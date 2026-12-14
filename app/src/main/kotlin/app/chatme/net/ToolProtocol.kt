package app.chatme.net

import app.chatme.core.Json
import okio.BufferedSink

// One collector per HTTP response. Only a completed stream may yield a call.
internal class ToolStream(private val protocol: String, private val round: Int) {
    private var id: String? = null
    private var name = ""
    private var input: Json.Obj? = null
    private val pieces = StringBuilder()
    private var index: Json? = null
    private var finished = false
    var signature: String? = null
        private set

    fun accept(root: Json.Obj) {
        when (protocol) {
            PROVIDER_OPENAI -> {
                val choice = (root.map["choices"] as? Json.Arr)?.items?.firstOrNull() as? Json.Obj ?: return
                val delta = choice.map["delta"] as? Json.Obj
                val calls = delta?.map?.get("tool_calls") as? Json.Arr
                if (calls != null && calls.items.isNotEmpty()) {
                    val call = calls.items.singleOrNull() as? Json.Obj ?: error("每轮只允许一次工具调用")
                    require(!finished && call.map["index"] == Json.Num(0.0)) { "不支持并行工具调用" }
                    if ("id" in call.map) {
                        require(id == null) { "重复调用 ID" }
                        id = call.string("id")
                    }
                    val fn = call.map["function"] as? Json.Obj ?: error("缺少工具信息")
                    if ("name" in fn.map) name += fn.string("name")
                    if ("arguments" in fn.map) pieces.append(fn.string("arguments"))
                }
                if (choice.map["finish_reason"] == Json.Str("tool_calls")) finished = true
            }
            PROVIDER_ANTHROPIC -> {
                val block = root.map["content_block"] as? Json.Obj
                if (block?.map?.get("type") == Json.Str("tool_use")) {
                    require(!finished && id == null) { "每轮只允许一次工具调用" }
                    id = block.string("id")
                    name = block.string("name")
                    index = root.map.getValue("index")
                    input = (block.map["input"] as? Json.Obj)?.takeIf { it.map.isNotEmpty() }
                }
                val delta = root.map["delta"] as? Json.Obj
                if (delta?.map?.get("type") == Json.Str("input_json_delta")) {
                    require(index != null && root.map["index"] == index && input == null && !finished) { "工具参数分片无效" }
                    pieces.append(delta.string("partial_json"))
                }
                if (delta?.map?.get("stop_reason") == Json.Str("tool_use")) finished = true
            }
            PROVIDER_GEMINI -> {
                val first = (root.map["candidates"] as? Json.Arr)?.items?.firstOrNull() as? Json.Obj ?: return
                val content = first.map["content"] as? Json.Obj
                (content?.map?.get("parts") as? Json.Arr)?.items.orEmpty().forEach {
                    val part = it as? Json.Obj ?: return@forEach
                    val fn = part.map["functionCall"] as? Json.Obj ?: return@forEach
                    require(!finished && id == null) { "每轮只允许一次工具调用" }
                    id = if ("id" in fn.map) fn.string("id") else "gemini-$round"
                    generatedId = "id" !in fn.map
                    name = fn.string("name")
                    input = fn.map["args"] as? Json.Obj ?: error("缺少工具参数")
                    signature = (part.map["thoughtSignature"] as? Json.Str)?.value
                }
                if (first.map["finishReason"] == Json.Str("STOP") && id != null) finished = true
            }
        }
        require(pieces.length <= 1024 && name.length <= 64) { "工具请求过长" }
    }

    private var generatedId = false

    fun complete(tools: ToolRegistry): ToolCall? {
        if (!finished && id == null && name.isEmpty() && pieces.isEmpty()) return null
        require(finished) { "工具调用未正常结束" }
        val args = input ?: (Json.parse(pieces.toString(), uniqueKeys = true) as? Json.Obj ?: error("工具参数格式错误"))
        return tools.parse(requireNotNull(id) { "缺少工具调用 ID" }, name, args, generatedId)
    }
}

data class ToolRound(val result: ToolResult, val text: String, val signature: String?)

internal fun toolTokens(kind: String, tools: ToolRegistry, rounds: List<ToolRound>): Long {
    val protocol = normalizeProviderKind(kind)
    val bytes = okio.Buffer().apply {
        writeDefinition(protocol, tools)
        writeRounds(protocol, rounds)
    }.size
    return (bytes + 2) / 3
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
    is Json.Obj -> map.entries.joinToString(",", "{", "}") { (key, item) -> key.quoted() + ":" + item.encoded() }
}

internal fun BufferedSink.writeDefinition(protocol: String, tools: ToolRegistry) {
    if (tools.definitions.isEmpty()) return
    val functions = tools.definitions.joinToString(",") { tool ->
        val head = """"name":${tool.name.quoted()},"description":${tool.description.quoted()}"""
        when (protocol) {
            PROVIDER_OPENAI -> """{"type":"function","function":{$head,"parameters":${tool.schema}}}"""
            PROVIDER_ANTHROPIC -> """{$head,"input_schema":${tool.schema}}"""
            else -> """{$head,"parameters":${tool.schema}}"""
        }
    }
    writeUtf8(when (protocol) {
        PROVIDER_OPENAI -> """"tools":[$functions],"parallel_tool_calls":false,"""
        PROVIDER_ANTHROPIC -> """"tools":[$functions],"""
        else -> """"tools":[{"functionDeclarations":[$functions]}],"""
    })
}

internal fun BufferedSink.writeRounds(protocol: String, rounds: List<ToolRound>) {
    for ((result, text, signature) in rounds) {
        val call = result.call
        val id = call.id
        val name = call.definition.name.quoted()
        val value = result.value.quoted()
        when (protocol) {
            PROVIDER_OPENAI -> {
                writeUtf8(""",{"role":"assistant","content":""")
                writeJsonString(text)
                writeUtf8(""", "tool_calls":[{"id":"$id","type":"function","function":{"name":$name,"arguments":""")
                writeJsonString(call.arguments)
                writeUtf8("""}}]},{"role":"tool","tool_call_id":"$id","content":$value}""")
            }
            PROVIDER_ANTHROPIC -> {
                writeUtf8(""",{"role":"assistant","content":[""")
                if (text.isNotBlank()) {
                    writeUtf8("""{"type":"text","text":""")
                    writeJsonString(text)
                    writeUtf8("},")
                }
                writeUtf8("""{"type":"tool_use","id":"$id","name":$name,"input":${call.arguments}}]},{"role":"user","content":[{"type":"tool_result","tool_use_id":"$id","content":$value}]}""")
            }
            PROVIDER_GEMINI -> {
                val ref = if (call.generatedId) "" else "\"id\":\"$id\","
                writeUtf8(""",{"role":"model","parts":[""")
                if (text.isNotBlank()) {
                    writeUtf8("""{"text":""")
                    writeJsonString(text)
                    writeUtf8("},")
                }
                writeUtf8("""{"functionCall":{${ref}"name":$name,"args":${call.arguments}}""")
                if (signature != null) {
                    writeUtf8(",\"thoughtSignature\":")
                    writeJsonString(signature)
                }
                writeUtf8("""}]},{"role":"user","parts":[{"functionResponse":{${ref}"name":$name,"response":{"result":$value}}}]}""")
            }
        }
    }
}
