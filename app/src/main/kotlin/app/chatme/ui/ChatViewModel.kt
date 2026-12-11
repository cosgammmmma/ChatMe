package app.chatme.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import app.chatme.ChatMeApp
import app.chatme.data.AppDb
import app.chatme.data.AttachmentEntity
import app.chatme.data.BranchExport
import app.chatme.data.BranchInfo
import app.chatme.data.ConversationEntity
import app.chatme.data.ConversationSearchHit
import app.chatme.data.KEY_GLOBAL_SYSTEM_PROMPT
import app.chatme.data.MessageEntity
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteModeEntity
import app.chatme.data.branchAttachments
import app.chatme.data.branchForExport
import app.chatme.data.computeBranchInfos
import app.chatme.data.descendToLeaf
import app.chatme.data.escapeLikeQuery
import app.chatme.data.gearsOf as dataGearsOf
import app.chatme.data.nextLeafAfterDelete
import app.chatme.data.normalizeConversationTitle
import app.chatme.data.normalizeSearchQuery
import app.chatme.data.normalizeSystemPrompt
import app.chatme.data.providerCredentials
import app.chatme.data.refreshProviders
import app.chatme.data.resolveBranchPath
import app.chatme.data.subtreeIds
import app.chatme.data.syncActiveBranch
import app.chatme.net.Api
import app.chatme.net.ChatTurn
import app.chatme.net.ChatImage
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

data class ChatState(
    val conversations: List<ConversationEntity> = emptyList(),
    val messages: List<MessageEntity> = emptyList(),
    val conversationId: String? = null,
    val sessionKey: String = UUID.randomUUID().toString(),
    val conversationTitle: String = "",
    val providers: List<ProviderEntity> = emptyList(),
    val models: List<ModelEntity> = emptyList(),
    val providerId: String? = null,
    val model: ModelEntity? = null,
    val effort: String = "default",
    val sending: Boolean = false,
    val loading: Boolean = false,
    val notice: String = "",
    val providerName: String = "",
    val pending: List<PendingFile> = emptyList(),
    val draft: String = "",
    val recovering: Boolean = true,
    val importing: Boolean = false,
    val attachments: List<AttachmentEntity> = emptyList(),
    val currentLeafId: String? = null,
    val branches: Map<String, BranchInfo> = emptyMap(),
    val systemPrompt: String = "",
    val globalSystemPrompt: String = "",
    val routeModes: List<RouteModeEntity> = emptyList(),
    val allRouteCases: List<RouteCaseEntity> = emptyList(),
    val routeModeId: String? = null,
    val routeCaseId: String? = null,
) {
    val routeMode: RouteModeEntity?
        get() = routeModeId?.let { id -> routeModes.firstOrNull { it.id == id } }
    val routeCases: List<RouteCaseEntity>
        get() = routeModeId?.let { id -> allRouteCases.filter { it.modeId == id }.sortedBy { it.position } }.orEmpty()
    val routeCase: RouteCaseEntity?
        get() = routeCaseId?.let { id -> routeCases.firstOrNull { it.id == id } }
    val activeGearLabel: String
        get() = if (routeModeId != null) (routeCase?.caseName ?: "选情况") else effort
}

class ChatViewModel internal constructor(
    private val db: AppDb,
    private val api: Api,
    private val keyFor: (String) -> String?,
    refresh: suspend () -> String,
    private val pickedDir: File,
    prepare: suspend () -> String,
    private val ocr: suspend (Bitmap) -> String = ::recognizeTextOnDevice,
) : ViewModel() {
    constructor(app: ChatMeApp) : this(app.db, app.api, app.keys::get, {
        refreshProviders(app.db, app.keys, app.api).filter { !it.ok }
            .joinToString("；") { "${it.providerName}：${it.detail}" }
    }, File(app.filesDir, "picked"), { app.storageReady.await() })

    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state
    private var sendJob: Job? = null
    private var sendSession: String? = null
    private var loadJob: Job? = null
    private val writes = Mutex()
    private data class Input(val text: String, val files: List<PendingFile>)
    private data class CatalogSnapshot(
        val providers: List<ProviderEntity>,
        val models: List<ModelEntity>,
        val modes: List<RouteModeEntity>,
        val cases: List<RouteCaseEntity>,
    )
    private data class SendTarget(
        val provider: ProviderEntity,
        val key: String,
        val model: ModelEntity,
        val effort: String,
        val systemPrompt: String,
    )
    private val inputs = mutableMapOf<String, Input>()
    private val deletedSessions = mutableSetOf<String>()
    private var imports = 0

    init {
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
            combine(
                db.providers().observe(),
                db.models().observeAll(),
                db.routes().observeModes(),
                db.routes().observeAllCases(),
            ) { providers, models, modes, cases ->
                CatalogSnapshot(providers, models, modes, cases)
            }.collect { catalog ->
                _state.update { state ->
                    if (state.loading) {
                        state.copy(
                            providers = catalog.providers,
                            routeModes = catalog.modes,
                            allRouteCases = catalog.cases,
                        )
                    } else if (state.routeModeId != null) {
                        val mode = catalog.modes.firstOrNull { it.id == state.routeModeId }
                        val routeCase = state.routeCaseId?.let { cid ->
                            catalog.cases.firstOrNull { it.modeId == state.routeModeId && it.id == cid }
                        }
                        val resolvedProvider = routeCase?.let { rc -> catalog.providers.firstOrNull { it.id == rc.providerId } }
                        val resolvedModel = routeCase?.let { rc -> catalog.models.firstOrNull { it.id == rc.modelId } }
                        val resolvedEffort = routeCase?.effort ?: state.effort
                        val issue = resolveSelectionIssue(
                            state.routeModeId, state.routeCaseId, mode, routeCase, resolvedProvider, resolvedModel, resolvedEffort,
                        )
                        val changed = state.model != resolvedModel ||
                            state.providerId != routeCase?.providerId ||
                            state.effort != resolvedEffort ||
                            state.routeMode != mode ||
                            state.routeCase != routeCase ||
                            (state.providerName != resolvedProvider?.name.orEmpty())
                        state.copy(
                            providers = catalog.providers,
                            routeModes = catalog.modes,
                            allRouteCases = catalog.cases,
                            providerId = routeCase?.providerId,
                            providerName = resolvedProvider?.name.orEmpty(),
                            model = resolvedModel,
                            models = catalog.models.filter { it.providerId == routeCase?.providerId },
                            effort = resolvedEffort,
                            notice = if (changed) issue else state.notice,
                        )
                    } else {
                        val selected = state.model?.let { old -> catalog.models.firstOrNull { it.id == old.id } }
                        val provider = state.providerId?.let { pid -> catalog.providers.firstOrNull { it.id == pid } }
                        state.copy(
                            providers = catalog.providers,
                            routeModes = catalog.modes,
                            allRouteCases = catalog.cases,
                            providerName = provider?.name ?: if (state.providerId == null) "" else state.providerName,
                            model = selected,
                            models = catalog.models.filter { it.providerId == state.providerId },
                            notice = if (state.model != selected) selectionIssue(selected, state.effort) else state.notice,
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            val initialSession = _state.value.sessionKey
            val recoveryError = prepare()
            _state.update { it.copy(recovering = recoveryError.isNotEmpty(), notice = recoveryError) }
            if (recoveryError.isEmpty()) {
                try {
                    val draft = db.chat().latestDraft()
                    if (draft != null && _state.value.sessionKey == initialSession && !_state.value.loading && _state.value.draft.isEmpty()) open(draft.id)
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) { _state.update { it.copy(notice = "恢复草稿失败：${e.message}") } }
                val notice = refresh()
                if (notice.isNotEmpty()) _state.update { it.copy(notice = notice) }
            }
        }
    }

    private fun rememberInput() {
        val state = _state.value
        inputs[state.sessionKey] = Input(state.draft, state.pending)
    }

    private suspend fun saveInput(session: String, selection: ChatState, replacement: Input? = null) {
        if (session in deletedSessions) return
        val current = _state.value
        val input = replacement ?: if (current.sessionKey == session) Input(current.draft, current.pending) else inputs[session] ?: return
        db.withTransaction {
            if (db.chat().conversation(session) == null && (input.text.isNotEmpty() || input.files.isNotEmpty())) {
                val now = System.currentTimeMillis()
                db.chat().upsertConversation(ConversationEntity(session,
                    selection.conversationTitle.ifBlank { input.text.take(24).ifBlank { input.files.firstOrNull()?.name?.take(24) ?: "草稿" } },
                    selection.providerId, selection.model?.id, now, now, selection.effort,
                    systemPrompt = selection.systemPrompt,
                    routeModeId = selection.routeModeId,
                    routeCaseId = selection.routeCaseId))
            }
            db.chat().updateDraft(session, input.text, System.currentTimeMillis())
            db.chat().clearDraftAttachments(session)
            input.files.forEach { file ->
                db.chat().upsertAttachment(AttachmentEntity("draft:$session:${file.path}", null, session,
                    file.name, file.mime, file.path, System.currentTimeMillis()))
            }
        }
    }

    private fun persistInput() {
        val snapshot = _state.value
        viewModelScope.launch {
            try {
                writes.withLock { saveInput(snapshot.sessionKey, snapshot) }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { notice(snapshot.sessionKey, "草稿保存失败：${e.message}") }
        }
    }

    fun newChat(title: String = "") {
        val name = title.trim()
        rememberInput()
        val previous = _state.value
        if (previous.conversationId == null && !previous.loading && sendSession != previous.sessionKey) {
            discardSession(previous.sessionKey)
        }
        loadJob?.cancel()
        stop()
        _state.update {
            val inheritedIssue = if (it.routeModeId != null || it.model != null) currentSelectionIssue(it) else ""
            ChatState(
                conversations = it.conversations, providers = it.providers,
                providerId = it.providerId, providerName = it.providerName,
                model = it.model, models = it.models, effort = it.effort,
                conversationTitle = name, loading = name.isNotEmpty(),
                recovering = it.recovering,
                importing = it.importing,
                globalSystemPrompt = it.globalSystemPrompt,
                routeModes = it.routeModes,
                allRouteCases = it.allRouteCases,
                routeModeId = it.routeModeId,
                routeCaseId = it.routeCaseId,
                notice = inheritedIssue,
            )
        }
        if (name.isEmpty()) return
        val snapshot = _state.value
        viewModelScope.launch {
            try {
                writes.withLock {
                    val now = System.currentTimeMillis()
                    db.chat().upsertConversation(ConversationEntity(
                        snapshot.sessionKey, name, snapshot.providerId, snapshot.model?.id,
                        now, now, snapshot.effort,
                        routeModeId = snapshot.routeModeId,
                        routeCaseId = snapshot.routeCaseId,
                    ))
                    updateSession(snapshot.sessionKey) { it.copy(conversationId = snapshot.sessionKey, loading = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateSession(snapshot.sessionKey) { it.copy(loading = false, notice = "新建对话失败：${e.message}") }
            }
        }
    }

    fun open(id: String) {
        if (_state.value.conversationId == id) return
        rememberInput()
        val previous = _state.value
        if (previous.conversationId == null && !previous.loading && sendSession != previous.sessionKey) {
            discardSession(previous.sessionKey)
        }
        loadJob?.cancel()
        stop()
        val input = inputs[id] ?: Input("", emptyList())
        _state.update {
            ChatState(
                conversations = it.conversations, providers = it.providers,
                conversationId = id, sessionKey = id, loading = true,
                draft = input.text, pending = input.files,
                recovering = it.recovering,
                importing = it.importing,
                globalSystemPrompt = it.globalSystemPrompt,
                routeModes = it.routeModes,
                allRouteCases = it.allRouteCases,
            )
        }
        loadJob = viewModelScope.launch {
            try {
                // Wait for the previous stream's final save before reading its messages.
                sendJob?.join()
                writes.withLock {
                    val conversation = db.chat().conversation(id) ?: error("对话已不存在")
                    val allMessages = db.chat().messages(id)
                    val path = resolveBranchPath(allMessages, conversation.currentLeafId)
                    val leafId = path.lastOrNull()?.id
                    val branches = computeBranchInfos(allMessages, path)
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
                        resolveSelectionIssue(
                            conversation.routeModeId, conversation.routeCaseId, routeMode, routeCase, provider, model, effectiveEffort,
                        )
                    } else {
                        selectionIssue(model, effectiveEffort)
                    }
                    val attachments = db.chat().attachments(id)
                    var attachmentError = ""
                    val files = withContext(Dispatchers.IO) {
                        attachments.filter { it.messageId == null }.map { attachment ->
                            val file = PendingFile(attachment.name, attachment.mime, attachment.localPath)
                            try { inspectPicked(file)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                attachmentError = "草稿附件不可读，请移除后重选：${e.message}"
                                file
                            }
                        }
                    }
                    val restored = inputs[id] ?: Input(conversation.draftText, files)
                    updateSession(id) {
                        it.copy(
                            conversationTitle = conversation.title, messages = path,
                            providerId = effectiveProviderId, providerName = provider?.name.orEmpty(),
                            model = model, models = models, effort = effectiveEffort,
                            systemPrompt = conversation.systemPrompt,
                            routeModeId = conversation.routeModeId,
                            routeCaseId = conversation.routeCaseId,
                            loading = false, notice = issue,
                            draft = restored.text, pending = restored.files,
                            attachments = branchAttachments(path, attachments),
                            currentLeafId = leafId, branches = branches,
                        )
                    }
                    if (attachmentError.isNotEmpty()) notice(id, attachmentError)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateSession(id) { it.copy(loading = false, notice = "读取对话失败：${e.message}") }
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
                    updateSession(session) {
                        it.copy(
                            providerId = provider.id, providerName = provider.name, model = model,
                            models = models, effort = effort,
                            routeModeId = null, routeCaseId = null,
                            notice = selectionIssue(model, effort),
                        )
                    }
                    saveInput(session, _state.value.takeIf { it.sessionKey == session } ?: snapshot)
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
                            targetCase.providerId,
                            targetCase.modelId,
                            targetCase.effort,
                            mode.id,
                            targetCase.id,
                            System.currentTimeMillis(),
                        )
                    }
                    val issue = resolveSelectionIssue(
                        mode.id, targetCase.id, mode, targetCase, provider, model, targetCase.effort,
                    )
                    updateSession(session) {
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
                    saveInput(session, _state.value.takeIf { it.sessionKey == session } ?: snapshot)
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
                        updateSession(session) {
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
                    updateSession(session) { it.copy(effort = next, notice = selectionIssue(model, next)) }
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
                    if (targetId == null || _state.value.conversationId == targetId || _state.value.sessionKey == targetId) {
                        _state.update { state ->
                            if (targetId == null && state.sessionKey != session) state
                            else state.copy(conversationTitle = trimmed, notice = "")
                        }
                    }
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
                    updateSession(session) { it.copy(systemPrompt = normalized, notice = "") }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(session, "保存背景提示词失败：${e.message}")
            }
        }
    }

    fun editDraft(text: String) {
        if (_state.value.recovering || _state.value.loading) return
        _state.update { it.copy(draft = text) }
        persistInput()
    }

    fun importFiles(session: String, context: Context, uris: List<Uri>, image: Boolean) {
        if (imports != 0) {
            notice(session, "请等待当前附件读取完成")
            return
        }
        if (uris.size > MAX_FILES) {
            notice(session, "每次最多选择 4 个附件，未导入任何文件")
            return
        }
        uris.forEach { uri -> importFile(session, context, uri, image) }
    }

    private fun importFile(session: String, context: Context, uri: Uri, image: Boolean) {
        imports++
        _state.update { it.copy(importing = true) }
        viewModelScope.launch {
            var copied: PendingFile? = null
            var transferred = false
            try {
                withContext(Dispatchers.IO) { copied = copyPicked(context, uri, image) }
                transferred = true
                storeAttachment(session, checkNotNull(copied))
            } catch (e: TimeoutCancellationException) {
                notice(session, "附件读取超过 30 秒，未添加此文件")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(session, "附件读取失败：${e.message}")
            } finally {
                imports--
                _state.update { it.copy(importing = imports != 0) }
                if (!transferred) withContext(Dispatchers.IO + NonCancellable) {
                    copied?.let { deletePickedFile(pickedDir, it.path) }
                }
            }
        }
    }

    fun attach(session: String, file: PendingFile) {
        viewModelScope.launch { storeAttachment(session, file) }
    }

    private suspend fun storeAttachment(session: String, file: PendingFile) {
        var kept = false
        try {
            writes.withLock {
                require(!_state.value.recovering) { "本地数据尚未恢复" }
                require(session !in deletedSessions) { "原对话已删除或已放弃" }
                require(File(file.path).canonicalFile.parentFile == pickedDir.canonicalFile) { "附件路径无效" }
                val existing = if (_state.value.sessionKey == session) _state.value.pending else inputs[session]?.files.orEmpty()
                val inspected = withContext(Dispatchers.IO) {
                    validateFiles(existing + file)
                    val digest = fileDigest(file.path)
                    require(existing.none { fileDigest(it.path) == digest }) { "同一内容的附件已添加，请勿重复选择" }
                    if (file.doc != null) file else inspectPicked(file)
                }
                require(session !in deletedSessions) { "原对话已删除或已放弃" }
                withContext(NonCancellable) {
                    val currentInput = if (_state.value.sessionKey == session) Input(_state.value.draft, _state.value.pending)
                        else inputs[session] ?: Input("", emptyList())
                    saveInput(session, _state.value, currentInput.copy(files = currentInput.files + inspected))
                    if (_state.value.sessionKey == session) {
                        updateSession(session) {
                            it.copy(
                                pending = it.pending + inspected,
                                notice = if (inspected.doc?.ready == false) inspected.doc.blockingReason else it.notice,
                            )
                        }
                    } else {
                        val input = inputs[session] ?: Input("", emptyList())
                        inputs[session] = input.copy(files = input.files + inspected)
                    }
                    kept = true
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notice(session, "附件未添加：${e.message}")
        } finally {
            if (!kept) withContext(Dispatchers.IO + NonCancellable) {
                try {
                    if (db.chat().allAttachments().none { it.localPath == file.path }) deletePickedFile(pickedDir, file.path)
                } catch (e: Exception) {
                    _state.update { it.copy(notice = "附件清理失败，请重启重试：${e.message}") }
                }
            }
        }
    }

    fun configureDocument(path: String, mode: PdfMode, rangeSpec: String) {
        val snapshot = _state.value
        if (snapshot.recovering || snapshot.loading || snapshot.sending || imports != 0) return
        val session = snapshot.sessionKey
        val target = snapshot.pending.firstOrNull { it.path == path } ?: return
        val meta = target.doc ?: return
        imports++
        _state.update { it.copy(importing = true, notice = "") }
        viewModelScope.launch {
            var createdImages = emptyList<String>()
            var applied = false
            try {
                val parsed = withContext(Dispatchers.IO) {
                    if (meta.kind == "pdf") {
                        inspectPdf(File(target.path), pageSpec = rangeSpec, mode = mode, pickedDir = pickedDir, ocr = ocr)
                    } else {
                        inspectDocx(File(target.path), rangeSpec = rangeSpec)
                    }
                }
                createdImages = parsed.meta.renderedImages
                val updated = target.copy(bytes = File(target.path).length(), text = parsed.text, doc = parsed.meta)
                withContext(NonCancellable) {
                    writes.withLock {
                        val currentList = if (_state.value.sessionKey == session) _state.value.pending else inputs[session]?.files.orEmpty()
                        if (session in deletedSessions || currentList.none { it.path == path }) return@withLock
                        val oldImages = currentList.first { it.path == path }.doc?.renderedImages.orEmpty()
                        val replaced = currentList.map { if (it.path == path) updated else it }
                        if (_state.value.sessionKey == session) {
                            updateSession(session) {
                                it.copy(
                                    pending = replaced,
                                    notice = if (!parsed.meta.ready) parsed.meta.blockingReason else "",
                                )
                            }
                        } else {
                            val input = inputs[session] ?: Input("", emptyList())
                            inputs[session] = input.copy(files = replaced)
                        }
                        applied = true
                        val retained = db.chat().allAttachments().map { it.localPath }.toSet() + createdImages
                        withContext(Dispatchers.IO) {
                            oldImages.filter { it !in retained }.forEach { deletePickedFile(pickedDir, it) }
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                notice(session, "文档处理超过 30 秒，请缩小页码范围后重试")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(session, "文档处理失败：${e.message}")
            } finally {
                imports--
                _state.update { it.copy(importing = imports != 0) }
                if (!applied && createdImages.isNotEmpty()) withContext(Dispatchers.IO + NonCancellable) {
                    createdImages.forEach { runCatching { deletePickedFile(pickedDir, it) } }
                }
            }
        }
    }

    fun removeAttachment(path: String) {
        val session = _state.value.sessionKey
        if (_state.value.sending || _state.value.loading || _state.value.recovering) return
        viewModelScope.launch {
            try {
                writes.withLock {
                    val target = _state.value.pending.firstOrNull { it.path == path }
                        ?: inputs[session]?.files?.firstOrNull { it.path == path }
                    val pathsToClean = target?.allLocalPaths() ?: listOf(path)
                    db.chat().deleteDraftAttachment(path)
                    // A restored failed draft may also reference a saved message attachment.
                    val referenced = db.chat().allAttachments().map { it.localPath }.toSet()
                    withContext(Dispatchers.IO) {
                        pathsToClean.distinct().filter { it !in referenced }.forEach { deletePickedFile(pickedDir, it) }
                    }
                    updateSession(session) { it.copy(pending = it.pending.filterNot { file -> file.path == path }) }
                    inputs[session]?.let { inputs[session] = it.copy(files = it.files.filterNot { file -> file.path == path }) }
                    saveInput(session, _state.value)
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { notice(session, "移除附件失败：${e.message}") }
        }
    }

    private fun discardSession(session: String) {
        viewModelScope.launch {
            try {
                writes.withLock {
                    if (db.chat().conversation(session) != null) return@withLock
                    deletedSessions.add(session)
                    val inputFiles = inputs.remove(session)?.files.orEmpty()
                    val files = db.chat().attachments(session)
                    db.chat().deleteAttachments(session)
                    val referenced = db.chat().allAttachments().map { it.localPath }.toSet()
                    val toDelete = (files.map { it.localPath } + inputFiles.flatMap { it.allLocalPaths() }).distinct().filter { it !in referenced }
                    withContext(Dispatchers.IO) { toDelete.forEach { deletePickedFile(pickedDir, it) } }
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { _state.update { it.copy(notice = "清理未发送附件失败：${e.message}") } }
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
        deletedSessions.add(id)
        val activeSend = sendJob.takeIf { sendSession == id }
        activeSend?.cancel()
        val pendingSnapshot = if (_state.value.sessionKey == id) _state.value.pending else emptyList()
        if (_state.value.sessionKey == id) newChat()
        viewModelScope.launch {
            try {
                activeSend?.join()
                writes.withLock {
                    val files = db.chat().attachments(id)
                    val inputFiles = inputs.remove(id)?.files.orEmpty() + pendingSnapshot
                    db.withTransaction {
                        db.chat().deleteAttachments(id)
                        db.chat().deleteMessages(id)
                        db.chat().deleteConversation(id)
                    }
                    val retained = db.chat().allAttachments().map { it.localPath }.toSet()
                    val toDelete = (files.map { it.localPath } + inputFiles.flatMap { it.allLocalPaths() }).distinct().filter { it !in retained }
                    withContext(Dispatchers.IO) { toDelete.forEach { deletePickedFile(pickedDir, it) } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(notice = "删除对话失败：${e.message}") }
            }
        }
    }

    fun stop() {
        sendJob?.cancel()
    }

    suspend fun currentBranchExport(conversationId: String): BranchExport = writes.withLock {
        val conversation = db.chat().conversation(conversationId) ?: error("对话已不存在")
        val allMessages = db.chat().messages(conversationId)
        val allAttachments = db.chat().attachments(conversationId)
        branchForExport(allMessages, allAttachments, conversation.currentLeafId)
    }

    fun switchBranch(targetMessageId: String) {
        val snapshot = _state.value
        val id = snapshot.conversationId ?: return
        if (snapshot.recovering || snapshot.loading || snapshot.sending || sendJob?.isCompleted == false) return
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
                    updateSession(snapshot.sessionKey) {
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
        if (snapshot.recovering || snapshot.loading || snapshot.sending || sendJob?.isCompleted == false) return
        viewModelScope.launch {
            try {
                writes.withLock {
                    if (id in deletedSessions) return@withLock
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
                    val remainingAttachments = db.chat().attachments(id)
                    val retained = db.chat().allAttachments().map { it.localPath }.toSet()
                    val toDelete = removedPaths.distinct().filter { it !in retained }
                    withContext(Dispatchers.IO) { toDelete.forEach { deletePickedFile(pickedDir, it) } }
                    updateSession(snapshot.sessionKey) {
                        it.copy(
                            messages = newPath,
                            currentLeafId = actualLeafId,
                            branches = computeBranchInfos(remaining, newPath),
                            attachments = branchAttachments(newPath, remainingAttachments),
                            notice = "",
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

    private fun currentSelectionIssue(state: ChatState): String = if (state.routeModeId != null) {
        val provider = state.providerId?.let { pid -> state.providers.firstOrNull { it.id == pid } }
        resolveSelectionIssue(
            state.routeModeId, state.routeCaseId, state.routeMode, state.routeCase, provider, state.model, state.effort,
        )
    } else {
        selectionIssue(state.model, state.effort)
    }

    private suspend fun resolveSendTarget(snapshot: ChatState): SendTarget {
        val globalPrompt = db.settings().get(KEY_GLOBAL_SYSTEM_PROMPT).orEmpty()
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
            val (provider, key) = providerCredentials(db, routeCase.providerId, keyFor)
            return SendTarget(provider, key, currentModel, routeCase.effort, resolveSystemPrompt(currentModel, convPrompt, globalPrompt))
        }
        val model = checkNotNull(snapshot.model)
        val providerId = checkNotNull(snapshot.providerId)
        val (provider, key) = providerCredentials(db, providerId, keyFor)
        val currentModel = db.models().get(model.id)
        val currentIssue = selectionIssue(currentModel, snapshot.effort)
        if (currentIssue.isNotEmpty()) {
            updateSession(snapshot.sessionKey) { it.copy(model = currentModel) }
            error(currentIssue)
        }
        checkNotNull(currentModel)
        return SendTarget(provider, key, currentModel, snapshot.effort, resolveSystemPrompt(currentModel, convPrompt, globalPrompt))
    }

    fun editMessage(messageId: String, newText: String, confirmed: Boolean = false) {
        val snapshot = _state.value
        val id = snapshot.conversationId ?: return
        if (snapshot.recovering || snapshot.importing || snapshot.loading || snapshot.sending || sendJob?.isCompleted == false) return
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
        val preCheckIds = includedHistory(ancestorPrefix).map { it.id }.toSet() + origMsg.id
        val preImages = snapshot.attachments.any { it.mime.startsWith("image/") && it.messageId in preCheckIds }
        if (preImages && model.vision == "NO") {
            notice(snapshot.sessionKey, "当前模型仅支持文字，不能发送图片；请自行选择其他模型")
            return
        }
        if (!confirmed && preImages && model.vision == "UNKNOWN") {
            notice(snapshot.sessionKey, "请先确认附件限制后发送")
            return
        }
        _state.update { it.copy(sending = true, notice = "") }
        sendSession = snapshot.sessionKey
        sendJob = viewModelScope.launch {
            var assistant: MessageEntity? = null
            var failure: String? = null
            var status = "complete"
            val full = StringBuffer()
            val fullReasoning = StringBuffer()
            try {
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
                val newReply = MessageEntity(UUID.randomUUID().toString(), id, newUser.id, "assistant", "", now + 1, true, "streaming")
                val clonedAttachments = targetAttachments.map { att ->
                    AttachmentEntity(UUID.randomUUID().toString(), newUser.id, id, att.name, att.mime, att.localPath, now)
                }
                val requestPath = ancestorPath + newUser
                val requestAttachments = ancestorAttachments + clonedAttachments
                val includedIds = includedHistory(requestPath).map { it.id }.toSet()
                val hasImages = requestAttachments.any { it.mime.startsWith("image/") && it.messageId in includedIds }
                if (hasImages && currentModel.vision == "NO") error("当前模型仅支持文字，不能发送图片")
                if (hasImages && currentModel.vision == "UNKNOWN" && !confirmed) error("看图能力已变化，请确认后重新发送")
                val history = requestHistoryForPath(currentModel, requestPath, requestAttachments, sendTarget.systemPrompt)
                withContext(Dispatchers.IO) { validateRequest(history, pickedDir) }
                writes.withLock {
                    require(snapshot.sessionKey !in deletedSessions) { "对话已删除" }
                    val newPath = requestPath + newReply
                    db.withTransaction {
                        db.chat().upsertMessage(newUser)
                        db.chat().upsertMessage(newReply)
                        clonedAttachments.forEach { db.chat().upsertAttachment(it) }
                        syncActiveBranch(db.chat(), id, newPath.map { it.id }, newReply.id, now)
                    }
                    assistant = newReply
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
                streamReply(snapshot.sessionKey, sendTarget.provider, sendTarget.key, currentModel, sendTarget.effort, history, newReply, full, fullReasoning)
            } catch (e: CancellationException) {
                status = "stopped"
                throw e
            } catch (e: Exception) {
                status = "failed"
                failure = "请求失败：${e.message}"
            } finally {
                finalizeReply(snapshot, assistant, full, fullReasoning, status, failure, restoreDraftOnFailure = false, persistDraft = false)
            }
        }
    }

    fun regenerate(assistantMessageId: String, confirmed: Boolean = false) {
        val snapshot = _state.value
        val id = snapshot.conversationId ?: return
        if (snapshot.recovering || snapshot.importing || snapshot.loading || snapshot.sending || sendJob?.isCompleted == false) return
        val issue = currentSelectionIssue(snapshot)
        if (issue.isNotEmpty()) {
            notice(snapshot.sessionKey, issue)
            return
        }
        val model = checkNotNull(snapshot.model)
        val targetOnPath = snapshot.messages.firstOrNull { it.id == assistantMessageId && it.role == "assistant" } ?: return
        val userPrefix = snapshot.messages.takeWhile { it.id != targetOnPath.id }
        val preCheckIds = includedHistory(userPrefix).map { it.id }.toSet()
        val preImages = snapshot.attachments.any { it.mime.startsWith("image/") && it.messageId in preCheckIds }
        if (preImages && model.vision == "NO") {
            notice(snapshot.sessionKey, "当前模型仅支持文字，不能发送图片；请自行选择其他模型")
            return
        }
        if (!confirmed && preImages && model.vision == "UNKNOWN") {
            notice(snapshot.sessionKey, "请先确认附件限制后发送")
            return
        }
        _state.update { it.copy(sending = true, notice = "") }
        sendSession = snapshot.sessionKey
        sendJob = viewModelScope.launch {
            var assistant: MessageEntity? = null
            var failure: String? = null
            var status = "complete"
            val full = StringBuffer()
            val fullReasoning = StringBuffer()
            try {
                val sendTarget = resolveSendTarget(snapshot)
                val currentModel = sendTarget.model
                val allMessages = db.chat().messages(id)
                val allAttachments = db.chat().attachments(id)
                val target = allMessages.firstOrNull { it.id == assistantMessageId && it.role == "assistant" } ?: error("原回复已不存在")
                val userMsg = target.parentId?.let { pid -> allMessages.firstOrNull { it.id == pid && it.role == "user" } }
                    ?: error("找不到对应的提问消息")
                val userPath = resolveBranchPath(allMessages, userMsg.id)
                val pathAttachments = branchAttachments(userPath, allAttachments)
                val includedIds = includedHistory(userPath).map { it.id }.toSet()
                val hasImages = pathAttachments.any { it.mime.startsWith("image/") && it.messageId in includedIds }
                if (hasImages && currentModel.vision == "NO") error("当前模型仅支持文字，不能发送图片")
                if (hasImages && currentModel.vision == "UNKNOWN" && !confirmed) error("看图能力已变化，请确认后重新发送")
                val history = requestHistoryForPath(currentModel, userPath, pathAttachments, sendTarget.systemPrompt)
                withContext(Dispatchers.IO) { validateRequest(history, pickedDir) }
                val now = System.currentTimeMillis()
                val newReply = MessageEntity(UUID.randomUUID().toString(), id, userMsg.id, "assistant", "", now, true, "streaming")
                writes.withLock {
                    require(snapshot.sessionKey !in deletedSessions) { "对话已删除" }
                    val newPath = userPath + newReply
                    db.withTransaction {
                        db.chat().upsertMessage(newReply)
                        syncActiveBranch(db.chat(), id, newPath.map { it.id }, newReply.id, now)
                    }
                    assistant = newReply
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
                streamReply(snapshot.sessionKey, sendTarget.provider, sendTarget.key, currentModel, sendTarget.effort, history, newReply, full, fullReasoning)
            } catch (e: CancellationException) {
                status = "stopped"
                throw e
            } catch (e: Exception) {
                status = "failed"
                failure = "请求失败：${e.message}"
            } finally {
                finalizeReply(snapshot, assistant, full, fullReasoning, status, failure, restoreDraftOnFailure = false, persistDraft = false)
            }
        }
    }

    fun send(confirmed: Boolean = false) {
        val snapshot = _state.value
        if (snapshot.recovering || snapshot.importing || snapshot.loading || snapshot.sending || sendJob?.isCompleted == false) return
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
        val images = snapshot.pending.any { it.attachedImages().isNotEmpty() } || snapshot.attachments.any { it.mime.startsWith("image/") && it.messageId in includedHistory(snapshot.messages).map { m -> m.id } }
        if (images && model.vision == "NO") {
            notice(snapshot.sessionKey, "当前模型仅支持文字，不能发送图片；请移除图片或自行选择其他模型")
            return
        }
        if (!confirmed && images && model.vision == "UNKNOWN") {
            notice(snapshot.sessionKey, "请先确认附件限制后发送")
            return
        }
        _state.update { it.copy(sending = true, notice = "") }
        sendSession = snapshot.sessionKey
        sendJob = viewModelScope.launch {
            var assistant: MessageEntity? = null
            var userStored = false
            var failure: String? = null
            var status = "complete"
            val full = StringBuffer()
            val fullReasoning = StringBuffer()
            try {
                val currentFiles = withContext(Dispatchers.IO) {
                    validateFiles(snapshot.pending)
                    snapshot.pending.map { file ->
                        val doc = file.doc
                        if (doc == null) {
                            inspectPicked(file)
                        } else {
                            require(doc.ready) { doc.blockingReason.ifBlank { "文档尚未完成处理" } }
                            require(File(file.path).length() in 1..MAX_FILE_BYTES) { "附件缺失、为空或超过 5 MiB" }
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
                val actualImages = currentFiles.any { it.attachedImages().isNotEmpty() } ||
                    currentAttachments.any { it.mime.startsWith("image/") && it.messageId in includedHistory(currentPath).map { m -> m.id } }
                if (actualImages && currentModel.vision == "NO") error("当前模型仅支持文字，不能发送图片")
                if (actualImages && currentModel.vision == "UNKNOWN" && !confirmed) error("看图能力已变化，请确认后重新发送")
                val history = requestHistory(currentModel, currentPath, userText, currentFiles, currentAttachments, sendTarget.systemPrompt)
                withContext(Dispatchers.IO) { validateRequest(history, pickedDir) }
                val user = MessageEntity(UUID.randomUUID().toString(), id, currentPath.lastOrNull()?.id,
                    "user", userText, now, true)
                val reply = MessageEntity(UUID.randomUUID().toString(), id, user.id, "assistant", "", now + 1, true, "streaming")
                writes.withLock {
                    require(snapshot.sessionKey !in deletedSessions) { "对话已删除" }
                    val savedAttachments = mutableListOf<AttachmentEntity>()
                    val newPath = currentPath + user + reply
                    db.withTransaction {
                        if (db.chat().conversation(id) == null) {
                            val selection = _state.value.takeIf { it.sessionKey == snapshot.sessionKey } ?: snapshot
                            db.chat().upsertConversation(ConversationEntity(
                                id, snapshot.conversationTitle.ifBlank { snapshot.draft.trim().take(24).ifBlank { snapshot.pending.first().name.take(24) } }, selection.providerId, selection.model?.id,
                                now, now, selection.effort, currentLeafId = reply.id,
                                systemPrompt = selection.systemPrompt,
                                routeModeId = selection.routeModeId,
                                routeCaseId = selection.routeCaseId,
                            ))
                        }
                        db.chat().upsertMessage(user)
                        db.chat().upsertMessage(reply)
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
                                    savedAttachments.add(pageAttachment)
                                }
                            }
                            db.chat().deleteDraftAttachment(file.path)
                        }
                    }
                    assistant = reply
                    userStored = true
                    val allAfter = allMessages + user + reply
                    updateSession(snapshot.sessionKey) {
                        it.copy(conversationId = id, conversationTitle = it.conversationTitle.ifBlank { snapshot.draft.trim().take(24).ifBlank { snapshot.pending.first().name.take(24) } },
                            messages = newPath,
                            currentLeafId = reply.id,
                            branches = computeBranchInfos(allAfter, newPath),
                            draft = if (it.draft == snapshot.draft) "" else it.draft,
                            pending = it.pending.filterNot { file -> file in snapshot.pending },
                            attachments = currentAttachments + savedAttachments)
                    }
                    if (_state.value.sessionKey != snapshot.sessionKey) {
                        val input = inputs[snapshot.sessionKey] ?: Input("", emptyList())
                        inputs[snapshot.sessionKey] = Input(if (input.text == snapshot.draft) "" else input.text,
                            input.files.filterNot { it in snapshot.pending })
                    }
                    saveInput(snapshot.sessionKey, snapshot)
                }
                streamReply(snapshot.sessionKey, sendTarget.provider, sendTarget.key, currentModel, sendTarget.effort, history, reply, full, fullReasoning)
            } catch (e: CancellationException) {
                status = "stopped"
                throw e
            } catch (e: Exception) {
                status = "failed"
                failure = "请求失败：${e.message}"
            } finally {
                finalizeReply(snapshot, assistant, full, fullReasoning, status, failure, restoreDraftOnFailure = userStored, persistDraft = true)
            }
        }
    }

    private suspend fun streamReply(
        sessionKey: String,
        provider: ProviderEntity,
        key: String,
        model: ModelEntity,
        effort: String,
        history: List<ChatTurn>,
        reply: MessageEntity,
        full: StringBuffer,
        fullReasoning: StringBuffer,
    ) {
        coroutineScope {
            val checkpoint = launch {
                while (true) {
                    delay(1000)
                    db.chat().checkpoint(reply.id, full.toString(), fullReasoning.toString())
                }
            }
            try {
                api.streamChat(
                    provider.baseUrl,
                    key,
                    model.remoteId,
                    history,
                    effort.takeIf { it != "default" },
                    onReasoningDelta = { piece ->
                        fullReasoning.append(piece)
                        updateSession(sessionKey) { state ->
                            state.copy(messages = state.messages.map {
                                if (it.id == reply.id) it.copy(text = full.toString(), reasoning = fullReasoning.toString()) else it
                            })
                        }
                    },
                ) { piece ->
                    full.append(piece)
                    updateSession(sessionKey) { state ->
                        state.copy(messages = state.messages.map {
                            if (it.id == reply.id) it.copy(text = full.toString(), reasoning = fullReasoning.toString()) else it
                        })
                    }
                }
            } finally { checkpoint.cancelAndJoin() }
        }
    }

    private suspend fun finalizeReply(
        snapshot: ChatState,
        assistant: MessageEntity?,
        full: StringBuffer,
        fullReasoning: StringBuffer,
        status: String,
        initialFailure: String?,
        restoreDraftOnFailure: Boolean,
        persistDraft: Boolean,
    ) {
        withContext(NonCancellable) {
            var failure = initialFailure
            try {
                assistant?.let {
                    db.chat().upsertMessage(it.copy(text = full.toString(), reasoning = fullReasoning.toString(), status = status))
                }
            } catch (e: Exception) {
                failure = "保存回复失败：${e.message}"
            }
            if (failure != null && restoreDraftOnFailure) restoreInput(snapshot)
            if (persistDraft) {
                try {
                    writes.withLock { saveInput(snapshot.sessionKey, snapshot) }
                } catch (e: Exception) { failure = "草稿保存失败：${e.message}" }
            }
            updateSession(snapshot.sessionKey) {
                it.copy(
                    sending = false,
                    notice = failure ?: it.notice,
                    messages = it.messages.map { message ->
                        if (message.id == assistant?.id) {
                            message.copy(text = full.toString(), reasoning = fullReasoning.toString(), status = status)
                        } else {
                            message
                        }
                    },
                )
            }
        }
    }

    private fun restoreInput(snapshot: ChatState) {
        if (_state.value.sessionKey == snapshot.sessionKey) {
            _state.update {
                it.copy(draft = it.draft.ifBlank { snapshot.draft },
                    pending = (it.pending + snapshot.pending).distinctBy { file -> file.path })
            }
        } else {
            val input = inputs[snapshot.sessionKey] ?: Input("", emptyList())
            inputs[snapshot.sessionKey] = Input(input.text.ifBlank { snapshot.draft },
                (input.files + snapshot.pending).distinctBy { it.path })
        }
    }

    private fun updateSession(session: String, change: (ChatState) -> ChatState) {
        _state.update { if (it.sessionKey == session) change(it) else it }
    }

    companion object {
        fun gearsOf(model: ModelEntity?): List<String> = dataGearsOf(model)

        internal fun selectionIssue(model: ModelEntity?, effort: String): String = when {
            model == null -> "原模型不可用或尚未选择，请选择模型"
            model.removed -> "供应商已不再列出 ${model.displayName}，请重新选择模型"
            effort !in gearsOf(model) -> "保存的档位 $effort 已不可用，请重新选择档位"
            else -> ""
        }

        internal fun resolveSelectionIssue(
            routeModeId: String?,
            routeCaseId: String?,
            routeMode: RouteModeEntity?,
            routeCase: RouteCaseEntity?,
            provider: ProviderEntity?,
            model: ModelEntity?,
            effort: String,
        ): String {
            if (routeModeId == null) return selectionIssue(model, effort)
            if (routeMode == null) return "保存的自定义模式已删除，请重新选择模型或模式"
            if (routeCaseId == null || routeCase == null) return "保存的路由情况已不存在，请切换情况或重新选择模型"
            if (provider == null) return "路由情况「${routeCase.caseName}」对应的供应商已删除，请修改模式或重新选择模型"
            val base = selectionIssue(model, effort)
            return if (base.isEmpty()) "" else "路由情况「${routeCase.caseName}」：$base"
        }

        internal fun resolveSystemPrompt(
            model: ModelEntity,
            conversationPrompt: String,
            globalPrompt: String,
        ): String = conversationPrompt.trim().ifEmpty {
            globalPrompt.trim().ifEmpty { "你是 meme，当前模型是 ${model.displayName}。" }
        }

        internal fun includedHistory(path: List<MessageEntity>): List<MessageEntity> {
            val failed = path.filter { it.role == "assistant" && it.status in setOf("failed", "interrupted", "streaming") }
            val excluded = failed.flatMap { listOfNotNull(it.id, it.parentId) }.toSet()
            return path.filter { (it.text.isNotEmpty() || it.role == "user") && it.id !in excluded }
        }

        internal fun requestHistoryForPath(
            model: ModelEntity,
            path: List<MessageEntity>,
            attachments: List<AttachmentEntity> = emptyList(),
            systemPrompt: String? = null,
        ): List<ChatTurn> {
            val prompt = systemPrompt?.trim()?.ifEmpty { null } ?: "你是 meme，当前模型是 ${model.displayName}。"
            return listOf(ChatTurn("system", prompt)) +
                includedHistory(path).map { message ->
                    ChatTurn(
                        message.role,
                        message.text,
                        attachments
                            .filter { it.messageId == message.id && it.mime.startsWith("image/") }
                            .map { ChatImage(it.localPath, it.mime) },
                    )
                }
        }

        internal fun requestHistory(
            model: ModelEntity,
            messages: List<MessageEntity>,
            text: String,
            files: List<PendingFile>,
            attachments: List<AttachmentEntity> = emptyList(),
            systemPrompt: String? = null,
        ): List<ChatTurn> {
            return requestHistoryForPath(model, messages, attachments, systemPrompt) +
                ChatTurn("user", text, files.flatMap { it.attachedImages() })
        }

        fun factory(app: ChatMeApp) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ChatViewModel(app) as T
        }
    }
}
