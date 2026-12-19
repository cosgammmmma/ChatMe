package app.chatme.ui

import app.chatme.core.SkillFormat
import app.chatme.data.ChatParameters
import app.chatme.data.ModelEntity
import app.chatme.net.ChatTurn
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
    private val access = SkillAccess(library)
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
        assertEquals(plain.turns.last(), extra.turns.last())
        assertEquals("hello", extra.turns.last().text)
        val slot = extra.turns[1]
        assertEquals("system", slot.role)
        assertTrue(slot.text.contains("FIRST-BODY") && slot.text.indexOf("SECOND-BODY") < slot.text.indexOf("FIRST-BODY"))
        assertFalse(slot.text.contains("private description"))
        assertTrue(extra.params.maxTokens!! < plain.params.maxTokens!!)
        assertTrue(extra.tools.definitions.isEmpty())
        assertTrue(runCatching { plan(18, use) }.isFailure)
        assertEquals("hello", plan(18, null).turns.last().text)
    }

    @Test fun autoMatchedBuiltInSkillMountsIntoSystemSlotWithoutTouchingUserText() {
        val builtIn = SkillEntry(
            skill = SkillFormat.create("travels-design", "纸飞机、星轨、航空信笺风格界面", "TRAVELS-RULE"),
            enabled = true,
            source = app.chatme.core.CapabilitySource.FIRST_PARTY,
            autoMatch = true,
            keywords = setOf("众生行迹", "纸飞机"),
        )
        val autoLib = MutableStateFlow(SkillState(ready = true, active = true, builtInEntries = listOf(builtIn)))
        val autoAccess = SkillAccess(autoLib)
        val matched = planChat(
            model.copy(contextWindow = 1024), "default", "host-system",
            ChatParameters(null, null, null, null), app.chatme.net.builtInTools.select(emptySet()), true,
            emptyList(), emptyList(), "openai", "帮我按众生行迹风格设计一个页面", emptyList(),
            skills = null, skillAccess = autoAccess,
        )
        assertEquals(ChatTurn("system", "host-system"), matched.turns[0])
        assertEquals("system", matched.turns[1].role)
        assertTrue(matched.turns[1].text.contains("TRAVELS-RULE"))
        assertEquals("帮我按众生行迹风格设计一个页面", matched.turns.last().text)

        val unrelated = planChat(
            model.copy(contextWindow = 1024), "default", "host-system",
            ChatParameters(null, null, null, null), app.chatme.net.builtInTools.select(emptySet()), true,
            emptyList(), emptyList(), "openai", "今天天气怎么样", emptyList(),
            skills = null, skillAccess = autoAccess,
        )
        assertEquals(2, unrelated.turns.size)
        assertEquals("今天天气怎么样", unrelated.turns.last().text)
    }

    @Test fun staleSnapshotsCannotAuthorizeTheNextRound() {
        access.validate(use)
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
