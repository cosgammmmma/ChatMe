package app.chatme.data

import app.chatme.core.Json

/** Display-only values. No runtime registry, execution arguments or authorization. */
internal data class ToolRecord(val source: String, val tool: String, val id: String, val summary: String, val result: String)

private const val MAX_TRACE_BYTES = 64 * 1024
private val identifier = Regex("[a-zA-Z0-9_.:-]{1,128}")
private val fields = setOf("version", "source", "tool", "id", "summary", "result")

private fun List<ToolRecord>.validateRecords() {
    require(size <= 16 && distinctBy { it.id }.size == size) { "工具记录过多或调用 ID 重复" }
    for (record in this) with(record) {
        require(identifier.matches(source) && identifier.matches(tool) && identifier.matches(id)) { "工具记录标识无效" }
        require(summary.isNotBlank() && summary.length <= 512 && result.length <= 8192) { "工具摘要为空或记录过长" }
        summary.encodeToByteArray(throwOnInvalidSequence = true)
        result.encodeToByteArray(throwOnInvalidSequence = true)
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
        append(",\"result\":").appendJson(row.result).append('}')
    }
    append(']')
}.also { require(it.encodeToByteArray().size <= MAX_TRACE_BYTES) { "工具记录超过 64 KiB" } }

internal fun readTrace(items: List<Json>): List<ToolRecord> {
    require(items.size <= 16) { "工具记录过多" }
    return items.map {
        require(it is Json.Obj && it.map.keys == fields && it.map["version"] == Json.Num(1.0)) { "不支持的工具记录格式" }
        fun text(key: String) = requireNotNull((it.map[key] as? Json.Str)?.value) { "工具记录字段无效：$key" }
        ToolRecord(text("source"), text("tool"), text("id"), text("summary"), text("result"))
    }.also { it.validateRecords() }
}

internal fun MessageEntity.history(): List<ToolRecord> {
    require(role == "assistant" && toolTrace.length <= MAX_TRACE_BYTES && toolTrace.encodeToByteArray().size <= MAX_TRACE_BYTES)
    val array = Json.parse(toolTrace, uniqueKeys = true)
    require(array is Json.Arr) { "工具历史不是数组" }
    return readTrace(array.items)
}

internal fun MessageEntity.toolLabels() = history().joinToString("\n") { "${it.summary} = ${it.result}" }
