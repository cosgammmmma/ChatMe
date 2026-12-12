package app.chatme.data

import androidx.room.withTransaction
import app.chatme.core.Json
import app.chatme.net.modelsUrl
import app.chatme.net.normalizeProviderKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

const val BACKUP_FORMAT_V1 = "chatme_backup_v1"
const val CONVERSATION_EXPORT_FORMAT_V1 = "chatme_conversation_v1"
const val MAX_BACKUP_CHARS = 20 * 1024 * 1024

private val VALID_ROLES = setOf("user", "assistant")
private val VALID_STATUSES = setOf("complete", "failed", "stopped", "interrupted", "streaming")
private val VALID_VISIONS = setOf("YES", "NO", "UNKNOWN")
private val ALLOWED_SETTING_KEYS = setOf(
    KEY_GLOBAL_SYSTEM_PROMPT,
    KEY_TEMPERATURE,
    KEY_TOP_P,
    KEY_MAX_TOKENS,
    KEY_CONTEXT_MESSAGES,
)

data class KeylessBackup(
    val exportedAt: Long,
    val providers: List<ProviderEntity>,
    val models: List<ModelEntity>,
    val conversations: List<ConversationEntity>,
    val messages: List<MessageEntity>,
    val settings: List<AppSettingEntity>,
    val routeModes: List<RouteModeEntity>,
    val routeCases: List<RouteCaseEntity>,
    val prompts: List<PromptEntity> = emptyList(),
)

data class BackupSummary(
    val providers: Int,
    val models: Int,
    val conversations: Int,
    val messages: Int,
    val routeModes: Int,
    val settings: Int,
)

fun sanitizeExportFileName(title: String, ext: String): String {
    val clean = title.trim()
        .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]+"), "_")
        .trim('_')
        .take(48)
        .ifEmpty { "chatme_chat" }
    return "$clean.$ext"
}

fun exportConversationMarkdown(
    title: String,
    systemPrompt: String,
    export: BranchExport,
): String = buildString {
    append("# ").append(title.trim().ifEmpty { "ChatMe 对话" }).append("\n\n")
    if (systemPrompt.isNotBlank()) {
        append("> 系统提示词：").append(systemPrompt.trim().replace("\n", "\n> ")).append("\n\n")
    }
    val attachmentsByMessage = export.attachments.groupBy { it.messageId }
    export.messages.forEachIndexed { index, msg ->
        if (index > 0) append("\n---\n\n")
        append("## ").append(if (msg.role == "user") "我" else "meme").append("\n\n")
        if (msg.role == "assistant" && msg.reasoning.isNotBlank()) {
            append("<details>\n<summary>思考过程</summary>\n\n")
            append(msg.reasoning.trim()).append("\n\n</details>\n\n")
        }
        if (msg.text.isNotEmpty()) {
            append(msg.text).append("\n")
        }
        val files = attachmentsByMessage[msg.id].orEmpty()
        if (files.isNotEmpty()) {
            append("\n附件：").append(files.joinToString("、") { "${it.name} (${it.mime})" }).append("\n")
        }
        val meta = buildList {
            msg.actualModelId?.takeIf { it.isNotBlank() }?.let { add("模型：$it") }
            if (msg.status != "complete") add("状态：${msg.status}")
            if (msg.promptTokens != null || msg.completionTokens != null) {
                add("用量：输入 ${msg.promptTokens ?: "-"} / 输出 ${msg.completionTokens ?: "-"} tokens")
            }
        }
        if (meta.isNotEmpty()) {
            append("\n*").append(meta.joinToString(" · ")).append("*\n")
        }
    }
}

fun exportConversationJson(
    conversationId: String?,
    title: String,
    systemPrompt: String,
    export: BranchExport,
    exportedAt: Long = System.currentTimeMillis(),
): String = buildString {
    val attachmentsByMessage = export.attachments.groupBy { it.messageId }
    append("{\"format\":").appendJson(CONVERSATION_EXPORT_FORMAT_V1)
    append(",\"version\":1")
    append(",\"exportedAt\":").append(exportedAt)
    append(",\"conversationId\":").appendNullableJson(conversationId)
    append(",\"title\":").appendJson(title.trim().ifEmpty { "ChatMe 对话" })
    append(",\"systemPrompt\":").appendJson(systemPrompt)
    append(",\"messages\":[")
    export.messages.forEachIndexed { idx, msg ->
        if (idx > 0) append(',')
        append("{\"id\":").appendJson(msg.id)
        append(",\"parentId\":").appendNullableJson(msg.parentId)
        append(",\"role\":").appendJson(msg.role)
        append(",\"text\":").appendJson(msg.text)
        append(",\"reasoning\":").appendJson(msg.reasoning)
        append(",\"status\":").appendJson(msg.status)
        append(",\"createdAt\":").append(msg.createdAt)
        append(",\"promptTokens\":").append(msg.promptTokens?.toString() ?: "null")
        append(",\"completionTokens\":").append(msg.completionTokens?.toString() ?: "null")
        append(",\"actualModelId\":").appendNullableJson(msg.actualModelId)
        append(",\"attachments\":[")
        val files = attachmentsByMessage[msg.id].orEmpty()
        files.forEachIndexed { fIdx, file ->
            if (fIdx > 0) append(',')
            append("{\"name\":").appendJson(file.name)
            append(",\"mime\":").appendJson(file.mime)
            append('}')
        }
        append("]}")
    }
    append("]}")
}

suspend fun exportKeylessBackup(db: AppDb, exportedAt: Long = System.currentTimeMillis()): KeylessBackup =
    withContext(Dispatchers.IO) {
        db.withTransaction {
            KeylessBackup(
                exportedAt = exportedAt,
                providers = db.providers().all(),
                models = db.models().all(),
                conversations = db.chat().allConversations().map { it.copy(draftText = "") },
                messages = db.chat().allMessages().map {
                    if (it.status == "streaming") it.copy(status = "interrupted") else it
                },
                settings = db.settings().all(),
                routeModes = db.routes().allModes(),
                routeCases = db.routes().allCases(),
                prompts = db.prompts().all(),
            )
        }
    }

fun serializeKeylessBackup(backup: KeylessBackup): String = buildString {
    append("{\"format\":").appendJson(BACKUP_FORMAT_V1)
    append(",\"version\":1")
    append(",\"includesKeys\":false")
    append(",\"exportedAt\":").append(backup.exportedAt)

    append(",\"providers\":[")
    backup.providers.forEachIndexed { i, p ->
        if (i > 0) append(',')
        append("{\"id\":").appendJson(p.id)
        append(",\"name\":").appendJson(p.name)
        append(",\"baseUrl\":").appendJson(p.baseUrl)
        append(",\"kind\":").appendJson(p.kind)
        append(",\"createdAt\":").append(p.createdAt)
        append(",\"updatedAt\":").append(p.updatedAt)
        append(",\"revision\":").append(p.revision)
        append('}')
    }
    append("]")

    append(",\"models\":[")
    backup.models.forEachIndexed { i, m ->
        if (i > 0) append(',')
        append("{\"id\":").appendJson(m.id)
        append(",\"providerId\":").appendJson(m.providerId)
        append(",\"remoteId\":").appendJson(m.remoteId)
        append(",\"displayName\":").appendJson(m.displayName)
        append(",\"vision\":").appendJson(m.vision)
        append(",\"visionSource\":").appendJson(m.visionSource)
        append(",\"contextWindow\":").append(m.contextWindow?.toString() ?: "null")
        append(",\"maxOutput\":").append(m.maxOutput?.toString() ?: "null")
        append(",\"efforts\":").appendJson(m.efforts)
        append(",\"removed\":").append(m.removed)
        append(",\"updatedAt\":").append(m.updatedAt)
        append(",\"manual\":").append(m.manual)
        append(",\"hidden\":").append(m.hidden)
        append('}')
    }
    append("]")

    append(",\"conversations\":[")
    backup.conversations.forEachIndexed { i, c ->
        if (i > 0) append(',')
        append("{\"id\":").appendJson(c.id)
        append(",\"title\":").appendJson(c.title)
        append(",\"providerId\":").appendNullableJson(c.providerId)
        append(",\"modelId\":").appendNullableJson(c.modelId)
        append(",\"createdAt\":").append(c.createdAt)
        append(",\"updatedAt\":").append(c.updatedAt)
        append(",\"effort\":").appendJson(c.effort)
        append(",\"currentLeafId\":").appendNullableJson(c.currentLeafId)
        append(",\"systemPrompt\":").appendJson(c.systemPrompt)
        append(",\"routeModeId\":").appendNullableJson(c.routeModeId)
        append(",\"routeCaseId\":").appendNullableJson(c.routeCaseId)
        append('}')
    }
    append("]")

    append(",\"messages\":[")
    backup.messages.forEachIndexed { i, m ->
        if (i > 0) append(',')
        append("{\"id\":").appendJson(m.id)
        append(",\"conversationId\":").appendJson(m.conversationId)
        append(",\"parentId\":").appendNullableJson(m.parentId)
        append(",\"role\":").appendJson(m.role)
        append(",\"text\":").appendJson(m.text)
        append(",\"createdAt\":").append(m.createdAt)
        append(",\"active\":").append(m.active)
        append(",\"status\":").appendJson(m.status)
        append(",\"reasoning\":").appendJson(m.reasoning)
        append(",\"promptTokens\":").append(m.promptTokens?.toString() ?: "null")
        append(",\"completionTokens\":").append(m.completionTokens?.toString() ?: "null")
        append(",\"actualModelId\":").appendNullableJson(m.actualModelId)
        append('}')
    }
    append("]")

    append(",\"settings\":[")
    backup.settings.forEachIndexed { i, s ->
        if (i > 0) append(',')
        append("{\"key\":").appendJson(s.key)
        append(",\"value\":").appendJson(s.value)
        append('}')
    }
    append("]")

    append(",\"routeModes\":[")
    backup.routeModes.forEachIndexed { i, rm ->
        if (i > 0) append(',')
        append("{\"id\":").appendJson(rm.id)
        append(",\"name\":").appendJson(rm.name)
        append(",\"createdAt\":").append(rm.createdAt)
        append(",\"updatedAt\":").append(rm.updatedAt)
        append('}')
    }
    append("]")

    append(",\"routeCases\":[")
    backup.routeCases.forEachIndexed { i, rc ->
        if (i > 0) append(',')
        append("{\"id\":").appendJson(rc.id)
        append(",\"modeId\":").appendJson(rc.modeId)
        append(",\"position\":").append(rc.position)
        append(",\"caseName\":").appendJson(rc.caseName)
        append(",\"providerId\":").appendJson(rc.providerId)
        append(",\"modelId\":").appendJson(rc.modelId)
        append(",\"effort\":").appendJson(rc.effort)
        append('}')
    }
    append("]")

    append(",\"prompts\":[")
    backup.prompts.forEachIndexed { i, p ->
        if (i > 0) append(',')
        append("{\"id\":").append(p.id)
        append(",\"name\":").appendJson(p.name)
        append(",\"body\":").appendJson(p.body)
        append(",\"enabled\":").append(p.enabled)
        append('}')
    }
    append("]}")
}

fun parseKeylessBackup(rawJson: String): KeylessBackup {
    require(rawJson.length <= MAX_BACKUP_CHARS) { "备份文件超过 20 MiB 上限" }
    val root = Json.parse(rawJson) as? Json.Obj ?: error("备份文件不是有效的 JSON 对象")
    val format = root.reqString("format")
    require(format == BACKUP_FORMAT_V1) { "不支持的备份格式：$format" }
    val version = root.reqLong("version")
    require(version == 1L) { "不支持的备份版本：$version" }
    val exportedAt = root.optLong("exportedAt") ?: 0L

    val providers = root.reqArray("providers").map { item ->
        val o = item as? Json.Obj ?: error("provider 条目不是对象")
        val id = o.reqNonBlankString("id")
        val name = o.reqNonBlankString("name").take(80)
        val kind = normalizeProviderKind(o.optString("kind") ?: "openai")
        val baseUrl = o.reqNonBlankString("baseUrl").trim().trimEnd('/')
        modelsUrl(baseUrl, kind)
        ProviderEntity(
            id = id,
            name = name,
            baseUrl = baseUrl,
            kind = kind,
            createdAt = o.optLong("createdAt") ?: 0L,
            updatedAt = o.optLong("updatedAt") ?: 0L,
            revision = o.optLong("revision") ?: 0L,
        )
    }

    val models = root.reqArray("models").map { item ->
        val o = item as? Json.Obj ?: error("model 条目不是对象")
        val vision = o.optString("vision") ?: "UNKNOWN"
        require(vision in VALID_VISIONS) { "模型 vision 值无效：$vision" }
        ModelEntity(
            id = o.reqNonBlankString("id"),
            providerId = o.reqNonBlankString("providerId"),
            remoteId = o.reqNonBlankString("remoteId"),
            displayName = o.reqNonBlankString("displayName"),
            vision = vision,
            visionSource = o.optString("visionSource") ?: "unknown",
            contextWindow = o.optInt("contextWindow"),
            maxOutput = o.optInt("maxOutput"),
            efforts = o.optString("efforts") ?: "",
            removed = o.optBool("removed") ?: false,
            updatedAt = o.optLong("updatedAt") ?: 0L,
            manual = o.optBool("manual") ?: false,
            hidden = o.optBool("hidden") ?: false,
        )
    }

    val conversations = root.reqArray("conversations").map { item ->
        val o = item as? Json.Obj ?: error("conversation 条目不是对象")
        ConversationEntity(
            id = o.reqNonBlankString("id"),
            title = o.reqString("title").trim().take(120),
            providerId = o.optString("providerId"),
            modelId = o.optString("modelId"),
            createdAt = o.optLong("createdAt") ?: 0L,
            updatedAt = o.optLong("updatedAt") ?: 0L,
            effort = o.optString("effort") ?: "default",
            draftText = "",
            currentLeafId = o.optString("currentLeafId"),
            systemPrompt = (o.optString("systemPrompt") ?: "").take(MAX_SYSTEM_PROMPT_CHARS),
            routeModeId = o.optString("routeModeId"),
            routeCaseId = o.optString("routeCaseId"),
        )
    }

    val messages = root.reqArray("messages").map { item ->
        val o = item as? Json.Obj ?: error("message 条目不是对象")
        val role = o.reqNonBlankString("role")
        require(role in VALID_ROLES) { "消息角色无效：$role" }
        val rawStatus = o.optString("status") ?: "complete"
        require(rawStatus in VALID_STATUSES) { "消息状态无效：$rawStatus" }
        val status = if (rawStatus == "streaming") "interrupted" else rawStatus
        MessageEntity(
            id = o.reqNonBlankString("id"),
            conversationId = o.reqNonBlankString("conversationId"),
            parentId = o.optString("parentId"),
            role = role,
            text = o.optString("text") ?: "",
            createdAt = o.optLong("createdAt") ?: 0L,
            active = o.optBool("active") ?: true,
            status = status,
            reasoning = o.optString("reasoning") ?: "",
            promptTokens = o.optInt("promptTokens")?.takeIf { it >= 0 },
            completionTokens = o.optInt("completionTokens")?.takeIf { it >= 0 },
            actualModelId = o.optString("actualModelId")?.trim()?.take(120)?.ifEmpty { null },
        )
    }

    val settings = root.optArray("settings").mapNotNull { item ->
        val o = item as? Json.Obj ?: error("setting 条目不是对象")
        val key = o.reqNonBlankString("key")
        if (key !in ALLOWED_SETTING_KEYS) return@mapNotNull null
        val value = (o.optString("value") ?: "").let {
            if (key == KEY_GLOBAL_SYSTEM_PROMPT) it.take(MAX_SYSTEM_PROMPT_CHARS) else it.take(64)
        }
        AppSettingEntity(key = key, value = value)
    }
    val settingValues = settings.associate { it.key to it.value }
    ChatParameters.parse(
        temperatureRaw = settingValues[KEY_TEMPERATURE].orEmpty(),
        topPRaw = settingValues[KEY_TOP_P].orEmpty(),
        maxTokensRaw = settingValues[KEY_MAX_TOKENS].orEmpty(),
        contextMessagesRaw = settingValues[KEY_CONTEXT_MESSAGES].orEmpty(),
    )

    val routeModes = root.optArray("routeModes").map { item ->
        val o = item as? Json.Obj ?: error("routeMode 条目不是对象")
        RouteModeEntity(
            id = o.reqNonBlankString("id"),
            name = o.reqNonBlankString("name").take(80),
            createdAt = o.optLong("createdAt") ?: 0L,
            updatedAt = o.optLong("updatedAt") ?: 0L,
        )
    }

    val routeCases = root.optArray("routeCases").map { item ->
        val o = item as? Json.Obj ?: error("routeCase 条目不是对象")
        RouteCaseEntity(
            id = o.reqNonBlankString("id"),
            modeId = o.reqNonBlankString("modeId"),
            position = o.optInt("position") ?: 0,
            caseName = o.reqNonBlankString("caseName").take(40),
            providerId = o.reqNonBlankString("providerId"),
            modelId = o.reqNonBlankString("modelId"),
            effort = o.optString("effort")?.ifBlank { "default" } ?: "default",
        )
    }

    val prompts = root.optArray("prompts").map { item ->
        val o = item as? Json.Obj ?: error("prompt 条目不是对象")
        val id = o.optLong("id") ?: 0L
        require(id >= 0L) { "prompt id 无效：$id" }
        PromptEntity(
            id = id,
            name = o.reqNonBlankString("name").take(80),
            body = (o.optString("body") ?: "").take(MAX_SYSTEM_PROMPT_CHARS),
            enabled = o.optBool("enabled") ?: true,
        )
    }

    return KeylessBackup(exportedAt, providers, models, conversations, messages, settings, routeModes, routeCases, prompts)
}

suspend fun importKeylessBackup(db: AppDb, rawJson: String): BackupSummary =
    withContext(Dispatchers.IO + NonCancellable) {
        val backup = parseKeylessBackup(rawJson)
        db.withTransaction {
            backup.providers.forEach { db.providers().upsert(it) }
            if (backup.models.isNotEmpty()) db.models().upsert(backup.models)
            backup.conversations.forEach { db.chat().upsertConversation(it) }
            backup.messages.forEach { db.chat().upsertMessage(it) }
            backup.settings.forEach { db.settings().upsert(it) }
            backup.routeModes.forEach {
                db.routes().upsertMode(it)
                db.routes().deleteCasesForMode(it.id)
            }
            if (backup.routeCases.isNotEmpty()) db.routes().upsertCases(backup.routeCases)
            backup.prompts.forEach { db.prompts().upsert(it) }
        }
        BackupSummary(
            providers = backup.providers.size,
            models = backup.models.size,
            conversations = backup.conversations.size,
            messages = backup.messages.size,
            routeModes = backup.routeModes.size,
            settings = backup.settings.size,
        )
    }

private fun StringBuilder.appendNullableJson(value: String?): StringBuilder =
    if (value == null) append("null") else appendJson(value)

private fun StringBuilder.appendJson(value: String): StringBuilder {
    append('"')
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch.code < 32) append("\\u%04x".format(ch.code)) else append(ch)
        }
    }
    return append('"')
}

private fun Json.Obj.reqString(key: String): String =
    (map[key] as? Json.Str)?.value ?: error("备份缺少字符串字段：$key")

private fun Json.Obj.reqNonBlankString(key: String): String =
    reqString(key).trim().also { require(it.isNotEmpty()) { "备份字段为空：$key" } }

private fun Json.Obj.optString(key: String): String? = when (val v = map[key]) {
    null, Json.Null -> null
    is Json.Str -> v.value
    else -> error("备份字段不是字符串：$key")
}

private fun Json.Obj.reqLong(key: String): Long =
    (map[key] as? Json.Num)?.value?.toLong() ?: error("备份缺少数字字段：$key")

private fun Json.Obj.optLong(key: String): Long? = when (val v = map[key]) {
    null, Json.Null -> null
    is Json.Num -> v.value.toLong()
    else -> error("备份字段不是数字：$key")
}

private fun Json.Obj.optInt(key: String): Int? = optLong(key)?.toInt()

private fun Json.Obj.optBool(key: String): Boolean? = when (val v = map[key]) {
    null, Json.Null -> null
    is Json.Bool -> v.value
    else -> error("备份字段不是布尔值：$key")
}

private fun Json.Obj.reqArray(key: String): List<Json> =
    (map[key] as? Json.Arr)?.items ?: error("备份缺少数组字段：$key")

private fun Json.Obj.optArray(key: String): List<Json> = when (val v = map[key]) {
    null, Json.Null -> emptyList()
    is Json.Arr -> v.items
    else -> error("备份字段不是数组：$key")
}
