package app.chatme.data

import app.chatme.core.Json

internal const val STEP_STATUS_RUNNING = "running"
internal const val STEP_STATUS_COMPLETED = "completed"
internal const val STEP_STATUS_FAILED = "failed"
internal const val STEP_STATUS_STOPPED = "stopped"

internal const val STEP_KIND_TOOL = "tool"
internal const val STEP_KIND_DOCUMENT = "document"
internal const val STEP_KIND_SKILL = "skill"
internal const val STEP_KIND_STEER = "steer"

/** Display-only values. No runtime registry, execution arguments or authorization. */
internal data class ToolRecord(
    val source: String,
    val tool: String,
    val id: String,
    val summary: String,
    val result: String,
    val status: String = STEP_STATUS_COMPLETED,
    val kind: String = STEP_KIND_TOOL,
    val error: String = "",
)

internal data class StepSummary(
    val total: Int,
    val running: Int,
    val completed: Int,
    val failed: Int,
    val stopped: Int,
    val skillCount: Int,
    val documentCount: Int,
    val toolCount: Int,
    val steerCount: Int = 0,
) {
    val hasCompletedWork: Boolean get() = completed > 0
}

private const val MAX_TRACE_BYTES = 64 * 1024
internal const val MAX_TRACE_RECORDS = 24
private const val MAX_ERROR_CHARS = 1024
private val identifier = Regex("[a-zA-Z0-9_.:-]{1,128}")
private val requiredFields = setOf("version", "source", "tool", "id", "summary", "result")
private val allowedFields = requiredFields + setOf("status", "kind", "error")
private val validStepStatuses = setOf(STEP_STATUS_RUNNING, STEP_STATUS_COMPLETED, STEP_STATUS_FAILED, STEP_STATUS_STOPPED)
private val validStepKinds = setOf(STEP_KIND_TOOL, STEP_KIND_DOCUMENT, STEP_KIND_SKILL, STEP_KIND_STEER)

private fun List<ToolRecord>.validateRecords() {
    require(size <= MAX_TRACE_RECORDS && distinctBy { it.id }.size == size) { "工具记录过多或调用 ID 重复" }
    for (record in this) with(record) {
        require(identifier.matches(source) && identifier.matches(tool) && identifier.matches(id)) { "工具记录标识无效" }
        require(status in validStepStatuses) { "步骤状态无效：$status" }
        require(kind in validStepKinds) { "步骤类型无效：$kind" }
        require(summary.isNotBlank() && summary.length <= 512 && result.length <= 8192 && error.length <= MAX_ERROR_CHARS) {
            "工具摘要为空或记录过长"
        }
        summary.encodeToByteArray(throwOnInvalidSequence = true)
        result.encodeToByteArray(throwOnInvalidSequence = true)
        error.encodeToByteArray(throwOnInvalidSequence = true)
    }
}

internal fun List<ToolRecord>.traceJson(): String = buildString {
    validateRecords()
    append('[')
    this@traceJson.forEachIndexed { index, row ->
        if (index > 0) append(',')
        append("{\"version\":1,\"source\":").appendJson(row.source)
        append(",\"tool\":").appendJson(row.tool)
        append(",\"id\":").appendJson(row.id)
        append(",\"summary\":").appendJson(row.summary)
        append(",\"result\":").appendJson(row.result)
        if (row.status != STEP_STATUS_COMPLETED || row.kind != STEP_KIND_TOOL || row.error.isNotEmpty()) {
            append(",\"status\":").appendJson(row.status)
            append(",\"kind\":").appendJson(row.kind)
            if (row.error.isNotEmpty()) append(",\"error\":").appendJson(row.error)
        }
        append('}')
    }
    append(']')
}.also { require(it.encodeToByteArray().size <= MAX_TRACE_BYTES) { "工具记录超过 64 KiB" } }

internal fun readTrace(items: List<Json>): List<ToolRecord> {
    require(items.size <= MAX_TRACE_RECORDS) { "工具记录过多" }
    return items.map {
        require(it is Json.Obj && requiredFields.all { key -> key in it.map } &&
            it.map.keys.all { key -> key in allowedFields } && it.map["version"] == Json.Num(1.0)) {
            "不支持的工具记录格式"
        }
        fun text(key: String) = requireNotNull((it.map[key] as? Json.Str)?.value) { "工具记录字段无效：$key" }
        fun optText(key: String, default: String): String {
            if (key !in it.map) return default
            return requireNotNull((it.map[key] as? Json.Str)?.value) { "工具记录字段无效：$key" }
        }
        ToolRecord(
            source = text("source"),
            tool = text("tool"),
            id = text("id"),
            summary = text("summary"),
            result = text("result"),
            status = optText("status", STEP_STATUS_COMPLETED),
            kind = optText("kind", STEP_KIND_TOOL),
            error = optText("error", ""),
        )
    }.also { it.validateRecords() }
}

internal fun MessageEntity.history(): List<ToolRecord> {
    require(role == "assistant" && toolTrace.length <= MAX_TRACE_BYTES && toolTrace.encodeToByteArray().size <= MAX_TRACE_BYTES)
    val array = Json.parse(toolTrace, uniqueKeys = true)
    require(array is Json.Arr) { "工具历史不是数组" }
    return readTrace(array.items)
}

internal fun List<ToolRecord>.summarizeSteps(): StepSummary = StepSummary(
    total = size,
    running = count { it.status == STEP_STATUS_RUNNING },
    completed = count { it.status == STEP_STATUS_COMPLETED },
    failed = count { it.status == STEP_STATUS_FAILED },
    stopped = count { it.status == STEP_STATUS_STOPPED },
    skillCount = count { it.kind == STEP_KIND_SKILL },
    documentCount = count { it.kind == STEP_KIND_DOCUMENT },
    toolCount = count { it.kind == STEP_KIND_TOOL },
    steerCount = count { it.kind == STEP_KIND_STEER },
)

internal fun MessageEntity.normalizeInterruptedTrace(reason: String): String {
    if (role != "assistant" || toolTrace == "[]") return toolTrace
    val records = runCatching { history() }.getOrNull() ?: return toolTrace
    if (records.none { it.status == STEP_STATUS_RUNNING }) return toolTrace
    val safeReason = reason.trim().take(MAX_ERROR_CHARS)
    val updated = records.map { row ->
        if (row.status == STEP_STATUS_RUNNING) {
            row.copy(status = STEP_STATUS_STOPPED, error = row.error.ifBlank { safeReason })
        } else {
            row
        }
    }
    return runCatching { updated.traceJson() }.getOrDefault(toolTrace)
}

internal fun MessageEntity.toolLabels() = history().joinToString("\n") { row ->
    when (row.status) {
        STEP_STATUS_RUNNING -> "${row.summary}（进行中）"
        STEP_STATUS_FAILED -> {
            val detail = row.error.ifBlank { row.result }.ifBlank { "执行失败" }
            "${row.summary}（失败：$detail）"
        }
        STEP_STATUS_STOPPED -> {
            val detail = row.error.ifBlank { "已停止" }
            "${row.summary}（$detail）"
        }
        else -> if (row.result.isNotBlank()) "${row.summary} = ${row.result}" else row.summary
    }
}
