package app.chatme.data

import androidx.room.withTransaction
import app.chatme.core.Json
import app.chatme.core.SkillFormat
import app.chatme.net.modelsUrl
import app.chatme.net.normalizeProviderKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

const val BACKUP_FORMAT_V2 = "chatme_backup_v2"
const val CONVERSATION_EXPORT_FORMAT_V2 = "chatme_conversation_v2"

// Never serialize arbitrary exception details, server text or credentials.
private val safeFailure = Regex("HTTP [1-5][0-9]{2}|网络读写超时|无法解析服务地址|网络连接中断|服务返回流式错误|请求失败")
private fun MessageEntity.exportFailure(): String? = if (role == "assistant" && status == "failed") {
    failureSummary?.takeIf(safeFailure::matches) ?: "请求失败"
} else null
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
    KEY_DEFAULT_MODEL, KEY_DEFAULT_EFFORT, KEY_DEFAULT_CASE,
    KEY_WEB_NATIVE_SEARCH, KEY_WEB_SEARCH_BACKEND, KEY_WEB_SEARCH_ENDPOINT, KEY_WEB_AUTO_ALLOW_READ_NETWORK,
)

data class BackupSkill(
    val name: String,
    val enabled: Boolean,
    val source: String,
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
    val userSkills: List<BackupSkill> = emptyList(),
    val artifacts: List<ArtifactEntity> = emptyList(),
)

data class BackupSummary(
    val providers: Int,
    val models: Int,
    val conversations: Int,
    val messages: Int,
    val routeModes: Int,
    val settings: Int,
    val userSkills: Int = 0,
    val skillMergeFailed: Boolean = false,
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
        if (msg.toolTrace != "[]") append(msg.toolLabels().prependIndent()).append("\n\n")
        msg.exportFailure()?.let { append(it).append("\n\n") }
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
    append("{\"format\":").appendJson(CONVERSATION_EXPORT_FORMAT_V2)
    append(",\"version\":2")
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
        if (msg.toolTrace != "[]") append(",\"toolTrace\":").append(msg.history().traceJson())
        msg.exportFailure()?.let { append(",\"failureSummary\":").appendJson(it) }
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

suspend fun exportKeylessBackup(
    db: AppDb,
    exportedAt: Long = System.currentTimeMillis(),
    conversationIds: Set<String>? = null,
    userSkills: List<BackupSkill> = emptyList(),
): KeylessBackup =
    withContext(Dispatchers.IO) {
        validateBackupSkills(userSkills)
        db.withTransaction {
            val conversations = db.chat().allConversations().filter { conversationIds == null || it.id in conversationIds }
            require(conversationIds == null || (conversationIds.isNotEmpty() && conversations.size == conversationIds.size)) {
                "所选对话已变化，请重新选择"
            }
            val messages = if (conversationIds == null) db.chat().allMessages() else {
                conversationIds.sorted().flatMap { db.chat().messages(it) }
            }
            KeylessBackup(
                exportedAt = exportedAt,
                providers = db.providers().all(),
                models = db.models().all(),
                conversations = conversations.map { it.copy(draftText = "") },
                messages = messages.map {
                    if (it.status == "streaming") {
                        it.copy(status = "interrupted", toolTrace = it.normalizeInterruptedTrace("备份时回复未完成，已中止"))
                    } else it
                },
                settings = db.settings().all().filter { it.key in ALLOWED_SETTING_KEYS },
                routeModes = db.routes().allModes(),
                routeCases = db.routes().allCases(),
                prompts = db.prompts().all(),
                userSkills = userSkills,
                artifacts = db.artifacts().all(),
            )
        }
    }

private const val MAX_BACKUP_SKILLS = 100

private fun validateBackupSkills(skills: List<BackupSkill>) {
    require(skills.size <= MAX_BACKUP_SKILLS) { "自定义技能数量超过上限（$MAX_BACKUP_SKILLS）" }
    val seen = hashSetOf<String>()
    for (item in skills) {
        val bytes = item.source.encodeToByteArray(throwOnInvalidSequence = true)
        require(bytes.size in 1..SkillFormat.MAX_BYTES) { "自定义技能超出大小限制：${item.name}" }
        val parsed = SkillFormat.parse(item.source)
        require(parsed.name == item.name) { "自定义技能名称与原文不一致：${item.name}" }
        require(seen.add(parsed.name)) { "备份包含重复自定义技能：${parsed.name}" }
    }
}

fun serializeKeylessBackup(backup: KeylessBackup): String = buildString {
    append("{\"format\":").appendJson(BACKUP_FORMAT_V2)
    append(",\"version\":2")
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
        if (m.toolTrace != "[]") append(",\"toolTrace\":").append(m.history().traceJson())
        m.exportFailure()?.let { append(",\"failureSummary\":").appendJson(it) }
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
    append("]")
    if (backup.userSkills.isNotEmpty()) {
        validateBackupSkills(backup.userSkills)
        append(",\"userSkills\":[")
        backup.userSkills.forEachIndexed { i, skill ->
            if (i > 0) append(',')
            append("{\"name\":").appendJson(skill.name)
            append(",\"enabled\":").append(skill.enabled)
            append(",\"source\":").appendJson(skill.source)
            append('}')
        }
        append("]")
    }
    if (backup.artifacts.isNotEmpty()) {
        append(",\"artifacts\":[")
        backup.artifacts.forEachIndexed { i, a ->
            validateArtifactEntity(a)
            if (i > 0) append(',')
            append("{\"conversationId\":").appendJson(a.conversationId)
            append(",\"artifactId\":").appendJson(a.artifactId)
            append(",\"type\":").appendJson(a.type)
            append(",\"title\":").appendJson(a.title)
            append(",\"version\":").append(a.version)
            append(",\"payloadJson\":").appendJson(a.payloadJson)
            append(",\"sourceReplyId\":").appendNullableJson(a.sourceReplyId)
            append(",\"updatedAt\":").append(a.updatedAt)
            append('}')
        }
        append("]")
    }
    append("}")
}.also(::checkBackupSize)

private fun checkBackupSize(json: String) {
    // Keep the export limit identical to the document picker's byte limit, including CJK text.
    if (json.length <= MAX_BACKUP_CHARS / 3) return
    require(json.length <= MAX_BACKUP_CHARS && json.encodeToByteArray().size <= MAX_BACKUP_CHARS) {
        "备份文件超过 20 MiB 上限，请按对话分批备份"
    }
}

/** Validate all branches, including inactive ones, without recursing on long conversations. */
private fun validateBackupBranches(conversations: List<ConversationEntity>, messages: List<MessageEntity>) {
    val chats = conversations.associateBy { it.id }
    val byId = messages.associateBy { it.id }
    require(chats.size == conversations.size) { "备份包含重复对话 ID" }
    require(byId.size == messages.size) { "备份包含重复消息 ID" }
    for (chat in conversations) {
        require(chat.currentLeafId == null || byId[chat.currentLeafId]?.conversationId == chat.id) {
            "备份中的当前分支不存在或属于其他对话"
        }
    }
    // Reaching a node from a previous walk is a shared ancestor. Only a repeat in this walk is a cycle.
    val firstWalk = hashMapOf<String, String>()
    for (message in messages) {
        require(message.conversationId in chats) { "备份中的消息缺少所属对话" }
        var node: MessageEntity = message
        while (true) {
            val origin = firstWalk.putIfAbsent(node.id, message.id)
            require(origin != message.id) { "备份中的消息分支存在循环" }
            if (origin != null) break
            val parentId = node.parentId ?: break
            node = requireNotNull(byId[parentId]) { "备份中的消息缺少父消息" }
            require(node.conversationId == message.conversationId) { "备份中的父消息属于其他对话" }
        }
    }
}

fun parseKeylessBackup(rawJson: String): KeylessBackup {
    checkBackupSize(rawJson)
    val root = Json.parse(rawJson, uniqueKeys = true) as? Json.Obj ?: error("备份文件不是有效的 JSON 对象")
    val format = root.reqString("format")
    require(format == BACKUP_FORMAT_V2) { "不支持的备份格式：$format" }
    require(root.map["version"] == Json.Num(2.0)) { "不支持的备份版本" }
    require(root.optBool("includesKeys") != true) { "仅支持无密钥备份" }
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
            failureSummary = o.optString("failureSummary")?.also {
                require(role == "assistant" && status == "failed" && safeFailure.matches(it)) { "失败摘要无效" }
            },
            toolTrace = if ("toolTrace" in o.map) {
                require(role == "assistant") { "只有助手回复可含工具记录" }
                val parsed = readTrace(o.reqArray("toolTrace"))
                val normalized = if (rawStatus == "streaming") {
                    parsed.map {
                        if (it.status == STEP_STATUS_RUNNING) {
                            it.copy(status = STEP_STATUS_STOPPED, error = it.error.ifBlank { "备份时回复未完成，已中止" })
                        } else it
                    }
                } else parsed
                normalized.traceJson()
            } else "[]",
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
            when (key) {
                in webKeys -> it.also { value -> validateWebField(key, value) }
                KEY_GLOBAL_SYSTEM_PROMPT -> it.take(MAX_SYSTEM_PROMPT_CHARS)
                else -> it.take(64)
            }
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

    val userSkills = root.optArray("userSkills").map { item ->
        val o = item as? Json.Obj ?: error("userSkill 条目不是对象")
        val name = o.reqNonBlankString("name")
        val source = o.reqString("source")
        val enabled = o.optBool("enabled") ?: false
        BackupSkill(name = name, enabled = enabled, source = source)
    }
    validateBackupSkills(userSkills)

    val artifacts = root.optArray("artifacts").map { item ->
        val o = item as? Json.Obj ?: error("artifact 条目不是对象")
        ArtifactEntity(
            conversationId = o.reqNonBlankString("conversationId"),
            artifactId = o.reqNonBlankString("artifactId"),
            type = o.reqNonBlankString("type"),
            title = o.reqNonBlankString("title"),
            version = o.optInt("version") ?: 1,
            payloadJson = o.reqString("payloadJson"),
            sourceReplyId = o.optString("sourceReplyId"),
            updatedAt = o.optLong("updatedAt") ?: exportedAt,
        ).also(::validateArtifactEntity)
    }
    val conversationIds = conversations.mapTo(hashSetOf()) { it.id }
    require(artifacts.all { it.conversationId in conversationIds }) { "备份产物引用了不存在的对话" }
    require(artifacts.distinctBy { it.conversationId to it.artifactId }.size == artifacts.size) { "备份包含重复产物" }

    validateBackupBranches(conversations, messages)
    require(providers.distinctBy { it.id }.size == providers.size && models.distinctBy { it.id }.size == models.size &&
        models.distinctBy { it.providerId to it.remoteId }.size == models.size &&
        routeModes.distinctBy { it.id }.size == routeModes.size && routeCases.distinctBy { it.id }.size == routeCases.size &&
        prompts.distinctBy { it.id }.size == prompts.size && settings.distinctBy { it.key }.size == settings.size) {
        "备份包含重复服务、模型、路由、提示词或设置"
    }
    return KeylessBackup(exportedAt, providers, models, conversations, messages, settings, routeModes, routeCases, prompts, userSkills, artifacts)
}

enum class ConflictChoice { LOCAL, BACKUP }

class RestorePreview internal constructor(
    internal val incoming: KeylessBackup,
    internal val local: KeylessBackup,
    internal val attachments: List<AttachmentEntity>,
    internal val epoch: Long,
    internal val localSkills: Map<String, BackupSkill>,
    val differences: List<String>,
)

private suspend fun AppDb.localRows() = KeylessBackup(0, providers().all(), models().all(),
    chat().allConversations(), chat().allMessages(), settings().all(), routes().allModes(), routes().allCases(), prompts().all(),
    artifacts = artifacts().all())

internal suspend fun previewRestore(
    db: AppDb,
    raw: String,
    localSkills: List<BackupSkill> = emptyList(),
): RestorePreview = withContext(Dispatchers.IO) {
    val epoch = db.admission.ticket()
    val backup = parseKeylessBackup(raw)
    val (local, files) = db.withTransaction { db.localRows() to db.chat().allAttachments() }
    val rows = local.messages.associateBy { it.id }
    val attached = files.groupBy { it.messageId }
    val prompts = local.prompts.associateBy { it.id }
    val skillsByName = localSkills.associateBy { it.name }
    val differences = mutableListOf<String>()
    for (row in backup.messages) {
        val old = rows[row.id] ?: continue
        require(old.conversationId == row.conversationId && old.role == row.role && old.parentId == row.parentId) {
            "消息 ${row.id} 的所属会话、角色或父节点不同，无法安全合并"
        }
        if (old.copy(active = row.active) != row) {
            val names = attached[row.id].orEmpty().joinToString { it.name }
            differences += "消息 ${row.id}\n本机：${old.describe()}\n备份：${row.describe()}" +
                if (names.isEmpty()) "" else "\n本机附件：$names；采用备份将保留原分支，另建无附件分支。"
        }
    }
    for (prompt in backup.prompts) {
        val old = prompts[prompt.id] ?: continue
        if (old != prompt) differences += "提示词 ${prompt.id}\n本机：${old.describe()}\n备份：${prompt.describe()}"
    }
    for (skill in backup.userSkills) {
        val old = skillsByName[skill.name] ?: continue
        if (old != skill) differences += "自定义技能 ${skill.name}\n本机：${old.describe()}\n备份：${skill.describe()}"
    }
    RestorePreview(backup, local, files, epoch, skillsByName, differences)
}

private fun MessageEntity.describe() = "$status · $createdAt · ${actualModelId.orEmpty()}\n$text\n推理：$reasoning\n工具：$toolTrace\n" +
    "用量：${promptTokens ?: "—"}/${completionTokens ?: "—"} ${failureSummary.orEmpty()}"

private fun PromptEntity.describe() = "$name（${if (enabled) "已启用" else "已停用"}）\n$body"

private fun BackupSkill.describe() = "$name（${if (enabled) "已启用" else "已停用"}，${source.encodeToByteArray().size} 字节）"

internal suspend fun importKeylessBackup(db: AppDb, rawJson: String): BackupSummary =
    applyRestore(db, previewRestore(db, rawJson), null)

internal suspend fun applyRestore(
    db: AppDb,
    preview: RestorePreview,
    choice: ConflictChoice?,
    restoreSkills: (suspend (List<BackupSkill>, ConflictChoice?) -> Int)? = null,
): BackupSummary =
    withContext(Dispatchers.IO + NonCancellable) {
        require(choice != null || preview.differences.isEmpty()) { "请先确认备份冲突" }
        val backup = preview.incoming
        val locals = preview.local.messages.associateBy { it.id }
        val localPrompts = preview.local.prompts.associateBy { it.id }
        val attached = preview.attachments.mapNotNullTo(hashSetOf()) { it.messageId }
        val byConversation = backup.messages.groupBy { it.conversationId }
        db.admission.restore { committed -> db.withTransaction {
            val chat = db.chat()
            require(preview.epoch == db.admission.restored.value && db.localRows() == preview.local &&
                chat.allAttachments() == preview.attachments) { "预览后本机数据已变化，请重新导入" }
            require(!chat.hasStreamingMessages()) { "请等待回复完成或先停止生成，再恢复备份" }
            backup.providers.forEach { provider ->
                // A key is stored separately and bound to the local ID. Never redirect it on restore.
                val local = db.providers().get(provider.id)
                require(local == null || (local.baseUrl.trimEnd('/') == provider.baseUrl &&
                    normalizeProviderKind(local.kind) == provider.kind)) {
                    "备份服务与本机同 ID 服务的地址或协议不同，请先核对服务设置"
                }
                db.providers().upsert(provider)
            }
            for (model in backup.models) {
                require(db.providers().get(model.providerId) != null) { "备份模型缺少所属服务" }
                val old = db.models().get(model.id)
                require(old == null || old.providerId == model.providerId && old.remoteId == model.remoteId) { "同 ID 模型指向不同服务或远端模型" }
                val duplicate = db.models().byRemoteId(model.providerId, model.remoteId)
                require(duplicate == null || duplicate.id == model.id) { "远端模型与本机 ID 不一致" }
            }
            if (backup.models.isNotEmpty()) db.models().upsert(backup.models)
            backup.conversations.forEach { conversation ->
                val id = conversation.id
                val local = chat.conversation(id)
                val incoming = byConversation[id].orEmpty()
                incoming.map { it.id }.chunked(500).forEach { ids ->
                    require(!chat.hasMessageConflict(id, ids)) { "备份消息 ID 已被其他本机对话使用" }
                }
                val fork = mutableMapOf<String, String>()
                if (choice == ConflictChoice.BACKUP) {
                    val children = incoming.groupBy { it.parentId }
                    val queue = ArrayDeque(incoming.filter { it.id in attached && locals[it.id]?.copy(active = it.active) != it })
                    while (queue.isNotEmpty()) {
                        val item = queue.removeFirst()
                        if (item.id in fork) continue
                        fork[item.id] = java.util.UUID.randomUUID().toString()
                        queue.addAll(children[item.id].orEmpty())
                    }
                }
                val merged = incoming.map { row ->
                    if (choice == ConflictChoice.LOCAL) locals[row.id] ?: row
                    else row.copy(id = fork[row.id] ?: row.id, parentId = fork[row.parentId] ?: row.parentId)
                }
                val path = resolveBranchPath(merged, fork[conversation.currentLeafId] ?: conversation.currentLeafId)
                chat.upsertConversation(conversation.copy(
                    draftText = local?.draftText.orEmpty(),
                    currentLeafId = path.lastOrNull()?.id ?: local?.currentLeafId,
                ))
                if (path.isNotEmpty()) {
                    val active = path.mapTo(hashSetOf()) { it.id }
                    chat.deactivateAllMessages(id)
                    merged.forEach { chat.upsertMessage(it.copy(active = it.id in active)) }
                }
            }
            if (backup.settings.any { it.key in webKeys }) {
                val local = preview.local.settings.associate { it.key to it.value }
                val merged = webConfig(local + backup.settings.associate { it.key to it.value })
                require(webConfig(local).target == merged.target || !db.admission.hasSearchSecret()) {
                    "备份搜索目标不同，请先清除本机搜索密钥再恢复"
                }
            }
            backup.settings.forEach { db.settings().upsert(it) }
            val localCases = preview.local.routeCases.associateBy { it.id }
            val modes = backup.routeModes.mapTo(hashSetOf()) { it.id }
            backup.routeCases.forEach { row ->
                require(row.modeId in modes) { "路由情况缺少所属模式" }
                require(localCases[row.id]?.modeId?.let { it == row.modeId } != false) { "路由情况归属冲突" }
                require(db.models().get(row.modelId)?.providerId == row.providerId) { "路由模型与服务不匹配" }
            }
            backup.routeModes.forEach {
                db.routes().upsertMode(it)
                db.routes().deleteCasesForMode(it.id)
            }
            if (backup.routeCases.isNotEmpty()) db.routes().upsertCases(backup.routeCases)
            backup.prompts.forEach { if (choice != ConflictChoice.LOCAL || it.id !in localPrompts) db.prompts().upsert(it) }
            val localArtifacts = preview.local.artifacts.associateBy { it.conversationId to it.artifactId }
            backup.artifacts.forEach {
                if (choice != ConflictChoice.LOCAL || (it.conversationId to it.artifactId) !in localArtifacts) {
                    db.artifacts().upsert(it)
                }
            }
        }
            committed()
            val summary = BackupSummary(
                providers = backup.providers.size,
                models = backup.models.size,
                conversations = backup.conversations.size,
                messages = backup.messages.size,
                routeModes = backup.routeModes.size,
                settings = backup.settings.size,
            )
            if (backup.userSkills.isEmpty() || restoreSkills == null) return@restore summary
            try {
                summary.copy(userSkills = restoreSkills(backup.userSkills, choice))
            } catch (_: java.io.IOException) {
                summary.copy(skillMergeFailed = true)
            } catch (_: IllegalArgumentException) {
                summary.copy(skillMergeFailed = true)
            } catch (failure: IllegalStateException) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                summary.copy(skillMergeFailed = true)
            }
        }
    }

private fun StringBuilder.appendNullableJson(value: String?): StringBuilder =
    if (value == null) append("null") else appendJson(value)

internal fun StringBuilder.appendJson(value: String): StringBuilder {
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
