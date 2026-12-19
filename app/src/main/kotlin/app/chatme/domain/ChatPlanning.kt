package app.chatme.domain

import app.chatme.core.DefaultModelResolver
import app.chatme.core.ModelResolution
import app.chatme.core.ModelResolver
import app.chatme.core.ModelTarget
import app.chatme.data.DEFAULT_SYSTEM_TEXT
import app.chatme.data.MODEL_NAME_TOKEN
import app.chatme.data.MessageEntity
import app.chatme.data.ModelEntity
import app.chatme.data.PromptEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteModeEntity
import app.chatme.data.compilePrompts
import app.chatme.data.gearsOf as dataGearsOf

/** Default assistant system prompt text with model display name substituted. */
internal fun defaultSystemPromptFor(model: ModelEntity): String =
    DEFAULT_SYSTEM_TEXT.replace(MODEL_NAME_TOKEN, model.displayName)

internal fun selectionIssue(model: ModelEntity?, effort: String): String = when {
    model == null -> "原模型不可用或尚未选择，请选择模型"
    model.removed -> "供应商已不再列出 ${model.displayName}，请重新选择模型"
    effort !in dataGearsOf(model) -> "保存的档位 $effort 已不可用，请重新选择档位"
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

/**
 * Optional routing adapter implementing [ModelResolver].
 * Keeps route_modes / route_cases lookups isolated behind the resolver seam.
 */
internal class RouteModelResolver(
    private val routeModeId: String?,
    private val routeCaseId: String?,
    private val modes: List<RouteModeEntity>,
    private val cases: List<RouteCaseEntity>,
    private val providers: List<ProviderEntity>,
    private val models: List<ModelEntity>,
) : ModelResolver {
    override fun resolve(target: ModelTarget): ModelResolution {
        if (routeModeId == null) return DefaultModelResolver.resolve(target)
        val mode = modes.firstOrNull { it.id == routeModeId }
        val routeCase = routeCaseId?.let { cid ->
            cases.firstOrNull { it.modeId == routeModeId && it.id == cid }
        }
        val provider = routeCase?.let { rc -> providers.firstOrNull { it.id == rc.providerId } }
        val model = routeCase?.let { rc -> models.firstOrNull { it.id == rc.modelId } }
        val effort = routeCase?.effort ?: target.effort
        val issue = resolveSelectionIssue(routeModeId, routeCaseId, mode, routeCase, provider, model, effort)
        val resolvedTarget = ModelTarget(
            providerId = routeCase?.providerId,
            modelId = routeCase?.modelId,
            effort = effort,
        )
        val label = if (model != null && routeCase != null) "${model.displayName} · ${routeCase.caseName}" else null
        return ModelResolution(resolvedTarget, label = label, issue = issue)
    }
}

internal fun resolveSystemPrompt(
    model: ModelEntity,
    conversationPrompt: String,
    globalPrompt: String,
    prompts: List<PromptEntity> = emptyList(),
): String {
    val conv = conversationPrompt.trim()
    if (conv.isNotEmpty()) return conv.replace(MODEL_NAME_TOKEN, model.displayName)
    val global = globalPrompt.trim()
    if (global.isNotEmpty()) return global.replace(MODEL_NAME_TOKEN, model.displayName)
    if (prompts.isNotEmpty()) return compilePrompts(prompts, model.displayName)
    return defaultSystemPromptFor(model)
}

internal fun includedHistory(path: List<MessageEntity>): List<MessageEntity> {
    val failed = path.filter {
        it.role == "assistant" && (
            it.status in setOf("failed", "interrupted", "streaming") ||
                (it.status == "stopped" && it.text.isEmpty())
            )
    }
    val excluded = failed.flatMap { listOfNotNull(it.id, it.parentId) }.toSet()
    return path.filter { (it.text.isNotEmpty() || it.role == "user") && it.id !in excluded }
}

internal fun trimHistoryForContext(included: List<MessageEntity>, maxMessages: Int?): List<MessageEntity> {
    if (maxMessages == null || maxMessages <= 0) return included
    if (included.size <= maxMessages) return included
    val sliced = included.takeLast(maxMessages)
    // Drop leading assistant messages so protocols requiring a user-first turn (Anthropic/Gemini) stay valid.
    return sliced.dropWhile { it.role != "user" }
}

internal fun includedHistoryIdsForContext(
    path: List<MessageEntity>,
    maxContextMessages: Int?,
    reserveForNewUser: Boolean = false,
): Set<String> {
    val limit = if (reserveForNewUser) maxContextMessages?.let { (it - 1).coerceAtLeast(0) } else maxContextMessages
    if (limit == 0) return emptySet()
    return trimHistoryForContext(includedHistory(path), limit).map { it.id }.toSet()
}
