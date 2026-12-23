package app.chatme.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.chatme.ChatMeApp
import app.chatme.data.AppDb
import app.chatme.data.AttachmentEntity
import app.chatme.data.BackupSummary
import app.chatme.data.ConflictChoice
import app.chatme.data.ConversationEntity
import app.chatme.data.KEY_CONTEXT_MESSAGES
import app.chatme.data.KEY_GLOBAL_SYSTEM_PROMPT
import app.chatme.data.MAX_CONTEXT_MESSAGES_LIMIT
import app.chatme.data.MessageEntity
import app.chatme.data.PendingDraft
import app.chatme.data.ProviderAdapter
import app.chatme.data.RestorePreview
import app.chatme.data.chatDefaults
import app.chatme.data.gearsOf
import app.chatme.data.normalizeSystemPrompt
import app.chatme.data.refreshProviders
import app.chatme.data.saveDraft
import app.chatme.documents.*
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    pickedDir: File,
    prepare: suspend () -> String,
    ocr: suspend (Bitmap) -> String = ::recognizeTextOnDevice,
    afterReplyCommit: suspend () -> Unit = {},
    afterDocxScan: suspend () -> Unit = {},
    internal val tools: app.chatme.capability.ToolRegistry,
    private val skillAccess: SkillAccess? = null,
    skillManager: app.chatme.skills.SkillManager? = null,
    private val createActivateSkillTool: ((app.chatme.core.SkillActivator) -> app.chatme.capability.LocalTool?)? = null,
    private val createUpsertChecklistTool: ((app.chatme.core.ChecklistArtifactStore) -> app.chatme.capability.LocalTool?)? = null,
) : ViewModel() {
    constructor(app: ChatMeApp) : this(app.db, ProviderAdapter(app.db, app.api, app.keys::get), {
        refreshProviders(app.db, app.keys, app.api).filter { !it.ok }
            .joinToString("；") { "${it.providerName}：${it.detail}" }
    }, File(app.filesDir, "picked"), { app.storageReady.await() },
        tools = app.capabilities.tools,
        skillAccess = SkillAccess(app.skills.state),
        skillManager = app.skills,
        createActivateSkillTool = app.capabilities::createActivateSkillTool,
        createUpsertChecklistTool = app.capabilities::createUpsertChecklistTool)

    private val _state = MutableStateFlow(ChatState(enabledTools = tools.defaultEnabledIds, restoreEpoch = db.admission.restored.value))
    private val catalogState = MutableStateFlow<CatalogSnapshot?>(null)
    val state: StateFlow<ChatState> = _state
    internal val pendingExport = PendingExport()
    private val writes = db.admission.writes
    internal val activeRun = db.admission.active
    internal val unsaved = db.admission.unsaved
    private val inputs = mutableMapOf<String, SessionInput>()

    private val streamer = ChatPipeline(app.chatme.data.RoomReplyStore(db), adapter, viewModelScope,
        SessionController.replyProjection(db.admission), afterReplyCommit,
        SessionController.unconsumedSteerProjection(db, pickedDir))
    private val sessions = SessionController(db, pickedDir, viewModelScope, _state, catalogState, inputs, streamer, tools)
    private val attachments = AttachmentController(
        db = db,
        pickedDir = pickedDir,
        ocr = ocr,
        afterDocxScan = afterDocxScan,
        scope = viewModelScope,
        state = _state,
        inputs = inputs,
        isSendingSession = streamer::isSendingSession,
        openBlankDraft = sessions::openBlankDraft,
        editDraft = sessions::editDraft,
        updateSession = sessions::project,
        notice = sessions::notice,
        saveInput = { id, selection, input -> db.saveDraft(selection.draftWrite(id, input.text, input.files)) },
    )

    internal val skillLibrary = skillAccess?.library
    internal val hostModels = HostModelService(db, adapter, state, skillAccess)
    internal val backup = BackupController(db, _state, skillManager)
    private val requests = ChatRequests(streamer, db, tools, adapter, pickedDir, _state, skillAccess,
        SessionController.sessionProjection(db.admission), createActivateSkillTool, createUpsertChecklistTool)

    init {
        if (skillAccess != null) viewModelScope.launch {
            skillAccess.availability.collect {
                _state.update { current ->
                    val selected = current.skillSelection
                    if (selected == null || skillAccess.valid(selected)) current
                    else current.copy(skillSelection = null, notice = "技能已停用或变更，已清除本次选择")
                }
            }
        }
        viewModelScope.launch {
            var statusJob: kotlinx.coroutines.Job? = null
            activeRun.collect { run ->
                statusJob?.cancel()
                if (run == null) {
                    var carriedDraft: PendingDraft? = null
                    val carryEpoch = db.admission.restored.value
                    _state.update { current ->
                        val isSameSession = current.activeRunSession == current.sessionKey
                        val carrySteer = current.steerInput.takeIf { it.isNotBlank() && isSameSession }
                        val carryFiles = current.steerPending.takeIf { it.isNotEmpty() && isSameSession }.orEmpty()
                        val nextDraft = when {
                            carrySteer == null -> current.draft
                            current.draft.isBlank() -> carrySteer
                            else -> "${current.draft.trimEnd()}\n$carrySteer"
                        }
                        val existingPaths = current.pending.mapTo(hashSetOf()) { it.path }
                        val nextPending = current.pending + carryFiles.filter { it.path !in existingPaths }
                        if ((carrySteer != null || carryFiles.isNotEmpty()) && current.sessionKey !in db.admission.deleted) {
                            carriedDraft = current.draftWrite(
                                current.sessionKey,
                                nextDraft,
                                if (carryFiles.isNotEmpty()) nextPending else null,
                            )
                        }
                        current.copy(
                            sending = false,
                            activeRunSession = null,
                            loopStatus = null,
                            steerInput = "",
                            steerPending = emptyList(),
                            draft = nextDraft,
                            pending = nextPending,
                        )
                    }
                    carriedDraft?.let { draft ->
                        if (db.admission.editing(draft, carryEpoch)) {
                            viewModelScope.launch {
                                runCatching {
                                    writes.withLock {
                                        val latest = db.admission.pendingDraft(draft.row.id) ?: return@withLock
                                        if (latest.row === draft.row) db.saveDraft(latest)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    _state.update { current ->
                        current.copy(
                            sending = true,
                            activeRunSession = run.session,
                            loopStatus = run.loopStatus.value.takeIf { current.sessionKey == run.session },
                        )
                    }
                    statusJob = viewModelScope.launch {
                        run.loopStatus.collect { status ->
                            _state.update { current ->
                                current.copy(loopStatus = status.takeIf { current.sessionKey == run.session })
                            }
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            db.admission.approval.collect { prompt ->
                _state.update { state -> state.copy(toolRequest = prompt?.takeIf { it.run.session == state.sessionKey }?.call) }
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
                    sessions.restoreLast(initialSession)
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

    internal suspend fun restoreBackup(raw: String) = backup.restore(raw)

    internal suspend fun restoreBackup(preview: RestorePreview, choice: ConflictChoice?): BackupSummary =
        backup.restore(preview, choice)

    fun newChat(title: String = "") = sessions.newChat(title)
    fun open(id: String, targetMessageId: String? = null) = sessions.open(id, targetMessageId)
    fun renameConversation(id: String?, rawTitle: String) = sessions.renameConversation(id, rawTitle)
    fun searchHistory(query: String) = sessions.searchHistory(query)
    fun deleteChat(id: String) = sessions.deleteChat(id)
    fun switchBranch(targetMessageId: String) = sessions.switchBranch(targetMessageId)
    fun deleteMessage(messageId: String) = sessions.deleteMessage(messageId)
    fun editDraft(text: String) = sessions.editDraft(text)
    fun notice(session: String, message: String) = sessions.notice(session, message)

    fun toggleChecklistItem(artifactId: String, itemId: String) {
        val snapshot = _state.value
        val conversationId = snapshot.conversationId ?: return
        val epoch = snapshot.restoreEpoch
        viewModelScope.launch {
            try {
                app.chatme.data.toggleChecklistArtifactItem(
                    db = db,
                    epoch = epoch,
                    conversationId = conversationId,
                    artifactId = artifactId,
                    itemId = itemId,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sessions.notice(snapshot.sessionKey, "更新清单失败：${e.message}")
            }
        }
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
                    sessions.project(session) {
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
                sessions.updateSession(session) { it.copy(notice = "保存模型失败：${e.message}") }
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
                    sessions.project(session) {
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
                sessions.updateSession(session) { it.copy(notice = "切换自定义模式失败：${e.message}") }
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
                            sessions.updateSession(session) {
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
                        sessions.project(session) {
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
                    sessions.project(session) { it.copy(effort = next, notice = selectionIssue(model, next)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sessions.updateSession(session) { it.copy(notice = "保存档位失败：${e.message}") }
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
                    sessions.project(session) { it.copy(systemPrompt = normalized, notice = "") }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(session, "保存背景提示词失败：${e.message}")
            }
        }
    }

    fun importFiles(session: String, context: Context, uris: List<Uri>, image: Boolean) =
        attachments.importFiles(session, context, uris, image)

    fun importSteerFiles(session: String, context: Context, uris: List<Uri>, image: Boolean) =
        attachments.importSteerFiles(session, context, uris, image)

    internal fun receiveShare(context: Context, share: IncomingShare) = attachments.receiveShare(context, share)

    fun attach(session: String, file: PendingFile) = attachments.attach(session, file)

    internal fun attachSteer(session: String, file: PendingFile) = attachments.attachSteer(session, file)

    fun configureDocument(path: String, mode: PdfMode, rangeSpec: String) =
        attachments.configureDocument(path, mode, rangeSpec)

    fun removeAttachment(path: String) = attachments.removeAttachment(path)

    fun removeSteerAttachment(path: String) = attachments.removeSteerAttachment(path)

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

    fun decideTool(call: app.chatme.capability.ToolCall, approved: Boolean) {
        val current = state.value
        if (current.toolRequest === call) streamer.decide(current.sessionKey, call, approved)
    }

    fun editMessage(messageId: String, newText: String, confirmed: Boolean = false) =
        requests.editMessage(messageId, newText, confirmed)

    fun regenerate(assistantMessageId: String, confirmed: Boolean = false) =
        requests.regenerate(assistantMessageId, confirmed)

    fun send(confirmed: Boolean = false) = requests.send(confirmed)

    fun editSteerInput(text: String) {
        _state.update { current ->
            if (current.activeRunSession == current.sessionKey) current.copy(steerInput = text) else current
        }
    }

    fun steer(text: String = _state.value.steerInput, confirmed: Boolean = false): Boolean = requests.steer(text, confirmed)

    override fun onCleared() = sessions.close()

    companion object {
        fun factory(app: ChatMeApp) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ChatViewModel(app) as T
        }
    }
}
