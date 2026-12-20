package app.chatme.ui

import app.chatme.core.MAX_SHARED_FILES
import app.chatme.core.mergeSharedDraft
import app.chatme.core.normalizeSharePayload
import app.chatme.documents.*
import app.chatme.data.ProviderAdapter

import app.chatme.data.cleanupUnusedFiles

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import app.chatme.ChatMeApp
import app.chatme.data.AppDb
import app.chatme.data.PendingDraft
import app.chatme.data.saveDraft
import app.chatme.data.AppSettingEntity
import app.chatme.data.KEY_LAST_CHAT
import app.chatme.data.chatDefaults
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import app.chatme.data.AttachmentEntity
import app.chatme.data.BackupSummary
import app.chatme.data.applyRestore
import app.chatme.data.previewRestore
import app.chatme.data.RestorePreview
import app.chatme.data.ConflictChoice
import app.chatme.data.ConversationEntity
import app.chatme.data.ConversationSearchHit
import app.chatme.data.KEY_CONTEXT_MESSAGES
import app.chatme.data.KEY_GLOBAL_SYSTEM_PROMPT
import app.chatme.data.MAX_CONTEXT_MESSAGES_LIMIT
import app.chatme.data.MessageEntity
import app.chatme.data.branchAttachments
import app.chatme.data.computeBranchInfos
import app.chatme.data.descendToLeaf
import app.chatme.data.escapeLikeQuery
import app.chatme.data.gearsOf
import app.chatme.data.nextLeafAfterDelete
import app.chatme.data.normalizeConversationTitle
import app.chatme.data.normalizeSearchQuery
import app.chatme.data.createWebSearchRunner
import app.chatme.data.isWebSearchApiReady
import app.chatme.data.normalizeSystemPrompt
import app.chatme.data.refreshProviders
import app.chatme.data.resolveBranchPath
import app.chatme.net.createBuiltInTools
import app.chatme.data.subtreeIds
import app.chatme.data.syncActiveBranch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

internal fun ChatState.draftWrite(id: String, text: String, files: List<PendingFile>? = null): PendingDraft {
    val now = System.currentTimeMillis()
    val row = ConversationEntity(id, conversationTitle, providerId, model?.id, now, now, effort, text,
        systemPrompt = systemPrompt, routeModeId = routeModeId, routeCaseId = routeCaseId)
    val rows = files?.flatMap { file ->
        listOf(AttachmentEntity("draft:$id:${file.path}", null, id, file.name, file.mime, file.path, now, file.documentJson())) +
            file.doc?.renderedImages.orEmpty().map { path ->
                AttachmentEntity("page:$id:$path", null, id, file.name, "image/png", path, now)
            }
    }
    return PendingDraft(row, conversationId == null && sessionKey == id, rows)
}

class ChatViewModel internal constructor(
    private val db: AppDb,
    adapter: app.chatme.data.ModelTransport,
    refresh: suspend () -> String,
    private val pickedDir: File,
    prepare: suspend () -> String,
    ocr: suspend (Bitmap) -> String = ::recognizeTextOnDevice,
    afterReplyCommit: suspend () -> Unit = {},
    afterDocxScan: suspend () -> Unit = {},
    internal val tools: app.chatme.net.ToolRegistry = app.chatme.net.builtInTools,
    private val skillAccess: SkillAccess? = null,
    private val isWebSearchReady: suspend () -> Boolean = { false },
    private val skillManager: app.chatme.skills.SkillManager? = null,
) : ViewModel() {
    constructor(app: ChatMeApp) : this(app.db, ProviderAdapter(app.db, app.api, app.keys::get), {
        refreshProviders(app.db, app.keys, app.api).filter { !it.ok }
            .joinToString("；") { "${it.providerName}：${it.detail}" }
    }, File(app.filesDir, "picked"), { app.storageReady.await() },
        tools = createBuiltInTools(createWebSearchRunner(app.db, app.keys)),
        skillAccess = SkillAccess(app.skills.state),
        isWebSearchReady = { isWebSearchApiReady(app.db, app.keys) },
        skillManager = app.skills)

    private val _state = MutableStateFlow(ChatState(enabledTools = tools.defaultEnabledIds, restoreEpoch = db.admission.restored.value))
    private val catalogState = MutableStateFlow<CatalogSnapshot?>(null)
    val state: StateFlow<ChatState> = _state
    internal val pendingExport = PendingExport()
    private var loadJob: Job? = null
    private val writes = db.admission.writes
    internal val activeRun = db.admission.active
    internal val unsaved = db.admission.unsaved
    private val inputs = mutableMapOf<String, SessionInput>()
    private val deletedSessions = db.admission.deleted

    private val attachments = ChatAttachmentManager(
        db = db,
        pickedDir = pickedDir,
        ocr = ocr,
        afterDocxScan = afterDocxScan,
        scope = viewModelScope,
        writes = writes,
        state = _state,
        inputs = inputs,
        deletedSessions = deletedSessions,
        updateSession = ::project,
        notice = ::notice,
        saveInput = { id, selection, input -> db.saveDraft(selection.draftWrite(id, input.text, input.files)) },
    )

    internal val skillLibrary = skillAccess?.library
    internal val hostModels = HostModelService(db, adapter, state, skillAccess)
    private val streamer = ChatPipeline(app.chatme.data.RoomReplyStore(db), adapter, viewModelScope,
        replyProjection(db.admission), afterReplyCommit)
    private val requests = ChatRequests(streamer, db, tools, adapter, pickedDir, _state, skillAccess, sessionProjection(db.admission), isWebSearchReady)

    init {
        windows.add(this)
        if (skillAccess != null) viewModelScope.launch {
            skillAccess.availability.collect {
                _state.update { current ->
                    val selected = current.skillSelection
                    if (selected == null || skillAccess.valid(selected)) current
                    else current.copy(skillSelection = null, notice = "技能已停用或变更，已清除本次选择")
                }
            }
        }
        var epoch = db.admission.restored.value
        viewModelScope.launch {
            db.admission.restored.collect { current ->
                if (current != epoch) {
                    epoch = current
                    inputs.clear()
                    try {
                        val visible = _state.value.sessionKey
                        _state.update { it.copy(loading = true, restoreEpoch = current, skillSelection = null) }
                        val ids = db.chat().allConversations().mapTo(hashSetOf()) { it.id }
                        deletedSessions.removeAll(ids)
                        if (_state.value.sessionKey == visible) {
                            if (visible in ids) loadConversation(visible, null, reload = true)
                            else _state.update { it.copy(loading = false) }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _state.update { it.copy(loading = false, notice = "已恢复，页面刷新失败：${e.message}") }
                    }
                }
            }
        }
        viewModelScope.launch {
            activeRun.collect { run -> _state.update { it.copy(sending = run != null) } }
        }
        viewModelScope.launch {
            db.admission.approval.collect { prompt ->
                _state.update { state -> state.copy(toolRequest = prompt?.takeIf { it.run.session == state.sessionKey }?.call) }
            }
        }
        viewModelScope.launch {
            db.chat().observeConversations().collect { rows ->
                _state.update { it.copy(conversations = rows) }
            }
        }
        viewModelScope.launch {
            db.settings().observe(KEY_GLOBAL_SYSTEM_PROMPT).collect { prompt ->
                _state.update { it.copy(globalSystemPrompt = prompt.orEmpty()) }
            }
        }
        viewModelScope.launch {
            db.settings().observe(KEY_CONTEXT_MESSAGES).collect { raw ->
                val limit = raw?.toIntOrNull()?.takeIf { it in 1..MAX_CONTEXT_MESSAGES_LIMIT }
                _state.update { it.copy(contextMessages = limit) }
            }
        }
        viewModelScope.launch {
            combine(
                db.providers().observe(),
                db.models().observeAll(),
                db.routes().observeModes(),
                db.routes().observeAllCases(),
                db.settings().observeDefaults(),
            ) { providers, models, modes, cases, defaults ->
                CatalogSnapshot(providers, models, modes, cases, defaults.chatDefaults())
            }.collect { catalog ->
                val prevDefaults = catalogState.value?.defaults
                catalogState.value = catalog
                _state.update { applyCatalogSnapshot(it, catalog, adoptDefaults = prevDefaults != null && prevDefaults != catalog.defaults) }
            }
        }
        viewModelScope.launch {
            val initialSession = _state.value.sessionKey
            val recoveryError = prepare()
            if (recoveryError.isNotEmpty()) {
                _state.update { it.copy(recovering = true, notice = recoveryError) }
            } else {
                var initError = ""
                try {
                    val last = db.admission.pendingQuick() ?: db.chat().lastConversationId(db.settings().get(KEY_LAST_CHAT))
                    val catalog = catalogState.filterNotNull().first()
                    val current = _state.value
                    if (current.sessionKey == initialSession && current.draft.isEmpty() && current.pending.isEmpty() &&
                        current.model == null && !current.loading && !current.importing && !current.sending) {
                        if (last != null) open(last) else _state.update { it.withDefaults(catalog) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    initError = "恢复对话失败：${e.message}"
                }
                _state.update {
                    it.copy(
                        recovering = false,
                        notice = initError.ifEmpty { it.notice },
                    )
                }
                val notice = refresh()
                if (notice.isNotEmpty()) _state.update { it.copy(notice = notice) }
            }
        }
    }

    private suspend fun rememberLastChat(id: String) {
        if (_state.value.sessionKey == id && db.settings().get(KEY_LAST_CHAT) != id) {
            db.settings().upsert(AppSettingEntity(KEY_LAST_CHAT, id))
        }
    }

    private fun rememberInput() {
        val state = _state.value
        if (state.loading) return
        inputs[state.sessionKey] = SessionInput(state.draft, state.pending)
    }

    private var draftSave: Job? = null

    private fun leaveConversation(resume: () -> Unit): Boolean {
        val previous = _state.value
        val quick = previous.conversationId == null && !previous.loading && !streamer.isSendingSession(previous.sessionKey)
        if (quick && db.admission.draftPending(previous.sessionKey)) {
            val id = previous.sessionKey
            val revision = db.admission.revision(id)
            val save = draftSave
            val epoch = db.admission.restored.value
            viewModelScope.launch {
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
        _state.update {
            val inheritedIssue = if (it.routeModeId != null || it.model != null) currentSelectionIssue(it) else ""
            ChatState(
                enabledTools = tools.defaultEnabledIds,
                restoreEpoch = it.restoreEpoch,
                conversations = it.conversations, providers = it.providers,
                providerId = it.providerId, providerName = it.providerName,
                model = it.model, models = it.models, effort = it.effort,
                conversationTitle = name, loading = name.isNotEmpty(),
                sending = streamer.isSending,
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
        val snapshot = _state.value
        viewModelScope.launch {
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

    internal suspend fun restoreBackup(raw: String) = restoreBackup(previewRestore(db, raw), null)

    internal suspend fun restoreBackup(preview: RestorePreview, choice: ConflictChoice?): BackupSummary = withContext(Dispatchers.Main.immediate) {
        val state = _state.value
        require(!state.loading && !state.sending && !state.importing && !state.recovering) {
            "请等待当前操作完成再恢复"
        }
        _state.update { it.copy(recovering = true) }
        try {
            withContext(kotlinx.coroutines.NonCancellable) {
                applyRestore(db, preview, choice) { incomingSkills, conflictChoice ->
                    val manager = skillManager ?: return@applyRestore 0
                    manager.start()
                    val parsed = incomingSkills.map { app.chatme.core.SkillFormat.parse(it.source) to it.enabled }
                    manager.mergeRestored(parsed, overwriteConflicts = conflictChoice != ConflictChoice.LOCAL)
                }
            }
        } finally {
            _state.update { it.copy(recovering = false) }
        }
    }

    fun open(id: String, targetMessageId: String? = null) {
        if (db.admission.ready) loadConversation(id, targetMessageId, false)
    }

    private fun loadConversation(id: String, targetMessageId: String?, reload: Boolean) {
        if (!reload && _state.value.conversationId == id) {
            if (targetMessageId != null && _state.value.messages.none { it.id == targetMessageId }) {
                switchBranch(targetMessageId)
            }
            return
        }
        if (!reload && !leaveConversation { open(id, targetMessageId) }) return
        loadJob?.cancel()
        val input = inputs[id] ?: SessionInput("", emptyList())
        _state.update {
            ChatState(
                enabledTools = tools.defaultEnabledIds,
                restoreEpoch = it.restoreEpoch,
                conversations = it.conversations, providers = it.providers,
                conversationId = id, sessionKey = id, loading = true,
                sending = streamer.isSending,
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
        loadJob = viewModelScope.launch {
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
            unsaved.value?.takeIf { it.id == row.id }?.copy(status = "unsaved") ?: row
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
        inputs[id] = restored
        updateSession(id) {
            it.copy(
                conversationTitle = conversation.title, messages = path.map { row ->
                    activeRun.value?.visible?.takeIf { row.status == "streaming" && it.id == row.id } ?: row
                },
                providerId = effectiveProviderId, providerName = provider?.name.orEmpty(),
                model = model, models = models, effort = effectiveEffort,
                systemPrompt = conversation.systemPrompt,
                routeModeId = conversation.routeModeId, routeCaseId = conversation.routeCaseId,
                conversationId = saved?.id,
                loading = false, notice = attachmentError.ifEmpty { if (unsavedDraft != null) "草稿尚未保存，请重新编辑保存" else issue },
                draft = restored.text, pending = restored.files, attachments = historyFiles,
                currentLeafId = leafId, branches = branches,
            )
        }
        true
    }

    fun pickModel(providerId: String, modelId: String) {
        val snapshot = _state.value
        if (snapshot.loading) return
        val session = snapshot.sessionKey
        viewModelScope.launch {
            try {
                writes.withLock {
                    val provider = db.providers().get(providerId) ?: error("供应商已不存在")
                    val model = db.models().get(modelId) ?: error("模型已不存在")
                    require(model.providerId == provider.id) { "模型不属于该供应商" }
                    val models = db.models().forProvider(provider.id)
                    val active = _state.value.takeIf { it.sessionKey == session }
                    val conversationId = snapshot.conversationId ?: active?.conversationId
                    val saved = db.chat().conversation(conversationId ?: session)
                    val gears = gearsOf(model)
                    val prevEffort = saved?.effort ?: active?.effort ?: snapshot.effort
                    val hadModel = (saved?.modelId ?: active?.model?.id ?: snapshot.model?.id) != null
                    val effort = if (hadModel && prevEffort in gears) prevEffort else gears.first()
                    if (saved != null) {
                        db.chat().updateSelectionWithRoute(
                            conversationId ?: session, provider.id, model.id, effort, null, null, System.currentTimeMillis(),
                        )
                    }
                    project(session) {
                        it.copy(
                            providerId = provider.id, providerName = provider.name, model = model,
                            models = models, effort = effort,
                            routeModeId = null, routeCaseId = null,
                            notice = selectionIssue(model, effort),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateSession(session) { it.copy(notice = "保存模型失败：${e.message}") }
            }
        }
    }

    fun pickRouteMode(modeId: String) {
        val snapshot = _state.value
        if (snapshot.loading) return
        val session = snapshot.sessionKey
        viewModelScope.launch {
            try {
                writes.withLock {
                    val mode = db.routes().getMode(modeId) ?: error("自定义模式已不存在")
                    val cases = db.routes().casesForMode(modeId)
                    require(cases.isNotEmpty()) { "该模式尚未配置任何路由情况" }
                    val active = _state.value.takeIf { it.sessionKey == session }
                    val conversationId = snapshot.conversationId ?: active?.conversationId
                    val saved = db.chat().conversation(conversationId ?: session)
                    val prevModeId = saved?.routeModeId ?: active?.routeModeId ?: snapshot.routeModeId
                    val prevCaseId = saved?.routeCaseId ?: active?.routeCaseId ?: snapshot.routeCaseId
                    val targetCase = if (prevModeId == modeId) {
                        cases.firstOrNull { it.id == prevCaseId } ?: cases.first()
                    } else {
                        cases.first()
                    }
                    val provider = db.providers().get(targetCase.providerId)
                    val model = db.models().get(targetCase.modelId)
                    val models = provider?.let { db.models().forProvider(it.id) }.orEmpty()
                    if (saved != null) {
                        db.chat().updateSelectionWithRoute(
                            conversationId ?: session,
                            targetCase.providerId, targetCase.modelId, targetCase.effort,
                            mode.id, targetCase.id, System.currentTimeMillis(),
                        )
                    }
                    val issue = resolveSelectionIssue(
                        mode.id, targetCase.id, mode, targetCase, provider, model, targetCase.effort,
                    )
                    project(session) {
                        it.copy(
                            providerId = targetCase.providerId,
                            providerName = provider?.name.orEmpty(),
                            model = model,
                            models = models,
                            effort = targetCase.effort,
                            routeModeId = mode.id,
                            routeCaseId = targetCase.id,
                            notice = issue,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateSession(session) { it.copy(notice = "切换自定义模式失败：${e.message}") }
            }
        }
    }

    fun cycleEffort() {
        val snapshot = _state.value
        if (snapshot.loading) return
        if (snapshot.routeModeId == null && snapshot.model == null) return
        val session = snapshot.sessionKey
        viewModelScope.launch {
            try {
                writes.withLock {
                    val active = _state.value.takeIf { it.sessionKey == session }
                    val id = snapshot.conversationId ?: active?.conversationId ?: snapshot.sessionKey.takeIf { db.chat().conversation(it) != null }
                    val saved = id?.let { db.chat().conversation(it) }
                    val modeId = saved?.routeModeId ?: active?.routeModeId ?: snapshot.routeModeId
                    if (modeId != null) {
                        val mode = db.routes().getMode(modeId)
                        val cases = db.routes().casesForMode(modeId)
                        if (mode == null || cases.isEmpty()) {
                            updateSession(session) {
                                it.copy(notice = if (mode == null) "保存的自定义模式已删除，请重新选择模型或模式" else "该模式尚未配置任何路由情况")
                            }
                            return@withLock
                        }
                        val currentCaseId = saved?.routeCaseId ?: active?.routeCaseId ?: snapshot.routeCaseId
                        val currentIdx = cases.indexOfFirst { it.id == currentCaseId }
                        val nextCase = cases[(currentIdx + 1).mod(cases.size)]
                        val provider = db.providers().get(nextCase.providerId)
                        val model = db.models().get(nextCase.modelId)
                        val models = provider?.let { db.models().forProvider(it.id) }.orEmpty()
                        id?.let {
                            db.chat().updateSelectionWithRoute(
                                it, nextCase.providerId, nextCase.modelId, nextCase.effort, mode.id, nextCase.id, System.currentTimeMillis(),
                            )
                        }
                        val issue = resolveSelectionIssue(
                            mode.id, nextCase.id, mode, nextCase, provider, model, nextCase.effort,
                        )
                        project(session) {
                            it.copy(
                                providerId = nextCase.providerId,
                                providerName = provider?.name.orEmpty(),
                                model = model,
                                models = models,
                                effort = nextCase.effort,
                                routeModeId = mode.id,
                                routeCaseId = nextCase.id,
                                notice = issue,
                            )
                        }
                        return@withLock
                    }
                    val model = saved?.modelId?.let { db.models().get(it) } ?: active?.model ?: snapshot.model ?: return@withLock
                    val effort = saved?.effort ?: active?.effort ?: snapshot.effort
                    val gears = gearsOf(model)
                    val next = gears[(gears.indexOf(effort) + 1).mod(gears.size)]
                    id?.let {
                        db.chat().updateSelectionWithRoute(it, model.providerId, model.id, next, null, null, System.currentTimeMillis())
                    }
                    project(session) { it.copy(effort = next, notice = selectionIssue(model, next)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateSession(session) { it.copy(notice = "保存档位失败：${e.message}") }
            }
        }
    }

    fun renameConversation(id: String?, rawTitle: String) {
        val snapshot = _state.value
        val session = snapshot.sessionKey
        viewModelScope.launch {
            try {
                val trimmed = normalizeConversationTitle(rawTitle)
                writes.withLock {
                    val active = _state.value.takeIf { it.sessionKey == session }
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

    fun updateSystemPrompt(rawPrompt: String) {
        val snapshot = _state.value
        if (snapshot.loading) return
        val session = snapshot.sessionKey
        viewModelScope.launch {
            try {
                val normalized = normalizeSystemPrompt(rawPrompt)
                writes.withLock {
                    val active = _state.value.takeIf { it.sessionKey == session }
                    val convId = snapshot.conversationId ?: active?.conversationId ?: session.takeIf { db.chat().conversation(it) != null }
                    if (convId != null && db.chat().conversation(convId) != null) {
                        db.chat().updateSystemPrompt(convId, normalized, System.currentTimeMillis())
                    }
                    project(session) { it.copy(systemPrompt = normalized, notice = "") }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(session, "保存背景提示词失败：${e.message}")
            }
        }
    }

    fun editDraft(text: String) {
        val current = _state.value
        if (!viewModelScope.isActive || current.recovering || current.loading) return
        val id = current.sessionKey
        val draft = current.draftWrite(id, text)
        if (!db.admission.editing(draft, current.restoreEpoch)) return
        project(id) { it.copy(draft = text) }
        draftSave = persistInput(db, draft.row)
    }

    fun importFiles(session: String, context: Context, uris: List<Uri>, image: Boolean) =
        attachments.importFiles(session, context, uris, image)

    internal fun receiveShare(context: Context, share: IncomingShare) {
        val snapshot = _state.value
        if (!db.admission.ready || db.admission.restoring || snapshot.recovering || snapshot.loading) return
        val normalized = try {
            normalizeSharePayload(
                mode = share.mode,
                declaredMime = share.declaredMime,
                subject = share.subject,
                text = share.text,
                rawUris = share.uris,
            )
        } catch (e: IllegalArgumentException) {
            notice(snapshot.sessionKey, "无法导入分享内容：${e.message}")
            return
        }

        val needsNewSession = streamer.isSendingSession(snapshot.sessionKey) ||
            snapshot.messages.isNotEmpty() ||
            snapshot.pending.size + normalized.uris.size > MAX_SHARED_FILES
        if (needsNewSession) {
            if (!leaveConversation { receiveShare(context, share) }) return
            startBlankDraftSession()
        }

        val target = _state.value
        val targetSession = target.sessionKey
        if (normalized.text.isNotEmpty()) {
            editDraft(mergeSharedDraft(target.draft, normalized.text))
        }
        if (normalized.uris.isNotEmpty()) {
            val uris = normalized.uris.map(Uri::parse)
            attachments.importFiles(targetSession, context, uris, image = false, fallbackMime = normalized.declaredMime)
        }
        if (normalized.warnings.isNotEmpty()) {
            notice(targetSession, normalized.warnings.joinToString("；"))
        }
    }

    fun attach(session: String, file: PendingFile) = attachments.attach(session, file)

    fun configureDocument(path: String, mode: PdfMode, rangeSpec: String) =
        attachments.configureDocument(path, mode, rangeSpec)

    fun removeAttachment(path: String) = attachments.removeAttachment(path)

    private fun discardSession(session: String) {
        viewModelScope.launch {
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
                _state.update { it.copy(notice = "清理未发送附件失败：${e.message}") }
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
        val pendingSnapshot = if (_state.value.sessionKey == id) _state.value.pending else emptyList()
        viewModelScope.launch {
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
                                db.chat().deleteConversation(id)
                            }
                            committed = true
                            db.admission.draftSaved(id, db.admission.revision(id))
                            if (unsaved.value?.conversationId == id) unsaved.value = null
                            for (vm in peers()) {
                                if (vm._state.value.sessionKey == id) vm.newChat()
                                vm.inputs.remove(id)
                            }
                            cleanupUnusedFiles(db, pickedDir, files.map { it.localPath } + pendingPaths + inputFiles.flatMap { it.allLocalPaths() })
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = if (committed) "对话已删除，文件清理失败" else "删除对话失败"
                _state.update { it.copy(notice = "$reason：${e.message}") }
            } finally {
                if (!committed) deletedSessions.remove(id)
            }
        }
    }

    fun stop() = streamer.stop(activeRun.value)
    internal fun stop(expected: app.chatme.data.ReplyRun?) = streamer.stop(expected)
    internal fun retrySave(row: MessageEntity) = streamer.retrySave(row)

    internal fun chooseSkills(owner: Any, entries: List<app.chatme.skills.SkillEntry>, keep: Boolean) {
        val selected = entries.takeIf { it.isNotEmpty() }?.let { SkillSelection(it.toList(), keep) }
        _state.update {
            when {
                owner !== it.sessionInstance || it.loading || it.recovering || it.sending || streamer.isSending -> it
                selected == null -> it.copy(skillSelection = null)
                skillAccess?.valid(selected) != true -> it.copy(notice = "技能不可用或超出上限，请重新选择")
                else -> it.copy(skillSelection = selected, notice = "")
            }
        }
    }

    internal fun toggleTool(id: String) = _state.update {
        val enabled = it.enabledTools
        when {
            it.sending || it.loading || streamer.isSending -> it
            id in enabled -> it.copy(enabledTools = enabled - id)
            tools.available(id) -> it.copy(enabledTools = enabled + id)
            else -> it.copy(notice = "工具已失效")
        }
    }

    fun decideTool(call: app.chatme.net.ToolCall, approved: Boolean) {
        val current = state.value
        if (current.toolRequest === call) streamer.decide(current.sessionKey, call, approved)
    }

    fun switchBranch(targetMessageId: String) {
        val snapshot = _state.value
        val id = snapshot.conversationId ?: return
        if (snapshot.recovering || snapshot.loading || snapshot.sending || streamer.isSending) return
        viewModelScope.launch {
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
        val snapshot = _state.value
        val id = snapshot.conversationId ?: return
        if (snapshot.recovering || snapshot.loading || streamer.isSendingSession(id)) return
        viewModelScope.launch {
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
                    if (unsaved.value?.id in deletedIds) unsaved.value = null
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

    fun editMessage(messageId: String, newText: String, confirmed: Boolean = false) =
        requests.editMessage(messageId, newText, confirmed)

    fun regenerate(assistantMessageId: String, confirmed: Boolean = false) =
        requests.regenerate(assistantMessageId, confirmed)

    fun send(confirmed: Boolean = false) = requests.send(confirmed)

    private fun updateSession(session: String, change: (ChatState) -> ChatState) {
        _state.update { if (it.sessionKey == session) change(it) else it }
    }

    override fun onCleared() { windows.remove(this) }

    private fun peers() = windows.filter { it.db === db }.let { if (this in it) it else it + this }

    // Session commands run on Main. Apply the same delta, never another window's whole state.
    private fun project(session: String, change: (ChatState) -> ChatState) {
        for (vm in peers()) vm.applyProjection(session, change)
    }

    private fun applyProjection(session: String, change: (ChatState) -> ChatState) {
        updateSession(session, change)
        inputs[session]?.let { cached ->
            val next = change(ChatState(sessionKey = session, draft = cached.text, pending = cached.files))
            inputs[session] = SessionInput(next.draft, next.pending)
        }
    }

    companion object {
        private val windows = java.util.Collections.newSetFromMap(java.util.WeakHashMap<ChatViewModel, Boolean>())

        private fun sessionProjection(owner: app.chatme.data.Admission): (String, (ChatState) -> ChatState) -> Unit = { id, change ->
            windows.filter { it.db.admission === owner }.forEach { it.applyProjection(id, change) }
        }

        private fun replyProjection(owner: app.chatme.data.Admission): (String, MessageEntity?, String?) -> Unit = { id, row, notice ->
            windows.filter { it.db.admission === owner }.forEach { vm ->
                vm.updateSession(id) { current ->
                    current.copy(notice = notice ?: current.notice, messages = if (row == null) current.messages
                        else current.messages.map { if (it.id == row.id) row else it })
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

        fun factory(app: ChatMeApp) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ChatViewModel(app) as T
        }
    }
}
