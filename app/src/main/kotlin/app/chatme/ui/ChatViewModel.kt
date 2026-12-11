package app.chatme.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import app.chatme.data.resolveTarget
import app.chatme.data.reasoningEfforts
import app.chatme.data.compilePrompts
import app.chatme.ChatMeApp
import app.chatme.data.AppDb
import app.chatme.data.AttachmentEntity
import app.chatme.data.BranchExport
import app.chatme.data.BranchInfo
import app.chatme.data.ConversationEntity
import app.chatme.data.ConversationSearchHit
import app.chatme.data.MessageEntity
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.branchAttachments
import app.chatme.data.branchForExport
import app.chatme.data.computeBranchInfos
import app.chatme.data.descendToLeaf
import app.chatme.data.escapeLikeQuery
import app.chatme.data.nextLeafAfterDelete
import app.chatme.data.normalizeSearchQuery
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
    val tierId: String? = null,
    val currentLeafId: String? = null,
    val branches: Map<String, BranchInfo> = emptyMap(),
) {
    val hasImages: Boolean get() = pending.any { it.attachedImages().isNotEmpty() } || historyHasImages(messages, attachments)
    internal fun targetFor(images: Boolean) = model?.resolveTarget(tierId, models, images)
    val targetModel: ModelEntity? get() = targetFor(hasImages)
    val displayedEffort: String get() = effortFor(model, effort, targetModel, providerUrl)
    internal val providerUrl: String? get() = providers.find { it.id == providerId }?.baseUrl
    val availableEfforts: List<String> get() = reasoningEfforts(targetModel, providerUrl)
}

internal fun historyHasImages(path: List<MessageEntity>, attachments: List<AttachmentEntity>): Boolean {
    val imageOwners = attachments.filter { it.mime.startsWith("image/") }.mapNotNull { it.messageId }.toSet()
    return imageOwners.isNotEmpty() && ChatViewModel.includedHistory(path).any { it.id in imageOwners }
}

private fun effortFor(profile: ModelEntity?, preference: String, target: ModelEntity?, baseUrl: String?): String =
    if (profile?.visionModelId != null && preference !in reasoningEfforts(target, baseUrl)) "default" else preference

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
            db.providers().observe().collect { rows ->
                _state.update { state ->
                    state.copy(providers = rows, providerName = rows.find { it.id == state.providerId }?.name.orEmpty())
                }
            }
        }
        viewModelScope.launch {
            db.models().observeAll().collect { models ->
                _state.update { state ->
                    val selected = state.model?.let { old -> models.firstOrNull { it.id == old.id } }
                    val providerId = selected?.providerId ?: state.providerId
                    val provider = state.providers.find { it.id == providerId }
                    state.copy(model = selected, providerId = providerId, providerName = provider?.name.orEmpty(),
                        models = models.filter { it.providerId == providerId },
                        notice = if (selected != state.model || (selected != null && selected.resolveTarget(state.tierId, models, state.hasImages) != state.targetModel))
                            routingIssue(selected, state.effort, state.tierId, models, provider?.baseUrl, state.hasImages) else state.notice)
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
                    selection.conversationTitle,
                    selection.providerId, selection.model?.id, now, now, selection.effort, tierId = selection.tierId))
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
            ChatState(
                conversations = it.conversations, providers = it.providers,
                providerId = it.providerId, providerName = it.providerName,
                model = it.model, models = it.models, effort = it.effort, tierId = it.tierId,
                conversationTitle = name, loading = name.isNotEmpty(),
                recovering = it.recovering,
                importing = it.importing,
                notice = if (it.model != null) routingIssue(it.model, it.effort, it.tierId, it.models, it.providerUrl) else "",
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
                        now, now, snapshot.effort, tierId = snapshot.tierId,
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
                    val model = conversation.modelId?.let { db.models().get(it) }
                    val providerId = model?.providerId ?: conversation.providerId
                    val provider = providerId?.let { db.providers().get(it) }
                    val models = providerId?.let { db.models().forProvider(it) }.orEmpty()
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
                            providerId = providerId, providerName = provider?.name.orEmpty(),
                            model = model, models = models, effort = conversation.effort, tierId = conversation.tierId,
                            loading = false,
                            notice = attachmentError.ifEmpty {
                                routingIssue(model, conversation.effort, conversation.tierId, models, provider?.baseUrl,
                                    restored.files.any { file -> file.attachedImages().isNotEmpty() } || historyHasImages(path, attachments))
                            },
                            draft = restored.text, pending = restored.files,
                            attachments = branchAttachments(path, attachments),
                            currentLeafId = leafId, branches = branches,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateSession(id) { it.copy(loading = false, notice = "读取对话失败：${e.message}") }
            }
        }
    }

    fun pickModel(providerId: String, modelId: String) = selectModel(providerId, modelId, null)

    fun pickTier(tierId: String) {
        val model = _state.value.model ?: return
        selectModel(model.providerId, model.id, tierId)
    }

    fun pickEffort(effort: String) {
        val state = _state.value
        val model = state.model ?: return
        selectModel(model.providerId, model.id, state.tierId, effort)
    }

    private fun selectModel(providerId: String, modelId: String, requestedTier: String?, requestedEffort: String? = null) {
        val snapshot = _state.value
        if (snapshot.loading) return
        val session = snapshot.sessionKey
        updateSession(session) { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                writes.withLock {
                    val provider = db.providers().get(providerId) ?: error("供应商已不存在")
                    val model = db.models().get(modelId) ?: error("模型已不存在")
                    require(model.providerId == provider.id) { "模型不属于该供应商" }
                    val models = db.models().forProvider(provider.id)
                    val tierId = requestedTier ?: model.defaultTierId
                    require(requestedTier == null || model.tiers.any { it.id == requestedTier }) { "该档位已删除，请重新选择" }
                    val target = model.resolveTarget(tierId, models, snapshot.hasImages)
                    val available = reasoningEfforts(target, provider.baseUrl)
                    val effort = when {
                        requestedEffort != null -> {
                            require(target != null && requestedEffort in available) { "该思考强度已不可用，请重新选择档位" }
                            requestedEffort
                        }
                        model.isProfile && snapshot.model?.id != model.id -> "default"
                        model.visionModelId != null && snapshot.model?.id == model.id -> snapshot.effort
                        snapshot.effort in available -> snapshot.effort
                        else -> "default"
                    }
                    val conversationId = snapshot.conversationId ?: _state.value
                        .takeIf { it.sessionKey == session }?.conversationId
                    if (db.chat().conversation(conversationId ?: session) != null) {
                        db.chat().updateSelection(conversationId ?: session, provider.id, model.id, effort, System.currentTimeMillis(), tierId)
                    }
                    updateSession(session) {
                        it.copy(providerId = provider.id, providerName = provider.name, model = model,
                            models = models, effort = effort, tierId = tierId, loading = false, notice = routingIssue(model, effort, tierId, models, provider.baseUrl, it.hasImages))
                    }
                    saveInput(session, snapshot.copy(providerId = provider.id, model = model, effort = effort, tierId = tierId))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateSession(session) { it.copy(loading = false, notice = "保存模型失败：${e.message}") }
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

    suspend fun renameChat(id: String, title: String) {
        val name = title.trim()
        require(name.isNotEmpty()) { "请输入对话标题" }
        writes.withLock {
            check(db.chat().rename(id, name) == 1) { "对话已不存在" }
            updateSession(id) { it.copy(conversationTitle = name) }
        }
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

    fun editMessage(messageId: String, newText: String, confirmed: Boolean = false) {
        val snapshot = _state.value
        val id = snapshot.conversationId ?: return
        if (snapshot.recovering || snapshot.importing || snapshot.loading || snapshot.sending || sendJob?.isCompleted == false) return
        val trimmed = newText.trim()
        val origMsg = snapshot.messages.firstOrNull { it.id == messageId && it.role == "user" } ?: return
        val origAtts = snapshot.attachments.filter { it.messageId == origMsg.id }
        if (trimmed.isEmpty() && origAtts.isEmpty()) {
            notice(snapshot.sessionKey, "问题内容不能为空")
            return
        }
        val ancestorPrefix = snapshot.messages.takeWhile { it.id != origMsg.id }
        val preImages = historyHasImages(ancestorPrefix + origMsg, snapshot.attachments)
        if (!canSendTo(snapshot, preImages, confirmed)) return
        val providerId = checkNotNull(snapshot.providerId)
        _state.update { it.copy(sending = true, notice = "") }
        sendSession = snapshot.sessionKey
        sendJob = viewModelScope.launch {
            var assistant: MessageEntity? = null
            var failure: String? = null
            var status = "complete"
            val full = StringBuffer()
            val fullReasoning = StringBuffer()
            try {
                val (provider, key) = providerCredentials(db, providerId, keyFor)
                val allMessages = db.chat().messages(id)
                val allAttachments = db.chat().attachments(id)
                val target = allMessages.firstOrNull { it.id == messageId && it.role == "user" } ?: error("原问题已不存在")
                val targetAttachments = allAttachments.filter { it.messageId == target.id }
                require(trimmed.isNotEmpty() || targetAttachments.isNotEmpty()) { "问题内容不能为空" }
                val ancestorPath = target.parentId?.let { resolveBranchPath(allMessages, it) }.orEmpty()
                val ancestorAttachments = branchAttachments(ancestorPath, allAttachments)
                val now = System.currentTimeMillis()
                val newUser = MessageEntity(UUID.randomUUID().toString(), id, target.parentId, "user", trimmed, now, true)
                val clonedAttachments = targetAttachments.map { att ->
                    AttachmentEntity(UUID.randomUUID().toString(), newUser.id, id, att.name, att.mime, att.localPath, now)
                }
                val requestPath = ancestorPath + newUser
                val requestAttachments = ancestorAttachments + clonedAttachments
                val hasImages = historyHasImages(requestPath, requestAttachments)
                val currentModel = checkedTarget(snapshot, provider, hasImages, confirmed)
                val effort = effortFor(snapshot.model, snapshot.effort, currentModel, provider.baseUrl)
                val prompt = compilePrompts(db.prompts().all(), currentModel.displayName)
                val newReply = MessageEntity(UUID.randomUUID().toString(), id, newUser.id, "assistant", "", now + 1, true, "streaming", actualModelId = currentModel.remoteId)
                val history = requestHistoryForPath(prompt, requestPath, requestAttachments)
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
                streamReply(snapshot.sessionKey, provider, key, currentModel, effort, history, newReply, full, fullReasoning)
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
        val targetOnPath = snapshot.messages.firstOrNull { it.id == assistantMessageId && it.role == "assistant" } ?: return
        val userPrefix = snapshot.messages.takeWhile { it.id != targetOnPath.id }
        val preImages = historyHasImages(userPrefix, snapshot.attachments)
        if (!canSendTo(snapshot, preImages, confirmed)) return
        val providerId = checkNotNull(snapshot.providerId)
        _state.update { it.copy(sending = true, notice = "") }
        sendSession = snapshot.sessionKey
        sendJob = viewModelScope.launch {
            var assistant: MessageEntity? = null
            var failure: String? = null
            var status = "complete"
            val full = StringBuffer()
            val fullReasoning = StringBuffer()
            try {
                val (provider, key) = providerCredentials(db, providerId, keyFor)
                val allMessages = db.chat().messages(id)
                val allAttachments = db.chat().attachments(id)
                val target = allMessages.firstOrNull { it.id == assistantMessageId && it.role == "assistant" } ?: error("原回复已不存在")
                val userMsg = target.parentId?.let { pid -> allMessages.firstOrNull { it.id == pid && it.role == "user" } }
                    ?: error("找不到对应的提问消息")
                val userPath = resolveBranchPath(allMessages, userMsg.id)
                val pathAttachments = branchAttachments(userPath, allAttachments)
                val hasImages = historyHasImages(userPath, pathAttachments)
                val currentModel = checkedTarget(snapshot, provider, hasImages, confirmed)
                val effort = effortFor(snapshot.model, snapshot.effort, currentModel, provider.baseUrl)
                val prompt = compilePrompts(db.prompts().all(), currentModel.displayName)
                val history = requestHistoryForPath(prompt, userPath, pathAttachments)
                withContext(Dispatchers.IO) { validateRequest(history, pickedDir) }
                val now = System.currentTimeMillis()
                val newReply = MessageEntity(UUID.randomUUID().toString(), id, userMsg.id, "assistant", "", now, true, "streaming", actualModelId = currentModel.remoteId)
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
                streamReply(snapshot.sessionKey, provider, key, currentModel, effort, history, newReply, full, fullReasoning)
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
        if (snapshot.draft.isBlank() && snapshot.pending.isEmpty()) return
        val unready = snapshot.pending.firstOrNull { it.doc?.ready == false }
        if (unready != null) {
            notice(snapshot.sessionKey, unready.doc?.blockingReason.orEmpty().ifBlank { "附件 ${unready.name} 尚未完成范围或模式选择" })
            return
        }
        if (!canSendTo(snapshot, snapshot.hasImages, confirmed)) return
        val providerId = checkNotNull(snapshot.providerId)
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
                val (provider, key) = providerCredentials(db, providerId, keyFor)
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
                    historyHasImages(currentPath, currentAttachments)
                val currentModel = checkedTarget(snapshot, provider, actualImages, confirmed)
                val effort = effortFor(snapshot.model, snapshot.effort, currentModel, provider.baseUrl)
                val prompt = compilePrompts(db.prompts().all(), currentModel.displayName)
                val history = requestHistory(prompt, currentPath, userText, currentFiles, currentAttachments)
                withContext(Dispatchers.IO) { validateRequest(history, pickedDir) }
                val user = MessageEntity(UUID.randomUUID().toString(), id, currentPath.lastOrNull()?.id,
                    "user", userText, now, true)
                val reply = MessageEntity(UUID.randomUUID().toString(), id, user.id, "assistant", "", now + 1, true, "streaming", actualModelId = currentModel.remoteId)
                writes.withLock {
                    require(snapshot.sessionKey !in deletedSessions) { "对话已删除" }
                    val savedAttachments = mutableListOf<AttachmentEntity>()
                    val newPath = currentPath + user + reply
                    val savedTitle = db.withTransaction {
                        val existing = db.chat().conversation(id)
                        val title = (existing?.title ?: snapshot.conversationTitle).ifBlank {
                            firstSentenceTitle(snapshot.draft).ifBlank { currentFiles.first().name }
                        }
                        if (existing == null) {
                            val selection = _state.value.takeIf { it.sessionKey == snapshot.sessionKey } ?: snapshot
                            db.chat().upsertConversation(ConversationEntity(
                                id, title, selection.providerId, selection.model?.id,
                                now, now, selection.effort, currentLeafId = reply.id, tierId = selection.tierId,
                            ))
                        } else db.chat().recordTurn(id, title, now)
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
                        title
                    }
                    assistant = reply
                    userStored = true
                    val allAfter = allMessages + user + reply
                    updateSession(snapshot.sessionKey) {
                        it.copy(conversationId = id, conversationTitle = savedTitle,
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
                streamReply(snapshot.sessionKey, provider, key, currentModel, effort, history, reply, full, fullReasoning)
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

    private fun canSendTo(snapshot: ChatState, images: Boolean, confirmed: Boolean): Boolean {
        val routeError = routingIssue(snapshot.model, snapshot.effort, snapshot.tierId, snapshot.models, snapshot.providerUrl, images)
        val issue = routeError.ifEmpty {
            val vision = snapshot.targetFor(images)?.vision
            when {
                !images -> ""
                vision == "NO" -> "当前模型仅支持文字，不能发送图片，请选择支持识图的模型"
                !confirmed && vision == "UNKNOWN" -> "请先确认附件限制后发送"
                else -> ""
            }
        }
        if (issue.isNotEmpty()) notice(snapshot.sessionKey, issue)
        return issue.isEmpty()
    }

    private suspend fun checkedTarget(snapshot: ChatState, provider: ProviderEntity, images: Boolean, confirmed: Boolean): ModelEntity {
        val profile = db.models().get(checkNotNull(snapshot.model).id)
        require(profile == null || profile.providerId == provider.id) { "模型连接已更改，请重新发送" }
        val catalog = db.models().forProvider(provider.id)
        val issue = routingIssue(profile, snapshot.effort, snapshot.tierId, catalog, provider.baseUrl, images)
        val actual = profile?.resolveTarget(snapshot.tierId, catalog, images)
        if (issue.isNotEmpty() || actual == null || actual.remoteId != snapshot.targetFor(images)?.remoteId) {
            updateSession(snapshot.sessionKey) {
                if (it.model?.id == snapshot.model?.id && it.tierId == snapshot.tierId) it.copy(model = profile, models = catalog) else it
            }
            error(issue.ifEmpty { "模型绑定已更改，请确认后重新发送" })
        }
        if (images && actual.vision == "NO") error("当前模型仅支持文字，不能发送图片")
        if (images && actual.vision == "UNKNOWN" && !confirmed) error("看图能力已变化，请确认后重新发送")
        return actual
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
                    maxOutput = model.maxOutput,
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
            // Persistence is complete. A user action observing sending=false can start immediately.
            sendJob = null
            sendSession = null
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
        private fun routingIssue(model: ModelEntity?, effort: String, tierId: String?, catalog: List<ModelEntity>, baseUrl: String?, images: Boolean = false): String {
            if (model?.isProfile != true) return selectionIssue(model, effort, baseUrl)
            val target = model.resolveTarget(tierId, catalog, images)
                ?: return if (images && model.visionModelId != null) "识图模型已不可用，请在高级设置中重新选择" else "绑定的模型或档位已不可用，请重新选择"
            return selectionIssue(target, effortFor(model, effort, target, baseUrl), baseUrl)
        }

        internal fun selectionIssue(model: ModelEntity?, effort: String, baseUrl: String? = null): String = when {
            model == null -> "原模型不可用或尚未选择，请选择模型"
            model.removed -> "供应商已不再列出 ${model.displayName}，请重新选择模型"
            effort !in reasoningEfforts(model, baseUrl) -> "保存的思考强度 $effort 已不可用，请重新选择档位"
            else -> ""
        }

        internal fun includedHistory(path: List<MessageEntity>): List<MessageEntity> {
            val failed = path.filter { it.role == "assistant" && it.status in setOf("failed", "interrupted", "streaming") }
            val excluded = failed.flatMap { listOfNotNull(it.id, it.parentId) }.toSet()
            return path.filter { (it.text.isNotEmpty() || it.role == "user") && it.id !in excluded }
        }

        internal fun requestHistoryForPath(
            systemPrompt: String,
            path: List<MessageEntity>,
            attachments: List<AttachmentEntity> = emptyList(),
        ): List<ChatTurn> {
            return listOfNotNull(systemPrompt.takeIf { it.isNotEmpty() }?.let { ChatTurn("system", it) }) +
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

        internal fun requestHistory(systemPrompt: String, messages: List<MessageEntity>, text: String, files: List<PendingFile>, attachments: List<AttachmentEntity> = emptyList()): List<ChatTurn> {
            return requestHistoryForPath(systemPrompt, messages, attachments) +
                ChatTurn("user", text, files.flatMap { it.attachedImages() })
        }

        fun factory(app: ChatMeApp) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ChatViewModel(app) as T
        }
    }
}
