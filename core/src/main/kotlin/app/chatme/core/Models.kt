package app.chatme.core

/** What we actually know. Unknown stays unknown; a model name is not evidence. */
enum class Cap {
    YES, NO, UNKNOWN
}

data class ListedModel(
    val id: String,
    val displayName: String,
    val vision: Cap,
    val contextWindow: Int?,
    val maxOutput: Int?,
    val efforts: List<String>? = null,
)

/**
 * Parses GET /models. DeepSeek fills vision and limits. A plain OpenAI-compatible
 * list usually has only id; those caps stay UNKNOWN instead of being guessed.
 * Extra fields are ignored.
 */
fun parseModelList(json: String): List<ListedModel> {
    val root = Json.parse(json) as? Json.Obj ?: error("模型列表不是 JSON 对象")
    return parseModelList(root)
}

fun parseModelList(root: Json.Obj, anthropic: Boolean = false): List<ListedModel> {
    val data = root.map["data"] as? Json.Arr ?: error("模型列表缺少 data")
    val ids = HashSet<String>()
    return data.items.map { item ->
        val obj = item as? Json.Obj ?: error("模型条目不是对象")
        val id = (obj.map["id"] as? Json.Str)?.value?.trim() ?: error("模型缺少 id")
        require(id.isNotEmpty() && ids.add(id)) { "模型 id 为空或重复" }
        val name = (obj.map["name"] ?: obj.map["display_name"])?.let { (it as? Json.Str)?.value ?: error("模型名称不是文字") }
            ?.trim()?.ifEmpty { id } ?: id
        val inputs = stringList(obj.map["input_modalities"])
        val vision = when {
            inputs == null -> Cap.UNKNOWN
            "image" in inputs -> Cap.YES
            else -> Cap.NO
        }
        ListedModel(
            id = id,
            displayName = name,
            vision = vision,
            contextWindow = positiveInt(obj.map["context_window"]),
            maxOutput = positiveInt(obj.map["max_output_tokens"]),
            efforts = if (anthropic) anthropicEfforts(obj) else stringList(obj.map["reasoning_efforts"]),
        )
    }
}

private fun anthropicEfforts(model: Json.Obj): List<String>? {
    val caps = model.map["capabilities"] as? Json.Obj ?: return null
    val effort = caps.map["effort"] as? Json.Obj ?: return null
    if (effort.map["supported"] == Json.Bool(false)) return emptyList()
    return listOf("low", "medium", "high", "xhigh", "max").filter { level ->
        (effort.map[level] as? Json.Obj)?.map?.get("supported") == Json.Bool(true)
    }
}

private fun stringList(node: Json?): List<String>? {
    if (node == null) return null
    val arr = node as? Json.Arr ?: error("模型能力字段不是数组")
    return arr.items.map {
        val value = (it as? Json.Str)?.value ?: error("模型能力不是文字")
        require(value.isNotBlank() && ',' !in value) { "模型能力为空或包含逗号" }
        value
    }.also { require(it.distinct().size == it.size) { "模型能力重复" } }
}

private fun positiveInt(node: Json?): Int? {
    if (node == null) return null
    val value = (node as? Json.Num)?.value ?: error("模型长度限制不是数字")
    require(value.isFinite() && value > 0 && value <= Int.MAX_VALUE && value % 1 == 0.0) { "模型长度限制无效" }
    return value.toInt()
}

/** Tiny JSON reader. Enough for /models and chat chunks; not a general parser. */
sealed interface Json {
    data class Obj(val map: Map<String, Json>) : Json
    data class Arr(val items: List<Json>) : Json
    data class Str(val value: String) : Json
    data class Num(val value: Double) : Json
    data class Bool(val value: Boolean) : Json
    data object Null : Json

    companion object {
        fun parse(text: String): Json {
            val p = Parser(text)
            val value = p.parseValue()
            p.skipWs()
            if (p.i != text.length) error("模型列表 JSON 后面还有多余内容")
            return value
        }
    }
}

private class Parser(private val s: String) {
    var i = 0
    private var depth = 0

    fun parseValue(): Json {
        skipWs()
        if (i >= s.length) error("JSON 意外结束")
        return when (s[i]) {
            '{', '[' -> {
                require(depth < 64) { "JSON 嵌套超过 64 层" }
                depth++
                val value = if (s[i] == '{') parseObj() else parseArr()
                depth--
                value
            }
            '"' -> Json.Str(parseString())
            't' -> literal("true", Json.Bool(true))
            'f' -> literal("false", Json.Bool(false))
            'n' -> literal("null", Json.Null)
            else -> parseNum()
        }
    }

    fun skipWs() {
        while (i < s.length && s[i].isWhitespace()) i++
    }

    private fun parseObj(): Json.Obj {
        expect('{')
        val map = LinkedHashMap<String, Json>()
        skipWs()
        if (peek('}')) return Json.Obj(map)
        while (true) {
            skipWs()
            val key = parseString()
            skipWs()
            expect(':')
            map[key] = parseValue()
            skipWs()
            when {
                peek(',') -> continue
                peek('}') -> return Json.Obj(map)
                else -> error("JSON 对象格式错误")
            }
        }
    }

    private fun parseArr(): Json.Arr {
        expect('[')
        val items = ArrayList<Json>()
        skipWs()
        if (peek(']')) return Json.Arr(items)
        while (true) {
            items += parseValue()
            skipWs()
            when {
                peek(',') -> continue
                peek(']') -> return Json.Arr(items)
                else -> error("JSON 数组格式错误")
            }
        }
    }

    private fun parseString(): String {
        expect('"')
        val out = StringBuilder()
        while (i < s.length) {
            val ch = s[i++]
            when (ch) {
                '"' -> return out.toString()
                '\\' -> {
                    if (i >= s.length) error("JSON 字符串未结束")
                    out.append(
                        when (val esc = s[i++]) {
                            '"', '\\', '/' -> esc
                            'b' -> '\b'
                            'f' -> '\u000C'
                            'n' -> '\n'
                            'r' -> '\r'
                            't' -> '\t'
                            'u' -> {
                                require(i + 4 <= s.length) { "JSON unicode 不完整" }
                                val hex = s.substring(i, i + 4)
                                i += 4
                                hex.toInt(16).toChar()
                            }
                            else -> error("JSON 未知转义")
                        },
                    )
                }
                else -> {
                    require(ch.code >= 32) { "JSON 字符串含未转义控制字符" }
                    out.append(ch)
                }
            }
        }
        error("JSON 字符串未结束")
    }

    private fun parseNum(): Json.Num {
        val start = i
        if (peek('-')) { /* consumed */ }
        while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
        if (i == start) error("JSON 数字错误")
        return Json.Num(s.substring(start, i).toDouble())
    }

    private fun literal(word: String, value: Json): Json {
        require(s.startsWith(word, i)) { "JSON 字面量错误" }
        i += word.length
        return value
    }

    private fun expect(ch: Char) {
        skipWs()
        require(i < s.length && s[i] == ch) { "JSON 期望 $ch" }
        i++
    }

    private fun peek(ch: Char): Boolean {
        if (i < s.length && s[i] == ch) {
            i++
            return true
        }
        return false
    }
}
