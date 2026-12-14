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
                    val call = calls.items.singleOrNull() as? Json.Obj ?: error("每轮只允许一次计算")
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
                    require(id == null) { "每轮只允许一次计算" }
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
                    require(id == null) { "每轮只允许一次计算" }
                    id = if ("id" in fn.map) fn.string("id") else "gemini-$round"
                    generatedId = "id" !in fn.map
                    name = fn.string("name")
                    input = fn.map["args"] as? Json.Obj ?: error("缺少计算参数")
                    signature = (part.map["thoughtSignature"] as? Json.Str)?.value
                }
                if (first.map["finishReason"] == Json.Str("STOP") && id != null) finished = true
            }
        }
        require(pieces.length <= 1024 && name.length <= 64) { "工具请求过长" }
    }

    private var generatedId = false

    fun complete(): ToolCall? {
        if (!finished && id == null && name.isEmpty() && pieces.isEmpty()) return null
        require(finished) { "工具调用未正常结束" }
        val args = input ?: (Json.parse(pieces.toString(), uniqueKeys = true) as? Json.Obj ?: error("计算参数格式错误"))
        return ToolRegistry.parse(requireNotNull(id) { "缺少工具调用 ID" }, name, args).copy(generatedId = generatedId)
    }
}

data class ToolRound(val result: ToolResult, val text: String, val signature: String?)

internal fun toolTokens(kind: String, rounds: List<ToolRound>): Long {
    val protocol = normalizeProviderKind(kind)
    val bytes = okio.Buffer().apply {
        writeDefinition(protocol)
        writeRounds(protocol, rounds)
    }.size
    return (bytes + 2) / 3
}

internal fun BufferedSink.writeDefinition(protocol: String) {
    val tool = ToolRegistry.calculator
    val head = "\"name\":\"${tool.name}\",\"description\":\"Calculate a op b. Use decimal strings without exponents.\""
    writeUtf8(when (protocol) {
        PROVIDER_OPENAI -> """"tools":[{"type":"function","function":{$head,"parameters":${tool.schema}}}],"parallel_tool_calls":false,"""
        PROVIDER_ANTHROPIC -> """"tools":[{$head,"input_schema":${tool.schema}}],"""
        else -> """"tools":[{"functionDeclarations":[{$head,"parameters":${tool.schema}}]}],"""
    })
}

internal fun BufferedSink.writeRounds(protocol: String, rounds: List<ToolRound>) {
    for ((result, text, signature) in rounds) {
        val call = result.call
        val id = call.id
        val value = result.value
        when (protocol) {
            PROVIDER_OPENAI -> {
                writeUtf8(""",{"role":"assistant","content":""")
                writeJsonString(text)
                writeUtf8(""", "tool_calls":[{"id":"$id","type":"function","function":{"name":"calculator","arguments":""")
                writeJsonString(call.arguments)
                writeUtf8("""}}]},{"role":"tool","tool_call_id":"$id","content":"$value"}""")
            }
            PROVIDER_ANTHROPIC -> {
                writeUtf8(""",{"role":"assistant","content":[""")
                if (text.isNotBlank()) {
                    writeUtf8("""{"type":"text","text":""")
                    writeJsonString(text)
                    writeUtf8("},")
                }
                writeUtf8("""{"type":"tool_use","id":"$id","name":"calculator","input":${call.arguments}}]},{"role":"user","content":[{"type":"tool_result","tool_use_id":"$id","content":"$value"}]}""")
            }
            PROVIDER_GEMINI -> {
                val ref = if (call.generatedId) "" else "\"id\":\"$id\","
                writeUtf8(""",{"role":"model","parts":[""")
                if (text.isNotBlank()) {
                    writeUtf8("""{"text":""")
                    writeJsonString(text)
                    writeUtf8("},")
                }
                writeUtf8("""{"functionCall":{${ref}"name":"calculator","args":${call.arguments}}""")
                if (signature != null) {
                    writeUtf8(",\"thoughtSignature\":")
                    writeJsonString(signature)
                }
                writeUtf8("""}]},{"role":"user","parts":[{"functionResponse":{${ref}"name":"calculator","response":{"result":"$value"}}}]}""")
            }
        }
    }
}
