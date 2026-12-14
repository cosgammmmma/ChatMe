package app.chatme.ui

import app.chatme.core.BuiltInExtensions
import app.chatme.core.ExtensionRegistry
import app.chatme.data.MessageEntity
import org.junit.Assert.*
import org.junit.Test

class ExtensionActionsTest {
    @Test fun pickerReturnsOriginalDocumentOnceAndDiscardsStalePluginResults() {
        val pending = PendingExport()
        val original = state.exportSnapshot().format(BuiltInFormat.JSON)
        pending.begin(original, null)
        assertSame(original, pending.take(state.copy(sessionKey = "elsewhere"), registry))
        assertNull(pending.take(state, registry))
        val request = ActionRequest(registry, registry.entries.single { it.id == "chatme.text" }, state)
        pending.begin(request.render().document(), request)
        assertNull(pending.take(state.copy(currentLeafId = "q"), registry))
        assertFalse(pending.busy)
        pending.begin(request.render().document(), request)
        assertNull(pending.take(state, ExtensionRegistry()))
    }
    private val registry = ExtensionRegistry().apply {
        BuiltInExtensions.entries.forEach { register(it, builtIn = true) }
    }
    private val ask = MessageEntity("q", "c", null, "user", "hello", 1, true)
    private val reply = MessageEntity("r", "c", "q", "assistant", "selected", 2, true, reasoning = "private")
    private val state = ChatState(
        recovering = false, conversationId = "c", sessionKey = "c", currentLeafId = "r",
        messages = listOf(ask, reply), systemPrompt = "system secret", draft = "original",
    )

    @Test fun selectedMessageOnlyAndDraftAlwaysAppendedToLatestText() {
        val entry = registry.entries.single { it.id == "chatme.quote" }
        val preview = ActionRequest(registry, entry, state, "r").render()
        assertTrue(preview.content.contains("selected"))
        assertFalse(preview.content.contains("hello"))
        assertFalse(preview.content.contains("private"))
        assertEquals("original", state.draft)
        assertEquals("changed\n\n" + preview.content, preview.appendTo(state.copy(draft = "changed"), registry))
        assertNull(preview.appendTo(state.copy(sessionKey = "other"), registry))
        assertNull(preview.appendTo(state.copy(currentLeafId = "q"), registry))
        assertNull(preview.appendTo(state.copy(messages = listOf(ask)), registry))
        assertNull(preview.appendTo(state.copy(sending = true), registry))
        registry.remove(entry.id)
        assertNull(preview.appendTo(state, registry))
    }

    @get:org.junit.Rule val folder = org.junit.rules.TemporaryFolder()
    @Test fun removedOrReplacedEntriesInvalidateOutstandingActions() = kotlinx.coroutines.runBlocking {
        val host = app.chatme.ExtensionHost()
        check(!host.active.value.ready && host.active.value.registry.entries.isEmpty())
        val manager = app.chatme.plugins.PluginManager(folder.newFolder(), host)
        manager.start()
        check(host.active.value.ready)
        val old = host.active.value.registry
        val entry = old.entries.single { it.id == "chatme.quote" }
        val preview = ActionRequest(old, entry, state, "r").render()
        manager.disableAll()
        assertTrue(host.active.value.registry.entries.isEmpty())
        assertNull(preview.appendTo(state, host.active.value.registry))
        manager.setEnabled(entry.id, true)
        assertNull(preview.appendTo(state, host.active.value.registry))
        assertThrows(IllegalArgumentException::class.java) { app.chatme.plugins.PluginState(List(2) { app.chatme.plugins.InstalledPlugin(entry, true, true) }, ready = true) }
        assertEquals(listOf(entry), host.active.value.registry.entries)
    }

    @Test fun textExportSeesOnlyVisibleMessageBody() {
        val entry = registry.entries.single { it.id == "chatme.text" }
        val branch = state.copy(messages = state.messages + reply.copy(id = "s", text = "sibling"))
        val preview = ActionRequest(registry, entry, branch).render()
        assertTrue(preview.document().fileName.endsWith(".txt"))
        assertTrue(preview.content.contains("selected"))
        listOf("sibling", "system secret", "original", "private").forEach { assertFalse(preview.content.contains(it)) }
        assertNull(preview.appendTo(branch, registry))
    }
}
