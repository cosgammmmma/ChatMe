package app.chatme.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import app.chatme.ChatMeApp
import app.chatme.data.AppDb
import app.chatme.data.ConversationEntity
import app.chatme.data.MessageEntity
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.AttachmentEntity
import app.chatme.data.refreshProviders
import app.chatme.data.providerCredentials
import app.chatme.net.Api
import app.chatme.net.ChatTurn
import app.chatme.net.ChatImage
import android.content.Context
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
)

class ChatViewModel internal constructor(
    private val db: AppDb,
    private val api: Api,
    private val keyFor: (String) -> String?,
    refresh: suspend () -> String,
    private val pickedDir: File,
    prepare: suspend () -> String,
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
                _state.update { it.copy(providers = rows) }
            }
        }
        viewModelScope.launch {
            db.models().observeAll().collect { models ->
                _state.update { state ->
                    val selected = state.model?.let { old -> models.firstOrNull { it.id == old.id } }
                    state.copy(model = selected, models = models.filter { it.providerId == state.providerId },
                        notice = if (state.model != selected) selectionIssue(selected, state.effort) else state.notice)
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
                    selection.providerId, selection.model?.id, now, now, selection.effort))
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
                model = it.model, models = it.models, effort = it.effort,
                conversationTitle = name, loading = name.isNotEmpty(),
                recovering = it.recovering,
                importing = it.importing,
                notice = if (it.model != null) selectionIssue(it.model, it.effort) else "",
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
                    val messages = db.chat().messages(id).filter { it.active }
                    val provider = conversation.providerId?.let { db.providers().get(it) }
                    val models = conversation.providerId?.let { db.models().forProvider(it) }.orEmpty()
                    val model = models.firstOrNull { it.id == conversation.modelId }
                    val attachments = db.chat().attachments(id)
                    var attachmentError = ""
                    val files = withContext(Dispatchers.IO) {
                        attachments.filter { it.messageId == null }.map { attachment ->
                            val file = PendingFile(attachment.name, attachment.mime, attachment.localPath)
                            try { inspectPicked(file)
                            } catch (e: Exception) {
                                attachmentError = "草稿附件不可读，请移除后重选：${e.message}"
                                file
                            }
                        }
                    }
                    val restored = inputs[id] ?: Input(conversation.draftText, files)
                    updateSession(id) {
                        it.copy(
                            conversationTitle = conversation.title, messages = messages,
                            providerId = conversation.providerId, providerName = provider?.name.orEmpty(),
                            model = model, models = models, effort = conversation.effort,
                            loading = false, notice = selectionIssue(model, conversation.effort),
                            draft = restored.text, pending = restored.files, attachments = attachments.filter { it.messageId != null },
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
                    val effort = if (snapshot.model == null) gearsOf(model).first() else snapshot.effort
                    val conversationId = snapshot.conversationId ?: _state.value
                        .takeIf { it.sessionKey == session }?.conversationId
                    if (db.chat().conversation(conversationId ?: session) != null) {
                        db.chat().updateSelection(conversationId ?: session, provider.id, model.id, effort, System.currentTimeMillis())
                    }
                    updateSession(session) {
                        it.copy(providerId = provider.id, providerName = provider.name, model = model,
                            models = models, effort = effort, notice = selectionIssue(model, effort))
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

    fun cycleEffort() {
        val snapshot = _state.value
        if (snapshot.loading || snapshot.model == null) return
        val session = snapshot.sessionKey
        viewModelScope.launch {
            try {
                writes.withLock {
                    val active = _state.value.takeIf { it.sessionKey == session }
                    val id = snapshot.conversationId ?: active?.conversationId ?: snapshot.sessionKey.takeIf { db.chat().conversation(it) != null }
                    val saved = id?.let { db.chat().conversation(it) }
                    val model = saved?.modelId?.let { db.models().get(it) } ?: active?.model ?: snapshot.model
                    val effort = saved?.effort ?: active?.effort ?: snapshot.effort
                    val gears = gearsOf(model)
                    val next = gears[(gears.indexOf(effort) + 1).mod(gears.size)]
                    id?.let {
                        db.chat().updateSelection(it, model.providerId, model.id, next, System.currentTimeMillis())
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
                    inspectPicked(file)
                }
                require(session !in deletedSessions) { "原对话已删除或已放弃" }
                withContext(NonCancellable) {
                    val currentInput = if (_state.value.sessionKey == session) Input(_state.value.draft, _state.value.pending)
                        else inputs[session] ?: Input("", emptyList())
                    saveInput(session, _state.value, currentInput.copy(files = currentInput.files + inspected))
                    if (_state.value.sessionKey == session) {
                        updateSession(session) { it.copy(pending = it.pending + inspected) }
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

    fun removeAttachment(path: String) {
        val session = _state.value.sessionKey
        if (_state.value.sending || _state.value.loading || _state.value.recovering) return
        viewModelScope.launch {
            try {
                writes.withLock {
                    db.chat().deleteDraftAttachment(path)
                    // A restored failed draft may also reference a saved message attachment.
                    if (db.chat().allAttachments().none { it.localPath == path }) {
                        withContext(Dispatchers.IO) { deletePickedFile(pickedDir, path) }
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
                    inputs.remove(session)
                    val files = db.chat().attachments(session)
                    db.chat().deleteAttachments(session)
                    withContext(Dispatchers.IO) { files.distinctBy { it.localPath }.forEach { deletePickedFile(pickedDir, it.localPath) } }
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { _state.update { it.copy(notice = "清理未发送附件失败：${e.message}") } }
        }
    }

    fun notice(session: String, message: String) {
        updateSession(session) { it.copy(notice = message) }
    }

    fun deleteChat(id: String) {
        deletedSessions.add(id)
        val activeSend = sendJob.takeIf { sendSession == id }
        activeSend?.cancel()
        if (_state.value.sessionKey == id) newChat()
        viewModelScope.launch {
            try {
                activeSend?.join()
                writes.withLock {
                    val files = db.chat().attachments(id)
                    db.withTransaction {
                        db.chat().deleteAttachments(id)
                        db.chat().deleteMessages(id)
                        db.chat().deleteConversation(id)
                    }
                    inputs.remove(id)
                    val retained = db.chat().allAttachments().map { it.localPath }.toSet()
                    withContext(Dispatchers.IO) { files.distinctBy { it.localPath }.filter { it.localPath !in retained }.forEach { deletePickedFile(pickedDir, it.localPath) } }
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

    fun send(confirmed: Boolean = false) {
        val snapshot = _state.value
        if (snapshot.recovering || snapshot.importing || snapshot.loading || snapshot.sending || sendJob?.isCompleted == false) return
        val model = snapshot.model
        val issue = selectionIssue(model, snapshot.effort)
        if (issue.isNotEmpty()) {
            notice(snapshot.sessionKey, issue)
            return
        }
        checkNotNull(model)
        val providerId = checkNotNull(snapshot.providerId)
        if (snapshot.draft.isBlank() && snapshot.pending.isEmpty()) return
        val images = snapshot.pending.any { it.mime.startsWith("image/") } || snapshot.attachments.any { it.mime.startsWith("image/") && it.messageId in includedHistory(snapshot.messages).map { m -> m.id } }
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
            try {
                val currentFiles = withContext(Dispatchers.IO) {
                    validateFiles(snapshot.pending)
                    snapshot.pending.map { inspectPicked(it) }
                }
                val (provider, key) = providerCredentials(db, providerId, keyFor)
                val currentModel = db.models().get(model.id)
                val currentIssue = selectionIssue(currentModel, snapshot.effort)
                if (currentIssue.isNotEmpty()) {
                    updateSession(snapshot.sessionKey) { it.copy(model = currentModel) }
                    error(currentIssue)
                }
                checkNotNull(currentModel)
                if (images && currentModel.vision == "NO") error("当前模型仅支持文字，不能发送图片")
                if (images && currentModel.vision == "UNKNOWN" && !confirmed) error("看图能力已变化，请确认后重新发送")
                val now = System.currentTimeMillis()
                val id = snapshot.conversationId ?: snapshot.sessionKey
                val userText = snapshot.draft.trim() + currentFiles.joinToString("") {
                    if (it.mime.startsWith("image/")) "\n图片：${it.name}" else it.requestText()
                }
                val attachments = db.chat().attachments(id)
                val history = requestHistory(model, snapshot.messages, userText, currentFiles, attachments)
                withContext(Dispatchers.IO) { validateRequest(history, pickedDir) }
                val user = MessageEntity(UUID.randomUUID().toString(), id, snapshot.messages.lastOrNull()?.id,
                    "user", userText, now, true)
                val reply = MessageEntity(UUID.randomUUID().toString(), id, user.id, "assistant", "", now + 1, true, "streaming")
                writes.withLock {
                    require(snapshot.sessionKey !in deletedSessions) { "对话已删除" }
                    val savedAttachments = mutableListOf<AttachmentEntity>()
                    db.withTransaction {
                        if (db.chat().conversation(id) == null) {
                            val selection = _state.value.takeIf { it.sessionKey == snapshot.sessionKey } ?: snapshot
                            db.chat().upsertConversation(ConversationEntity(
                                id, snapshot.conversationTitle.ifBlank { snapshot.draft.trim().take(24).ifBlank { snapshot.pending.first().name.take(24) } }, selection.providerId, selection.model?.id,
                                now, now, selection.effort,
                            ))
                        } else db.chat().touch(id, now)
                        db.chat().upsertMessage(user)
                        db.chat().upsertMessage(reply)
                        db.chat().consumeDraft(id, snapshot.draft)
                        snapshot.pending.forEach { file ->
                            // Retrying a failed draft gets its own record; the old failed turn stays visible.
                            val attachment = AttachmentEntity(UUID.randomUUID().toString(), user.id, id, file.name, file.mime, file.path, now)
                            db.chat().upsertAttachment(attachment)
                            savedAttachments.add(attachment)
                            db.chat().deleteDraftAttachment(file.path)
                        }
                    }
                    assistant = reply
                    userStored = true
                    updateSession(snapshot.sessionKey) {
                        it.copy(conversationId = id, conversationTitle = it.conversationTitle.ifBlank { snapshot.draft.trim().take(24).ifBlank { snapshot.pending.first().name.take(24) } },
                            messages = snapshot.messages + user + reply,
                            draft = if (it.draft == snapshot.draft) "" else it.draft,
                            pending = it.pending.filterNot { file -> file in snapshot.pending }, attachments = it.attachments + savedAttachments)
                    }
                    if (_state.value.sessionKey != snapshot.sessionKey) {
                        val input = inputs[snapshot.sessionKey] ?: Input("", emptyList())
                        inputs[snapshot.sessionKey] = Input(if (input.text == snapshot.draft) "" else input.text,
                            input.files.filterNot { it in snapshot.pending })
                    }
                    saveInput(snapshot.sessionKey, snapshot)
                }
                coroutineScope {
                    val checkpoint = launch {
                        while (true) {
                            delay(1000)
                            db.chat().checkpoint(reply.id, full.toString())
                        }
                    }
                    try {
                        api.streamChat(provider.baseUrl, key, model.remoteId, history,
                            snapshot.effort.takeIf { it != "default" }) { piece ->
                            full.append(piece)
                            updateSession(snapshot.sessionKey) { state ->
                                state.copy(messages = state.messages.map { if (it.id == reply.id) it.copy(text = full.toString()) else it })
                            }
                        }
                    } finally { checkpoint.cancelAndJoin() }
                }
            } catch (e: CancellationException) {
                status = "stopped"
                throw e
            } catch (e: Exception) {
                status = "failed"
                failure = "请求失败：${e.message}"
            } finally {
                withContext(NonCancellable) {
                    try {
                        assistant?.let { db.chat().upsertMessage(it.copy(text = full.toString(), status = status)) }
                    } catch (e: Exception) {
                        failure = "保存回复失败：${e.message}"
                    }
                    val error = failure
                    if (error != null && userStored) restoreInput(snapshot)
                    try {
                        writes.withLock { saveInput(snapshot.sessionKey, snapshot) }
                    } catch (e: Exception) { failure = "草稿保存失败：${e.message}" }
                    updateSession(snapshot.sessionKey) {
                        it.copy(sending = false, notice = failure ?: it.notice,
                            messages = it.messages.map { message -> if (message.id == assistant?.id) message.copy(text = full.toString(), status = status) else message })
                    }
                }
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
        fun gearsOf(model: ModelEntity?): List<String> {
            val listed = model?.efforts?.split(",")?.filter { it.isNotBlank() }.orEmpty()
            if (listed.isNotEmpty()) return listed
            if (model?.remoteId in listOf("deepseek-flash", "deepseek-v4-pro")) return listOf("none", "low", "high", "max")
            return listOf("default")
        }

        internal fun selectionIssue(model: ModelEntity?, effort: String): String = when {
            model == null -> "原模型不可用或尚未选择，请选择模型"
            model.removed -> "供应商已不再列出 ${model.displayName}，请重新选择模型"
            effort !in gearsOf(model) -> "保存的档位 $effort 已不可用，请重新选择档位"
            else -> ""
        }

        internal fun includedHistory(messages: List<MessageEntity>): List<MessageEntity> {
            val failed = messages.filter { it.role == "assistant" && it.status in setOf("failed", "interrupted", "streaming") }
            val excluded = failed.flatMap { listOfNotNull(it.id, it.parentId) }.toSet()
            return messages.filter { it.active && (it.text.isNotEmpty() || it.role == "user") && it.id !in excluded }
        }

        internal fun requestHistory(model: ModelEntity, messages: List<MessageEntity>, text: String, files: List<PendingFile>, attachments: List<AttachmentEntity> = emptyList()): List<ChatTurn> {
            return listOf(ChatTurn("system", "你是 meme，当前模型是 ${model.displayName}。")) +
                includedHistory(messages).map { message -> ChatTurn(message.role, message.text,
                    attachments.filter { it.messageId == message.id && it.mime.startsWith("image/") }.map { ChatImage(it.localPath, it.mime) }) } +
                ChatTurn("user", text, files.filter { it.mime.startsWith("image/") }.map { ChatImage(it.path, it.mime) })
        }

        fun factory(app: ChatMeApp) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ChatViewModel(app) as T
        }
    }
}
