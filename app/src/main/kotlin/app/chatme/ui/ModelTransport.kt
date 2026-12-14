package app.chatme.ui

import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.net.Api
import app.chatme.net.ChatOptions
import app.chatme.net.ChatTurn
import app.chatme.net.ChatUsage
import app.chatme.net.ToolRound
import app.chatme.net.toolTokens

internal fun ChatPlan.roundBudget(kind: String, rounds: List<ToolRound>): Int? {
    if (!calculator || model.contextWindow == null) return params.maxTokens
    return ContextBuilder.outputBudget(model, turns, params.maxTokens, toolTokens(kind, rounds))
}

internal fun interface ModelTransport {
    suspend fun stream(
        provider: ProviderEntity, key: String, model: ModelEntity, messages: List<ChatTurn>,
        effort: String, options: ChatOptions, onUsage: (ChatUsage) -> Unit,
        onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, admit: suspend (() -> Unit) -> Unit,
    ): String
}

internal class ProviderAdapter(private val api: Api) : ModelTransport {
    override suspend fun stream(
        provider: ProviderEntity, key: String, model: ModelEntity, messages: List<ChatTurn>,
        effort: String, options: ChatOptions, onUsage: (ChatUsage) -> Unit,
        onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, admit: suspend (() -> Unit) -> Unit,
    ): String {
        require(provider.id == model.providerId) { "模型与服务不匹配" }
        return api.streamChat(provider.baseUrl, key, model.remoteId, messages,
            effort.takeUnless { it == "default" }, onReasoningDelta, provider.kind, options, onUsage, admit, onDelta)
    }
}

internal fun ChatUsage?.includingRound(next: ChatUsage): ChatUsage {
    if (this == null) return next
    fun sum(a: Int?, b: Int?) = if (a == null || b == null) null else Math.addExact(a, b)
    return ChatUsage(sum(promptTokens, next.promptTokens), sum(completionTokens, next.completionTokens))
}
