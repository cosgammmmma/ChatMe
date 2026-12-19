package app.chatme.core

import java.nio.charset.CharacterCodingException

/** Only the body is an instruction. Keep the original file for lossless editing and export. */
data class Skill(val name: String, val description: String, val body: String, val source: String)

/** Single-file SKILL.md subset. Never expand YAML tags, aliases, paths or executable metadata. */
object SkillFormat {
    const val MAX_BYTES = 65_536
    private const val MAX_NAME_LENGTH = 64
    private val slug = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")
    private val field = Regex("([A-Za-z_][A-Za-z0-9_.-]*):(?:[ \\t]+(.*))?")
    private val block = Regex("[|>][+-]?")
    private val lineBreak = Regex("\\r\\n?|\\n")

    fun decode(bytes: ByteArray): Skill {
        require(bytes.size <= MAX_BYTES) { "技能文件不能超过 64 KiB" }
        return try {
            parse(bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("请使用 UTF-8 编码的 SKILL.md", e)
        }
    }

    fun create(name: String, description: String, body: String): Skill {
        val id = name.trim()
        val summary = description.trim()
        validate(id, summary, body)
        val escaped = summary.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t")
        // Quote even legal numeric or boolean-looking names so YAML readers preserve their type.
        return parse("---\nname: \"$id\"\ndescription: \"$escaped\"\n---\n\n$body")
    }

    /** Edit only the name token in a validated file, retaining comments, metadata and line endings. */
    fun copySource(skill: Skill): String {
        fun renamed(suffix: String) = skill.name.take(MAX_NAME_LENGTH - suffix.length).trimEnd('-') + suffix
        val name = renamed("-copy").takeUnless { it == skill.name } ?: renamed("-copy-2")
        val lines = skill.source.lines()
        val header = lines.indexOfFirst { it.startsWith("name:") }
        require(header > 0) { "技能文件缺少 name 字段" }
        val first = lines[header].substringAfter(':').trimStart()
        // A valid slug has no whitespace. Even a folded name occupies one non-comment line.
        val index = if (first.isEmpty() || blockStyle(first) != null) {
            (header + 1 until lines.size).first { lines[it].isNotBlank() && !lines[it].trimStart().startsWith('#') }
        } else header
        val value = if (index == header) first else lines[index].trimStart()
        val lineStart = lineBreak.findAll(skill.source).drop(index - 1).first().range.last + 1
        val start = lineStart + lines[index].length - value.length
        val end = start + value.takeWhile { !it.isWhitespace() }.length
        val quote = if (value.first() == '"' || value.first() == '\'') 1 else 0
        return skill.source.replaceRange(start + quote, end - quote, name)
    }

    private fun blockStyle(first: String) = first.substringBefore(" #").trimEnd().takeIf { block.matches(it) }

    fun parse(source: String): Skill {
        require(source.length <= MAX_BYTES && checkedSize(source) <= MAX_BYTES) { "技能文件不能超过 64 KiB" }
        val lines = source.removePrefix("\uFEFF").lines()
        require(lines.first().trimEnd() == "---") { "文件开头须用 --- 标记技能信息" }
        val end = (1 until lines.size).firstOrNull { lines[it].trimEnd() == "---" }
            ?: throw IllegalArgumentException("技能信息缺少结束的 ---")
        val seen = mutableSetOf<String>()
        var name = ""
        var description = ""
        var i = 1
        while (i < end) {
            val line = lines[i++]
            if (line.isBlank() || line.trimStart().startsWith('#')) continue
            val match = requireNotNull(field.matchEntire(line)) { "技能信息第 $i 行应为字段名、冒号、空格和内容" }
            val key = match.groupValues[1]
            require(seen.add(key)) { "技能信息第 $i 行存在重复字段" }
            val start = i
            while (i < end && (lines[i].isBlank() || lines[i].first().isWhitespace())) i++
            // Optional metadata, including allowed-tools, is inert and never grants permissions.
            if (key != "name" && key != "description") continue
            val first = match.groupValues[2].trim()
            val tail = lines.subList(start, i).map { it.trim() }
            val style = blockStyle(first)
            val value = if (style != null) {
                tail.joinToString(if (style.first() == '|') "\n" else " ").trim()
            } else {
                val parts = tail.filterNot { it.isBlank() || it.startsWith('#') }
                scalar((listOf(first) + parts).joinToString(" ").trim())
            }
            if (key == "name") name = value else description = value
        }
        val body = lines.subList(end + 1, lines.size).joinToString("\n").trim('\n')
        validate(name, description, body)
        return Skill(name, description, body, source)
    }

    private fun scalar(raw: String): String {
        val quote = raw.firstOrNull()
        if (quote != '"' && quote != '\'') {
            require(quote == null || quote !in "&*!{[|>") { "名称和描述只接受文本，请用引号包裹特殊字符" }
            return if (quote == '#') "" else raw.substringBefore(" #").trimEnd()
        }
        val invalid = "技能信息的引号或转义格式不正确"
        var i = 1
        while (i < raw.length) {
            when {
                quote == '"' && raw[i] == '\\' -> i += 2
                quote == '\'' && raw.startsWith("''", i) -> i += 2
                raw[i] == quote -> {
                    val rest = raw.substring(i + 1)
                    require(rest.isBlank() || (rest.first().isWhitespace() && rest.trimStart().startsWith('#'))) { invalid }
                    if (quote == '\'') return raw.substring(1, i).replace("''", "'")
                    return try {
                        (Json.parse(raw.substring(0, i + 1)) as Json.Str).value
                    } catch (e: RuntimeException) {
                        throw IllegalArgumentException(invalid, e)
                    }
                }
                else -> i++
            }
        }
        throw IllegalArgumentException(invalid)
    }

    private fun validate(name: String, description: String, body: String) {
        require(name.length in 1..MAX_NAME_LENGTH && slug.matches(name)) {
            "name 须为 1–$MAX_NAME_LENGTH 位小写英文字母或数字，可用单个短横线连接"
        }
        require(description.isNotBlank() && description.length <= 1024) { "description 须为 1–1024 个字符" }
        checkedSize(description) // Quoted escapes may introduce invalid characters.
        require(body.isNotBlank()) { "请在技能信息下方编写 Markdown 正文" }
    }

    private fun checkedSize(value: String): Int {
        require(value.none {
            (it.isISOControl() && it !in "\r\n\t") || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069'
        }) { "技能文件含不支持的控制字符" }
        return try {
            value.encodeToByteArray(throwOnInvalidSequence = true).size
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("技能文件含无效的 Unicode 字符", e)
        }
    }
}
