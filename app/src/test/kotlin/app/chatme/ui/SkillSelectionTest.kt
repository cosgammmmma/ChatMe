package app.chatme.ui

import app.chatme.core.SkillFormat
import app.chatme.data.ChatParameters
import app.chatme.data.ModelEntity
import app.chatme.plugins.PluginState
import app.chatme.skills.SkillEntry
import app.chatme.skills.SkillState
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class SkillSelectionTest {
    private fun item(name: String, body: String) = SkillEntry(SkillFormat.create(name, "private description", body), true)
    private val a = item("first", "FIRST-BODY")
    private val b = item("second", "SECOND-BODY")
    private val library = MutableStateFlow(SkillState(true, true, listOf(a, b)))
    private val plugins = MutableStateFlow(PluginState(emptyList(), ready = true))
    private val access = SkillAccess(library, plugins)
    private val model = ModelEntity("m", "p", "model", "model", "UNKNOWN", "unknown",
        null, null, "low,high", false, 1)
    private val use = SkillSelection(listOf(b, a), false)

    @Test fun promptsRemainIndependentAndExpandedTextCountsTowardBudget() {
        fun plan(limit: Int, selected: SkillSelection?) = planChat(
            model.copy(contextWindow = limit), "default", "system",
            ChatParameters(null, null, null, null), app.chatme.net.builtInTools.select(emptySet()), true,
            emptyList(), emptyList(), "openai", "hello", listOf(PendingFile("x.png", "image/png", "/x.png")),
            selected, access,
        )
        val plain = plan(512, null)
        val extra = plan(512, use)
        assertEquals(plain.turns.first(), extra.turns.first())
        assertEquals(plain.turns.last().images, extra.turns.last().images)
        val text = extra.turns.last().text
        assertTrue(text.contains("FIRST-BODY") && text.indexOf("SECOND-BODY") < text.indexOf("FIRST-BODY"))
        assertTrue(text.endsWith("hello"))
        assertFalse(text.contains("private description"))
        assertTrue(extra.params.maxTokens!! < plain.params.maxTokens!!)
        assertTrue(extra.tools.definitions.isEmpty())
        assertTrue(runCatching { plan(18, use) }.isFailure)
        assertEquals("hello", plan(18, null).turns.last().text)
    }

    @Test fun staleSnapshotsAndSafeModeCannotAuthorizeTheNextRound() {
        access.validate(use)
        plugins.value = PluginState(emptyList(), ready = true, safeMode = true)
        assertFalse(access.valid(use))
        plugins.value = PluginState(emptyList(), ready = true)
        library.value = SkillState(true, true, listOf(a, b, item("third", "new")))
        assertTrue(access.valid(use))
        library.value = library.value.copy(entries = listOf(a, b.copy(enabled = false)))
        library.value = library.value.copy(entries = listOf(a, b.copy()))
        assertFalse(access.valid(use))
    }

    @Test fun limitsAreInUtf8AndOneShotDoesNotClearAnotherWindow() {
        val large = item("big", "雪".repeat(12000))
        assertFalse(SkillSelection(listOf(large, item("other", large.skill.body)), true).withinLimit)
        assertFalse(SkillSelection(listOf(a, a), false).withinLimit)
        assertFalse(SkillSelection(List(5) { item("a-it" + it, "x") }, true).withinLimit)
        val source = ChatState(skillSelection = use)
        val other = ChatState(skillSelection = SkillSelection(listOf(b, a), false))
        assertNull(source.afterSkillUse(source))
        assertSame(other.skillSelection, other.afterSkillUse(source))
    }

    @Test fun searchMatchesNameAndDescriptionButNotInstructions() {
        assertTrue(a.matchesSearch("  FIRST  "))
        assertTrue(a.matchesSearch("Private Descr"))
        assertTrue(a.matchesSearch("  "))
        assertFalse(a.matchesSearch("first-body"))
    }

    @Test fun combinedBodyBudgetCountsUtf8BytesAndRoundsOnce() {
        val text = "雪".repeat(5_461) + "a" // Exactly 16 KiB
        val four = List(4) { item("note-$it", text) }
        val full = SkillSelection(four, false)
        assertTrue(full.withinLimit)
        assertEquals(estimateSkillTokens(text.repeat(4)), full.estimatedTokens)
        assertFalse(SkillSelection(four.dropLast(1) + item("more", text + "x"), false).withinLimit)
    }

    @Test fun bundledPresetsAreStandaloneSkillFiles() {
        val root = File(System.getProperty("chatme.root")!!, "app/src/main/assets/skills")
        for (name in listOf("travels-design", "rhine-design")) {
            val skill = SkillFormat.decode(File(root, "$name/SKILL.md").readBytes())
            assertEquals(name, skill.name)
            assertTrue(estimateSkillTokens(skill.body) in 100..2000)
        }
    }
}
