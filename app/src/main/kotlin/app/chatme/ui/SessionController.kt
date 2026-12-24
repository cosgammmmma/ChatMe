package app.chatme.ui

import app.chatme.runtime.*

import androidx.room.withTransaction
import app.chatme.data.AppDb
import app.chatme.data.AppSettingEntity
import app.chatme.data.AttachmentEntity
import app.chatme.data.ConversationEntity
import app.chatme.data.ConversationSearchHit
import app.chatme.data.KEY_LAST_CHAT
import app.chatme.data.MessageEntity
import app.chatme.data.PendingDraft
import app.chatme.data.branchAttachments
import app.chatme.data.cleanupUnusedFiles
import app.chatme.data.computeBranchInfos
import app.chatme.data.descendToLeaf
import app.chatme.data.escapeLikeQuery
import app.chatme.data.nextLeafAfterDelete
import app.chatme.data.normalizeConversationTitle
import app.chatme.data.normalizeSearchQuery
import app.chatme.data.resolveBranchPath
import app.chatme.data.saveDraft
import app.chatme.data.subtreeIds
import app.chatme.data.syncActiveBranch
import app.chatme.documents.*
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class SessionController(
    private val db: AppDb,
    private val pickedDir: File,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<ChatState>,
    private val catalogState: StateFlow<CatalogSnapshot?>,
    private val inputs: MutableMap<String, SessionInput>,
    private val streamer: ChatPipeline,
    private val tools: app.chatme.capability.ToolRegistry,
) {
    private var loadJob: Job? = null
    private val writes = db.admission.writes
    private val deletedSessions = db.admission.deleted

    init {
        windows.add(this)
        var epoch = db.admission.restored.value
        scope.launch {
            db.admission.restored.collect { current ->
                if (current != epoch) {
                    epoch = current
                    inputs.clear()
                    try {
                        val visible = state.value.sessionKey
                        state.update { it.copy(loading = true, restoreEpoch = current, skillSelection = null) }
                        val ids = db.chat().allConversations().mapTo(hashSetOf()) { it.id }
                        deletedSessions.removeAll(ids)
                        if (state.value.sessionKey == visible) {
                            if (visible in ids) loadConversation(visible, null, reload = true)
                            else state.update { it.copy(loading = false) }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        state.update { it.copy(loading = false, notice = "已恢复，页面刷新失败：${e.message}") }
                    }
                }
            }
        }
        scope.launch {
            db.chat().observeConversations().collect { rows ->
                state.update { it.copy(conversations = rows) }
            }
        }
        scope.launch {
            state.map { it.sessionKey }.distinctUntilChanged().collectLatest { id ->
                db.artifacts().observeForConversation(id).collect { rows ->
                    state.update { current ->
                        if (current.sessionKey == id) current.copy(artifacts = rows) else current
                    }
                }
            }
        }
    }

    fun close() { windows.remove(this) }

    suspend fun restoreLast(initialSession: String) {
        val last = db.admission.pendingQuick() ?: db.chat().lastConversationId(db.settings().get(KEY_LAST_CHAT))
        val catalog = catalogState.filterNotNull().first()
        val current = state.value
        if (current.sessionKey == initialSession && current.draft.isEmpty() && current.pending.isEmpty() &&
            current.model == null && !current.loading && !current.importing && !current.sending) {
            if (last != null) open(last) else state.update { it.withDefaults(catalog) }
        }
    }

    fun openBlankDraft(resume: () -> Unit): Boolean {
        if (!leaveConversation(resume)) return false
        startBlankDraftSession()
        return true
    }

    private suspend fun rememberLastChat(id: String) {
        if (state.value.sessionKey == id && db.settings().get(KEY_LAST_CHAT) != id) {
            db.settings().upsert(AppSettingEntity(KEY_LAST_CHAT, id))
        }
    }

    private fun rememberInput() {
        val current = state.value
        if (current.loading) return
        inputs[current.sessionKey] = SessionInput(current.draft, current.pending)
    }

    private var draftSave: Job? = null

    private fun leaveConversation(resume: () -> Unit): Boolean {
        val previous = state.value
        val quick = previous.conversationId == null && !previous.loading && !streamer.isSendingSession(previous.sessionKey)
        if (quick && db.admission.draftPending(previous.sessionKey)) {
            val id = previous.sessionKey
            val revision = db.admission.revision(id)
            val save = draftSave
            val epoch = db.admission.restored.value
            scope.launch {
                save?.join()
                if (state.value.sessionKey != id || revision != db.admission.revision(id)) return@launch
                if (db.admission.draftPending(id)) notice(id, "草稿保存失败，请重新编辑后再切换")
                else db.admission.dispatch(epoch, resume)
            }
            return false
        }
        rememberInput()
        if (quick) discardSession(previous.sessionKey)
        return true
    }

    private fun startBlankDraftSession(name: String = "") {
        loadJob?.cancel()
        state.update {
            val inheritedIssue = if (it.routeModeId != null || it.model != null) currentSelectionIssue(it) else ""
            ChatState(
                enabledTools = tools.defaultEnabledIds,
                restoreEpoch = it.restoreEpoch,
                conversations = it.conversations, providers = it.providers,
                providerId = it.providerId, providerName = it.providerName,
                model = it.model, models = it.models, effort = it.effort,
                conversationTitle = name, loading = name.isNotEmpty(),
                sending = streamer.isSending,
                activeRunSession = db.admission.active.value?.session,
                loopStatus = null,
                recovering = it.recovering,
                importing = it.importing,
                globalSystemPrompt = it.globalSystemPrompt,
                routeModes = it.routeModes,
                allRouteCases = it.allRouteCases,
                routeModeId = it.routeModeId,
                routeCaseId = it.routeCaseId,
                contextMessages = it.contextMessages,
                notice = inheritedIssue,
            ).let { fresh -> catalogState.value?.let(fresh::withDefaults) ?: fresh }
        }
    }

    fun newChat(title: String = "") {
        if (!db.admission.ready || !leaveConversation { newChat(title) }) return
        val name = title.trim()
        startBlankDraftSession(name)
        if (name.isEmpty()) return
        val snapshot = state.value
        scope.launch {
            try {
                writes.withLock {
                    val now = System.currentTimeMillis()
                    db.chat().upsertConversation(
                        ConversationEntity(
                            snapshot.sessionKey, name, snapshot.providerId, snapshot.model?.id,
                            now, now, snapshot.effort,
                            routeModeId = snapshot.routeModeId,
                            routeCaseId = snapshot.routeCaseId,
                        ),
                    )
                    rememberLastChat(snapshot.sessionKey)
                    updateSession(snapshot.sessionKey) { it.copy(conversationId = snapshot.sessionKey, loading = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateSession(snapshot.sessionKey) { it.copy(loading = false, notice = "新建对话失败：${e.message}") }
            }
        }
    }

    fun open(id: String, targetMessageId: String? = null) {
        if (db.admission.ready) loadConversation(id, targetMessageId, false)
    }

    private fun loadConversation(id: String, targetMessageId: String?, reload: Boolean) {
        if (!reload && state.value.conversationId == id) {
            if (targetMessageId != null && state.value.messages.none { it.id == targetMessageId }) {
                switchBranch(targetMessageId)
            }
            return
        }
        if (!reload && !leaveConversation { open(id, targetMessageId) }) return
        loadJob?.cancel()
        val input = inputs[id] ?: SessionInput("", emptyList())
        state.update {
            ChatState(
                enabledTools = tools.defaultEnabledIds,
                restoreEpoch = it.restoreEpoch,
                conversations = it.conversations, providers = it.providers,
                conversationId = id, sessionKey = id, loading = true,
                sending = streamer.isSending,
                activeRunSession = db.admission.active.value?.session,
                loopStatus = db.admission.active.value?.takeIf { it.session == id }?.loopStatus?.value,
                toolRequest = db.admission.approval.value?.takeIf { it.run.session == id }?.call,
                draft = input.text, pending = input.files,
                recovering = it.recovering,
                importing = it.importing,
                globalSystemPrompt = it.globalSystemPrompt,
                routeModes = it.routeModes,
                allRouteCases = it.allRouteCases,
                contextMessages = it.contextMessages,
            )
        }
        loadJob = scope.launch {
            try {
                val epoch = db.admission.ticket()
                while (true) {
                    val draftRows = db.admission.pendingDraft(id)?.files ?: db.chat().attachments(id).filter { it.messageId == null }
                    var attachmentError = ""
                    val files = withContext(Dispatchers.IO) {
                        app.chatme.data.readingFiles(draftRows.map { it.localPath }) {
                            draftRows.filterNot { it.id.startsWith("page:") }.map { attachment ->
                                val file = PendingFile(attachment.name, attachment.mime, attachment.localPath)
                                try {
                                    file.restoreDocument(attachment.draftDocument, pickedDir)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    attachmentError = "草稿附件不可读，请移除后重选：${e.message}"
                                    if (file.mime == PDF_MIME || file.mime == DOCX_MIME || attachment.draftDocument != null)
                                        file.copy(doc = DocMeta(if (file.mime == PDF_MIME) "pdf" else "docx", 0, ready = false, blockingReason = attachmentError))
                                    else file
                                }
                            }
                        }
                    }
                    if (publishConversation(id, targetMessageId, epoch, draftRows, files, attachmentError)) break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateSession(id) { it.copy(loading = false, notice = "读取对话失败：${e.message}") }
            }
        }
    }

    private suspend fun publishConversation(
        id: String, targetMessageId: String?, epoch: Long, draftRows: List<AttachmentEntity>,
        files: List<PendingFile>, attachmentError: String,
    ) = writes.withLock {
        check(db.admission.ticket() == epoch) { "数据已恢复，请重新打开" }
        val attachments = db.chat().attachments(id)
        val pending = db.admission.pendingDraft(id)
        if ((pending?.files ?: attachments.filter { it.messageId == null }) != draftRows) return@withLock false
        val saved = db.chat().conversation(id)
        val conversation = saved ?: pending?.takeIf { it.quick }?.row ?: error("对话已不存在")
        val allMessages = db.chat().messages(id)
        val preferredLeaf = if (!streamer.isSendingSession(id) && targetMessageId != null && allMessages.any { it.id == targetMessageId }) {
            descendToLeaf(allMessages, targetMessageId)
        } else conversation.currentLeafId
        val path = resolveBranchPath(allMessages, preferredLeaf).map { row ->
            db.admission.unsaved.value?.takeIf { it.id == row.id }?.copy(status = "unsaved") ?: row
        }
        val leafId = path.lastOrNull()?.id
        val branches = computeBranchInfos(allMessages, path)
        val historyFiles = branchAttachments(path, attachments)
        if (targetMessageId != null && leafId != null && leafId != conversation.currentLeafId) {
            db.withTransaction {
                syncActiveBranch(db.chat(), id, path.map { it.id }, leafId, System.currentTimeMillis())
            }
            project(id) { it.copy(messages = path, currentLeafId = leafId, branches = branches, attachments = historyFiles) }
        }
        val routeMode = conversation.routeModeId?.let { db.routes().getMode(it) }
        val modeCases = conversation.routeModeId?.let { db.routes().casesForMode(it) }.orEmpty()
        val routeCase = conversation.routeCaseId?.let { cid -> modeCases.firstOrNull { it.id == cid } }
        val effectiveProviderId = if (conversation.routeModeId != null) routeCase?.providerId else conversation.providerId
        val effectiveModelId = if (conversation.routeModeId != null) routeCase?.modelId else conversation.modelId
        val effectiveEffort = if (conversation.routeModeId != null) (routeCase?.effort ?: conversation.effort) else conversation.effort
        val provider = effectiveProviderId?.let { db.providers().get(it) }
        val models = effectiveProviderId?.let { db.models().forProvider(it) }.orEmpty()
        val model = models.firstOrNull { it.id == effectiveModelId }
        val issue = if (conversation.routeModeId != null) {
            resolveSelectionIssue(conversation.routeModeId, conversation.routeCaseId, routeMode, routeCase, provider, model, effectiveEffort)
        } else selectionIssue(model, effectiveEffort)
        if (saved != null) rememberLastChat(id)
        val unsavedDraft = db.admission.pendingDraft(id)
        val restored = SessionInput(unsavedDraft?.row?.draftText ?: conversation.draftText, files)
        val artifacts = db.artifacts().forConversation(id)
        inputs[id] = restored
        updateSession(id) {
            it.copy(
                conversationTitle = conversation.title, messages = path.map { row ->
                    db.admission.active.value?.visible?.takeIf { row.status == "streaming" && it.id == row.id } ?: row
                },
                providerId = effectiveProviderId, providerName = provider?.name.orEmpty(),
                model = model, models = models, effort = effectiveEffort,
                systemPrompt = conversation.systemPrompt,
                routeModeId = conversation.routeModeId, routeCaseId = conversation.routeCaseId,
                conversationId = saved?.id,
                loading = false, notice = attachmentError.ifEmpty { if (unsavedDraft != null) "草稿尚未保存，请重新编辑保存" else issue },
                draft = restored.text, pending = restored.files, attachments = historyFiles,
                currentLeafId = leafId, branches = branches, artifacts = artifacts,
            )
        }
        true
    }

    fun renameConversation(id: String?, rawTitle: String) {
        val snapshot = state.value
        val session = snapshot.sessionKey
        scope.launch {
            try {
                val trimmed = normalizeConversationTitle(rawTitle)
                writes.withLock {
                    val active = state.value.takeIf { it.sessionKey == session }
                    val targetId = id ?: active?.conversationId ?: snapshot.conversationId ?: session.takeIf { db.chat().conversation(it) != null }
                    if (targetId != null && db.chat().conversation(targetId) != null) {
                        db.chat().updateTitle(targetId, trimmed, System.currentTimeMillis())
                    }
                    project(targetId ?: session) { it.copy(conversationTitle = trimmed, notice = "") }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(session, "重命名失败：${e.message}")
            }
        }
    }

    fun editDraft(text: String) {
        val current = state.value
        if (!scope.isActive || current.recovering || current.loading) return
        val id = current.sessionKey
        val draft = current.draftWrite(id, text)
        if (!db.admission.editing(draft, current.restoreEpoch)) return
        project(id) { it.copy(draft = text) }
        draftSave = persistInput(db, draft.row)
    }

    private fun discardSession(session: String) {
        scope.launch {
            try {
                writes.withLock {
                    if (db.chat().conversation(session) != null || db.admission.draftPending(session)) return@withLock
                    deletedSessions.add(session)
                    val inputFiles = inputs.remove(session)?.files.orEmpty()
                    val files = db.chat().attachments(session)
                    db.chat().deleteAttachments(session)
                    cleanupUnusedFiles(db, pickedDir, files.map { it.localPath } + inputFiles.flatMap { it.allLocalPaths() })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.update { it.copy(notice = "清理未发送附件失败：${e.message}") }
            }
        }
    }

    fun notice(session: String, message: String) {
        updateSession(session) { it.copy(notice = message) }
    }

    fun searchHistory(query: String): Flow<List<ConversationSearchHit>> {
        val normalized = normalizeSearchQuery(query)
        return if (normalized.isEmpty()) {
            db.chat().observeConversations().map { rows ->
                rows.map { ConversationSearchHit(it.id, it.title, it.updatedAt, null) }
            }
        } else {
            db.chat().searchConversations(escapeLikeQuery(normalized))
        }
    }

    fun deleteChat(id: String) {
        if (!db.admission.ready || db.admission.restoring || !deletedSessions.add(id)) return
        val activeSend = streamer.cancelForSession(id)
        val pendingSnapshot = if (state.value.sessionKey == id) state.value.pending else emptyList()
        scope.launch {
            var committed = false
            try {
                db.admission.write {
                    activeSend?.join()
                    withContext(kotlinx.coroutines.NonCancellable) {
                        writes.withLock {
                            val files = db.chat().attachments(id)
                            val inputFiles = inputs[id]?.files.orEmpty() + pendingSnapshot
                            val pendingPaths = db.admission.pendingDraft(id)?.files.orEmpty().map { it.localPath }
                            db.withTransaction {
                                db.chat().deleteAttachments(id)
                                db.chat().deleteMessages(id)
                                db.artifacts().deleteForConversation(id)
                                db.chat().deleteConversation(id)
                            }
                            committed = true
                            db.admission.draftSaved(id, db.admission.revision(id))
                            if (db.admission.unsaved.value?.conversationId == id) db.admission.unsaved.value = null
                            for (window in peers()) {
                                if (window.state.value.sessionKey == id) window.newChat()
                                window.inputs.remove(id)
                            }
                            cleanupUnusedFiles(db, pickedDir, files.map { it.localPath } + pendingPaths + inputFiles.flatMap { it.allLocalPaths() })
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = if (committed) "对话已删除，文件清理失败" else "删除对话失败"
                state.update { it.copy(notice = "$reason：${e.message}") }
            } finally {
                if (!committed) deletedSessions.remove(id)
            }
        }
    }

    fun switchBranch(targetMessageId: String) {
        val snapshot = state.value
        val id = snapshot.conversationId ?: return
        if (snapshot.recovering || snapshot.loading || snapshot.sending || streamer.isSending) return
        scope.launch {
            try {
                writes.withLock {
                    if (id in deletedSessions) return@withLock
                    val allMessages = db.chat().messages(id)
                    if (allMessages.none { it.id == targetMessageId }) error("目标分支消息已不存在")
                    val leafId = descendToLeaf(allMessages, targetMessageId)
                    val path = resolveBranchPath(allMessages, leafId)
                    val allAttachments = db.chat().attachments(id)
                    val now = System.currentTimeMillis()
                    db.withTransaction {
                        syncActiveBranch(db.chat(), id, path.map { it.id }, leafId, now)
                    }
                    project(snapshot.sessionKey) {
                        it.copy(
                            messages = path,
                            currentLeafId = leafId,
                            branches = computeBranchInfos(allMessages, path),
                            attachments = branchAttachments(path, allAttachments),
                            notice = "",
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(snapshot.sessionKey, "切换分支失败：${e.message}")
            }
        }
    }

    fun deleteMessage(messageId: String) {
        val snapshot = state.value
        val id = snapshot.conversationId ?: return
        if (snapshot.recovering || snapshot.loading || streamer.isSendingSession(id)) return
        scope.launch {
            try {
                writes.withLock {
                    if (id in deletedSessions || streamer.isSendingSession(id)) return@withLock
                    val allMessages = db.chat().messages(id)
                    val deletedIds = subtreeIds(allMessages, messageId)
                    if (deletedIds.isEmpty()) return@withLock
                    val allAttachments = db.chat().attachments(id)
                    val removedPaths = allAttachments
                        .filter { it.messageId != null && it.messageId in deletedIds }
                        .map { it.localPath }
                    val nextLeafId = nextLeafAfterDelete(allMessages, messageId, deletedIds)
                    val remaining = allMessages.filterNot { it.id in deletedIds }
                    val newPath = resolveBranchPath(remaining, nextLeafId)
                    val actualLeafId = newPath.lastOrNull()?.id
                    val now = System.currentTimeMillis()
                    db.withTransaction {
                        deletedIds.toList().chunked(500).forEach { chunk ->
                            db.chat().deleteAttachmentsForMessages(id, chunk)
                            db.chat().deleteMessagesByIds(id, chunk)
                        }
                        syncActiveBranch(db.chat(), id, newPath.map { it.id }, actualLeafId, now)
                    }
                    if (db.admission.unsaved.value?.id in deletedIds) db.admission.unsaved.value = null
                    val remainingAttachments = allAttachments.filterNot { it.messageId in deletedIds }
                    val cleanupNotice = try {
                        cleanupUnusedFiles(db, pickedDir, removedPaths)
                        ""
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        "消息已删除，附件清理失败：${e.message}"
                    }
                    project(snapshot.sessionKey) {
                        it.copy(
                            messages = newPath,
                            currentLeafId = actualLeafId,
                            branches = computeBranchInfos(remaining, newPath),
                            attachments = branchAttachments(newPath, remainingAttachments),
                            notice = cleanupNotice,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(snapshot.sessionKey, "删除消息失败：${e.message}")
            }
        }
    }

    fun updateSession(session: String, change: (ChatState) -> ChatState) {
        state.update { if (it.sessionKey == session) change(it) else it }
    }

    private fun peers() = windows.filter { it.db === db }.let { if (this in it) it else it + this }

    // Session commands run on Main. Apply the same delta, never another window's whole state.
    fun project(session: String, change: (ChatState) -> ChatState) {
        for (window in peers()) window.applyProjection(session, change)
    }

    private fun applyProjection(session: String, change: (ChatState) -> ChatState) {
        updateSession(session, change)
        inputs[session]?.let { cached ->
            val next = change(ChatState(sessionKey = session, draft = cached.text, pending = cached.files))
            inputs[session] = SessionInput(next.draft, next.pending)
        }
    }

    companion object {
        private val windows = java.util.Collections.newSetFromMap(java.util.WeakHashMap<SessionController, Boolean>())

        fun sessionProjection(owner: app.chatme.data.Admission): (String, (ChatState) -> ChatState) -> Unit = { id, change ->
            windows.filter { it.db.admission === owner }.forEach { it.applyProjection(id, change) }
        }

        fun replyProjection(owner: app.chatme.data.Admission): (String, MessageEntity?, String?) -> Unit = { id, row, notice ->
            windows.filter { it.db.admission === owner }.forEach { window ->
                window.updateSession(id) { current ->
                    current.copy(notice = notice ?: current.notice, messages = if (row == null) current.messages
                        else current.messages.map { if (it.id == row.id) row else it })
                }
            }
        }

        fun unconsumedSteerProjection(db: AppDb, pickedDir: File): (String, List<app.chatme.data.SteerInput>) -> Unit = { id, items ->
            val merged = items.map { it.text.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
            val rawAttachments = items.flatMap { it.attachments }
            if (id in db.admission.deleted) {
                val orphanPaths = rawAttachments.flatMap { it.allLocalPaths }
                if (orphanPaths.isNotEmpty()) {
                    db.draftWrites.launch {
                        runCatching {
                            db.admission.writes.withLock {
                                cleanupUnusedFiles(db, pickedDir, orphanPaths)
                            }
                        }
                    }
                }
            } else if (merged.isNotEmpty() || rawAttachments.isNotEmpty()) {
                val refilledFiles = rawAttachments.map { attachment ->
                    PendingFile(
                        name = attachment.name,
                        mime = attachment.mime,
                        path = attachment.localPath,
                        bytes = attachment.sizeBytes,
                        text = attachment.documentText.takeIf { it.isNotEmpty() },
                    )
                }
                val docJsonByPath = rawAttachments.mapNotNull { a -> a.draftDocumentJson?.let { a.localPath to it } }.toMap()
                var persistedDraft: PendingDraft? = null
                val epoch = db.admission.restored.value
                windows.filter { it.db === db }.forEach { window ->
                    window.applyProjection(id) { current ->
                        val nextDraft = when {
                            merged.isEmpty() -> current.draft
                            current.draft.isBlank() -> merged
                            else -> "${current.draft.trimEnd()}\n$merged"
                        }
                        val existingPaths = current.pending.mapTo(hashSetOf()) { it.path }
                        val nextPending = current.pending + refilledFiles.filter { it.path !in existingPaths }
                        if (persistedDraft == null && current.sessionKey == id) {
                            val baseDraft = current.draftWrite(
                                id,
                                nextDraft,
                                if (refilledFiles.isNotEmpty()) nextPending else null,
                            )
                            persistedDraft = if (docJsonByPath.isEmpty()) baseDraft else baseDraft.copy(
                                files = baseDraft.files?.map { entity ->
                                    if (entity.draftDocument == null) {
                                        docJsonByPath[entity.localPath]?.let { entity.copy(draftDocument = it) } ?: entity
                                    } else entity
                                },
                            )
                        }
                        current.copy(
                            draft = nextDraft,
                            pending = nextPending,
                            notice = "已将未执行的补充指令放回草稿",
                        )
                    }
                }
                persistedDraft?.let { draft ->
                    if (db.admission.editing(draft, epoch)) persistInput(db, draft.row)
                }
            }
        }

        // Queue only a database write, never the originating VM or its ChatState.
        private fun persistInput(db: AppDb, row: ConversationEntity) = db.draftWrites.launch {
            val id = row.id
            try {
                db.admission.writes.withLock {
                    val latest = db.admission.pendingDraft(id) ?: return@withLock
                    if (latest.row === row) db.saveDraft(latest)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (db.admission.pendingDraft(id)?.row === row) {
                    windows.filter { it.db === db }.forEach { it.notice(id, "草稿保存失败：${e.message}") }
                }
            }
        }
    }
}
