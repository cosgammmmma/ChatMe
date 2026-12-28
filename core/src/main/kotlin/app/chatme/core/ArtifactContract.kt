package app.chatme.core

/**
 * Pure JVM contract for in-place updatable checklist artifacts stored per conversation.
 * Plugins depend only on [ArtifactStore]; persistence and admission stay in the host.
 */
data class ChecklistArtifactItem(
    val id: String,
    val text: String,
    val done: Boolean = false,
    val category: String = CATEGORY_REQUIRED,
    val priority: String = "normal",
    val due: String? = null,
) {
    init {
        require(id.isNotBlank() && id.length <= 64) { "清单项 ID 无效" }
        require(text.isNotBlank() && text.length <= MAX_ITEM_TEXT_CHARS) { "清单项内容无效" }
        require(category in VALID_CATEGORIES) { "清单项分类无效：$category" }
        require(priority in VALID_PRIORITIES) { "清单项优先级无效：$priority" }
    }

    companion object {
        const val CATEGORY_REQUIRED = "required"
        const val CATEGORY_EXTRA = "extra"
        const val MAX_ITEM_TEXT_CHARS = 200
        val VALID_CATEGORIES = setOf(CATEGORY_REQUIRED, CATEGORY_EXTRA)
        val VALID_PRIORITIES = setOf("high", "normal", "low")
    }
}

data class ChecklistArtifactPayload(
    val title: String,
    val items: List<ChecklistArtifactItem>,
) {
    init {
        require(title.isNotBlank() && title.length <= MAX_TITLE_CHARS) { "清单标题无效" }
        require(items.size <= MAX_ITEMS) { "清单项数不能超过 $MAX_ITEMS" }
    }

    val doneCount: Int get() = items.count { it.done }

    fun toJson(): String = buildString {
        append("{\"title\":").appendEscapedJson(title)
        append(",\"items\":[")
        items.forEachIndexed { idx, item ->
            if (idx > 0) append(',')
            append("{\"id\":").appendEscapedJson(item.id)
            append(",\"text\":").appendEscapedJson(item.text)
            append(",\"done\":").append(item.done)
            append(",\"category\":").appendEscapedJson(item.category)
            append(",\"priority\":").appendEscapedJson(item.priority)
            if (item.due != null) {
                append(",\"due\":").appendEscapedJson(item.due)
            }
            append('}')
        }
        append("]}")
    }

    fun toMarkdown(): String = buildString {
        append("### ").append(title).append('\n')
        val required = items.filter { it.category == ChecklistArtifactItem.CATEGORY_REQUIRED }
        val extra = items.filter { it.category == ChecklistArtifactItem.CATEGORY_EXTRA }
        if (required.isNotEmpty() && extra.isNotEmpty()) {
            append("\n**通知要求**\n")
            required.forEach { appendItemMarkdown(it) }
            append("\n**额外建议**\n")
            extra.forEach { appendItemMarkdown(it) }
        } else {
            items.forEach { appendItemMarkdown(it) }
        }
    }.trimEnd()

    private fun StringBuilder.appendItemMarkdown(item: ChecklistArtifactItem) {
        append("- [").append(if (item.done) "x" else " ").append("] ").append(item.text)
        if (!item.due.isNullOrBlank()) append("（截止：").append(item.due).append('）')
        append('\n')
    }

    companion object {
        const val MAX_TITLE_CHARS = 80
        const val MAX_ITEMS = 60

        fun parse(raw: String): ChecklistArtifactPayload {
            val root = Json.parse(raw) as? Json.Obj ?: throw IllegalArgumentException("清单产物 JSON 无效")
            val title = (root.map["title"] as? Json.Str)?.value?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("清单产物缺少标题")
            val arr = root.map["items"] as? Json.Arr ?: throw IllegalArgumentException("清单产物缺少 items 数组")
            val items = arr.items.mapIndexed { idx, node ->
                val obj = node as? Json.Obj ?: throw IllegalArgumentException("清单项不是对象")
                val id = (obj.map["id"] as? Json.Str)?.value?.trim()?.takeIf { it.isNotEmpty() } ?: "item-${idx + 1}"
                val text = (obj.map["text"] as? Json.Str)?.value?.trim()?.takeIf { it.isNotEmpty() }
                    ?: throw IllegalArgumentException("清单项缺少 text")
                val done = (obj.map["done"] as? Json.Bool)?.value ?: false
                val category = (obj.map["category"] as? Json.Str)?.value?.trim()?.lowercase()
                    ?.takeIf { it in ChecklistArtifactItem.VALID_CATEGORIES }
                    ?: ChecklistArtifactItem.CATEGORY_REQUIRED
                val priority = (obj.map["priority"] as? Json.Str)?.value?.trim()?.lowercase()
                    ?.takeIf { it in ChecklistArtifactItem.VALID_PRIORITIES }
                    ?: "normal"
                val due = (obj.map["due"] as? Json.Str)?.value?.trim()?.takeIf { it.isNotEmpty() }?.take(40)
                ChecklistArtifactItem(id, text.take(ChecklistArtifactItem.MAX_ITEM_TEXT_CHARS), done, category, priority, due)
            }
            return ChecklistArtifactPayload(title.take(MAX_TITLE_CHARS), items)
        }
    }
}

data class ChecklistArtifactSnapshot(
    val artifactId: String,
    val title: String,
    val version: Int,
    val payload: ChecklistArtifactPayload,
)

data class ChecklistArtifactUpsertRequest(
    val artifactId: String = DEFAULT_ARTIFACT_ID,
    val title: String,
    val items: List<ChecklistArtifactItem>,
    val replaceAll: Boolean = false,
) {
    init {
        require(ARTIFACT_ID_PATTERN.matches(artifactId)) { "清单 artifact_id 无效：$artifactId" }
        require(title.isNotBlank() && title.length <= ChecklistArtifactPayload.MAX_TITLE_CHARS) { "清单标题无效" }
        require(items.isNotEmpty() && items.size <= ChecklistArtifactPayload.MAX_ITEMS) {
            "清单条目数量需在 1..${ChecklistArtifactPayload.MAX_ITEMS} 之间"
        }
    }

    companion object {
        const val DEFAULT_ARTIFACT_ID = "checklist-main"
    }
}

/**
 * Pure merge engine that updates a checklist artifact in place while preserving user-checked items.
 */
object ChecklistArtifactMerge {
    private fun normalizeKey(text: String): String =
        text.replace(Regex("\\s+"), " ").trim().lowercase()

    fun merge(
        existing: ChecklistArtifactSnapshot?,
        request: ChecklistArtifactUpsertRequest,
    ): ChecklistArtifactSnapshot {
        val nextVersion = (existing?.version ?: 0) + 1
        val merged = mutableListOf<ChecklistArtifactItem>()
        val byKey = LinkedHashMap<String, Int>()
        val usedIds = hashSetOf<String>()

        if (existing != null && !request.replaceAll) {
            existing.payload.items.forEach { old ->
                val key = normalizeKey(old.text)
                if (key !in byKey) {
                    byKey[key] = merged.size
                    merged += old
                    usedIds += old.id
                }
            }
        } else if (existing != null) {
            // Even when replacing the item list, preserve checked state for matching items.
            val oldDone = existing.payload.items.associate { normalizeKey(it.text) to it.done }
            request.items.forEach { incoming ->
                val key = normalizeKey(incoming.text)
                if (key !in byKey && merged.size < ChecklistArtifactPayload.MAX_ITEMS) {
                    val id = uniqueId(incoming.id, usedIds, merged.size + 1)
                    byKey[key] = merged.size
                    merged += incoming.copy(id = id, done = incoming.done || (oldDone[key] == true))
                    usedIds += id
                }
            }
            return ChecklistArtifactSnapshot(
                artifactId = request.artifactId,
                title = request.title,
                version = nextVersion,
                payload = ChecklistArtifactPayload(request.title, merged),
            )
        }

        request.items.forEach { incoming ->
            val key = normalizeKey(incoming.text)
            val existingIdx = byKey[key]
            if (existingIdx != null) {
                val old = merged[existingIdx]
                merged[existingIdx] = old.copy(
                    done = old.done || incoming.done,
                    category = incoming.category,
                    priority = if (incoming.priority != "normal") incoming.priority else old.priority,
                    due = incoming.due ?: old.due,
                )
            } else if (merged.size < ChecklistArtifactPayload.MAX_ITEMS) {
                val id = uniqueId(incoming.id, usedIds, merged.size + 1)
                byKey[key] = merged.size
                merged += incoming.copy(id = id)
                usedIds += id
            }
        }

        return ChecklistArtifactSnapshot(
            artifactId = request.artifactId,
            title = request.title,
            version = nextVersion,
            payload = ChecklistArtifactPayload(request.title, merged),
        )
    }

    fun toggleItem(
        existing: ChecklistArtifactSnapshot,
        itemId: String,
    ): ChecklistArtifactSnapshot {
        var found = false
        val updated = existing.payload.items.map { item ->
            if (item.id == itemId) {
                found = true
                item.copy(done = !item.done)
            } else {
                item
            }
        }
        require(found) { "未找到指定清单项：$itemId" }
        return existing.copy(
            version = existing.version + 1,
            payload = existing.payload.copy(items = updated),
        )
    }

    private fun uniqueId(preferred: String, used: Set<String>, fallbackIndex: Int): String {
        if (preferred !in used) return preferred
        var seq = fallbackIndex
        while ("item-$seq" in used) seq++
        return "item-$seq"
    }
}

internal val ARTIFACT_ID_PATTERN = Regex("[a-zA-Z0-9_.:-]{1,64}")

/** Bound to one conversation and epoch. Replacement writes return the committed version. */
interface ArtifactStore {
    suspend fun upsertChecklist(request: ChecklistArtifactUpsertRequest): ChecklistArtifactSnapshot
    suspend fun upsertDraft(request: DraftArtifactUpsertRequest): Int
    suspend fun upsertCalendarEvent(request: CalendarEventArtifactUpsertRequest): Int
}

internal fun StringBuilder.appendEscapedJson(value: String): StringBuilder {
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
