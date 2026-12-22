package app.chatme.net

import app.chatme.core.Json
import app.chatme.core.NativeWebSearchWire
import java.io.File
import okio.BufferedSink

// One collector per HTTP response. Only a completed stream may yield calls.
internal class ToolStream(private val protocol: String, private val round: Int) {
    private class PendingCall(
        var id: String? = null,
        var generatedId: Boolean = false,
        var name: String = "",
        var input: Json.Obj? = null,
        val pieces: StringBuilder = StringBuilder(),
        var signature: String? = null,
    )

    private val pending = LinkedHashMap<Int, PendingCall>()
    private var finished = false
    val signature: String?
        get() = pending.values.firstOrNull()?.signature

    fun accept(root: Json.Obj) {
        when (protocol) {
            PROVIDER_OPENAI -> {
                val choice = (root.map["choices"] as? Json.Arr)?.items?.firstOrNull() as? Json.Obj ?: return
                val delta = choice.map["delta"] as? Json.Obj
                val calls = delta?.map?.get("tool_calls") as? Json.Arr
                if (calls != null) {
                    for (item in calls.items) {
                        val call = item as? Json.Obj ?: error("缺少工具信息")
                        require(!finished) { "工具调用已结束" }
                        val idx = (call.map["index"] as? Json.Num)?.value?.let {
                            require(it >= 0 && it % 1.0 == 0.0) { "工具调用序号无效" }
                            it.toInt()
                        } ?: 0
                        val entry = pending.getOrPut(idx) { PendingCall() }
                        if ("id" in call.map) {
                            require(entry.id == null) { "重复调用 ID" }
                            entry.id = call.string("id")
                        }
                        val fn = call.map["function"] as? Json.Obj ?: error("缺少工具信息")
                        if ("name" in fn.map) entry.name += fn.string("name")
                        if ("arguments" in fn.map) entry.pieces.append(fn.string("arguments"))
                        require(entry.pieces.length <= 1024 && entry.name.length <= 64) { "工具请求过长" }
                    }
                }
                if (choice.map["finish_reason"] == Json.Str("tool_calls")) finished = true
            }
            PROVIDER_ANTHROPIC -> {
                val block = root.map["content_block"] as? Json.Obj
                if (block?.map?.get("type") == Json.Str("tool_use")) {
                    require(!finished) { "工具调用已结束" }
                    val idx = (root.map["index"] as? Json.Num)?.value?.let {
                        require(it >= 0 && it % 1.0 == 0.0) { "工具调用序号无效" }
                        it.toInt()
                    } ?: error("工具调用序号无效")
                    require(idx !in pending) { "重复工具调用序号" }
                    val entry = PendingCall(
                        id = block.string("id"),
                        name = block.string("name"),
                        input = (block.map["input"] as? Json.Obj)?.takeIf { it.map.isNotEmpty() },
                    )
                    require(entry.name.length <= 64) { "工具请求过长" }
                    pending[idx] = entry
                }
                val delta = root.map["delta"] as? Json.Obj
                if (delta?.map?.get("type") == Json.Str("input_json_delta")) {
                    val idx = (root.map["index"] as? Json.Num)?.value?.toInt()
                    val entry = idx?.let { pending[it] } ?: error("工具参数分片无效")
                    require(entry.input == null && !finished) { "工具参数分片无效" }
                    entry.pieces.append(delta.string("partial_json"))
                    require(entry.pieces.length <= 1024) { "工具请求过长" }
                }
                if (delta?.map?.get("stop_reason") == Json.Str("tool_use")) finished = true
            }
            PROVIDER_GEMINI -> {
                val first = (root.map["candidates"] as? Json.Arr)?.items?.firstOrNull() as? Json.Obj ?: return
                val content = first.map["content"] as? Json.Obj
                (content?.map?.get("parts") as? Json.Arr)?.items.orEmpty().forEach {
                    val part = it as? Json.Obj ?: return@forEach
                    val fn = part.map["functionCall"] as? Json.Obj ?: return@forEach
                    require(!finished) { "工具调用已结束" }
                    val slot = pending.size
                    val hasId = "id" in fn.map
                    val callId = if (hasId) fn.string("id") else if (slot == 0) "gemini-$round" else "gemini-$round-$slot"
                    val entry = PendingCall(
                        id = callId,
                        generatedId = !hasId,
                        name = fn.string("name"),
                        input = fn.map["args"] as? Json.Obj ?: error("缺少工具参数"),
                        signature = (part.map["thoughtSignature"] as? Json.Str)?.value,
                    )
                    require(entry.name.length <= 64) { "工具请求过长" }
                    pending[slot] = entry
                }
                if (first.map["finishReason"] == Json.Str("STOP") && pending.isNotEmpty()) finished = true
            }
        }
    }

    fun completeBatch(tools: ToolRegistry): List<Pair<ToolCall, String?>> {
        if (!finished && pending.isEmpty()) return emptyList()
        require(finished) { "工具调用未正常结束" }
        val limit = maxOf(tools.budget.maxCallsPerRound, 1)
        require(pending.size <= limit) { "单轮工具调用超过上限（$limit）" }
        return pending.entries.sortedBy { it.key }.map { (_, entry) ->
            val args = entry.input ?: (Json.parse(entry.pieces.toString(), uniqueKeys = true) as? Json.Obj ?: error("工具参数格式错误"))
            val call = tools.parse(requireNotNull(entry.id) { "缺少工具调用 ID" }, entry.name, args, entry.generatedId)
            call to entry.signature
        }
    }

    fun complete(tools: ToolRegistry): ToolCall? {
        val batch = completeBatch(tools)
        if (batch.isEmpty()) return null
        require(batch.size == 1) { "检测到多个工具调用，请使用批量接口处理" }
        return batch.single().first
    }
}

data class ToolCallEntry(val result: ToolResult, val signature: String? = null)

private const val STEER_IMAGE_TOKENS_ESTIMATE = 1024L

data class ToolRound(
    val entries: List<ToolCallEntry>,
    val text: String,
    val steeredTexts: List<String> = emptyList(),
    val steeredImages: List<ChatImage> = emptyList(),
) {
    init {
        require(entries.isNotEmpty() || steeredTexts.isNotEmpty() || steeredImages.isNotEmpty()) { "工具或插话轮次不能为空" }
        require(steeredTexts.all { it.isNotBlank() }) { "插话内容不能为空" }
    }

    constructor(result: ToolResult, text: String, signature: String?) :
        this(listOf(ToolCallEntry(result, signature)), text, emptyList(), emptyList())

    val result: ToolResult get() = entries.first().result
    val signature: String? get() = entries.first().signature
}

internal fun toolTokens(
    kind: String,
    tools: ToolRegistry,
    rounds: List<ToolRound>,
    nativeWebSearch: NativeWebSearchWire = NativeWebSearchWire.NONE,
): Long {
    val protocol = normalizeProviderKind(kind)
    val bytes = okio.Buffer().apply {
        writeDefinition(protocol, tools, nativeWebSearch)
        writeRounds(protocol, rounds, encodeImages = false)
    }.size
    val imageTokens = rounds.sumOf { it.steeredImages.size * STEER_IMAGE_TOKENS_ESTIMATE }
    return (bytes + 2) / 3 + imageTokens
}

private fun String.quoted(): String {
    encodeToByteArray(throwOnInvalidSequence = true)
    return okio.Buffer().apply { writeJsonString(this@quoted) }.readUtf8()
}

internal fun Json.encoded(): String = when (this) {
    is Json.Str -> value.quoted()
    is Json.Num -> value.also { require(it.isFinite()) }.toString()
    is Json.Bool -> value.toString()
    Json.Null -> "null"
    is Json.Arr -> items.joinToString(",", "[", "]") { it.encoded() }
    is Json.Obj -> map.entries.joinToString(",", "{", "}") { (fieldName, item) -> fieldName.quoted() + ":" + item.encoded() }
}

internal fun BufferedSink.writeDefinition(
    protocol: String,
    tools: ToolRegistry,
    nativeWebSearch: NativeWebSearchWire = NativeWebSearchWire.NONE,
) {
    val hasFunctions = tools.definitions.isNotEmpty()
    val functions = if (hasFunctions) {
        tools.definitions.joinToString(",") { tool ->
            val head = """"name":${tool.name.quoted()},"description":${tool.description.quoted()}"""
            when (protocol) {
                PROVIDER_OPENAI -> """{"type":"function","function":{$head,"parameters":${tool.schema}}}"""
                PROVIDER_ANTHROPIC -> """{$head,"input_schema":${tool.schema}}"""
                else -> """{$head,"parameters":${tool.schema}}"""
            }
        }
    } else ""
    when (protocol) {
        PROVIDER_OPENAI -> {
            if (hasFunctions) {
                val parallel = tools.budget.maxCallsPerRound > 1
                writeUtf8(""""tools":[$functions],"parallel_tool_calls":$parallel,""")
            }
            when (nativeWebSearch) {
                NativeWebSearchWire.OPENAI_WEB_SEARCH_OPTIONS -> writeUtf8(""""web_search_options":{},""")
                NativeWebSearchWire.OPENROUTER_WEB_PLUGIN -> writeUtf8(""""plugins":[{"id":"web"}],""")
                else -> Unit
            }
        }
        PROVIDER_ANTHROPIC -> {
            val entries = buildList {
                if (hasFunctions) add(functions)
                if (nativeWebSearch == NativeWebSearchWire.ANTHROPIC_WEB_SEARCH) {
                    add("""{"type":"web_search_20250305","name":"web_search","max_uses":5}""")
                }
            }
            if (entries.isNotEmpty()) {
                writeUtf8(""""tools":[${entries.joinToString(",")}],""")
            }
        }
        else -> {
            val entries = buildList {
                if (hasFunctions) add("""{"functionDeclarations":[$functions]}""")
                if (nativeWebSearch == NativeWebSearchWire.GEMINI_GOOGLE_SEARCH) {
                    add("""{"googleSearch":{}}""")
                }
            }
            if (entries.isNotEmpty()) {
                writeUtf8(""""tools":[${entries.joinToString(",")}],""")
            }
        }
    }
}

internal fun BufferedSink.writeRounds(protocol: String, rounds: List<ToolRound>, encodeImages: Boolean = true) {
    for (round in rounds) {
        val entries = round.entries
        val text = round.text
        val steered = round.steeredTexts.joinToString("\n\n").trim()
        val images = round.steeredImages
        when (protocol) {
            PROVIDER_OPENAI -> {
                if (entries.isNotEmpty()) {
                    writeUtf8(""",{"role":"assistant","content":""")
                    writeJsonString(text)
                    writeUtf8(""","tool_calls":[""")
                    entries.forEachIndexed { i, entry ->
                        if (i > 0) writeByte(','.code)
                        val call = entry.result.call
                        val id = call.id
                        val name = call.definition.name.quoted()
                        writeUtf8("""{"id":"$id","type":"function","function":{"name":$name,"arguments":""")
                        writeJsonString(call.arguments)
                        writeUtf8("}}")
                    }
                    writeUtf8("]}")
                    for (entry in entries) {
                        val result = entry.result
                        writeUtf8(""",{"role":"tool","tool_call_id":"${result.call.id}","content":${result.value.quoted()}}""")
                    }
                } else {
                    writeUtf8(""",{"role":"assistant","content":""")
                    writeJsonString(text)
                    writeUtf8("}")
                }
                if (steered.isNotEmpty() || images.isNotEmpty()) {
                    writeUtf8(""",{"role":"user","content":""")
                    if (images.isEmpty()) {
                        writeJsonString(steered)
                    } else {
                        writeUtf8("""[{"type":"text","text":""")
                        writeJsonString(steered.ifEmpty { "请结合补充图片继续回答。" })
                        writeByte('}'.code)
                        images.forEach { image ->
                            writeUtf8(",{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:")
                            writeUtf8(image.mime)
                            writeUtf8(";base64,")
                            if (encodeImages) streamBase64Image(File(image.path), this)
                            writeUtf8("\"}}")
                        }
                        writeByte(']'.code)
                    }
                    writeUtf8("}")
                }
            }
            PROVIDER_ANTHROPIC -> {
                writeUtf8(""",{"role":"assistant","content":[""")
                if (entries.isNotEmpty()) {
                    if (text.isNotBlank()) {
                        writeUtf8("""{"type":"text","text":""")
                        writeJsonString(text)
                        writeUtf8("},")
                    }
                    entries.forEachIndexed { i, entry ->
                        if (i > 0) writeByte(','.code)
                        val call = entry.result.call
                        writeUtf8("""{"type":"tool_use","id":"${call.id}","name":${call.definition.name.quoted()},"input":${call.arguments}}""")
                    }
                } else {
                    writeUtf8("""{"type":"text","text":""")
                    writeJsonString(text.ifBlank { "(继续)" })
                    writeUtf8("}")
                }
                writeUtf8("""]},{"role":"user","content":[""")
                var wroteUserBlock = false
                entries.forEach { entry ->
                    if (wroteUserBlock) writeByte(','.code)
                    wroteUserBlock = true
                    val result = entry.result
                    val errFlag = if (result.isError) ""","is_error":true""" else ""
                    writeUtf8("""{"type":"tool_result","tool_use_id":"${result.call.id}"$errFlag,"content":${result.value.quoted()}}""")
                }
                images.forEach { image ->
                    if (wroteUserBlock) writeByte(','.code)
                    wroteUserBlock = true
                    writeUtf8("{\"type\":\"image\",\"source\":{\"type\":\"base64\",\"media_type\":")
                    writeJsonString(image.mime)
                    writeUtf8(",\"data\":\"")
                    if (encodeImages) streamBase64Image(File(image.path), this)
                    writeUtf8("\"}}")
                }
                if (steered.isNotEmpty() || !wroteUserBlock) {
                    if (wroteUserBlock) writeByte(','.code)
                    writeUtf8("""{"type":"text","text":""")
                    writeJsonString(steered)
                    writeUtf8("}")
                }
                writeUtf8("]}")
            }
            PROVIDER_GEMINI -> {
                writeUtf8(""",{"role":"model","parts":[""")
                if (entries.isNotEmpty()) {
                    if (text.isNotBlank()) {
                        writeUtf8("""{"text":""")
                        writeJsonString(text)
                        writeUtf8("},")
                    }
                    entries.forEachIndexed { i, entry ->
                        if (i > 0) writeByte(','.code)
                        val call = entry.result.call
                        val ref = if (call.generatedId) "" else "\"id\":\"${call.id}\","
                        writeUtf8("""{"functionCall":{${ref}"name":${call.definition.name.quoted()},"args":${call.arguments}}""")
                        if (entry.signature != null) {
                            writeUtf8(",\"thoughtSignature\":")
                            writeJsonString(entry.signature)
                        }
                        writeUtf8("}")
                    }
                } else {
                    writeUtf8("""{"text":""")
                    writeJsonString(text.ifBlank { "(继续)" })
                    writeUtf8("}")
                }
                writeUtf8("""]},{"role":"user","parts":[""")
                var wroteUserPart = false
                entries.forEach { entry ->
                    if (wroteUserPart) writeByte(','.code)
                    wroteUserPart = true
                    val result = entry.result
                    val call = result.call
                    val ref = if (call.generatedId) "" else "\"id\":\"${call.id}\","
                    val respKey = if (result.isError) "error" else "result"
                    writeUtf8("""{"functionResponse":{${ref}"name":${call.definition.name.quoted()},"response":{"$respKey":${result.value.quoted()}}}}""")
                }
                if (steered.isNotEmpty() || (images.isEmpty() && !wroteUserPart)) {
                    if (wroteUserPart) writeByte(','.code)
                    wroteUserPart = true
                    writeUtf8("""{"text":""")
                    writeJsonString(steered)
                    writeUtf8("}")
                }
                images.forEach { image ->
                    if (wroteUserPart) writeByte(','.code)
                    wroteUserPart = true
                    writeUtf8("{\"inlineData\":{\"mimeType\":")
                    writeJsonString(image.mime)
                    writeUtf8(",\"data\":\"")
                    if (encodeImages) streamBase64Image(File(image.path), this)
                    writeUtf8("\"}}")
                }
                writeUtf8("]}")
            }
        }
    }
}
