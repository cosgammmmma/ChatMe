package app.chatme.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PluginApiV1Test {
    private val common = """
        "id":"org.example.sample","name":"示例","version":"1.9.2","author":"张三",
        "description":"插件示例","apiVersion":1,"template":"{{text}}"
    """.trimIndent()
    private val message = """{$common,"point":"message.actions","scope":"selectedMessage"}"""
    private val export = """{$common,"point":"export.formats","scope":"visibleBranch","extension":"txt"}"""

    private fun rejects(vararg cases: String) {
        for (raw in cases) assertFailsWith<IllegalArgumentException>(raw.take(180)) { PluginApiV1.parse(raw) }
    }

    @Test fun acceptsBomEscapesAndOnlyOneUtf8DocumentWithinByteLimit() {
        val raw = "\uFEFF \n" + message.replace("示例\"", "\\u793A\\u4F8B\\uD83D\\uDE42\"")
            .replace("{{text}}", """\"\\\/\n\t\r{{text}}""")
        val exact = raw + " ".repeat(PluginApiV1.MAX_BYTES - raw.encodeToByteArray().size)
        val result = PluginApiV1.parse(exact)
        assertEquals("示例🙂", result.name)
        assertEquals("\"\\/\n\t\r{{text}}", result.template)
        assertEquals(ExtensionPoint.MESSAGE, result.point)
        assertEquals("\n\n", PluginApiV1.parse(export).separator)
        rejects(exact + " ", "\uFEFF$raw", message + export, message + "\u00a0", message.replace("张三", "\uD800"))
    }

    @Test fun rejectsMissingDuplicateUnknownAndReservedFields() {
        for (key in listOf("id", "name", "version", "author", "description", "apiVersion", "template", "point", "scope", "extension")) {
            rejects(export.replace(Regex(""",?"$key":("[^"]*"|1),?"""), ",").replace("{,", "{").replace(",}", "}"))
        }
        rejects(
            message.replace("org.example.sample", "chatme.quote"),
            message.replace("message.actions", "unknown"),
            message.replace("selectedMessage", "visibleBranch"),
            message.replaceFirst("{", """{"id":"com.test", """),
            message.replaceFirst("{", """{"\u0069d":"com.test", """),
            message.replaceFirst("{", """{"command":"send", """),
            message.replace("{{text}}", "{{title}}"),
            export.replace("txt", "js"),
        )
        for (extra in listOf(""""extension":"txt"""", """"header":""""", """"footer":""""", """"separator":"\n\n"""")) {
            rejects(message.replaceFirst("{", "{$extra,"))
        }
    }

    @Test fun apiRequiresExactIntegerAndOtherFieldsRequireStrings() {
        for (bad in listOf("0", "2", "10", "1e0", "1.0", "1.0000000000000001", "+1", "01", "\"1\"", "true", "null", "[]", "{}")) {
            rejects(message.replace("\"apiVersion\":1", "\"apiVersion\":$bad"))
        }
        for (bad in listOf("null", "1", "true", "{}", "[]", "[".repeat(20_000))) {
            rejects(message.replace("\"张三\"", bad))
        }
    }

    @Test fun malformedJsonIsRejectedWithoutCoercion() {
        rejects(
            "", "{}", "[$message]", "/*test*/$message", message.dropLast(1), message.dropLast(1) + ",}",
            message.replace("张三", "\\u+041"), message.replace("张三", "\\uD800"), message.replace("张三", "\\a"),
            message.replace("张三", "\r\n"), message.replace("张三", "\\u0000"),
            message.replace("\"id\":", "\"id\" "), message.replace("张三", "\\u１２３４"),
        )
    }

    @Test fun numericUpgradeChecksIdAndAllowsChangedScopeAfterHostConfirmation() {
        val old = PluginApiV1.parse(message)
        val changed = PluginApiV1.parse(export)
        for (version in listOf("1.10.0", "1.9.10", "2.0.0")) {
            PluginApiV1.requireUpdate(old, changed.copy(version = version))
        }
        for (next in listOf(
            old, old.copy(version = "1.8.99"), old.copy(version = "0.99.0"),
            old.copy(version = "1.09.3"), old.copy(id = "org.another.sample", version = "3.0.0"),
            old.copy(apiVersion = 2, version = "3.0.0"),
        )) {
            assertFailsWith<IllegalArgumentException> { PluginApiV1.requireUpdate(old, next) }
        }
    }

    @Test fun tutorialWorksVerbatimAndSupportsDocumentedUpdate() {
        val guide = File("../docs/plugin-api-v1.md").readText().replace("\r\n", "\n")
        val raw = guide.substringAfter("```json\n").substringBefore("\n```")
        val first = PluginApiV1.parse(raw)
        val registry = ExtensionRegistry()
        registry.register(first)
        val selected = MessageSnapshot("assistant", "可以提前交付")
        val draft = "我想再确认一下。\n\n" + registry.commands.message(first.id, selected)
        assertEquals(guide.substringAfter("```text\n").substringBefore("\n```"), draft)
        val next = PluginApiV1.parse(raw.replace("1.0.0", "1.0.1").replace("这个结论需要哪些前提？", "有什么反例？"))
        PluginApiV1.requireUpdate(first, next)
        registry.remove(first.id)
        registry.register(next)
        assertEquals("关于「可以提前交付」\n有什么反例？", registry.commands.message(first.id, selected))
    }

    @Test fun officialExamplesInstallTogetherAndExecuteOnOneRegistry() {
        val dir = listOf(File("../examples"), File("examples")).first { it.isDirectory }
        val files = dir.walkTopDown().filter { it.isFile && it.extension == "json" }.toList()
        assertEquals(5, files.size)
        val registry = ExtensionRegistry()
        for (file in files) {
            val raw = file.readBytes().decodeToString(throwOnInvalidSequence = true)
            registry.register(PluginApiV1.parse(raw))
        }
        assertEquals(ExtensionPoint.entries.toSet(), registry.entries.map { it.point }.toSet())
        val selected = MessageSnapshot("user", "本次会议的主题")
        val snapshot = ConversationSnapshot("周会", listOf(selected, MessageSnapshot("assistant", "项目进度")))
        for (manifest in registry.entries) {
            val result = when (manifest.point) {
                ExtensionPoint.EXPORT -> registry.commands.export(manifest.id, snapshot)
                ExtensionPoint.MESSAGE -> registry.commands.message(manifest.id, selected)
            }
            assertTrue(result.isNotBlank(), manifest.id)
        }
    }
}
