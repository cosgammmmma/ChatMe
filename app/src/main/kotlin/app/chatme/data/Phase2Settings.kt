package app.chatme.data

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.UUID

const val KEY_GLOBAL_SYSTEM_PROMPT = "global_system_prompt"
const val KEY_TEMPERATURE = "chat_temperature"
const val KEY_TOP_P = "chat_top_p"
const val KEY_MAX_TOKENS = "chat_max_tokens"
const val KEY_CONTEXT_MESSAGES = "chat_context_messages"
internal const val KEY_LAST_CHAT = "last_open_chat"
internal const val KEY_DEFAULT_MODEL = "new_chat_model"
internal const val KEY_DEFAULT_EFFORT = "new_chat_effort"
internal const val KEY_DEFAULT_CASE = "new_chat_route_case"

internal data class ChatDefaults(val modelId: String = "", val effort: String = "", val caseId: String = "") {
    val inherit get() = modelId.isEmpty() && caseId.isEmpty()
}

internal fun List<AppSettingEntity>.chatDefaults(): ChatDefaults {
    fun value(key: String) = firstOrNull { it.key == key }?.value.orEmpty()
    return ChatDefaults(value(KEY_DEFAULT_MODEL), value(KEY_DEFAULT_EFFORT), value(KEY_DEFAULT_CASE))
}

internal suspend fun saveChatDefaults(db: AppDb, defaults: ChatDefaults) = db.withTransaction {
    db.settings().upsert(AppSettingEntity(KEY_DEFAULT_MODEL, defaults.modelId))
    db.settings().upsert(AppSettingEntity(KEY_DEFAULT_EFFORT, defaults.effort))
    db.settings().upsert(AppSettingEntity(KEY_DEFAULT_CASE, defaults.caseId))
}
const val MAX_SYSTEM_PROMPT_CHARS = 16_000
const val MAX_OUTPUT_TOKENS_LIMIT = 1_000_000
const val MAX_CONTEXT_MESSAGES_LIMIT = 200
private val VALID_VISIONS = setOf("YES", "NO", "UNKNOWN")

data class ChatParameters(
    val temperature: Float? = null,
    val topP: Float? = null,
    val maxTokens: Int? = null,
    val contextMessages: Int? = null,
) {
    companion object {
        fun parse(
            temperatureRaw: String,
            topPRaw: String,
            maxTokensRaw: String,
            contextMessagesRaw: String,
        ): ChatParameters {
            val temp = temperatureRaw.trim().takeIf { it.isNotEmpty() }?.let { raw ->
                val v = raw.toFloatOrNull() ?: throw IllegalArgumentException("Temperature 须为 0.0—2.0 之间的数字")
                require(v.isFinite() && v in 0.0f..2.0f) { "Temperature 须在 0.0—2.0 之间" }
                v
            }
            val topP = topPRaw.trim().takeIf { it.isNotEmpty() }?.let { raw ->
                val v = raw.toFloatOrNull() ?: throw IllegalArgumentException("Top-P 须为 0.0—1.0 之间的数字")
                require(v.isFinite() && v > 0.0f && v <= 1.0f) { "Top-P 须在 (0.0, 1.0] 之间" }
                v
            }
            val maxTokens = maxTokensRaw.trim().takeIf { it.isNotEmpty() }?.let { raw ->
                val v = raw.toIntOrNull() ?: throw IllegalArgumentException("最大输出 Token 须为正整数")
                require(v in 1..MAX_OUTPUT_TOKENS_LIMIT) { "最大输出 Token 须在 1—$MAX_OUTPUT_TOKENS_LIMIT 之间" }
                v
            }
            val contextMessages = contextMessagesRaw.trim().takeIf { it.isNotEmpty() }?.let { raw ->
                val v = raw.toIntOrNull() ?: throw IllegalArgumentException("上下文消息上限须为正整数")
                require(v in 1..MAX_CONTEXT_MESSAGES_LIMIT) { "上下文消息上限须在 1—$MAX_CONTEXT_MESSAGES_LIMIT 之间" }
                v
            }
            return ChatParameters(temp, topP, maxTokens, contextMessages)
        }
    }
}

internal suspend fun loadChatParameters(db: AppDb): ChatParameters = withContext(Dispatchers.IO) {
    val settings = db.settings()
    ChatParameters(
        temperature = settings.get(KEY_TEMPERATURE)?.toFloatOrNull()?.takeIf { it.isFinite() && it in 0.0f..2.0f },
        topP = settings.get(KEY_TOP_P)?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0.0f && it <= 1.0f },
        maxTokens = settings.get(KEY_MAX_TOKENS)?.toIntOrNull()?.takeIf { it in 1..MAX_OUTPUT_TOKENS_LIMIT },
        contextMessages = settings.get(KEY_CONTEXT_MESSAGES)?.toIntOrNull()?.takeIf { it in 1..MAX_CONTEXT_MESSAGES_LIMIT },
    )
}

internal suspend fun saveChatParameters(db: AppDb, params: ChatParameters) =
    withContext(Dispatchers.IO + NonCancellable) {
        db.withTransaction {
            db.settings().upsert(AppSettingEntity(KEY_TEMPERATURE, params.temperature?.toString().orEmpty()))
            db.settings().upsert(AppSettingEntity(KEY_TOP_P, params.topP?.toString().orEmpty()))
            db.settings().upsert(AppSettingEntity(KEY_MAX_TOKENS, params.maxTokens?.toString().orEmpty()))
            db.settings().upsert(AppSettingEntity(KEY_CONTEXT_MESSAGES, params.contextMessages?.toString().orEmpty()))
        }
    }

fun gearsOf(model: ModelEntity?): List<String> {
    val listed = model?.efforts?.split(",")?.filter { it.isNotBlank() }.orEmpty()
    if (listed.isNotEmpty()) return listed
    if (model?.remoteId in listOf("deepseek-flash", "deepseek-v4-pro")) return listOf("none", "low", "high", "max")
    return listOf("default")
}

fun normalizeConversationTitle(raw: String): String {
    val trimmed = raw.trim()
    require(trimmed.isNotEmpty() && trimmed.length <= 120 && trimmed.none { it.code < 32 }) {
        "对话标题需要 1—120 个可见字符"
    }
    return trimmed
}

fun normalizeSystemPrompt(raw: String): String {
    val trimmed = raw.trim()
    require(trimmed.length <= MAX_SYSTEM_PROMPT_CHARS) { "背景提示词最多 $MAX_SYSTEM_PROMPT_CHARS 个字符" }
    return trimmed
}

fun parseEffortsInput(raw: String): String {
    val tokens = raw.split(',', '，', '\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return ""
    tokens.forEach { token ->
        require(token.length <= 32 && token.all { it.code in 33..126 && it != ',' }) {
            "档位名须为不含空白和逗号的可见 ASCII 字符：$token"
        }
    }
    require(tokens.distinct().size == tokens.size) { "档位名称不能重复" }
    return tokens.joinToString(",")
}

class ManualModelInput private constructor(
    val remoteId: String,
    val displayName: String,
    val vision: String,
    val efforts: String,
) {
    companion object {
        fun parse(remoteId: String, displayName: String, vision: String, effortsRaw: String): ManualModelInput {
            val rid = remoteId.trim()
            require(rid.isNotEmpty() && rid.length <= 160 && rid.all { it.code in 33..126 }) {
                "模型 ID 需要 1—160 个不含空白的可见 ASCII 字符"
            }
            val label = displayName.trim().ifEmpty { rid }
            require(label.length <= 120 && label.none { it.code < 32 }) {
                "显示名称需要 1—120 个可见字符"
            }
            require(vision in VALID_VISIONS) { "看图能力选项无效" }
            val efforts = parseEffortsInput(effortsRaw)
            return ManualModelInput(rid, label, vision, efforts)
        }
    }
}

data class RouteCaseInput(
    val id: String?,
    val caseName: String,
    val providerId: String,
    val modelId: String,
    val effort: String,
)

class RouteModeInput private constructor(
    val name: String,
    val cases: List<RouteCaseInput>,
) {
    companion object {
        fun parse(name: String, rawCases: List<RouteCaseInput>): RouteModeInput {
            val label = name.trim()
            require(label.isNotEmpty() && label.length <= 80 && label.none { it.code < 32 }) {
                "模式名称需要 1—80 个可见字符"
            }
            require(rawCases.isNotEmpty()) { "至少需要配置 1 个路由情况" }
            val normalized = rawCases.map { item ->
                val caseLabel = item.caseName.trim()
                require(caseLabel.isNotEmpty() && caseLabel.length <= 40 && caseLabel.none { it.code < 32 }) {
                    "情况名称需要 1—40 个可见字符"
                }
                require(item.providerId.isNotBlank()) { "情况「$caseLabel」尚未选择供应商" }
                require(item.modelId.isNotBlank()) { "情况「$caseLabel」尚未选择模型" }
                val effort = item.effort.trim()
                require(effort.isNotEmpty() && effort.length <= 32 && effort.all { it.code in 33..126 && it != ',' }) {
                    "情况「$caseLabel」的档位无效"
                }
                item.copy(caseName = caseLabel, effort = effort)
            }
            val duplicate = normalized.groupBy { it.caseName.lowercase() }.values.firstOrNull { it.size > 1 }
            require(duplicate == null) { "同一模式下情况名称不能重复：${duplicate!!.first().caseName}" }
            return RouteModeInput(label, normalized)
        }
    }
}

internal suspend fun saveGlobalSystemPrompt(db: AppDb, rawPrompt: String): String =
    withContext(Dispatchers.IO + NonCancellable) {
        val normalized = normalizeSystemPrompt(rawPrompt)
        db.settings().upsert(AppSettingEntity(KEY_GLOBAL_SYSTEM_PROMPT, normalized))
        normalized
    }

internal suspend fun saveManualModel(
    db: AppDb,
    providerId: String,
    existingId: String?,
    input: ManualModelInput,
): ModelEntity = withContext(Dispatchers.IO + NonCancellable) {
    db.withTransaction {
        db.providers().get(providerId) ?: error("供应商已不存在")
        val now = System.currentTimeMillis()
        val old = existingId?.let { db.models().get(it) ?: error("模型已不存在") }
        if (old != null) require(old.providerId == providerId) { "模型不属于该供应商" }
        val conflict = db.models().byRemoteId(providerId, input.remoteId)
        require(conflict == null || conflict.id == old?.id) { "该服务下已存在模型 ID：${input.remoteId}" }
        val row = ModelEntity(
            id = old?.id ?: UUID.randomUUID().toString(),
            providerId = providerId,
            remoteId = input.remoteId,
            displayName = input.displayName,
            vision = input.vision,
            visionSource = "manual",
            contextWindow = old?.contextWindow,
            maxOutput = old?.maxOutput,
            efforts = input.efforts,
            removed = false,
            updatedAt = now,
            manual = old?.manual ?: true,
            hidden = old?.hidden ?: false,
        )
        db.models().upsert(listOf(row))
        row
    }
}

internal suspend fun setModelHidden(db: AppDb, modelId: String, hidden: Boolean) =
    withContext(Dispatchers.IO + NonCancellable) {
        db.models().setHidden(modelId, hidden, System.currentTimeMillis())
    }

internal suspend fun deleteManualModel(db: AppDb, modelId: String) =
    withContext(Dispatchers.IO + NonCancellable) {
        db.withTransaction {
            val model = db.models().get(modelId) ?: return@withTransaction
            require(model.manual || model.removed) { "远端同步中的模型请使用隐藏，不能直接删除" }
            db.models().deleteModel(modelId)
        }
    }

internal suspend fun saveRouteMode(
    db: AppDb,
    existingModeId: String?,
    input: RouteModeInput,
): Pair<RouteModeEntity, List<RouteCaseEntity>> = withContext(Dispatchers.IO + NonCancellable) {
    db.withTransaction {
        val now = System.currentTimeMillis()
        val old = existingModeId?.let { db.routes().getMode(it) ?: error("自定义模式已删除") }
        val modeId = old?.id ?: UUID.randomUUID().toString()
        val existingCaseIds = if (old != null) db.routes().casesForMode(modeId).map { it.id }.toSet() else emptySet()
        val usedIds = mutableSetOf<String>()
        val mode = RouteModeEntity(modeId, input.name, old?.createdAt ?: now, now)
        val cases = input.cases.mapIndexed { index, item ->
            val provider = db.providers().get(item.providerId)
                ?: error("情况「${item.caseName}」对应的供应商已不存在")
            val model = db.models().get(item.modelId)
                ?: error("情况「${item.caseName}」对应的模型已不存在")
            require(model.providerId == provider.id) { "情况「${item.caseName}」的模型不属于所选供应商" }
            require(!model.removed) { "情况「${item.caseName}」所选模型已下架" }
            val allowedGears = gearsOf(model)
            require(item.effort in allowedGears) {
                "情况「${item.caseName}」的档位 ${item.effort} 不在模型 ${model.displayName} 支持范围内（${allowedGears.joinToString("/")}）"
            }
            val caseId = item.id?.takeIf { it in existingCaseIds && usedIds.add(it) } ?: UUID.randomUUID().toString()
            RouteCaseEntity(
                id = caseId,
                modeId = modeId,
                position = index,
                caseName = item.caseName,
                providerId = provider.id,
                modelId = model.id,
                effort = item.effort,
            )
        }
        db.routes().upsertMode(mode)
        db.routes().deleteCasesForMode(modeId)
        db.routes().upsertCases(cases)
        mode to cases
    }
}

internal suspend fun deleteRouteMode(db: AppDb, modeId: String) =
    withContext(Dispatchers.IO + NonCancellable) {
        db.withTransaction {
            db.routes().deleteCasesForMode(modeId)
            db.routes().deleteMode(modeId)
        }
    }
