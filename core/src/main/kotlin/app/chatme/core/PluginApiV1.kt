package app.chatme.core

import java.nio.charset.CharacterCodingException

typealias PluginManifest = ExtensionManifest

object PluginApiV1 {
    const val MAX_BYTES = 65_536
    private val exportFields = setOf("extension", "header", "separator", "footer")
    private val fields = exportFields + setOf(
        "id", "name", "version", "author", "description", "apiVersion", "point", "scope", "template",
    )

    /** Host must decode the bounded input with strict UTF-8 before passing it here. */
    fun parse(raw: String): PluginManifest {
        val size = try {
            if (raw.length > MAX_BYTES) raw.length else raw.encodeToByteArray(throwOnInvalidSequence = true).size
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("插件文件含无效 Unicode 字符", e)
        }
        require(size <= MAX_BYTES) { "插件文件不能超过 64 KiB" }
        val values = Reader(raw).read()
        fun required(key: String): String = requireNotNull(values[key]) { "插件缺少字段 $key" }
        val pointId = required("point")
        val point = requireNotNull(ExtensionPoint.entries.find { it.id == pointId }) { "不支持的插件扩展点" }
        if (point == ExtensionPoint.MESSAGE) {
            require(values.keys.none { it in exportFields }) { "消息操作不能包含导出字段" }
        }
        val manifest = PluginManifest(
            id = required("id"),
            name = required("name"),
            version = required("version"),
            author = required("author"),
            description = required("description"),
            apiVersion = required("apiVersion").toInt(),
            point = point,
            scope = required("scope"),
            template = required("template"),
            extension = if (point == ExtensionPoint.EXPORT) required("extension") else null,
            header = values["header"].orEmpty(),
            separator = values["separator"] ?: "\n\n",
            footer = values["footer"].orEmpty(),
        )
        ExtensionValidator.validate(manifest)
        return manifest
    }

    /** Host shows the new manifest and scope for confirmation before replacing the installation. */
    fun requireUpdate(old: PluginManifest, next: PluginManifest) {
        ExtensionValidator.validate(old)
        ExtensionValidator.validate(next)
        require(old.id == next.id) { "更新文件与已安装插件 ID 不一致" }
        val difference = old.version.split('.').zip(next.version.split('.')).firstOrNull { (a, b) -> a != b }
        require(difference != null && difference.first.toInt() < difference.second.toInt()) {
            "插件已安装，请选择更高版本的文件"
        }
    }

    // Only a flat object of strings and the exact numeric token 1. No recursive JSON traversal,
    // duplicate-key merging, implicit string conversions or floating-point rounding.
    private class Reader(private val source: String) {
        private var pos = if (source.startsWith('\uFEFF')) 1 else 0

        fun read(): Map<String, String> {
            val result = mutableMapOf<String, String>()
            expect('{')
            do {
                val key = string()
                require(key in fields) { "插件包含未定义的字段" }
                require(key !in result) { "插件字段 $key 重复" }
                expect(':')
                if (key == "apiVersion") {
                    require(take('1') && pos < source.length && source[pos] in ",} \n\r\t") {
                        "不兼容的插件 API 版本，apiVersion 必须是整数 1"
                    }
                    result[key] = "1"
                } else {
                    result[key] = string()
                }
            } while (take(','))
            expect('}')
            skipWhitespace()
            require(pos == source.length) { "每个文件只能包含一个插件对象" }
            return result
        }

        private fun skipWhitespace() {
            while (pos < source.length && source[pos] in " \t\r\n") pos++
        }

        private fun take(ch: Char): Boolean {
            skipWhitespace()
            if (source.getOrNull(pos) != ch) return false
            pos++
            return true
        }

        private fun expect(ch: Char) {
            require(take(ch)) { "插件 JSON 格式错误，第 ${pos + 1} 个字符应为 $ch" }
        }

        private fun string(): String {
            require(take('"')) { "插件字段名和值应为 JSON 字符串，apiVersion 除外" }
            val out = StringBuilder()
            while (pos < source.length) {
                val ch = source[pos++]
                when (ch) {
                    '"' -> return out.toString()
                    '\\' -> out.append(escape())
                    else -> {
                        require(ch.code >= 32) { "JSON 字符串含未转义的控制字符" }
                        out.append(ch)
                    }
                }
            }
            throw IllegalArgumentException("JSON 字符串未闭合")
        }

        private fun escape(): Char {
            require(pos < source.length) { "JSON 字符串转义不完整" }
            return when (val ch = source[pos++]) {
                '"', '\\', '/' -> ch
                'b' -> '\b'
                'f' -> '\u000C'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> {
                    require(pos + 4 <= source.length) { "Unicode 转义不完整" }
                    val hex = source.substring(pos, pos + 4)
                    require(hex.all { it in "0123456789abcdefABCDEF" }) { "Unicode 转义无效" }
                    pos += 4
                    hex.toInt(16).toChar()
                }
                else -> throw IllegalArgumentException("未知的 JSON 转义")
            }
        }
    }
}
