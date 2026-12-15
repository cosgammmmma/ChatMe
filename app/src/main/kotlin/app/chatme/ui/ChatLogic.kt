package app.chatme.ui

import app.chatme.data.AttachmentEntity
import app.chatme.data.BranchInfo
import app.chatme.data.ConversationEntity
import app.chatme.data.ChatDefaults
import app.chatme.data.ChatParameters
import app.chatme.data.MODEL_NAME_TOKEN
import app.chatme.data.MessageEntity
import app.chatme.data.ModelEntity
import app.chatme.data.PromptEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteModeEntity
import app.chatme.data.compilePrompts
import app.chatme.data.gearsOf as dataGearsOf
import app.chatme.net.ChatImage
import app.chatme.net.ChatTurn
import java.util.UUID

data class ChatState(
    val enabledTools: Set<String> = emptySet(),
    val toolRequest: app.chatme.net.ToolCall? = null,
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
    val contextMessages: Int? = null,
    val restoreEpoch: Long = 0,
    // A fresh projection is created on open/newChat, even when reopening the same ID.
    val sessionInstance: Any = Any(),
    val skillSelection: SkillSelection? = null,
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

internal data class SessionInput(val text: String, val files: List<PendingFile>)

internal data class ChatPlan(
    val model: ModelEntity, val effort: String, val turns: List<ChatTurn>,
    val params: ChatParameters, val tools: app.chatme.net.ToolRegistry,
    val validateContext: (() -> Unit)? = null,
)

internal fun ChatPlan.roundBudget(kind: String, rounds: List<app.chatme.net.ToolRound>): Int? {
    val extra = if (tools.definitions.isNotEmpty() && model.contextWindow != null) app.chatme.net.toolTokens(kind, tools, rounds) else 0L
    return ContextBuilder.outputBudget(model, turns, params.maxTokens, extra)
}

internal fun planChat(
    model: ModelEntity, effort: String, prompt: String, params: ChatParameters,
    tools: app.chatme.net.ToolRegistry, confirmed: Boolean, path: List<MessageEntity>, attachments: List<AttachmentEntity>,
    kind: String, newText: String? = null, files: List<PendingFile> = emptyList(),
    skills: SkillSelection? = null, skillAccess: SkillAccess? = null,
): ChatPlan {
    val turns = if (newText == null) {
        requestHistoryForPath(model, path, attachments, prompt, params.contextMessages)
    } else {
        requestHistory(model, path, newText, files, attachments, prompt, params.contextMessages)
    }
    if (turns.any { it.images.isNotEmpty() }) {
        require(model.vision != "NO") { "当前模型仅支持文字，不能发送图片" }
        require(model.vision != "UNKNOWN" || confirmed) { "看图能力已变化，请确认后重新发送" }
    }
    // Keep the database transcript unexpanded. Budget the actual outgoing user turn.
    val plan = if (skills == null) ChatPlan(model, effort, turns, params, tools) else {
        val access = checkNotNull(skillAccess) { "技能中心不可用，请重新选择" }
        access.validate(skills)
        ChatPlan(model, effort, skills.applyTo(turns), params, tools) { access.validate(skills) }
    }
    return plan.copy(params = params.copy(maxTokens = plan.roundBudget(kind, emptyList())))
}

internal data class CatalogSnapshot(
    val providers: List<ProviderEntity>,
    val models: List<ModelEntity>,
    val modes: List<RouteModeEntity>,
    val cases: List<RouteCaseEntity>,
    val defaults: ChatDefaults = ChatDefaults(),
)

internal fun ChatState.withDefaults(catalog: CatalogSnapshot): ChatState {
    val defaults = catalog.defaults
    if (defaults.inherit) return this
    val route = catalog.cases.firstOrNull { it.id == defaults.caseId }
    val model = catalog.models.firstOrNull { it.id == (route?.modelId ?: defaults.modelId) && !it.removed && !it.hidden }
    val provider = catalog.providers.firstOrNull { it.id == model?.providerId }
    val effort = route?.effort ?: defaults.effort
    if (model == null || provider == null || effort !in dataGearsOf(model) ||
        (route != null && (route.providerId != provider.id || catalog.modes.none { it.id == route.modeId }))) {
        return copy(providerId = null, providerName = "", model = null, models = emptyList(), effort = "default",
            routeModeId = null, routeCaseId = null, notice = "默认模型或档位已不可用，请重新选择")
    }
    return copy(providerId = provider.id, providerName = provider.name, model = model, effort = effort,
        models = catalog.models.filter { it.providerId == provider.id }, routeModeId = route?.modeId,
        routeCaseId = route?.id, routeModes = catalog.modes, allRouteCases = catalog.cases, notice = "")
}

internal fun applyCatalogSnapshot(state: ChatState, catalog: CatalogSnapshot): ChatState = when {
    state.loading -> state.copy(
        providers = catalog.providers,
        routeModes = catalog.modes,
        allRouteCases = catalog.cases,
    )
    state.routeModeId != null -> {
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
    }
    else -> {
        val selected = state.model?.let { old -> catalog.models.firstOrNull { it.id == old.id } }
        val provider = state.providerId?.let { pid -> catalog.providers.firstOrNull { it.id == pid } }
        state.copy(
            providers = catalog.providers,
            routeModes = catalog.modes,
            allRouteCases = catalog.cases,
            providerName = provider?.name.orEmpty(),
            model = selected,
            models = catalog.models.filter { it.providerId == state.providerId },
            notice = if (state.model != selected) selectionIssue(selected, state.effort) else state.notice,
        )
    }
}

internal fun currentSelectionIssue(state: ChatState): String = if (state.routeModeId != null) {
    val provider = state.providerId?.let { pid -> state.providers.firstOrNull { it.id == pid } }
    resolveSelectionIssue(
        state.routeModeId, state.routeCaseId, state.routeMode, state.routeCase, provider, state.model, state.effort,
    )
} else {
    selectionIssue(state.model, state.effort)
}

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
    return "你是 meme，当前模型是 ${model.displayName}。"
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

internal fun requestHistoryForPath(
    model: ModelEntity,
    path: List<MessageEntity>,
    attachments: List<AttachmentEntity> = emptyList(),
    systemPrompt: String? = null,
    maxContextMessages: Int? = null,
): List<ChatTurn> {
    val prompt = if (systemPrompt == null) "你是 meme，当前模型是 ${model.displayName}。" else systemPrompt.trim()
    val selected = trimHistoryForContext(includedHistory(path), maxContextMessages)
    val head = if (prompt.isEmpty()) emptyList() else listOf(ChatTurn("system", prompt))
    return head +
        selected.map { message ->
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
    maxContextMessages: Int? = null,
): List<ChatTurn> {
    val priorLimit = maxContextMessages?.let { (it - 1).coerceAtLeast(0) }
    val priorTurns = if (priorLimit == 0) {
        val prompt = if (systemPrompt == null) "你是 meme，当前模型是 ${model.displayName}。" else systemPrompt.trim()
        if (prompt.isEmpty()) emptyList() else listOf(ChatTurn("system", prompt))
    } else {
        requestHistoryForPath(model, messages, attachments, systemPrompt, priorLimit)
    }
    return priorTurns + ChatTurn("user", text, files.flatMap { it.attachedImages() })
}
