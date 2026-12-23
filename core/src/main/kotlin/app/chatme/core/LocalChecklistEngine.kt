package app.chatme.core

/**
 * Pure local, side-effect-free checklist and to-do draft organizer.
 * Never writes to external systems or storage; returns structured JSON + copyable Markdown.
 */
object LocalChecklistEngine {
    private const val MAX_TITLE_LENGTH = 80
    private const val MAX_ITEMS = 50
    private const val MAX_ITEM_LENGTH = 200

    private val leadingMarker = Regex("""^(?:[-*•·▪︎▫︎]\s*|\[\s*[xX✓✔]?\s*\]\s*|\d+[.、)）]\s*|[①②③④⑤⑥⑦⑧⑨⑩]\s*)+""")
    private val checkedPrefix = Regex("""^(?:(?:[-*•·]\s*|\d+[.、)）]\s*)*)\[\s*[xX✓✔]\s*\]|^(?:已完成|✅|☑️)\s*[:：]?""")
    private val highPriorityHint = Regex("""(紧急|立刻|马上|尽快|务必|必须|高优先|p0|p1|urgent|asap|重要)""", RegexOption.IGNORE_CASE)
    private val lowPriorityHint = Regex("""(以后|有空|可选|低优先|不急|p3|later|optional)""", RegexOption.IGNORE_CASE)
    private val dueHint = Regex("""(\d{4}-\d{1,2}-\d{1,2}|\d{1,2}月\d{1,2}[日号]?|\d{1,2}/\d{1,2}|今天|明天|后天|大后天|今晚|本周[一二三四五六日天]?|下周[一二三四五六日天]?|周[一二三四五六日天]|星期[一二三四五六日天]|月底|年底)""")

    data class ChecklistItem(
        val text: String,
        val done: Boolean,
        val priority: String,
        val due: String?,
        val order: Int,
    )

    data class PreparedChecklist(
        val preview: String,
        val execute: () -> String,
    )

    fun prepare(args: Json.Obj): PreparedChecklist {
        val allowed = setOf("title", "items", "raw_text", "sort_by")
        require(args.map.keys.all { it in allowed }) { "清单整理工具包含未知参数" }

        val title = (args.map["title"] as? Json.Str)?.value?.trim()?.ifEmpty { null } ?: "待办清单"
        require(args.map["title"] == null || args.map["title"] is Json.Str) { "title 必须为字符串" }
        require(title.length <= MAX_TITLE_LENGTH) { "清单标题过长" }

        val sortBy = (args.map["sort_by"] as? Json.Str)?.value?.trim()?.lowercase() ?: "priority"
        require(args.map["sort_by"] == null || sortBy in setOf("priority", "original")) {
            "sort_by 仅支持 priority 或 original"
        }

        val rawEntries = extractRawEntries(args)
        require(rawEntries.isNotEmpty()) { "至少需要提供一条待办事项（通过 items 或 raw_text）" }
        require(rawEntries.size <= MAX_ITEMS) { "单次最多整理 $MAX_ITEMS 条待办事项" }

        return PreparedChecklist("整理清单：$title（${rawEntries.size} 项）") {
            organize(title, rawEntries, sortBy)
        }
    }

    private fun extractRawEntries(args: Json.Obj): List<String> {
        val collected = mutableListOf<String>()
        args.map["items"]?.let { node ->
            val arr = node as? Json.Arr ?: throw IllegalArgumentException("items 必须为字符串数组")
            arr.items.forEach { elem ->
                val text = (elem as? Json.Str)?.value?.trim()
                    ?: throw IllegalArgumentException("items 中的每一项都必须为字符串")
                if (text.isNotEmpty()) collected += text
            }
        }
        args.map["raw_text"]?.let { node ->
            val text = (node as? Json.Str)?.value ?: throw IllegalArgumentException("raw_text 必须为字符串")
            text.split('\n', '\r', ';', '；').map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
                collected += line
            }
        }
        return collected
    }

    fun parseRawText(rawText: String, sortBy: String = "priority"): List<ChecklistItem> {
        require(sortBy in setOf("priority", "original")) { "sort_by 仅支持 priority 或 original" }
        val lines = rawText.split('\n', '\r', ';', '；').map { it.trim() }.filter { it.isNotEmpty() }
        require(lines.isNotEmpty()) { "至少需要提供一条待办事项" }
        require(lines.size <= MAX_ITEMS) { "单次最多整理 $MAX_ITEMS 条待办事项" }
        return parseAndSort(lines, sortBy).first
    }

    private fun parseAndSort(rawEntries: List<String>, sortBy: String): Pair<List<ChecklistItem>, Int> {
        val seen = linkedSetOf<String>()
        var duplicatesRemoved = 0
        val parsed = mutableListOf<ChecklistItem>()

        rawEntries.forEachIndexed { idx, raw ->
            val done = checkedPrefix.containsMatchIn(raw)
            val cleaned = raw
                .replace(Regex("""^(?:✅|☑️|已完成[:：]?)\s*"""), "")
                .replace(leadingMarker, "")
                .replace(Regex("""\s+"""), " ")
                .trim()
                .take(MAX_ITEM_LENGTH)
            if (cleaned.isEmpty()) return@forEachIndexed
            val dedupKey = cleaned.lowercase()
            if (!seen.add(dedupKey)) {
                duplicatesRemoved++
                return@forEachIndexed
            }
            val priority = when {
                highPriorityHint.containsMatchIn(cleaned) -> "high"
                lowPriorityHint.containsMatchIn(cleaned) -> "low"
                else -> "normal"
            }
            val due = dueHint.find(cleaned)?.value
            parsed += ChecklistItem(
                text = cleaned,
                done = done,
                priority = priority,
                due = due,
                order = idx,
            )
        }

        val sorted = when (sortBy) {
            "priority" -> parsed.sortedWith(
                compareBy<ChecklistItem> { it.done }
                    .thenBy { priorityRank(it.priority) }
                    .thenBy { it.due == null }
                    .thenBy { it.order },
            )
            else -> parsed.sortedWith(compareBy<ChecklistItem> { it.done }.thenBy { it.order })
        }
        return sorted to duplicatesRemoved
    }

    private fun organize(title: String, rawEntries: List<String>, sortBy: String): String {
        val (sorted, duplicatesRemoved) = parseAndSort(rawEntries, sortBy)

        val openCount = sorted.count { !it.done }
        val doneCount = sorted.count { it.done }
        val markdown = buildMarkdown(title, sorted)

        val jsonItems = Json.Arr(
            sorted.map { item ->
                val fields = linkedMapOf<String, Json>(
                    "text" to Json.Str(item.text),
                    "done" to Json.Bool(item.done),
                    "priority" to Json.Str(item.priority),
                )
                if (item.due != null) fields["due"] = Json.Str(item.due)
                Json.Obj(fields)
            },
        )

        return Json.Obj(
            linkedMapOf(
                "title" to Json.Str(title),
                "total" to Json.Num(sorted.size.toDouble()),
                "open_count" to Json.Num(openCount.toDouble()),
                "done_count" to Json.Num(doneCount.toDouble()),
                "duplicates_removed" to Json.Num(duplicatesRemoved.toDouble()),
                "items" to jsonItems,
                "markdown" to Json.Str(markdown),
            ),
        ).encodeCompact()
    }

    private fun priorityRank(priority: String): Int = when (priority) {
        "high" -> 0
        "normal" -> 1
        else -> 2
    }

    private fun buildMarkdown(title: String, items: List<ChecklistItem>): String = buildString {
        append("### ").append(title).append('\n')
        items.forEach { item ->
            val box = if (item.done) "[x]" else "[ ]"
            val tag = when {
                item.done -> ""
                item.priority == "high" -> "（高优先）"
                item.priority == "low" -> "（低优先）"
                else -> ""
            }
            append("- ").append(box).append(' ').append(item.text).append(tag).append('\n')
        }
    }.trimEnd()
}
