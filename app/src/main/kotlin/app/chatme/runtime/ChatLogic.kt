package app.chatme.runtime

import app.chatme.core.ModelResolver
import app.chatme.core.ModelTarget
import app.chatme.core.NativeWebSearchWire
import app.chatme.data.ArtifactEntity
import app.chatme.data.AttachmentEntity
import app.chatme.data.BranchInfo
import app.chatme.data.ChatDefaults
import app.chatme.data.ChatParameters
import app.chatme.data.ConversationEntity
import app.chatme.data.MessageEntity
import app.chatme.data.ModelEntity
import app.chatme.data.PromptEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteModeEntity
import app.chatme.data.gearsOf as dataGearsOf
import app.chatme.domain.ContextBuilder
import app.chatme.domain.RouteModelResolver
import app.chatme.domain.defaultSystemPromptFor
import app.chatme.domain.includedHistory as domainIncludedHistory
import app.chatme.domain.includedHistoryIdsForContext as domainIncludedHistoryIdsForContext
import app.chatme.domain.resolveSelectionIssue as domainResolveSelectionIssue
import app.chatme.domain.resolveSystemPrompt as domainResolveSystemPrompt
import app.chatme.domain.selectionIssue as domainSelectionIssue
import app.chatme.domain.trimHistoryForContext as domainTrimHistoryForContext
import app.chatme.net.ChatImage
import app.chatme.net.ChatTurn
import app.chatme.net.ToolRound
import java.util.UUID

data class ChatState(
    val enabledTools: Set<String> = emptySet(),
    val toolRequest: app.chatme.capability.ToolCall? = null,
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
    val activeRunSession: String? = null,
    val loopStatus: app.chatme.data.LoopStatus? = null,
    val steerInput: String = "",
    val steerPending: List<PendingFile> = emptyList(),
    val artifacts: List<ArtifactEntity> = emptyList(),
) {
    /** Unified single-target view of the current model selection. */
    val modelTarget: ModelTarget
        get() = ModelTarget(providerId = providerId, modelId = model?.id, effort = effort)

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

internal fun ChatState.draftWrite(id: String, text: String, files: List<PendingFile>? = null): app.chatme.data.PendingDraft {
    val now = System.currentTimeMillis()
    val row = ConversationEntity(id, conversationTitle, providerId, model?.id, now, now, effort, text,
        systemPrompt = systemPrompt, routeModeId = routeModeId, routeCaseId = routeCaseId)
    val rows = files?.flatMap { file ->
        listOf(AttachmentEntity("draft:$id:${file.path}", null, id, file.name, file.mime, file.path, now, file.documentJson())) +
            file.doc?.renderedImages.orEmpty().map { path ->
                AttachmentEntity("page:$id:$path", null, id, file.name, "image/png", path, now)
            }
    }
    return app.chatme.data.PendingDraft(row, conversationId == null && sessionKey == id, rows)
}

internal data class ChatPlan(
    val model: ModelEntity, val effort: String, val turns: List<ChatTurn>,
    val params: ChatParameters, val tools: app.chatme.capability.ToolRegistry,
    val validateContext: (() -> Unit)? = null,
    val nativeWebSearch: NativeWebSearchWire = NativeWebSearchWire.NONE,
    val initialSteps: List<app.chatme.data.ToolRecord> = emptyList(),
    val directSkills: SkillSelection? = null,
    val skillCatalog: app.chatme.core.SkillCatalog = app.chatme.core.SkillCatalog(emptyList()),
    val dynamicSkillSlot: DynamicSkillSlot? = null,
    val autoAllowReadNetwork: Boolean = false,
) {
    fun turnsForRound(): List<ChatTurn> = dynamicSkillSlot?.applyDynamicTo(turns) ?: turns
}

private val attachmentBlockBoundary = Regex("""(?:\r?\n){1,2}(?:\[附件：|PDF 图片附件：|图片：)""")

internal fun stripAttachmentPayloadForSkillMatch(text: String): String {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("[附件：") || trimmed.startsWith("PDF 图片附件：") || trimmed.startsWith("图片：")) return ""
    val boundary = attachmentBlockBoundary.find(trimmed) ?: return trimmed
    return trimmed.substring(0, boundary.range.first).trim()
}

internal fun ChatPlan.prepareRound(kind: String, rounds: List<ToolRound>) =
    ContextBuilder.prepare(model, turnsForRound(), params.maxTokens, rounds) { outgoing ->
        if (tools.definitions.isNotEmpty() || nativeWebSearch != NativeWebSearchWire.NONE || outgoing.isNotEmpty()) {
            app.chatme.net.toolTokens(kind, tools, outgoing, nativeWebSearch)
        } else 0L
    }

internal fun ChatPlan.roundBudget(kind: String, rounds: List<ToolRound>): Int? = prepareRound(kind, rounds).maxTokens

internal fun ChatPlan.prepareInitial(kind: String): ChatPlan {
    val request = prepareRound(kind, emptyList())
    return copy(turns = request.turns, params = params.copy(maxTokens = request.maxTokens))
}

internal fun planChat(
    model: ModelEntity, effort: String, prompt: String, params: ChatParameters,
    tools: app.chatme.capability.ToolRegistry, confirmed: Boolean, path: List<MessageEntity>, attachments: List<AttachmentEntity>,
    kind: String, newText: String? = null, files: List<PendingFile> = emptyList(),
    skills: SkillSelection? = null, skillAccess: SkillAccess? = null,
    nativeWebSearch: NativeWebSearchWire = NativeWebSearchWire.NONE,
    enableSkillCatalog: Boolean = false,
    autoAllowReadNetwork: Boolean = false,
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
    val initialSteps = mutableListOf<app.chatme.data.ToolRecord>()
    files.forEachIndexed { index, file ->
        val doc = file.doc ?: return@forEachIndexed
        val safeKind = doc.kind.filter { it.isLetterOrDigit() || it in "_.-" }.ifBlank { "doc" }
        val note = doc.notes.joinToString("；").ifBlank {
            if (doc.ready) "已自动提取文档内容" else doc.blockingReason.ifBlank { "文档无法解析" }
        }
        initialSteps += app.chatme.data.ToolRecord(
            source = "chatme",
            tool = "document:$safeKind",
            id = "doc:$index:$safeKind",
            summary = "文档处理 · ${file.name}".take(512),
            result = note.take(8192),
            status = if (doc.ready) app.chatme.data.STEP_STATUS_COMPLETED else app.chatme.data.STEP_STATUS_FAILED,
            kind = app.chatme.data.STEP_KIND_DOCUMENT,
            error = if (doc.ready) "" else doc.blockingReason.take(1024),
        )
    }
    // Keep the database transcript unexpanded. Resolve manual + auto-matched skills into an independent slot.
    val rawQueryText = newText ?: path.lastOrNull { it.role == "user" }?.text.orEmpty()
    val queryText = stripAttachmentPayloadForSkillMatch(rawQueryText)
    val mimeList = if (newText != null) {
        files.map { it.mime }
    } else {
        val lastUserId = path.lastOrNull { it.role == "user" }?.id
        attachments.filter { it.messageId == lastUserId }.map { it.mime }
    }
    val plan = if (skillAccess == null) {
        check(skills == null) { "技能中心不可用，请重新选择" }
        ChatPlan(model, effort, turns, params, tools, nativeWebSearch = nativeWebSearch, initialSteps = initialSteps)
    } else {
        val resolved = skillAccess.resolvePlan(skills, queryText, mimeList, includeCatalog = enableSkillCatalog)
        val resolvedSkills = resolved.direct
        val catalog = resolved.catalog
        if (resolvedSkills != null) {
            val manualNames = skills?.entries?.mapTo(hashSetOf()) { it.skill.name }.orEmpty()
            resolvedSkills.entries.forEach { entry ->
                val isAuto = entry.skill.name !in manualNames
                val safeName = entry.skill.name.filter { it.isLetterOrDigit() || it in "_.:-" }.ifBlank { "skill" }.take(110)
                initialSteps += app.chatme.data.ToolRecord(
                    source = "chatme",
                    tool = "skill:$safeName",
                    id = "skill:$safeName",
                    summary = "${if (isAuto) "自动挂载技能" else "已选技能"} · ${entry.skill.name}".take(512),
                    result = entry.skill.description.ifBlank { "已注入系统指令槽" }.take(8192),
                    status = app.chatme.data.STEP_STATUS_COMPLETED,
                    kind = app.chatme.data.STEP_KIND_SKILL,
                )
            }
        }
        var plannedTurns = resolvedSkills?.applyTo(turns) ?: turns
        if (enableSkillCatalog && !catalog.isEmpty) {
            plannedTurns = injectSkillCatalog(plannedTurns, catalog)
        }
        val dynamicSlot = if (enableSkillCatalog && !catalog.isEmpty) DynamicSkillSlot(skillAccess, resolvedSkills) else null
        val validator: (() -> Unit)? = when {
            dynamicSlot != null -> { { dynamicSlot.validate() } }
            resolvedSkills != null -> { { skillAccess.validate(resolvedSkills) } }
            else -> null
        }
        ChatPlan(
            model, effort, plannedTurns, params, tools,
            validateContext = validator,
            nativeWebSearch = nativeWebSearch,
            initialSteps = initialSteps,
            directSkills = resolvedSkills,
            skillCatalog = catalog,
            dynamicSkillSlot = dynamicSlot,
            autoAllowReadNetwork = autoAllowReadNetwork,
        )
    }
    return plan.prepareInitial(kind)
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
        return copy(
            providerId = null, providerName = "", model = null, models = emptyList(), effort = "default",
            routeModeId = null, routeCaseId = null, notice = "默认模型或档位已不可用，请重新选择",
        )
    }
    return copy(
        providerId = provider.id, providerName = provider.name, model = model, effort = effort,
        models = catalog.models.filter { it.providerId == provider.id }, routeModeId = route?.modeId,
        routeCaseId = route?.id, routeModes = catalog.modes, allRouteCases = catalog.cases, notice = "",
    )
}

internal fun applyCatalogSnapshot(
    state: ChatState,
    catalog: CatalogSnapshot,
    resolver: ModelResolver = RouteModelResolver(
        state.routeModeId, state.routeCaseId, catalog.modes, catalog.cases, catalog.providers, catalog.models,
    ),
    adoptDefaults: Boolean = false,
): ChatState {
    if (state.loading) {
        return state.copy(
            providers = catalog.providers,
            routeModes = catalog.modes,
            allRouteCases = catalog.cases,
        )
    }
    if (adoptDefaults && state.conversationId == null && state.providerId == null && state.model == null &&
        state.routeModeId == null && !state.sending && !catalog.defaults.inherit) {
        val defaulted = state.copy(
            providers = catalog.providers,
            routeModes = catalog.modes,
            allRouteCases = catalog.cases,
        ).withDefaults(catalog)
        if (defaulted.model != null) return defaulted
    }
    val resolution = resolver.resolve(state.modelTarget)
    val resolvedProvider = resolution.target.providerId?.let { pid -> catalog.providers.firstOrNull { it.id == pid } }
    val resolvedModel = resolution.target.modelId?.let { mid -> catalog.models.firstOrNull { it.id == mid } }
    val resolvedEffort = resolution.target.effort
    val issue = if (state.routeModeId != null) resolution.issue else selectionIssue(resolvedModel, resolvedEffort)
    val changed = state.model != resolvedModel ||
        state.providerId != resolution.target.providerId ||
        state.effort != resolvedEffort ||
        state.providerName != resolvedProvider?.name.orEmpty() ||
        (state.routeModeId != null && (
            state.routeMode != catalog.modes.firstOrNull { it.id == state.routeModeId } ||
                state.routeCase != state.routeCaseId?.let { cid -> catalog.cases.firstOrNull { it.modeId == state.routeModeId && it.id == cid } }
            ))
    return state.copy(
        providers = catalog.providers,
        routeModes = catalog.modes,
        allRouteCases = catalog.cases,
        providerId = resolution.target.providerId,
        providerName = resolvedProvider?.name.orEmpty(),
        model = resolvedModel,
        models = catalog.models.filter { it.providerId == resolution.target.providerId },
        effort = resolvedEffort,
        notice = if (changed) issue else state.notice,
    )
}

internal fun currentSelectionIssue(
    state: ChatState,
    resolver: ModelResolver = RouteModelResolver(
        state.routeModeId, state.routeCaseId, state.routeModes, state.allRouteCases, state.providers, state.models,
    ),
): String = if (state.routeModeId != null) {
    resolver.resolve(state.modelTarget).issue
} else {
    selectionIssue(state.model, state.effort)
}

internal fun selectionIssue(model: ModelEntity?, effort: String): String =
    domainSelectionIssue(model, effort)

internal fun resolveSelectionIssue(
    routeModeId: String?,
    routeCaseId: String?,
    routeMode: RouteModeEntity?,
    routeCase: RouteCaseEntity?,
    provider: ProviderEntity?,
    model: ModelEntity?,
    effort: String,
): String = domainResolveSelectionIssue(routeModeId, routeCaseId, routeMode, routeCase, provider, model, effort)

internal fun resolveSystemPrompt(
    model: ModelEntity,
    conversationPrompt: String,
    globalPrompt: String,
    prompts: List<PromptEntity> = emptyList(),
): String = domainResolveSystemPrompt(model, conversationPrompt, globalPrompt, prompts)

internal fun includedHistory(path: List<MessageEntity>): List<MessageEntity> =
    domainIncludedHistory(path)

internal fun trimHistoryForContext(included: List<MessageEntity>, maxMessages: Int?): List<MessageEntity> =
    domainTrimHistoryForContext(included, maxMessages)

internal fun includedHistoryIdsForContext(
    path: List<MessageEntity>,
    maxContextMessages: Int?,
    reserveForNewUser: Boolean = false,
): Set<String> = domainIncludedHistoryIdsForContext(path, maxContextMessages, reserveForNewUser)

internal fun requestHistoryForPath(
    model: ModelEntity,
    path: List<MessageEntity>,
    attachments: List<AttachmentEntity> = emptyList(),
    systemPrompt: String? = null,
    maxContextMessages: Int? = null,
): List<ChatTurn> {
    val prompt = if (systemPrompt == null) defaultSystemPromptFor(model) else systemPrompt.trim()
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
        val prompt = if (systemPrompt == null) defaultSystemPromptFor(model) else systemPrompt.trim()
        if (prompt.isEmpty()) emptyList() else listOf(ChatTurn("system", prompt))
    } else {
        requestHistoryForPath(model, messages, attachments, systemPrompt, priorLimit)
    }
    return priorTurns + ChatTurn("user", text, files.flatMap { it.attachedImages() })
}
