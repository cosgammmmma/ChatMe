package app.chatme.runtime

import androidx.room.withTransaction
import app.chatme.data.AppDb
import app.chatme.data.AppSettingEntity
import app.chatme.data.ConversationEntity
import app.chatme.data.ConversationSearchHit
import app.chatme.data.KEY_LAST_CHAT
import app.chatme.data.MessageEntity
import app.chatme.data.PendingDraft
import app.chatme.data.cleanupUnusedFiles
import app.chatme.data.normalizeConversationTitle
import app.chatme.data.saveDraft
import app.chatme.data.syncActiveBranch
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

    private val branches = BranchController(
        db.admission, scope, streamer,
        messages = { db.chat().messages(it) }, attachments = { db.chat().attachments(it) },
        transaction = { action -> db.withTransaction { action() } },
        syncActiveBranch = { id, path, leaf, now -> syncActiveBranch(db.chat(), id, path, leaf, now) },
        deleteChunk = { id, chunk ->
            db.chat().deleteAttachmentsForMessages(id, chunk)
            db.chat().deleteMessagesByIds(id, chunk)
        },
        cleanup = { cleanupUnusedFiles(db, pickedDir, it) },
        project = { id, branch, notice ->
            project(id) {
                it.copy(messages = branch.path, currentLeafId = branch.leafId, branches = branch.branches,
                    attachments = branch.historyFiles, notice = notice ?: it.notice)
            }
        },
        notice = ::notice,
    )
    private val query = SessionQuery(
        db.admission, scope, pickedDir, branches,
        conversations = { db.chat().observeConversations() }, search = { db.chat().searchConversations(it) },
        attachmentsFor = { db.chat().attachments(it) }, conversationFor = { db.chat().conversation(it) },
        modeFor = { db.routes().getMode(it) }, casesFor = { db.routes().casesForMode(it) },
        providerFor = { db.providers().get(it) }, modelsFor = { db.models().forProvider(it) },
        artifactsFor = { db.artifacts().forConversation(it) }, rememberLastChat = ::rememberLastChat,
    )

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
        query.subscribe(
            sessions = state.map { it.sessionKey }, observeArtifacts = { db.artifacts().observeForConversation(it) },
            onConversations = { rows -> state.update { it.copy(conversations = rows) } },
            onArtifacts = { id, rows ->
                state.update { current ->
                    if (current.sessionKey == id) current.copy(artifacts = rows) else current
                }
            },
        )
    }

    fun close() { windows.remove(this) }

    suspend fun restoreLast(initialSession: String) {
        query.restoreLast(
            catalogState, lastConversation = { db.chat().lastConversationId(db.settings().get(KEY_LAST_CHAT)) },
            canRestore = {
                val current = state.value
                current.sessionKey == initialSession && current.draft.isEmpty() && current.pending.isEmpty() &&
                    current.model == null && !current.loading && !current.importing && !current.sending
            },
            open = { open(it) }, defaults = { catalog -> state.update { it.withDefaults(catalog) } },
        )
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
        loadJob = query.loadConversation(id, targetMessageId,
            publish = { publishConversation(id, it) },
            onFailure = { message -> updateSession(id) { it.copy(loading = false, notice = message) } },
        )
    }

    private fun publishConversation(id: String, result: SessionQuery.Projection) {
        val conversation = result.conversation
        inputs[id] = result.input
        updateSession(id) {
            it.copy(
                conversationTitle = conversation.title, messages = result.branch.path.map { row ->
                    db.admission.active.value?.visible?.takeIf { row.status == "streaming" && it.id == row.id } ?: row
                },
                providerId = result.providerId, providerName = result.providerName,
                model = result.model, models = result.models, effort = result.effort,
                systemPrompt = conversation.systemPrompt,
                routeModeId = conversation.routeModeId, routeCaseId = conversation.routeCaseId,
                conversationId = result.savedId, loading = false, notice = result.notice,
                draft = result.input.text, pending = result.input.files, attachments = result.branch.historyFiles,
                currentLeafId = result.branch.leafId, branches = result.branch.branches, artifacts = result.artifacts,
            )
        }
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

    fun searchHistory(query: String): Flow<List<ConversationSearchHit>> = this.query.searchHistory(query)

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
        if (snapshot.recovering || snapshot.loading) return
        branches.switchBranch(id, snapshot.sessionKey, targetMessageId, snapshot.sending)
    }

    fun deleteMessage(messageId: String) {
        val snapshot = state.value
        val id = snapshot.conversationId ?: return
        if (snapshot.recovering || snapshot.loading) return
        branches.deleteMessage(id, snapshot.sessionKey, messageId)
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
