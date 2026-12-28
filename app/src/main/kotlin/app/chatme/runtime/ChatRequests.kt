package app.chatme.runtime

import app.chatme.core.ArtifactStore
import app.chatme.core.CalendarEventArtifactUpsertRequest
import app.chatme.core.ChecklistArtifactUpsertRequest
import app.chatme.core.DraftArtifactUpsertRequest
import app.chatme.core.NativeWebSearchWire
import app.chatme.core.resolveNativeWebSearchWire
import app.chatme.documents.*

import app.chatme.data.AppDb
import app.chatme.data.AttachmentEntity
import app.chatme.data.ChatParameters
import app.chatme.data.ConversationEntity
import app.chatme.data.KEY_GLOBAL_SYSTEM_PROMPT
import app.chatme.data.MessageEntity
import app.chatme.data.ModelEntity
import app.chatme.data.Binding
import app.chatme.data.ReplyRun
import app.chatme.data.branchAttachments
import app.chatme.data.computeBranchInfos
import app.chatme.data.loadChatParameters
import app.chatme.data.loadWebSearchConfig
import app.chatme.data.resolveBranchPath
import app.chatme.data.ModelTransport
import app.chatme.capability.ArtifactToolBinding
import app.chatme.capability.ToolRegistry
import app.chatme.data.MAX_FILE_BYTES
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import app.chatme.data.providerWrites
import java.io.File
import java.util.UUID
import app.chatme.data.ReplyCreation

// UI preflight and authoritative branch planning. Only the selected input crosses the job boundary.
internal class ChatRequests(
    private val pipeline: ChatPipeline,
    private val db: AppDb,
    private val tools: ToolRegistry,
    private val adapter: ModelTransport,
    private val pickedDir: File,
    private val state: MutableStateFlow<ChatState>,
    private val skillAccess: SkillAccess?,
    private val updateSession: (String, (ChatState) -> ChatState) -> Unit,
    private val createActivateSkillTool: ((app.chatme.core.SkillActivator) -> app.chatme.capability.LocalTool?)? = null,
    private val artifactToolBindings: List<ArtifactToolBinding> = emptyList(),
) {
    private fun notice(session: String, text: String) = state.update {
        if (it.sessionKey == session) it.copy(notice = text) else it
    }

    private data class SendTarget(
        val binding: Binding,
        val model: ModelEntity,
        val effort: String,
        val systemPrompt: String,
        val params: ChatParameters,
        val actualModelLabel: String,
        val nativeWebSearch: NativeWebSearchWire,
        val autoAllowReadNetwork: Boolean = false,
    )

    private suspend fun resolveSendTarget(snapshot: ConversationEntity, epoch: Long): SendTarget {
        val globalPrompt = db.settings().get(KEY_GLOBAL_SYSTEM_PROMPT).orEmpty()
        val prompts = db.prompts().all()
        val params = loadChatParameters(db)
        val webCfg = loadWebSearchConfig(db)
        val nativeEnabled = webCfg?.nativeWebSearch == true
        val autoAllowReadNetwork = webCfg?.autoAllowReadNetwork == true
        val convPrompt = db.chat().conversation(snapshot.id)?.systemPrompt ?: snapshot.systemPrompt
        val modeId = snapshot.routeModeId
        if (modeId != null) {
            val mode = db.routes().getMode(modeId)
            val cases = db.routes().casesForMode(modeId)
            val routeCase = snapshot.routeCaseId?.let { cid -> cases.firstOrNull { it.id == cid } }
            val preProvider = routeCase?.let { db.providers().get(it.providerId) }
            val currentModel = routeCase?.let { db.models().get(it.modelId) }
            val effort = routeCase?.effort ?: snapshot.effort
            val issue = resolveSelectionIssue(modeId, snapshot.routeCaseId, mode, routeCase, preProvider, currentModel, effort)
            if (issue.isNotEmpty()) {
                updateSession(snapshot.id) {
                    it.copy(
                        providerId = routeCase?.providerId,
                        providerName = preProvider?.name.orEmpty(),
                        model = currentModel,
                        effort = effort,
                    )
                }
                error(issue)
            }
            checkNotNull(routeCase)
            checkNotNull(currentModel)
            val binding = adapter.bind(routeCase.providerId, epoch)
            val nativeWeb = resolveNativeWebSearchWire(
                binding.provider.kind, binding.provider.baseUrl, currentModel.remoteId, nativeEnabled,
            )
            return SendTarget(
                binding,
                currentModel,
                routeCase.effort,
                resolveSystemPrompt(currentModel, convPrompt, globalPrompt, prompts),
                params,
                "${currentModel.displayName} · ${routeCase.caseName}",
                nativeWeb,
                autoAllowReadNetwork,
            )
        }
        val modelId = checkNotNull(snapshot.modelId)
        val providerId = checkNotNull(snapshot.providerId)
        val binding = adapter.bind(providerId, epoch)
        val currentModel = db.models().get(modelId)
        val currentIssue = selectionIssue(currentModel, snapshot.effort)
        if (currentIssue.isNotEmpty()) {
            updateSession(snapshot.id) { it.copy(model = currentModel) }
            error(currentIssue)
        }
        checkNotNull(currentModel)
        val nativeWeb = resolveNativeWebSearchWire(
            binding.provider.kind, binding.provider.baseUrl, currentModel.remoteId, nativeEnabled,
        )
        return SendTarget(
            binding,
            currentModel,
            snapshot.effort,
            resolveSystemPrompt(currentModel, convPrompt, globalPrompt, prompts),
            params,
            currentModel.displayName,
            nativeWeb,
            autoAllowReadNetwork,
        )
    }

    private suspend fun SendTarget.prepareHistory(
        conversationId: String, replyId: String, epoch: Long,
        enabledTools: Set<String>, confirmed: Boolean, path: List<MessageEntity>, attachments: List<AttachmentEntity>,
        skills: SkillSelection?, text: String? = null, files: List<PendingFile> = emptyList(),
    ) = withContext(Dispatchers.IO) {
        val boundTools = tools.bindForRequest(enabledTools)
        val useSkillCatalog = createActivateSkillTool != null && skillAccess != null && enabledTools.isNotEmpty()
        var plan = planChat(model, effort, systemPrompt, params, boundTools, confirmed, path, attachments,
            binding.provider.kind, text, files, skills, skillAccess, nativeWebSearch, enableSkillCatalog = useSkillCatalog,
            autoAllowReadNetwork = autoAllowReadNetwork)
        val slot = plan.dynamicSkillSlot
        if (useSkillCatalog && !plan.skillCatalog.isEmpty && slot != null) {
            val activateTool = createActivateSkillTool?.invoke(slot)
            if (activateTool != null) {
                val withActivate = plan.copy(tools = plan.tools.withExtraTool(activateTool))
                plan = withActivate.prepareInitial(binding.provider.kind)
            }
        }
        val store = object : ArtifactStore {
            override suspend fun upsertChecklist(request: ChecklistArtifactUpsertRequest) =
                app.chatme.data.upsertChecklistArtifact(db, epoch, conversationId, replyId, request)
            override suspend fun upsertDraft(request: DraftArtifactUpsertRequest) =
                app.chatme.data.upsertDraftArtifact(db, epoch, conversationId, replyId, request)
            override suspend fun upsertCalendarEvent(request: CalendarEventArtifactUpsertRequest) =
                app.chatme.data.upsertCalendarEventArtifact(db, epoch, conversationId, replyId, request)
        }
        for (artifact in artifactToolBindings) {
            if (artifact.capabilityId !in enabledTools) continue
            val upsertTool = artifact.factory(store) ?: continue
            val withUpsert = plan.copy(tools = plan.tools.replaceTool(artifact.capabilityId, upsertTool))
            plan = withUpsert.prepareInitial(binding.provider.kind)
        }
        validateRequest(plan.turns, pickedDir)
        plan
    }

    private fun startReply(
        stateAtClick: ChatState, send: Boolean = false,
        prepare: suspend (ReplyRun, ConversationEntity, List<PendingFile>, Set<String>, Long) -> PreparedReply,
    ) {
        val id = stateAtClick.sessionKey
        val files = if (send) stateAtClick.pending else emptyList()
        val input = stateAtClick.draftWrite(id, if (send) stateAtClick.draft else "", if (send) files else null)
        val paths = files.flatMap { it.allLocalPaths() } + stateAtClick.attachments.map { it.localPath }
        val enabled = stateAtClick.enabledTools
        val generation = db.admission.webGeneration
        val epoch = stateAtClick.restoreEpoch
        pipeline.startReply(id, stateAtClick.currentLeafId, epoch, paths, input.takeIf { send }, {
            updateSession(id) {
                it.copy(draft = it.draft.ifBlank { input.row.draftText },
                    pending = (it.pending + files).distinctBy { file -> file.path })
            }
        }, onClaim = { state.update { it.copy(sending = true, notice = "") } }) { run ->
            prepare(run, input.row, files, enabled, epoch).also { prepared ->
                val plan = prepared.plan
                plan.tools.releaseAfter(run.job)
                if (plan.nativeWebSearch != NativeWebSearchWire.NONE || plan.tools.hasBoundTools) {
                    providerWrites.withLock {
                        check(generation == db.admission.webGeneration) { "联网配置已变化，请重新发送" }
                        run.revokeWeb = {
                            plan.tools.revoke()
                            run.job.cancel()
                        }
                    }
                }
            }
        }
    }

    fun editMessage(messageId: String, newText: String, confirmed: Boolean = false) {
        val snapshot = state.value
        val id = snapshot.conversationId ?: return
        if (snapshot.recovering || snapshot.importing || snapshot.loading || snapshot.sending || pipeline.isSending) return
        val issue = currentSelectionIssue(snapshot)
        if (issue.isNotEmpty()) {
            notice(snapshot.sessionKey, issue)
            return
        }
        val model = checkNotNull(snapshot.model)
        val trimmed = newText.trim()
        val origMsg = snapshot.messages.firstOrNull { it.id == messageId && it.role == "user" } ?: return
        val origAtts = snapshot.attachments.filter { it.messageId == origMsg.id }
        if (trimmed.isEmpty() && origAtts.isEmpty()) {
            notice(snapshot.sessionKey, "问题内容不能为空")
            return
        }
        val ancestorPrefix = snapshot.messages.takeWhile { it.id != origMsg.id }
        val preCheckIds = includedHistoryIdsForContext(ancestorPrefix + origMsg, snapshot.contextMessages)
        val preImages = snapshot.attachments.any { it.mime.startsWith("image/") && it.messageId in preCheckIds }
        if (preImages && model.vision == "NO") {
            notice(snapshot.sessionKey, "当前模型仅支持文字，不能发送图片；请自行选择其他模型")
            return
        }
        if (!confirmed && preImages && model.vision == "UNKNOWN") {
            notice(snapshot.sessionKey, "请先确认附件限制后发送")
            return
        }
        startReply(snapshot) { run, input, _, enabled, epoch ->
            val sendTarget = resolveSendTarget(input, epoch)
            val allMessages = db.chat().messages(id)
            val allAttachments = db.chat().attachments(id)
            val target = allMessages.firstOrNull { it.id == messageId && it.role == "user" } ?: error("原问题已不存在")
            val targetAttachments = allAttachments.filter { it.messageId == target.id }
            require(trimmed.isNotEmpty() || targetAttachments.isNotEmpty()) { "问题内容不能为空" }
            val ancestorPath = target.parentId?.let { resolveBranchPath(allMessages, it) }.orEmpty()
            val ancestorAttachments = branchAttachments(ancestorPath, allAttachments)
            val now = System.currentTimeMillis()
            val newUser = MessageEntity(UUID.randomUUID().toString(), id, target.parentId, "user", trimmed, now, true)
            val newReply = MessageEntity(
                run.replyId, id, newUser.id, "assistant", "", now + 1, true, "streaming",
                actualModelId = sendTarget.actualModelLabel,
            )
            val clonedAttachments = targetAttachments.map { att ->
                AttachmentEntity(UUID.randomUUID().toString(), newUser.id, id, att.name, att.mime, att.localPath, now)
            }
            val requestPath = ancestorPath + newUser
            val requestAttachments = ancestorAttachments + clonedAttachments
            val prepared = sendTarget.prepareHistory(id, run.replyId, epoch, enabled, confirmed, requestPath, requestAttachments, snapshot.skillSelection)
            val newPath = requestPath + newReply
            val change = ReplyCreation(newReply, newUser, newPath.map { it.id }, clonedAttachments)
            PreparedReply(sendTarget.binding, prepared, { change }) {
                val allAfter = allMessages + newUser + newReply
                val allAttsAfter = allAttachments + clonedAttachments
                updateSession(id) {
                    it.copy(
                        skillSelection = it.afterSkillUse(snapshot),
                        messages = newPath,
                        currentLeafId = newReply.id,
                        branches = computeBranchInfos(allAfter, newPath),
                        attachments = branchAttachments(newPath, allAttsAfter),
                    )
                }
            }
        }
    }

    fun regenerate(assistantMessageId: String, confirmed: Boolean = false) {
        val snapshot = state.value
        val id = snapshot.conversationId ?: return
        if (snapshot.recovering || snapshot.importing || snapshot.loading || snapshot.sending || pipeline.isSending) return
        val issue = currentSelectionIssue(snapshot)
        if (issue.isNotEmpty()) {
            notice(snapshot.sessionKey, issue)
            return
        }
        val model = checkNotNull(snapshot.model)
        val targetOnPath = snapshot.messages.firstOrNull { it.id == assistantMessageId && it.role == "assistant" } ?: return
        val userPrefix = snapshot.messages.takeWhile { it.id != targetOnPath.id }
        val preCheckIds = includedHistoryIdsForContext(userPrefix, snapshot.contextMessages)
        val preImages = snapshot.attachments.any { it.mime.startsWith("image/") && it.messageId in preCheckIds }
        if (preImages && model.vision == "NO") {
            notice(snapshot.sessionKey, "当前模型仅支持文字，不能发送图片；请自行选择其他模型")
            return
        }
        if (!confirmed && preImages && model.vision == "UNKNOWN") {
            notice(snapshot.sessionKey, "请先确认附件限制后发送")
            return
        }
        startReply(snapshot) { run, input, _, enabled, epoch ->
            val sendTarget = resolveSendTarget(input, epoch)
            val allMessages = db.chat().messages(id)
            val allAttachments = db.chat().attachments(id)
            val target = allMessages.firstOrNull { it.id == assistantMessageId && it.role == "assistant" } ?: error("原回复已不存在")
            val userMsg = target.parentId?.let { pid -> allMessages.firstOrNull { it.id == pid && it.role == "user" } }
                ?: error("找不到对应的提问消息")
            val userPath = resolveBranchPath(allMessages, userMsg.id)
            val pathAttachments = branchAttachments(userPath, allAttachments)
            val prepared = sendTarget.prepareHistory(id, run.replyId, epoch, enabled, confirmed, userPath, pathAttachments, snapshot.skillSelection)
            val now = System.currentTimeMillis()
            val newReply = MessageEntity(
                run.replyId, id, userMsg.id, "assistant", "", now, true, "streaming",
                actualModelId = sendTarget.actualModelLabel,
            )
            val newPath = userPath + newReply
            val change = ReplyCreation(newReply, null, newPath.map { it.id }, emptyList())
            PreparedReply(sendTarget.binding, prepared, { change }) {
                val allAfter = allMessages + newReply
                updateSession(id) {
                    it.copy(
                        skillSelection = it.afterSkillUse(snapshot),
                        messages = newPath,
                        currentLeafId = newReply.id,
                        branches = computeBranchInfos(allAfter, newPath),
                        attachments = pathAttachments,
                    )
                }
            }
        }
    }

    fun send(confirmed: Boolean = false) {
        val snapshot = state.value
        if (snapshot.recovering || snapshot.importing || snapshot.loading || snapshot.sending || pipeline.isSending) return
        val issue = currentSelectionIssue(snapshot)
        if (issue.isNotEmpty()) {
            notice(snapshot.sessionKey, issue)
            return
        }
        val model = checkNotNull(snapshot.model)
        if (snapshot.draft.isBlank() && snapshot.pending.isEmpty()) return
        val unready = snapshot.pending.firstOrNull { it.doc?.ready == false }
        if (unready != null) {
            notice(snapshot.sessionKey, unready.doc?.blockingReason.orEmpty().ifBlank { "附件 ${unready.name} 尚未完成范围或模式选择" })
            return
        }
        val preCheckIds = includedHistoryIdsForContext(snapshot.messages, snapshot.contextMessages, reserveForNewUser = true)
        val images = snapshot.pending.any { it.attachedImages().isNotEmpty() } ||
            snapshot.attachments.any { it.mime.startsWith("image/") && it.messageId in preCheckIds }
        if (images && model.vision == "NO") {
            notice(snapshot.sessionKey, "当前模型仅支持文字，不能发送图片；请移除图片或自行选择其他模型")
            return
        }
        if (!confirmed && images && model.vision == "UNKNOWN") {
            notice(snapshot.sessionKey, "请先确认附件限制后发送")
            return
        }
        startReply(snapshot, send = true) { run, input, files, enabled, epoch ->
            val currentFiles = withContext(Dispatchers.IO) {
                validateFiles(files)
                files.map { file ->
                    val doc = file.doc
                    if (doc == null) {
                        inspectPicked(file)
                    } else {
                        require(doc.ready) { doc.blockingReason.ifBlank { "文档尚未完成处理" } }
                        require(File(file.path).length() in 1..MAX_FILE_BYTES) { "附件缺失、为空或超过 5 MiB" }
                        require(doc.digests == file.fingerprints()) { "文档已变化，请重新确认范围" }
                        if (doc.pdfMode == PdfMode.IMAGES) {
                            require(doc.renderedImages.isNotEmpty()) { "未找到已渲染的 PDF 页面图片，请重新选择页码" }
                            doc.renderedImages.forEach { imgPath ->
                                require(File(imgPath).canonicalFile.parentFile == pickedDir.canonicalFile) { "图片路径不在私有附件目录" }
                                inspectImage(PendingFile(file.name, "image/png", imgPath))
                            }
                        } else {
                            require(!file.text.isNullOrBlank()) { "文档正文为空，请重新选择范围" }
                        }
                        file.copy(bytes = File(file.path).length())
                    }
                }
            }
            val sendTarget = resolveSendTarget(input, epoch)
            val now = System.currentTimeMillis()
            val id = input.id
            val userText = input.draftText.trim() + currentFiles.joinToString("") {
                if (it.mime.startsWith("image/")) "\n图片：${it.name}" else it.requestText()
            }
            val existingConversation = db.chat().conversation(id)
            val allMessages = if (existingConversation != null) db.chat().messages(id) else emptyList()
            val currentPath = if (allMessages.isNotEmpty()) {
                resolveBranchPath(allMessages, existingConversation?.currentLeafId ?: run.leaf)
            } else {
                emptyList()
            }
            val allAttachments = db.chat().attachments(id)
            val currentAttachments = branchAttachments(currentPath, allAttachments)
            val prepared = sendTarget.prepareHistory(id, run.replyId, epoch, enabled, confirmed, currentPath, currentAttachments,
                snapshot.skillSelection, userText, currentFiles)
            val user = MessageEntity(UUID.randomUUID().toString(), id, currentPath.lastOrNull()?.id, "user", userText, now, true)
            val reply = MessageEntity(
                run.replyId, id, user.id, "assistant", "", now + 1, true, "streaming",
                actualModelId = sendTarget.actualModelLabel,
            )
            val autoTitle = firstSentenceTitle(input.draftText).ifBlank { currentFiles.firstOrNull()?.name?.take(48) ?: "新对话" }
            val newPath = currentPath + user + reply
            val savedAttachments = buildList {
                currentFiles.forEach { file ->
                    add(AttachmentEntity(UUID.randomUUID().toString(), user.id, id, file.name, file.mime, file.path, now))
                    val meta = file.doc
                    if (meta != null && meta.pdfMode == PdfMode.IMAGES) {
                        meta.selectedUnits.zip(meta.renderedImages).forEach { (page, imgPath) ->
                            add(AttachmentEntity(UUID.randomUUID().toString(), user.id, id,
                                "${file.name} (第 ${page} 页).png", "image/png", imgPath, now))
                        }
                    }
                }
            }
            PreparedReply(sendTarget.binding, prepared, {
                // A queued selection may have won SessionWrites while attachments were being read.
                val selection = state.value.takeIf { it.sessionKey == id }?.draftWrite(id, input.draftText)?.row ?: input
                val row = selection.copy(title = input.title.ifBlank { autoTitle }, currentLeafId = reply.id, createdAt = now, updatedAt = now)
                ReplyCreation(reply, user, newPath.map { it.id }, savedAttachments, row)
            }) { revision ->
                val allAfter = allMessages + user + reply
                updateSession(id) {
                    it.copy(
                        conversationId = id,
                        conversationTitle = it.conversationTitle.ifBlank { autoTitle },
                        skillSelection = it.afterSkillUse(snapshot),
                        messages = newPath,
                        currentLeafId = reply.id,
                        branches = computeBranchInfos(allAfter, newPath),
                        draft = if (revision == db.admission.revision(id)) "" else it.draft,
                        pending = it.pending.filterNot { file -> file in files },
                        attachments = currentAttachments + savedAttachments,
                    )
                }
            }
        }
    }

    fun steer(rawText: String = state.value.steerInput, confirmed: Boolean = false): Boolean {
        val snapshot = state.value
        if (!db.admission.ready || db.admission.restoring || snapshot.recovering || snapshot.loading) {
            return false
        }
        val session = snapshot.sessionKey
        val files = snapshot.steerPending
        if (rawText.isBlank() && files.isEmpty()) return false
        if (snapshot.importing) {
            notice(session, "请等待附件读取完成")
            return false
        }
        val unready = files.firstOrNull { it.doc?.ready == false }
        if (unready != null) {
            notice(session, unready.doc?.blockingReason?.ifBlank { "文档尚未就绪" } ?: "文档尚未就绪")
            return false
        }
        val hasImages = files.any { it.mime.startsWith("image/") || it.doc?.renderedImages?.isNotEmpty() == true }
        if (hasImages) {
            when (snapshot.model?.vision) {
                "NO" -> {
                    notice(session, "当前模型仅支持文字，不能追加图片")
                    return false
                }
                "UNKNOWN" -> if (!confirmed) {
                    notice(session, "当前模型看图能力未知，请确认后再追加图片")
                    return false
                }
            }
        }
        val active = db.admission.active.value
        if (active == null || active.session != session) {
            notice(session, "当前会话未在生成，无法追加指令")
            return false
        }
        val steerAttachments = files.map { file ->
            app.chatme.data.SteerAttachment(
                name = file.name,
                mime = file.mime,
                localPath = file.path,
                documentText = file.text.orEmpty(),
                renderedImages = file.doc?.renderedImages.orEmpty(),
                draftDocumentJson = file.documentJson(),
                sizeBytes = file.bytes.takeIf { it > 0L } ?: File(file.path).length(),
            )
        }
        val result = pipeline.steer(session, app.chatme.data.SteerInput(rawText, steerAttachments))
        return when (result.status) {
            app.chatme.data.SteerEnqueueStatus.ACCEPTED -> {
                updateSession(session) {
                    it.copy(steerInput = "", steerPending = emptyList(), notice = "已加入补充指令，等待当前步骤完成后吸收")
                }
                true
            }
            app.chatme.data.SteerEnqueueStatus.EMPTY -> false
            app.chatme.data.SteerEnqueueStatus.TOO_LONG -> {
                notice(session, "补充指令过长（最多 ${app.chatme.data.PendingSteerQueue.MAX_STEER_CHARS} 字）")
                false
            }
            app.chatme.data.SteerEnqueueStatus.TOO_MANY_ATTACHMENTS -> {
                notice(session, "待吸收附件过多（最多 ${app.chatme.data.PendingSteerQueue.MAX_QUEUED_ATTACHMENTS} 个）")
                false
            }
            app.chatme.data.SteerEnqueueStatus.ATTACHMENTS_TOO_LARGE -> {
                notice(session, "待吸收附件总大小超过上限（最多 16 MiB）")
                false
            }
            app.chatme.data.SteerEnqueueStatus.QUEUE_FULL -> {
                notice(session, "待吸收指令已满（最多 ${app.chatme.data.PendingSteerQueue.MAX_QUEUED_STEERS} 条），请稍候")
                false
            }
            app.chatme.data.SteerEnqueueStatus.CLOSED,
            app.chatme.data.SteerEnqueueStatus.SESSION_MISMATCH -> {
                notice(session, "当前回复即将结束或已切换会话，无法追加指令")
                false
            }
        }
    }
}
