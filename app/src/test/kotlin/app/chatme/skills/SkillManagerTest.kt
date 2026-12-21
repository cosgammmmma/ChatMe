package app.chatme.skills

import app.chatme.core.SkillFormat
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SkillManagerTest {
    @get:Rule val folder = TemporaryFolder()
    private val first = SkillFormat.create("paper", "论文阅读", "先分析方法。")
    private val second = SkillFormat.create("notes", "会议笔记", "提炼待办。")

    @Test fun failedAssetCanRetryAndUpgradeCollisionKeepsEditableOriginal() = runBlocking {
        val dir = folder.newFolder()
        val old = SkillManager(dir)
        old.start()
        old.save(first)
        old.setEnabled(old.state.value.entries.single(), true)
        var reads = 0
        val manager = SkillManager(dir) {
            if (++reads == 1) throw IOException("asset unavailable")
            listOf(SkillEntry(first, true, app.chatme.core.CapabilitySource.FIRST_PARTY))
        }
        val host = app.chatme.builtInCapabilities(skills = { manager.state.value.allEntries.map { it.descriptor } })
        manager.start()
        assertNotNull(manager.state.value.error)
        manager.start()
        manager.start()
        assertEquals(2, reads)
        val state = manager.state.value
        assertEquals(setOf(first.name), state.conflicts)
        assertTrue(state.usableEntries.isEmpty())
        assertEquals(first.source, state.allEntries.single().skill.source)
        assertEquals(1, host.capabilities.all().count { it.id == "skill.paper" })
        manager.save(second, state.entries.single())
        assertEquals(2, manager.state.value.usableEntries.size)
        assertEquals(2, host.capabilities.all().count { it.id.startsWith("skill.") })
    }

    @Test fun userControlsPersistButNewAndEditedSkillsAlwaysRequireEnabling() = runBlocking {
        val dir = folder.newFolder()
        val manager = SkillManager(dir)
        assertFalse(manager.state.value.ready)
        assertTrue(runCatching { manager.save(first) }.isFailure)
        manager.start()
        manager.save(first)
        val disabled = manager.state.value.entries.single()
        assertFalse(disabled.enabled)
        manager.setEnabled(disabled, true)
        manager.setActive(false)
        val restarted = SkillManager(dir)
        restarted.start()
        assertEquals(manager.state.value, restarted.state.value)
        assertFalse(restarted.state.value.active)
        val enabled = restarted.state.value.entries.single()
        assertTrue(enabled.enabled)
        // The global switch only affects use in chat, not editing and export.
        restarted.save(second, enabled)
        assertEquals(SkillEntry(second, false), restarted.state.value.entries.single())
        restarted.setActive(true)
        restarted.delete(restarted.state.value.entries.single())
        val empty = SkillManager(dir)
        empty.start()
        assertEquals(SkillState(ready = true), empty.state.value)
    }

    @Test fun duplicateNamesStaleChangesAndMismatchedPreviewsLeaveCatalogUntouched() = runBlocking {
        val dir = folder.newFolder()
        val manager = SkillManager(dir)
        manager.start()
        manager.save(first)
        val stale = manager.state.value.entries.single()
        manager.setEnabled(stale, true)
        manager.save(second)
        val snapshot = manager.state.value
        assertTrue(runCatching { manager.save(first) }.isFailure)
        assertTrue(runCatching { manager.save(second, snapshot.entries.first()) }.isFailure)
        assertTrue(runCatching { manager.save(first.copy(body = "tampered"), snapshot.entries.first()) }.isFailure)
        assertTrue(runCatching { manager.setEnabled(stale, false) }.isFailure)
        assertTrue(runCatching { manager.delete(stale) }.isFailure)
        assertTrue(runCatching { manager.save(first, stale) }.isFailure)
        assertSame(snapshot, manager.state.value)
        val reopened = SkillManager(dir)
        reopened.start()
        assertEquals(snapshot, reopened.state.value)
    }

    @Test fun concurrentInsertsAreSerializedWithoutOverwritingOneAnother() = runBlocking {
        val manager = SkillManager(folder.newFolder())
        manager.start()
        val results = listOf(first, second, first).map { skill ->
            async { runCatching { manager.save(skill) }.isSuccess }
        }.awaitAll()
        assertEquals(2, results.count { it })
        assertEquals(setOf(first, second), manager.state.value.entries.map { it.skill }.toSet())
    }

    @Test fun writeFailureKeepsPreviousPublishedState() = runBlocking {
        val dir = folder.newFolder().resolve("skills")
        val manager = SkillManager(dir)
        manager.start()
        val before = manager.state.value
        dir.writeText("not a directory")
        assertTrue(runCatching { manager.save(first) }.exceptionOrNull() is IOException)
        assertSame(before, manager.state.value)
        assertEquals("not a directory", dir.readText())
    }

    @Test fun corruptionFailsClosedAndDoesNotOverwriteTheOriginalFile() = runBlocking {
        val dir = folder.newFolder()
        val manager = SkillManager(dir)
        manager.start()
        manager.save(first)
        manager.setEnabled(manager.state.value.entries.single(), true)
        val catalog = dir.resolve("catalog")
        val bytes = catalog.readBytes()
        val recovered = SkillManager(dir)
        for (broken in listOf(
            bytes.copyOf().apply { this[4] = 0 }, // CRC protects the global switch too.
            bytes.copyOf(8), bytes + 0.toByte(),
        )) {
            catalog.writeBytes(broken)
            recovered.start()
            assertFalse(recovered.state.value.ready)
            assertFalse(recovered.state.value.active)
            assertNotNull(recovered.state.value.error)
            assertTrue(runCatching { recovered.save(second) }.isFailure)
            assertArrayEquals(broken, catalog.readBytes())
        }
        catalog.writeBytes(bytes)
        recovered.start()
        assertEquals(manager.state.value, recovered.state.value)
    }

    @Test fun mergeRestoredRespectsConflictChoiceAndSkipsBuiltInCollisions() = runBlocking {
        val dir = folder.newFolder()
        val builtIn = SkillEntry(
            skill = SkillFormat.parse("---\nname: builtin-one\ndescription: Built-in\n---\nBuilt-in body"),
            enabled = true,
            source = app.chatme.core.CapabilitySource.FIRST_PARTY,
        )
        val manager = SkillManager(dir, builtIn = listOf(builtIn))
        manager.start()
        manager.save(first)
        manager.setEnabled(manager.state.value.entries.single(), false)

        val updatedFirst = SkillFormat.parse("---\nname: ${first.name}\ndescription: Updated\n---\nUpdated body")
        val collidingBuiltIn = SkillFormat.parse("---\nname: builtin-one\ndescription: Clash\n---\nClash body")

        // Keep local on conflict, still add non-conflicting second, skip built-in collision.
        val addedKeepLocal = manager.mergeRestored(
            listOf(updatedFirst to true, second to true, collidingBuiltIn to true),
            overwriteConflicts = false,
            expected = manager.state.value.entries.associateBy { it.skill.name },
        )
        assertEquals(1, addedKeepLocal)
        assertEquals(listOf(first.name, second.name), manager.state.value.entries.map { it.skill.name })
        assertEquals(first.source, manager.state.value.entries.first { it.skill.name == first.name }.skill.source)
        assertFalse(manager.state.value.entries.first { it.skill.name == first.name }.enabled)
        assertTrue(manager.state.value.entries.first { it.skill.name == second.name }.enabled)

        // Overwrite conflict when overwriteConflicts = true.
        val overwritten = manager.mergeRestored(listOf(updatedFirst to true), true,
            manager.state.value.entries.associateBy { it.skill.name })
        assertEquals(1, overwritten)
        val after = manager.state.value.entries.first { it.skill.name == first.name }
        assertEquals(updatedFirst.source, after.skill.source)
        assertTrue(after.enabled)
    }
}
