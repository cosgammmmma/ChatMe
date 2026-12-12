package app.chatme.core

/** Parses literal spans and exact placeholders once per command. Substituted text is always opaque. */
object TemplateRenderer {
    private val messageKeys = setOf("role", "text")
    private val frameKeys = setOf("title", "count")
    private val exportKeys = messageKeys + frameKeys + "index"

    private data class Part(val value: String, val variable: Boolean = false)

    private fun parse(template: String, allowed: Set<String>): List<Part> = buildList {
        var start = 0
        var i = 0
        var placeholders = 0
        while (i + 1 < template.length) {
            require(!template.startsWith("}}", i)) { "模板中有多余的结束标记" }
            if (!template.startsWith("{{", i)) {
                i++
                continue
            }
            if (i > start) add(Part(template.substring(start, i)))
            val end = template.indexOf("}}", i + 2)
            require(end >= 0) { "模板变量缺少结束标记" }
            val key = template.substring(i + 2, end)
            require(key in allowed) { "模板变量不存在或超出数据范围" }
            require(++placeholders <= 128) { "单段模板最多使用 128 个变量" }
            add(Part(key, variable = true))
            i = end + 2
            start = i
        }
        if (start < template.length) add(Part(template.substring(start)))
    }

    internal fun validate(manifest: ExtensionManifest) {
        when (manifest.point) {
            ExtensionPoint.MESSAGE -> parse(manifest.template, messageKeys)
            ExtensionPoint.EXPORT -> {
                parse(manifest.header, frameKeys)
                parse(manifest.template, exportKeys)
                parse(manifest.footer, frameKeys)
            }
        }
    }

    private class Output(private val limit: Int) {
        private val result = StringBuilder()
        private var remainingParts = 2_000_000

        fun append(value: String) {
            require(remainingParts-- > 0) { "模板展开次数过多，请简化模板" }
            require(value.length <= limit - result.length) { "模板结果过长，请缩短内容或简化模板" }
            result.append(value)
        }

        fun render(parts: List<Part>, conversation: ConversationSnapshot? = null, index: Int = 0, message: MessageSnapshot? = null) {
            for (part in parts) {
                val value = if (!part.variable) part.value else when (part.value) {
                    "role" -> requireNotNull(message).role
                    "text" -> requireNotNull(message).text
                    "title" -> requireNotNull(conversation).title
                    "count" -> requireNotNull(conversation).messages.size.toString()
                    "index" -> index.toString()
                    else -> error("模板变量无效")
                }
                append(value)
            }
        }

        override fun toString(): String = result.toString()
    }

    internal fun message(manifest: ExtensionManifest, snapshot: MessageSnapshot): String {
        val output = Output(64 * 1024)
        output.render(parse(manifest.template, messageKeys), message = snapshot)
        return output.toString()
    }

    internal fun export(manifest: ExtensionManifest, snapshot: ConversationSnapshot): String {
        require(snapshot.messages.size <= 100_000) { "单次导出最多支持 100000 条消息" }
        val output = Output(4 * 1024 * 1024)
        output.render(parse(manifest.header, frameKeys), snapshot)
        val body = parse(manifest.template, exportKeys)
        snapshot.messages.forEachIndexed { i, message ->
            if (i > 0) output.append(manifest.separator)
            output.render(body, snapshot, i + 1, message)
        }
        output.render(parse(manifest.footer, frameKeys), snapshot)
        return output.toString()
    }
}
