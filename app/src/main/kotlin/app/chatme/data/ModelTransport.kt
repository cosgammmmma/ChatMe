package app.chatme.data

import app.chatme.net.Api
import app.chatme.net.ChatOptions
import app.chatme.net.ChatTurn
import app.chatme.net.ChatUsage

internal interface ModelTransport {
    suspend fun bind(id: String, ticket: Long): Binding
    suspend fun checkCurrent(binding: Binding, model: ModelEntity)
    suspend fun stream(
        binding: Binding, model: ModelEntity, messages: List<ChatTurn>,
        effort: String, options: ChatOptions, onUsage: (ChatUsage) -> Unit,
        onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, beforeSend: () -> Unit,
    ): String
}

internal class ProviderAdapter(private val db: AppDb, private val api: Api, private val keyFor: (String) -> String?) : ModelTransport {
    override suspend fun bind(id: String, ticket: Long) = providerBinding(db, id, ticket, keyFor)
    override suspend fun checkCurrent(binding: Binding, model: ModelEntity) = binding.admit(db, model) { Unit }
    override suspend fun stream(
        binding: Binding, model: ModelEntity, messages: List<ChatTurn>,
        effort: String, options: ChatOptions, onUsage: (ChatUsage) -> Unit,
        onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, beforeSend: () -> Unit,
    ): String {
        val provider = binding.provider
        require(provider.id == model.providerId) { "模型与服务不匹配" }
        return api.streamChat(provider.baseUrl, { enqueue ->
            binding.admit(db, model) {
                val key = provider.credential(keyFor)
                beforeSend()
                enqueue(key)
            }
        }, model.remoteId, messages, effort.takeUnless { it == "default" }, onReasoningDelta, provider.kind, options, onUsage, onDelta)
    }
}

internal fun ChatUsage?.includingRound(next: ChatUsage): ChatUsage {
    if (this == null) return next
    fun sum(a: Int?, b: Int?) = if (a == null || b == null) null else Math.addExact(a, b)
    return ChatUsage(sum(promptTokens, next.promptTokens), sum(completionTokens, next.completionTokens))
}
