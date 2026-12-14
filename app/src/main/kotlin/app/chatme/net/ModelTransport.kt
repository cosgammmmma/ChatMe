package app.chatme.net

import app.chatme.data.ModelEntity
import app.chatme.data.Binding

internal fun interface ModelTransport {
    suspend fun stream(
        binding: Binding, model: ModelEntity, messages: List<ChatTurn>,
        effort: String, options: ChatOptions, onUsage: (ChatUsage) -> Unit,
        onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, admit: suspend (() -> Unit) -> Unit,
    ): String
}

internal class ProviderAdapter(private val api: Api) : ModelTransport {
    override suspend fun stream(
        binding: Binding, model: ModelEntity, messages: List<ChatTurn>,
        effort: String, options: ChatOptions, onUsage: (ChatUsage) -> Unit,
        onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, admit: suspend (() -> Unit) -> Unit,
    ): String {
        val provider = binding.provider
        require(provider.id == model.providerId) { "模型与服务不匹配" }
        return api.streamChat(provider.baseUrl, binding.key, model.remoteId, messages,
            effort.takeUnless { it == "default" }, onReasoningDelta, provider.kind, options, onUsage, admit, onDelta)
    }
}

internal fun ChatUsage?.includingRound(next: ChatUsage): ChatUsage {
    if (this == null) return next
    fun sum(a: Int?, b: Int?) = if (a == null || b == null) null else Math.addExact(a, b)
    return ChatUsage(sum(promptTokens, next.promptTokens), sum(completionTokens, next.completionTokens))
}
