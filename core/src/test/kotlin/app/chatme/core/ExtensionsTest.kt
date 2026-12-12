package app.chatme.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ExtensionsTest {
    private val quote = BuiltInExtensions.entries.single { it.id == "chatme.quote" }.copy(id = "org.demo.quote")
    private val export = BuiltInExtensions.entries.single { it.id == "chatme.text" }.copy(id = "org.demo.text")
    private val question = MessageSnapshot("user", "如何阅读 {{title}}？")
    private val reply = MessageSnapshot("assistant", "{{text}}")
    private val snapshot = ConversationSnapshot("标题 {{role}}", listOf(question, reply))

    @Test fun defensiveReadOnlySnapshot() {
        val source = mutableListOf(question)
        val copy = ConversationSnapshot("标题", source)
        source.clear()
        assertEquals(listOf(question), copy.messages)
        assertFailsWith<UnsupportedOperationException> { (copy.messages as MutableList).clear() }
        assertFailsWith<IllegalArgumentException> { MessageSnapshot("system", "不属于可见分支") }
    }

    @Test fun builtInsUseSameRegistryAndLeaveNoCommandsAfterRemoval() {
        val registry = ExtensionRegistry()
        val commands = registry.commands
        BuiltInExtensions.entries.forEach { registry.register(it, builtIn = true) }
        assertEquals(BuiltInExtensions.entries, registry.entries)
        assertTrue(commands.export("chatme.text", snapshot).contains("user\n如何阅读 {{title}}？"))
        assertTrue(commands.message("chatme.quote", reply).contains("{{text}}"))
        assertFailsWith<IllegalArgumentException> { commands.message("chatme.text", question) }
        assertFailsWith<IllegalArgumentException> { commands.export("chatme.quote", snapshot) }
        BuiltInExtensions.entries.forEach { registry.remove(it.id) }
        assertTrue(registry.entries.isEmpty())
        assertFailsWith<IllegalArgumentException> { commands.message("chatme.quote", question) }
        assertFailsWith<IllegalArgumentException> { commands.export("chatme.text", snapshot) }
    }

    @Test fun duplicateInstallationPreservesExistingTemplateUntilExplicitRemoval() {
        val registry = ExtensionRegistry()
        val commands = registry.commands
        val first = quote.copy(template = "{{role}}={{text}}")
        val replacement = first.copy(template = "新模板 {{text}}")
        registry.register(first)
        assertFailsWith<IllegalArgumentException> { registry.register(replacement) }
        assertEquals("assistant={{text}}", commands.message(first.id, reply))
        registry.remove(first.id)
        registry.register(replacement)
        assertEquals("新模板 {{text}}", commands.message(first.id, reply))
    }

    @Test fun exportUsesOneBasedIndexAndNeverParsesSubstitutions() {
        val registry = ExtensionRegistry()
        registry.register(export.copy(
            header = "{{title}} ({{count}})\n",
            template = "{{index}}/{{count}} {{role}} {{text}}",
            separator = "\n---\n",
            footer = "\n{{count}}",
        ))
        assertEquals(
            "标题 {{role}} (2)\n1/2 user 如何阅读 {{title}}？\n---\n2/2 assistant {{text}}\n2",
            registry.commands.export(export.id, snapshot),
        )
        assertEquals("空 (0)\n\n0", registry.commands.export(export.id, ConversationSnapshot("空", emptyList())))
    }

    @Test fun invalidIdentityScopeOrTemplateNeverRegisters() {
        val registry = ExtensionRegistry()
        val invalid = listOf(
            quote.copy(id = "chatme.extra"), quote.copy(id = "abc"), quote.copy(id = "com.0start"),
            quote.copy(id = "ABC.example"), quote.copy(id = "a..b"), quote.copy(id = "com." + "a".repeat(93)),
            quote.copy(apiVersion = 2), quote.copy(version = "01.2.3"), quote.copy(version = "1.2.1000000"),
            quote.copy(author = " "), quote.copy(name = "a".repeat(49)), quote.copy(name = "a\nb"),
            quote.copy(description = "\u202E反向"), quote.copy(template = "\u0000"), quote.copy(author = "\uD800"),
            quote.copy(template = " "), quote.copy(template = "{{role}}".repeat(129)),
            quote.copy(template = "{{title}}"), quote.copy(template = "{{index}}"), quote.copy(template = "{{count}}"),
            quote.copy(template = "{{apiKey}}"), quote.copy(template = "{{text"), quote.copy(template = "text}}"),
            quote.copy(template = "{{ role }}"), quote.copy(header = "h"), quote.copy(extension = "md"),
            quote.copy(scope = "visibleBranch"), export.copy(scope = "selectedMessage"),
            export.copy(extension = "exe"), export.copy(extension = null),
            export.copy(header = "{{role}}"), export.copy(footer = "{{index}}"), export.copy(separator = "{{text}}"),
        )
        for (item in invalid) {
            assertFailsWith<IllegalArgumentException>(item.toString()) { registry.register(item) }
            assertTrue(registry.entries.isEmpty())
        }
        assertFailsWith<IllegalArgumentException> { registry.register(quote, builtIn = true) }
        registry.register(quote.copy(name = "新模板 🙂", version = "0.0.0", template = "{{text}}".repeat(128)))
        for (suffix in listOf("txt", "md", "csv", "log")) {
            ExtensionValidator.validate(export.copy(extension = suffix))
        }
    }

    @Test fun limitsBothExpandedLengthAndWorkForEmptySubstitutions() {
        val registry = ExtensionRegistry()
        registry.register(quote.copy(template = "{{text}}{{text}}"))
        val exact = MessageSnapshot("assistant", "字".repeat(32768))
        assertEquals(65536, registry.commands.message(quote.id, exact).length)
        assertFailsWith<IllegalArgumentException> { registry.commands.message(quote.id, exact.copy(text = exact.text + "!")) }
        registry.register(export.copy(template = "{{text}}".repeat(128), header = "", separator = ""))
        assertEquals(4194304, registry.commands.export(export.id, ConversationSnapshot("", listOf(exact))).length)
        assertFailsWith<IllegalArgumentException> {
            registry.commands.export(export.id, ConversationSnapshot("", listOf(exact, question)))
        }
        assertFailsWith<IllegalArgumentException> {
            registry.commands.export(export.id, ConversationSnapshot("", List(16_000) { MessageSnapshot("user", "") }))
        }
    }
}
