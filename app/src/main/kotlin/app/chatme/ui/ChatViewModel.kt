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
import app.chatme.data.refreshProviders
import app.chatme.net.Api
import app.chatme.net.ChatTurn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
)

class ChatViewModel internal constructor(
    private val db: AppDb,
    private val api: Api,
    private val keyFor: (String) -> String?,
    refresh: suspend () -> String,
) : ViewModel() {
    constructor(app: ChatMeApp) : this(app.db, app.api, app.keys::get, {
        refreshProviders(app.db, app.keys, app.api).filter { !it.ok }
            .joinToString("；") { "${it.providerName}：${it.detail}" }
    })

    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state
    private var sendJob: Job? = null
    private var sendSession: String? = null
    private var loadJob: Job? = null
    private val writes = Mutex()
    private data class Input(val text: String, val files: List<PendingFile>)
    // shortcut: drafts survive conversation switches only; persist them when process-restart recovery is added.
    private val inputs = mutableMapOf<String, Input>()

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
            val notice = refresh()
            if (notice.isNotEmpty()) _state.update { it.copy(notice = notice) }
        }
    }

    private fun rememberInput() {
        val state = _state.value
        inputs[state.sessionKey] = Input(state.draft, state.pending)
    }

    fun newChat(title: String = "") {
        val name = title.trim()
        rememberInput()
        loadJob?.cancel()
        stop()
        _state.update {
            ChatState(
                conversations = it.conversations, providers = it.providers,
                providerId = it.providerId, providerName = it.providerName,
                model = it.model, models = it.models, effort = it.effort,
                conversationTitle = name, loading = name.isNotEmpty(),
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
        loadJob?.cancel()
        stop()
        val input = inputs[id] ?: Input("", emptyList())
        _state.update {
            ChatState(
                conversations = it.conversations, providers = it.providers,
                conversationId = id, sessionKey = id, loading = true,
                draft = input.text, pending = input.files,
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
                    updateSession(id) {
                        it.copy(
                            conversationTitle = conversation.title, messages = messages,
                            providerId = conversation.providerId, providerName = provider?.name.orEmpty(),
                            model = model, models = models, effort = conversation.effort,
                            loading = false, notice = selectionIssue(model, conversation.effort),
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
                    if (conversationId != null) {
                        db.chat().updateSelection(conversationId, provider.id, model.id, effort, System.currentTimeMillis())
                    }
                    updateSession(session) {
                        it.copy(providerId = provider.id, providerName = provider.name, model = model,
                            models = models, effort = effort, notice = selectionIssue(model, effort))
                    }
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
                    val id = snapshot.conversationId ?: active?.conversationId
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
        _state.update { it.copy(draft = text) }
    }

    fun attach(session: String, file: PendingFile) {
        if (_state.value.sessionKey == session) {
            _state.update { it.copy(pending = it.pending + file) }
        } else {
            val input = inputs[session] ?: Input("", emptyList())
            inputs[session] = input.copy(files = input.files + file)
        }
    }

    fun notice(session: String, message: String) {
        updateSession(session) { it.copy(notice = message) }
    }

    fun deleteChat(id: String) {
        val activeSend = sendJob.takeIf { sendSession == id }
        activeSend?.cancel()
        if (_state.value.conversationId == id) newChat()
        viewModelScope.launch {
            try {
                activeSend?.join()
                writes.withLock {
                    db.withTransaction {
                        db.chat().deleteMessages(id)
                        db.chat().deleteConversation(id)
                    }
                    inputs.remove(id)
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

    fun send() {
        val snapshot = _state.value
        if (snapshot.loading || snapshot.sending || sendJob?.isCompleted == false) return
        val model = snapshot.model
        val issue = selectionIssue(model, snapshot.effort)
        if (issue.isNotEmpty()) {
            notice(snapshot.sessionKey, issue)
            return
        }
        checkNotNull(model)
        val providerId = checkNotNull(snapshot.providerId)
        if (snapshot.draft.isBlank()) return
        _state.update { it.copy(sending = true, notice = "") }
        sendSession = snapshot.sessionKey
        sendJob = viewModelScope.launch {
            var assistant: MessageEntity? = null
            var userStored = false
            var failure: String? = null
            val full = StringBuffer()
            try {
                val key = withContext(Dispatchers.IO) { keyFor(providerId) }
                    ?: error("这个服务还没有密钥")
                val provider = db.providers().get(providerId) ?: error("供应商已不存在")
                val currentModel = db.models().get(model.id)
                val currentIssue = selectionIssue(currentModel, snapshot.effort)
                if (currentIssue.isNotEmpty()) {
                    updateSession(snapshot.sessionKey) { it.copy(model = currentModel) }
                    error(currentIssue)
                }
                val now = System.currentTimeMillis()
                val id = snapshot.conversationId ?: snapshot.sessionKey
                val userText = snapshot.draft.trim() + snapshot.pending.joinToString("") { "\n附件：${it.name}" }
                val user = MessageEntity(UUID.randomUUID().toString(), id, snapshot.messages.lastOrNull()?.id,
                    "user", userText, now, true)
                val reply = MessageEntity(UUID.randomUUID().toString(), id, user.id, "assistant", "", now + 1, true)
                writes.withLock {
                    db.withTransaction {
                        if (snapshot.conversationId == null) {
                            val selection = _state.value.takeIf { it.sessionKey == snapshot.sessionKey } ?: snapshot
                            db.chat().upsertConversation(ConversationEntity(
                                id, snapshot.conversationTitle.ifBlank { snapshot.draft.trim().take(24) }, selection.providerId, selection.model?.id,
                                now, now, selection.effort,
                            ))
                        } else db.chat().touch(id, now)
                        db.chat().upsertMessage(user)
                        db.chat().upsertMessage(reply)
                    }
                    assistant = reply
                    userStored = true
                    updateSession(snapshot.sessionKey) {
                        it.copy(conversationId = id, conversationTitle = it.conversationTitle.ifBlank { snapshot.draft.trim().take(24) },
                            messages = snapshot.messages + user + reply,
                            draft = if (it.draft == snapshot.draft) "" else it.draft,
                            pending = it.pending.filterNot { file -> file in snapshot.pending })
                    }
                }
                val history = requestHistory(model, snapshot.messages, userText, snapshot.pending)
                api.streamChat(provider.baseUrl, key, model.remoteId, history,
                    snapshot.effort.takeIf { it != "default" }) { piece ->
                    full.append(piece)
                    updateSession(snapshot.sessionKey) { state ->
                        state.copy(messages = state.messages.map { if (it.id == reply.id) it.copy(text = full.toString()) else it })
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = "请求失败：${e.message}"
            } finally {
                withContext(NonCancellable) {
                    try {
                        // shortcut: flush on completion/stop/failure; checkpoint chunks when crash recovery is added.
                        assistant?.let { db.chat().upsertMessage(it.copy(text = full.toString())) }
                    } catch (e: Exception) {
                        failure = "保存回复失败：${e.message}"
                    }
                    val error = failure
                    if (error != null && userStored) restoreInput(snapshot)
                    updateSession(snapshot.sessionKey) {
                        it.copy(sending = false, notice = error ?: it.notice)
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

        internal fun requestHistory(model: ModelEntity, messages: List<MessageEntity>, text: String, files: List<PendingFile>) =
            listOf(ChatTurn("system", "你是 meme，当前模型是 ${model.displayName}。")) +
                messages.filter { it.text.isNotEmpty() }.map { ChatTurn(it.role, it.text) } +
                ChatTurn("user", text, files.filter { it.mime.startsWith("image/") }.map { it.path })

        fun factory(app: ChatMeApp) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ChatViewModel(app) as T
        }
    }
}
