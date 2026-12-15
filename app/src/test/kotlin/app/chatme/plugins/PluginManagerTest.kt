package app.chatme.plugins

import app.chatme.ExtensionHost
import app.chatme.core.BuiltInExtensions
import app.chatme.core.ConversationSnapshot
import app.chatme.core.MessageSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PluginManagerTest {
    @get:Rule val folder = TemporaryFolder()
    private val host = ExtensionHost()

    @Test fun admissionsClosedThroughoutCommitAndFailedSaveRestoresRevision() = runBlocking {
        val manager = PluginManager(folder.newFolder(), host)
        assertSame(host.active, manager.state)
        assertTrue(manager.state.value.registry.entries.isEmpty())
        manager.start()
        val before = manager.state.value
        assertThrows(IllegalStateException::class.java) { before.registry.remove("chatme.quote") }
        assertThrows(java.io.IOException::class.java) {
            host.commit {
                assertFalse(manager.state.value.ready)
                assertTrue(manager.state.value.registry.entries.isEmpty())
                throw java.io.IOException("disk full")
            }
        }
        assertSame(before, manager.state.value)
    }
    private val quote = """{"id":"org.sample.quote","name":"引用","author":"Sam","description":"选中消息","version":"1.0.0","apiVersion":1,"point":"message.actions","scope":"selectedMessage","template":"q:{{text}}"}"""
    private val export = """{"id":"org.sample.txt","name":"正文","author":"Sam","description":"全部可见","version":"1.0.0","apiVersion":1,"point":"export.formats","scope":"visibleBranch","template":"{{text}}","extension":"txt"}"""
    private val message = MessageSnapshot("user", "hello")
    private val branch = ConversationSnapshot("topic", listOf(message))
    private val id = "org.sample.quote"

    @Test fun officialExamplesSurviveDisabledUpgradeAndUninstall() = runBlocking {
        val dir = folder.newFolder()
        var manager = PluginManager(dir, host)
        manager.start()
        val examples = File(requireNotNull(System.getProperty("chatme.root")), "examples")
            .walkTopDown().filter { it.extension == "json" }.map { it.readText() }.toList()
        assertEquals(5, examples.size)
        for (raw in examples) manager.install(raw)
        for (raw in examples) {
            val entry = app.chatme.core.PluginApiV1.parse(raw)
            val key = entry.id
            fun render(): String = host.active.value.registry.commands.run {
                if (entry.point == app.chatme.core.ExtensionPoint.EXPORT) export(key, branch)
                else message(key, message)
            }
            val original = render()
            assertTrue(original.contains("hello"))
            val update = raw.replace("1.0.0", "1.0.1").replace("{{text}}", "updated:{{text}}")
            val pending = File(dir, "pending")
            assertTrue(pending.mkdir())
            assertTrue(runCatching { manager.install(update, key) }.isFailure)
            assertEquals(original, render())
            assertFalse(pending.exists())
            manager = PluginManager(dir, host)
            manager.start()
            assertEquals(original, render())
            manager.setEnabled(key, false)
            assertTrue(runCatching { render() }.isFailure)
            manager.install(update, key)
            manager = PluginManager(dir, host)
            manager.start()
            assertTrue(manager.state.value.registry.entries.none { it.id == key })
            manager.setEnabled(key, true)
            assertEquals(original.replace("hello", "updated:hello"), render())
            manager.uninstall(key)
            assertTrue(runCatching { render() }.isFailure)
        }
        manager.disableAll()
        val restarted = PluginManager(dir, host)
        restarted.start()
        assertTrue(restarted.state.value.registry.entries.isEmpty())
        assertEquals(BuiltInExtensions.entries.map { it.id }, restarted.state.value.plugins.map { it.manifest.id })
    }

    @Test fun oldPreviewCannotSurviveReenableUpgradeOrUninstall() = runBlocking {
        val manager = PluginManager(folder.newFolder(), host)
        manager.start()
        manager.install(quote)
        val chat = app.chatme.ui.ChatState(conversationId = "c", sessionKey = "c", recovering = false,
            messages = listOf(app.chatme.data.MessageEntity("m", "c", null, "user", "hello", 1, true)))
        fun preview() = host.active.value.registry.let { registry ->
            app.chatme.ui.ActionRequest(registry, registry.entries.single { it.id == id }, chat, "m").render()
        }
        val first = preview()
        manager.setEnabled(id, false)
        manager.setEnabled(id, true)
        assertNull(first.appendTo(chat, host.active.value.registry))
        val second = preview()
        manager.install(quote.replace("1.0.0", "1.1.0"), id)
        assertNull(second.appendTo(chat, host.active.value.registry))
        val third = preview()
        manager.uninstall(id)
        assertNull(third.appendTo(chat, host.active.value.registry))
    }

    @Test fun stableIdsSurviveReorderingRemovalAndInsertionAcrossWordBoundary() {
        val dir = folder.newFolder()
        val items = (0..40).map { BuiltInExtensions.entries.first().copy(id = "chatme.item$it") }
        val store = PluginStore(dir, items)
        val raw = "  $quote\n"
        store.save(store.load(false).first.change("chatme.item0", false).change("chatme.item39", false)
            .install(raw, null).change(id, false))
        val next = listOf(items.first().copy(id = "chatme.newitem")) + items.reversed().filterNot { it == items[0] }
        val loaded = PluginStore(dir, next).load(false).first
        assertEquals(next.map { it.id } + id, loaded.records.map { it.plugin.manifest.id })
        assertEquals(listOf("chatme.item39", id), loaded.records.filterNot { it.plugin.enabled }.map { it.plugin.manifest.id })
        assertEquals(raw, loaded.records.last().raw)
    }

    @Test fun failedToggleAndUnknownVersionNeverReplaceCommittedBytes() = runBlocking {
        val dir = folder.newFolder()
        val manager = PluginManager(dir, host)
        manager.start()
        manager.install(quote)
        val state = manager.state.value
        val active = host.active.value.registry
        val file = File(dir, "catalog")
        val bytes = file.readBytes()
        assertTrue(File(dir, "pending").mkdir())
        assertTrue(runCatching { manager.setEnabled(id, false) }.isFailure)
        assertSame(state, manager.state.value)
        assertSame(active, host.active.value.registry)
        assertArrayEquals(bytes, file.readBytes())
        bytes[3] = 99
        file.writeBytes(bytes)
        val unknown = PluginManager(dir, host)
        unknown.start()
        assertFalse(unknown.state.value.ready)
        assertTrue(runCatching { unknown.disableAll() }.isFailure)
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun twoExtensionsUpdateRollbackRestartAndRemove() = runBlocking {
        val dir = folder.newFolder()
        val manager = PluginManager(dir, host)
        manager.start()
        manager.install(quote)
        manager.install(export)
        assertEquals("q:hello", host.active.value.registry.commands.message(id, message))
        assertEquals("hello", host.active.value.registry.commands.export("org.sample.txt", branch))
        val newer = quote.replace("1.0.0", "1.1.0").replace("q:", "updated:")
        val before = host.active.value.registry
        for (invalid in listOf(quote, newer.replace("{{text}}", "{{key}}"), export)) {
            assertTrue(runCatching { manager.install(invalid, id) }.isFailure)
            assertSame(before, host.active.value.registry)
        }
        // Simulate write failure before rename without changing the previously committed catalog.
        val blocked = File(dir, "pending")
        assertTrue(blocked.mkdir())
        assertTrue(runCatching { manager.install(newer, id) }.isFailure)
        assertSame(before, host.active.value.registry)
        val reloaded = PluginManager(dir, host)
        reloaded.start()
        assertEquals("q:hello", host.active.value.registry.commands.message(id, message))
        reloaded.setEnabled(id, false)
        reloaded.install(newer, id)
        assertFalse(host.active.value.registry.entries.any { it.id == id })
        reloaded.setEnabled(id, true)
        assertEquals("updated:hello", host.active.value.registry.commands.message(id, message))
        reloaded.disableExternal()
        assertEquals(2, host.active.value.registry.entries.size)
        reloaded.uninstall(id)
        assertTrue(runCatching { reloaded.uninstall("chatme.text") }.isFailure)
        reloaded.disableAll()
        val final = PluginManager(dir, host)
        final.start()
        assertEquals(3, final.state.value.plugins.size)
        assertTrue(host.active.value.registry.entries.isEmpty())
    }

    @Test fun safeModeRestartKeepsDisabledPluginsOffAndUninstallIsPermanent() = runBlocking {
        val dir = folder.newFolder()
        val manager = PluginManager(dir, host)
        manager.start()
        manager.install(quote)
        manager.install(export)
        manager.setEnabled(id, false)
        manager.setSafeMode(true)
        val restarted = PluginManager(dir, host)
        restarted.start()
        assertTrue(restarted.state.value.safeMode)
        assertEquals(2, host.active.value.registry.entries.size)
        restarted.uninstall("org.sample.txt")
        restarted.setSafeMode(false)
        val restored = PluginManager(dir, host)
        restored.start()
        assertFalse(restored.state.value.safeMode)
        assertFalse(restored.state.value.plugins.single { it.manifest.id == id }.enabled)
        assertFalse(restored.state.value.plugins.any { it.manifest.id == "org.sample.txt" })
        assertEquals(2, host.active.value.registry.entries.size)
    }

    @Test fun failedSafeModeWritePreservesCatalogUntilRetry() = runBlocking {
        val dir = folder.newFolder()
        val manager = PluginManager(dir, host)
        manager.start()
        manager.install(quote)
        manager.install(export)
        manager.setEnabled(id, false)
        val catalog = File(dir, "catalog")
        val original = catalog.readBytes()
        assertTrue(File(dir, "pending").mkdir())
        manager.start(forceSafe = true)
        assertArrayEquals(original, catalog.readBytes())
        assertTrue(manager.state.value.safeMode)
        assertFalse(manager.state.value.ready)
        assertTrue(manager.state.value.warning.isNotBlank())
        assertFalse(host.active.value.registry.entries.any { it.id == "org.sample.txt" })
        assertTrue(runCatching { manager.disableAll() }.isFailure)
        manager.start()
        assertTrue(manager.state.value.ready && manager.state.value.safeMode)
        manager.setSafeMode(false)
        val restarted = PluginManager(dir, host)
        restarted.start()
        assertFalse(restarted.state.value.safeMode)
        assertFalse(restarted.state.value.plugins.single { it.manifest.id == id }.enabled)
        assertEquals("hello", host.active.value.registry.commands.export("org.sample.txt", branch))
    }

    @Test fun interruptedLoadingAndCorruptionFailClosed() = runBlocking {
        val dir = folder.newFolder()
        val manager = PluginManager(dir, host)
        manager.start()
        manager.install(export)
        manager.install(quote)
        File(dir, "loading").createNewFile()
        val afterCrash = PluginManager(dir, host)
        afterCrash.start()
        assertTrue(afterCrash.state.value.safeMode)
        assertEquals(2, host.active.value.registry.entries.size)
        afterCrash.setSafeMode(false)
        assertEquals(4, host.active.value.registry.entries.size)
        afterCrash.start(forceSafe = true)
        assertTrue(afterCrash.state.value.safeMode)
        val file = File(dir, "catalog")
        val bytes = file.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        file.writeBytes(bytes)
        val damaged = PluginManager(dir, host)
        damaged.start()
        assertTrue(damaged.state.value.warning.isNotEmpty())
        assertEquals(3, damaged.state.value.plugins.size)
        assertArrayEquals(bytes, dir.listFiles()!!.single { it.name.startsWith("damaged-") }.readBytes())
        damaged.setSafeMode(false)
        assertEquals("hello", host.active.value.registry.commands.export("org.sample.txt", branch))
        file.writeText("broken")
        val broken = PluginManager(dir, host)
        broken.start()
        assertTrue(broken.state.value.ready && broken.state.value.safeMode)
        assertEquals("broken", dir.listFiles()!!.single { it.name.startsWith("invalid-") }.readText())
        assertEquals(2, host.active.value.registry.entries.size)
    }
}
