package app.chatme.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.chatme.ChatMeApp
import app.chatme.data.ConversationEntity
import app.chatme.data.MessageEntity
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.refreshProviders
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class ChatState(
    val conversations: List<ConversationEntity> = emptyList(),
    val messages: List<MessageEntity> = emptyList(),
    val conversationId: String? = null,
    val conversationTitle: String = "",
    val providers: List<ProviderEntity> = emptyList(),
    val models: List<ModelEntity> = emptyList(),
    val providerId: String? = null,
    val model: ModelEntity? = null,
    val effort: String = "default",
    val sending: Boolean = false,
    val notice: String = "",
    val pending: List<String> = emptyList(),
)

class ChatViewModel(private val app: ChatMeApp) : ViewModel() {
    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state
    private var sendJob: Job? = null

    init {
        viewModelScope.launch {
            app.db.chat().observeConversations().collect { rows ->
                _state.update { it.copy(conversations = rows) }
            }
        }
        viewModelScope.launch {
            app.db.providers().observe().collect { rows ->
                _state.update { it.copy(providers = rows) }
            }
        }
        viewModelScope.launch {
            val results = refreshProviders(app.db, app.keys, app.api)
            val failed = results.filter { !it.ok }
            if (failed.isNotEmpty()) {
                _state.update { it.copy(notice = failed.joinToString("；") { "${it.providerName}：${it.detail}" }) }
            }
        }
    }

    fun newChat() {
        _state.update { it.copy(conversationId = null, conversationTitle = "", messages = emptyList()) }
    }

    fun open(id: String) {
        viewModelScope.launch {
            val conversation = app.db.chat().conversation(id) ?: return@launch
            val messages = app.db.chat().messages(id).filter { it.active }
            val models = conversation.providerId?.let { app.db.models().forProvider(it) }.orEmpty()
            _state.update {
                it.copy(
                    conversationId = id,
                    conversationTitle = conversation.title,
                    messages = messages,
                    providerId = conversation.providerId,
                    model = models.firstOrNull { model -> model.id == conversation.modelId },
                    models = models,
                )
            }
        }
    }

    fun pickModel(provider: ProviderEntity, model: ModelEntity) {
        viewModelScope.launch {
            val models = app.db.models().forProvider(provider.id)
            val gears = gearsOf(model)
            _state.update {
                it.copy(providerId = provider.id, model = model, models = models, effort = gears.first())
            }
        }
    }

    fun cycleEffort() {
        val gears = gearsOf(_state.value.model)
        val next = gears[(gears.indexOf(_state.value.effort) + 1).mod(gears.size)]
        _state.update { it.copy(effort = next) }
    }

    fun attach(name: String) {
        _state.update { it.copy(pending = it.pending + name) }
    }

    fun deleteChat(id: String) {
        viewModelScope.launch {
            app.db.chat().deleteMessages(id)
            app.db.chat().deleteConversation(id)
            if (_state.value.conversationId == id) newChat()
        }
    }

    fun stop() {
        sendJob?.cancel()
        _state.update { it.copy(sending = false) }
    }

    fun send(text: String) {
        val draft = text.trim()
        val model = _state.value.model
        val providerId = _state.value.providerId
        if (draft.isEmpty() || model == null || providerId == null) {
            _state.update { it.copy(notice = if (model == null) "先在设置里添加服务并选择模型" else it.notice) }
            return
        }
        val key = app.keys.get(providerId) ?: run {
            _state.update { it.copy(notice = "这个服务还没有密钥") }
            return
        }
        val provider = _state.value.providers.firstOrNull { it.id == providerId } ?: return
        sendJob = viewModelScope.launch {
            val now = System.currentTimeMillis()
            val conversationId = _state.value.conversationId ?: UUID.randomUUID().toString().also { id ->
                val title = draft.take(24)
                app.db.chat().upsertConversation(
                    ConversationEntity(id, title, providerId, model.id, now, now),
                )
                _state.update { it.copy(conversationId = id, conversationTitle = title) }
            }
            val parent = _state.value.messages.lastOrNull()?.id
            val attached = _state.value.pending
            val userText = if (attached.isEmpty()) draft else draft + "\n" + attached.joinToString("\n") { "附件：$it" }
            val user = MessageEntity(UUID.randomUUID().toString(), conversationId, parent, "user", userText, now, true)
            val assistant = MessageEntity(UUID.randomUUID().toString(), conversationId, user.id, "assistant", "", now + 1, true)
            app.db.chat().upsertMessage(user)
            app.db.chat().upsertMessage(assistant)
            _state.update { it.copy(messages = it.messages + user + assistant, sending = true, notice = "") }
            _state.update { it.copy(pending = emptyList()) }
            val history = listOf("system" to "你是 meme，当前模型是 ${model.displayName}。") +
                _state.value.messages.dropLast(1).map { it.role to it.text } + ("user" to userText)
            val effort = _state.value.effort.takeIf { it != "default" }
            try {
                val full = app.api.streamChat(provider.baseUrl, key, model.remoteId, history, effort) { piece ->
                    _state.update { state ->
                        state.copy(
                            messages = state.messages.map { row ->
                                if (row.id == assistant.id) row.copy(text = row.text + piece) else row
                            },
                        )
                    }
                }
                app.db.chat().upsertMessage(assistant.copy(text = full))
            } catch (e: Exception) {
                val failed = assistant.copy(text = "请求失败：${e.message ?: "未知错误"}")
                app.db.chat().upsertMessage(failed)
                _state.update { state ->
                    state.copy(messages = state.messages.map { if (it.id == assistant.id) failed else it })
                }
            } finally {
                _state.update { it.copy(sending = false) }
            }
        }
    }

    companion object {
        /** API-listed efforts, else DeepSeek's public set, else a single default. */
        fun gearsOf(model: ModelEntity?): List<String> {
            val listed = model?.efforts?.split(",")?.filter { it.isNotBlank() }.orEmpty()
            if (listed.isNotEmpty()) return listed
            val id = model?.remoteId.orEmpty()
            if (id == "deepseek-flash" || id == "deepseek-v4-pro") return listOf("none", "low", "high", "max")
            return listOf("default")
        }

        fun factory(app: ChatMeApp) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ChatViewModel(app) as T
        }
    }
}
