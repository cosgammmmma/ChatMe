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
    val efforts: List<String> = emptyList(),
)

/**
 * Parses GET /models. DeepSeek fills vision and limits. A plain OpenAI-compatible
 * list usually has only id; those caps stay UNKNOWN instead of being guessed.
 * Extra fields are ignored.
 */
fun parseModelList(json: String): List<ListedModel> {
    val root = Json.parse(json) as? Json.Obj ?: error("模型列表不是 JSON 对象")
    val data = root.map["data"] as? Json.Arr ?: error("模型列表缺少 data")
    return data.items.mapNotNull { item ->
        val obj = item as? Json.Obj ?: return@mapNotNull null
        val id = (obj.map["id"] as? Json.Str)?.value?.trim().orEmpty()
        if (id.isEmpty()) return@mapNotNull null
        val name = (obj.map["name"] as? Json.Str)?.value?.trim().orEmpty().ifEmpty { id }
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
            contextWindow = (obj.map["context_window"] as? Json.Num)?.value?.toInt(),
            maxOutput = (obj.map["max_output_tokens"] as? Json.Num)?.value?.toInt(),
            efforts = stringList(obj.map["reasoning_efforts"]).orEmpty(),
        )
    }
}

private fun stringList(node: Json?): List<String>? {
    val arr = node as? Json.Arr ?: return null
    return arr.items.mapNotNull { (it as? Json.Str)?.value }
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

    fun parseValue(): Json {
        skipWs()
        if (i >= s.length) error("JSON 意外结束")
        return when (s[i]) {
            '{' -> parseObj()
            '[' -> parseArr()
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
                else -> out.append(ch)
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
