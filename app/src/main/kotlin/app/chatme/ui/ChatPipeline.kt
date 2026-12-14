package app.chatme.ui

import androidx.room.withTransaction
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
import app.chatme.data.providerCredentials
import app.chatme.data.resolveBranchPath
import app.chatme.data.syncActiveBranch
import app.chatme.net.ChatOptions
import app.chatme.net.ChatTurn
import app.chatme.net.ChatUsage
import app.chatme.net.ReplyFailure
import app.chatme.net.ToolCall
import app.chatme.net.ToolExecutor
import app.chatme.net.ToolRegistry
import app.chatme.net.ToolRound
import app.chatme.data.ToolRecord
import app.chatme.data.MAX_FILE_BYTES
import app.chatme.data.traceJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal const val STREAM_UI_THROTTLE_MS = 64L

internal class ChatPipeline(
    private val db: AppDb,
    private val adapter: ProviderAdapter,
    private val keyFor: (String) -> String?,
    private val pickedDir: File,
    private val scope: CoroutineScope,
    private val writes: app.chatme.data.SessionWrites,
    private val state: MutableStateFlow<ChatState>,
    private val inputs: MutableMap<String, SessionInput>,
    private val deletedSessions: Set<String>,
    private val updateSession: (String, (ChatState) -> ChatState) -> Unit,
    private val notice: (String, String) -> Unit,
    private val saveInput: suspend (String, ChatState, SessionInput?) -> Unit,
    private val afterCommit: suspend () -> Unit,
) {
    private data class SendTarget(
        val binding: Binding,
        val model: ModelEntity,
        val effort: String,
        val systemPrompt: String,
        val params: ChatParameters,
        val actualModelLabel: String,
    )

    private val active get() = db.admission.active.value
    var request: ToolCall? = null
        private set
    private var approval: CompletableDeferred<Boolean>? = null

    fun decide(call: ToolCall, approved: Boolean) {
        if (state.value.toolRequest === call) approval?.complete(approved)
    }

    val isSending: Boolean
        get() = active != null

    fun isSendingSession(session: String): Boolean = active?.session == session

    fun stop() {
        active?.job?.cancel()
    }

    fun cancelForSession(id: String): Job? = active?.takeIf { it.session == id }?.job?.also { it.cancel() }

    private suspend fun resolveSendTarget(snapshot: ChatState): SendTarget {
        val globalPrompt = db.settings().get(KEY_GLOBAL_SYSTEM_PROMPT).orEmpty()
        val prompts = db.prompts().all()
        val params = loadChatParameters(db)
        val convPrompt = db.chat().conversation(snapshot.conversationId ?: snapshot.sessionKey)?.systemPrompt ?: snapshot.systemPrompt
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
                updateSession(snapshot.sessionKey) {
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
            val binding = providerCredentials(db, routeCase.providerId, keyFor)
            return SendTarget(
                binding,
                currentModel,
                routeCase.effort,
                resolveSystemPrompt(currentModel, convPrompt, globalPrompt, prompts),
                params,
                "${currentModel.displayName} · ${routeCase.caseName}",
            )
        }
        val model = checkNotNull(snapshot.model)
        val providerId = checkNotNull(snapshot.providerId)
        val binding = providerCredentials(db, providerId, keyFor)
        val currentModel = db.models().get(model.id)
        val currentIssue = selectionIssue(currentModel, snapshot.effort)
        if (currentIssue.isNotEmpty()) {
            updateSession(snapshot.sessionKey) { it.copy(model = currentModel) }
            error(currentIssue)
        }
        checkNotNull(currentModel)
        return SendTarget(
            binding,
            currentModel,
            snapshot.effort,
            resolveSystemPrompt(currentModel, convPrompt, globalPrompt, prompts),
            params,
            currentModel.displayName,
        )
    }

    private class PendingReply(val run: ReplyRun, val revision: Long?) {
        var assistant: MessageEntity? = null
    }

    private suspend fun PendingReply.commit(reply: MessageEntity, target: SendTarget, create: suspend () -> Unit) {
        target.binding.checkCurrent(db)
        run.job.ensureActive()
        check(active === run && run.session !in deletedSessions)
        check(revision == null || revision == db.admission.revision(run.session)) { "草稿已变化，请重新发送" }
        withContext(NonCancellable) {
            db.withTransaction {
                run.job.ensureActive()
                val conversation = db.chat().conversation(run.session)
                check(conversation?.currentLeafId == run.leaf) { "分支已变化，请重新打开对话" }
                check(db.models().get(target.model.id)?.providerId == target.binding.provider.id) { "模型归属已变化" }
                create()
                db.chat().insertMessage(reply)
            }
            assistant = reply
            afterCommit()
        }
    }

    private suspend fun SendTarget.prepareHistory(history: List<ChatTurn>) = withContext(Dispatchers.IO) {
        validateRequest(history, pickedDir)
        val budget = ContextBuilder.outputBudget(model, history, params.maxTokens)
        copy(params = params.copy(maxTokens = budget)) to history
    }

    private fun startReply(
        snapshot: ChatState,
        persistDraft: Boolean = false,
        prepare: suspend PendingReply.() -> Pair<SendTarget, List<ChatTurn>>,
    ) {
        lateinit var run: ReplyRun
        val revision = if (persistDraft) db.admission.revision(snapshot.sessionKey) else null
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val pending = PendingReply(run, revision)
            var failure: String? = null
            var status = "complete"
            val full = StringBuffer()
            val reasoning = StringBuffer()
            val usage = AtomicReference<ChatUsage?>(null)
            try {
                val paths = snapshot.pending.flatMap { it.allLocalPaths() } + snapshot.attachments.map { it.localPath }
                app.chatme.data.readingFiles(paths) {
                    val (target, history) = pending.prepare()
                    ensureActive()
                    streamReply(snapshot, target, history, pending, full, reasoning, usage)
                }
            } catch (e: CancellationException) {
                status = "stopped"
                throw e
            } catch (e: Exception) {
                status = "failed"
                val summary = when (e) {
                    is ReplyFailure -> e.summary
                    is java.net.SocketTimeoutException -> "网络读写超时"
                    is java.net.UnknownHostException -> "无法解析服务地址"
                    is java.net.SocketException, is java.io.EOFException, is java.net.ProtocolException -> "网络连接中断"
                    else -> "请求异常（${e.javaClass.simpleName}）"
                }
                pending.assistant = pending.assistant?.copy(failureSummary = summary)
                failure = "请求失败：${e.message}"
            } finally {
                finalizeReply(snapshot, pending.assistant, full, reasoning, usage.get(), status, failure,
                    restoreRevision = revision)
            }
        }
        run = ReplyRun(snapshot.sessionKey, snapshot.currentLeafId, job)
        if (!db.admission.claim(run)) {
            job.cancel()
            return
        }
        job.invokeOnCompletion { db.admission.release(run) }
        state.update { it.copy(sending = true, notice = "") }
        job.start()
    }

    fun editMessage(messageId: String, newText: String, confirmed: Boolean = false) {
        val snapshot = state.value
        val id = snapshot.conversationId ?: return
        if (snapshot.recovering || snapshot.importing || snapshot.loading || snapshot.sending || isSending) return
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
        startReply(snapshot) {
                val sendTarget = resolveSendTarget(snapshot)
                val currentModel = sendTarget.model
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
                val includedIds = includedHistoryIdsForContext(requestPath, sendTarget.params.contextMessages)
                val hasImages = requestAttachments.any { it.mime.startsWith("image/") && it.messageId in includedIds }
                if (hasImages && currentModel.vision == "NO") error("当前模型仅支持文字，不能发送图片")
                if (hasImages && currentModel.vision == "UNKNOWN" && !confirmed) error("看图能力已变化，请确认后重新发送")
                val history = requestHistoryForPath(
                    currentModel,
                    requestPath,
                    requestAttachments,
                    sendTarget.systemPrompt,
                    sendTarget.params.contextMessages,
                )
                val prepared = sendTarget.prepareHistory(history)
                writes.withLock {
                    require(snapshot.sessionKey !in deletedSessions) { "对话已删除" }
                    val newPath = requestPath + newReply
                    commit(newReply, sendTarget) {
                        db.chat().insertMessage(newUser)
                        clonedAttachments.forEach { db.chat().upsertAttachment(it) }
                        syncActiveBranch(db.chat(), id, newPath.map { it.id }, newReply.id, now)
                    }
                    val allAfter = allMessages + newUser + newReply
                    val allAttsAfter = allAttachments + clonedAttachments
                    updateSession(snapshot.sessionKey) {
                        it.copy(
                            messages = newPath,
                            currentLeafId = newReply.id,
                            branches = computeBranchInfos(allAfter, newPath),
                            attachments = branchAttachments(newPath, allAttsAfter),
                        )
                    }
                }
                prepared
        }
    }

    fun regenerate(assistantMessageId: String, confirmed: Boolean = false) {
        val snapshot = state.value
        val id = snapshot.conversationId ?: return
        if (snapshot.recovering || snapshot.importing || snapshot.loading || snapshot.sending || isSending) return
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
        startReply(snapshot) {
                val sendTarget = resolveSendTarget(snapshot)
                val currentModel = sendTarget.model
                val allMessages = db.chat().messages(id)
                val allAttachments = db.chat().attachments(id)
                val target = allMessages.firstOrNull { it.id == assistantMessageId && it.role == "assistant" } ?: error("原回复已不存在")
                val userMsg = target.parentId?.let { pid -> allMessages.firstOrNull { it.id == pid && it.role == "user" } }
                    ?: error("找不到对应的提问消息")
                val userPath = resolveBranchPath(allMessages, userMsg.id)
                val pathAttachments = branchAttachments(userPath, allAttachments)
                val includedIds = includedHistoryIdsForContext(userPath, sendTarget.params.contextMessages)
                val hasImages = pathAttachments.any { it.mime.startsWith("image/") && it.messageId in includedIds }
                if (hasImages && currentModel.vision == "NO") error("当前模型仅支持文字，不能发送图片")
                if (hasImages && currentModel.vision == "UNKNOWN" && !confirmed) error("看图能力已变化，请确认后重新发送")
                val history = requestHistoryForPath(
                    currentModel,
                    userPath,
                    pathAttachments,
                    sendTarget.systemPrompt,
                    sendTarget.params.contextMessages,
                )
                val prepared = sendTarget.prepareHistory(history)
                val now = System.currentTimeMillis()
                val newReply = MessageEntity(
                    run.replyId, id, userMsg.id, "assistant", "", now, true, "streaming",
                    actualModelId = sendTarget.actualModelLabel,
                )
                writes.withLock {
                    require(snapshot.sessionKey !in deletedSessions) { "对话已删除" }
                    val newPath = userPath + newReply
                    commit(newReply, sendTarget) {
                        syncActiveBranch(db.chat(), id, newPath.map { it.id }, newReply.id, now)
                    }
                    val allAfter = allMessages + newReply
                    updateSession(snapshot.sessionKey) {
                        it.copy(
                            messages = newPath,
                            currentLeafId = newReply.id,
                            branches = computeBranchInfos(allAfter, newPath),
                            attachments = pathAttachments,
                        )
                    }
                }
                prepared
        }
    }

    fun send(confirmed: Boolean = false) {
        val snapshot = state.value
        if (snapshot.recovering || snapshot.importing || snapshot.loading || snapshot.sending || isSending) return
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
        startReply(snapshot, persistDraft = true) {
                val currentFiles = withContext(Dispatchers.IO) {
                    validateFiles(snapshot.pending)
                    snapshot.pending.map { file ->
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
                val sendTarget = resolveSendTarget(snapshot)
                val currentModel = sendTarget.model
                val now = System.currentTimeMillis()
                val id = snapshot.conversationId ?: snapshot.sessionKey
                val userText = snapshot.draft.trim() + currentFiles.joinToString("") {
                    if (it.mime.startsWith("image/")) "\n图片：${it.name}" else it.requestText()
                }
                val existingConversation = db.chat().conversation(id)
                val allMessages = if (existingConversation != null) db.chat().messages(id) else emptyList()
                val currentPath = if (allMessages.isNotEmpty()) {
                    resolveBranchPath(allMessages, existingConversation?.currentLeafId ?: snapshot.currentLeafId)
                } else {
                    emptyList()
                }
                val allAttachments = db.chat().attachments(id)
                val currentAttachments = branchAttachments(currentPath, allAttachments)
                val includedIds = includedHistoryIdsForContext(currentPath, sendTarget.params.contextMessages, reserveForNewUser = true)
                val actualImages = currentFiles.any { it.attachedImages().isNotEmpty() } ||
                    currentAttachments.any { it.mime.startsWith("image/") && it.messageId in includedIds }
                if (actualImages && currentModel.vision == "NO") error("当前模型仅支持文字，不能发送图片")
                if (actualImages && currentModel.vision == "UNKNOWN" && !confirmed) error("看图能力已变化，请确认后重新发送")
                val history = requestHistory(
                    currentModel,
                    currentPath,
                    userText,
                    currentFiles,
                    currentAttachments,
                    sendTarget.systemPrompt,
                    sendTarget.params.contextMessages,
                )
                val prepared = sendTarget.prepareHistory(history)
                val user = MessageEntity(UUID.randomUUID().toString(), id, currentPath.lastOrNull()?.id, "user", userText, now, true)
                val reply = MessageEntity(
                    run.replyId, id, user.id, "assistant", "", now + 1, true, "streaming",
                    actualModelId = sendTarget.actualModelLabel,
                )
                val autoTitle = firstSentenceTitle(snapshot.draft).ifBlank { currentFiles.firstOrNull()?.name?.take(48) ?: "新对话" }
                writes.withLock {
                    require(snapshot.sessionKey !in deletedSessions) { "对话已删除" }
                    val savedAttachments = mutableListOf<AttachmentEntity>()
                    val newPath = currentPath + user + reply
                    commit(reply, sendTarget) {
                        val existingInTx = db.chat().conversation(id)
                        val resolvedTitle = snapshot.conversationTitle.ifBlank { autoTitle }
                        if (existingInTx == null) {
                            val selection = state.value.takeIf { it.sessionKey == snapshot.sessionKey } ?: snapshot
                            db.chat().upsertConversation(
                                ConversationEntity(
                                    id,
                                    resolvedTitle,
                                    selection.providerId,
                                    selection.model?.id,
                                    now,
                                    now,
                                    selection.effort,
                                    currentLeafId = reply.id,
                                    systemPrompt = selection.systemPrompt,
                                    routeModeId = selection.routeModeId,
                                    routeCaseId = selection.routeCaseId,
                                ),
                            )
                        } else if (existingInTx.title.isBlank()) {
                            db.chat().updateTitle(id, resolvedTitle, now)
                        }
                        db.chat().insertMessage(user)
                        syncActiveBranch(db.chat(), id, newPath.map { it.id }, reply.id, now)
                        db.chat().consumeDraft(id, snapshot.draft)
                        currentFiles.forEach { file ->
                            // Retrying a failed draft gets its own record; the old failed turn stays visible.
                            val attachment = AttachmentEntity(UUID.randomUUID().toString(), user.id, id, file.name, file.mime, file.path, now)
                            db.chat().upsertAttachment(attachment)
                            savedAttachments.add(attachment)
                            val meta = file.doc
                            if (meta != null && meta.pdfMode == PdfMode.IMAGES) {
                                meta.selectedUnits.zip(meta.renderedImages).forEach { (page, imgPath) ->
                                    val pageAttachment = AttachmentEntity(
                                        UUID.randomUUID().toString(), user.id, id,
                                        "${file.name} (第 ${page} 页).png", "image/png", imgPath, now,
                                    )
                                    db.chat().upsertAttachment(pageAttachment)
                                    db.chat().deleteDraftAttachment(id, imgPath)
                                    savedAttachments.add(pageAttachment)
                                }
                            }
                            db.chat().deleteDraftAttachment(id, file.path)
                        }
                    }
                    val allAfter = allMessages + user + reply
                    updateSession(snapshot.sessionKey) {
                        it.copy(
                            conversationId = id,
                            conversationTitle = it.conversationTitle.ifBlank { autoTitle },
                            messages = newPath,
                            currentLeafId = reply.id,
                            branches = computeBranchInfos(allAfter, newPath),
                            draft = if (revision == db.admission.revision(id)) "" else it.draft,
                            pending = it.pending.filterNot { file -> file in snapshot.pending },
                            attachments = currentAttachments + savedAttachments,
                        )
                    }
                    if (state.value.sessionKey != snapshot.sessionKey) {
                        val input = inputs[snapshot.sessionKey] ?: SessionInput("", emptyList())
                        inputs[snapshot.sessionKey] = SessionInput(
                            if (revision == db.admission.revision(id)) "" else input.text,
                            input.files.filterNot { it in snapshot.pending },
                        )
                    }
                }
                prepared
        }
    }

    private suspend fun streamReply(
        snapshot: ChatState,
        target: SendTarget,
        history: List<ChatTurn>,
        pending: PendingReply,
        full: StringBuffer,
        fullReasoning: StringBuffer,
        usageRef: AtomicReference<ChatUsage?>,
    ) {
        val reply = checkNotNull(pending.assistant)
        val sessionKey = snapshot.sessionKey
        val rounds = mutableListOf<ToolRound>()
        val checkpoints = Mutex()
        suspend fun saveCheckpoint() = checkpoints.withLock {
            check(db.chat().checkpoint(sessionKey, reply.id, full.toString(), fullReasoning.toString(), checkNotNull(pending.assistant).toolTrace) == 1) { "回复已失效" }
        }
        val uiDirty = AtomicBoolean(false)
        val firstToken = AtomicBoolean(true)
        var shownReasoning = ""
        fun flushUi() {
            val text = full.toString()
            if (shownReasoning.length != fullReasoning.length) shownReasoning = fullReasoning.toString()
            val reasoning = shownReasoning
            updateSession(sessionKey) { current ->
                current.copy(
                    messages = current.messages.map {
                        if (it.id == reply.id) it.copy(text = text, reasoning = reasoning) else it
                    },
                )
            }
        }
        coroutineScope {
            val uiFlusher = launch {
                while (true) {
                    delay(if (full.isEmpty()) 240L else STREAM_UI_THROTTLE_MS)
                    if (uiDirty.compareAndSet(true, false)) flushUi()
                }
            }
            val checkpoint = launch {
                while (true) {
                    delay(1000)
                    saveCheckpoint()
                }
            }
            try {
                while (true) {
                    var requested: ToolCall? = null
                    var signature: String? = null
                    target.binding.checkCurrent(db)
                    val text = adapter.stream(
                        target.binding.provider, target.binding.key, target.model, history, target.effort,
                        onReasoningDelta = { piece ->
                            fullReasoning.append(piece)
                            if (firstToken.compareAndSet(true, false)) flushUi() else uiDirty.set(true)
                        },
                        options = ChatOptions(
                            calculator = snapshot.calculator,
                            rounds = rounds.toList(),
                            onTool = { call, token -> requested = call; signature = token },
                            temperature = target.params.temperature,
                            topP = target.params.topP,
                            maxTokens = target.params.maxTokens,
                        ),
                        onUsage = { usage ->
                            val previous = usageRef.get()
                            fun sum(a: Int?, b: Int?) = if (a == null && b == null) null else Math.addExact(a ?: 0, b ?: 0)
                            usageRef.set(ChatUsage(
                                sum(previous?.promptTokens, usage.promptTokens),
                                sum(previous?.completionTokens, usage.completionTokens),
                            ))
                        },
                    ) { piece ->
                        full.append(piece)
                        if (firstToken.compareAndSet(true, false)) flushUi() else uiDirty.set(true)
                    }
                    val call = requested ?: break
                    check(rounds.size < ToolRegistry.MAX_ROUNDS) { "已达到每条回复 3 次计算上限" }
                    check(rounds.none { it.result.call.id == call.id }) { "工具调用 ID 重复" }
                    ensureActive()
                    val decision = CompletableDeferred<Boolean>()
                    approval = decision
                    request = call
                    updateSession(sessionKey) { it.copy(toolRequest = call) }
                    val approved = try {
                        decision.await()
                    } finally {
                        approval = null
                        request = null
                        updateSession(sessionKey) { it.copy(toolRequest = null) }
                    }
                    ensureActive()
                    if (!approved) throw CancellationException("已拒绝计算")
                    val result = ToolExecutor.execute(call, approved)
                    rounds += ToolRound(result, text, signature)
                    val trace = rounds.map { round ->
                        val completed = round.result
                        ToolRecord("chatme", ToolRegistry.calculator.name, completed.call.id,
                            "计算器 · ${completed.call.expression}", completed.value)
                    }.traceJson()
                    pending.assistant = reply.copy(toolTrace = trace)
                    if (text.isNotBlank()) full.append("\n\n")
                    updateSession(sessionKey) { current -> current.copy(messages = current.messages.map {
                        if (it.id == reply.id) it.copy(toolTrace = trace) else it
                    }) }
                    saveCheckpoint()
                }
            } finally {
                uiFlusher.cancelAndJoin()
                checkpoint.cancelAndJoin()
            }
        }
    }

    private suspend fun finish(row: MessageEntity) = writes.withLock {
        check(db.chat().finish(row.conversationId, row.id, row.text, row.reasoning, row.toolTrace,
            row.status, row.promptTokens, row.completionTokens, row.failureSummary) == 1) { "回复已失效" }
    }

    fun retrySave(row: MessageEntity) {
        if (isSending || db.admission.unsaved.value !== row) return
        scope.launch {
            try {
                withContext(NonCancellable) {
                    finish(row)
                    db.admission.unsaved.compareAndSet(row, null)
                    updateSession(row.conversationId) { current ->
                        current.copy(notice = "回复已保存", messages = current.messages.map { if (it.id == row.id) row else it })
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(row.conversationId, "本地保存失败：${e.message}")
            }
        }
    }

    private suspend fun finalizeReply(
        snapshot: ChatState,
        assistant: MessageEntity?,
        full: StringBuffer,
        fullReasoning: StringBuffer,
        usage: ChatUsage?,
        status: String,
        initialFailure: String?,
        restoreRevision: Long?,
    ) {
        withContext(NonCancellable) {
            var failure = initialFailure
            val terminal = assistant?.copy(text = full.toString(), reasoning = fullReasoning.toString(), status = status,
                promptTokens = usage?.promptTokens, completionTokens = usage?.completionTokens)
            try {
                terminal?.let { finish(it) }
            } catch (e: Exception) {
                db.admission.unsaved.value = terminal
                failure = "回复未保存，请重试本地保存：${e.message}"
            }
            if (initialFailure != null && terminal != null && restoreRevision != null) {
                try {
                    writes.withLock {
                        if (restoreRevision == db.admission.revision(snapshot.sessionKey)) {
                            restoreInput(snapshot)
                            saveInput(snapshot.sessionKey, snapshot, null)
                        }
                    }
                } catch (e: Exception) {
                    failure = "草稿保存失败：${e.message}"
                }
            }
            updateSession(snapshot.sessionKey) {
                it.copy(
                    notice = failure ?: it.notice,
                    messages = it.messages.map { message ->
                        when {
                            terminal == null || message.id != terminal.id -> message
                            db.admission.unsaved.value === terminal -> terminal.copy(status = "unsaved")
                            else -> terminal
                        }
                    },
                )
            }
        }
    }

    private fun restoreInput(snapshot: ChatState) {
        if (state.value.sessionKey == snapshot.sessionKey) {
            state.update {
                it.copy(
                    draft = it.draft.ifBlank { snapshot.draft },
                    pending = (it.pending + snapshot.pending).distinctBy { file -> file.path },
                )
            }
        } else {
            val input = inputs[snapshot.sessionKey] ?: SessionInput("", emptyList())
            inputs[snapshot.sessionKey] = SessionInput(
                input.text.ifBlank { snapshot.draft },
                (input.files + snapshot.pending).distinctBy { it.path },
            )
        }
    }
}
