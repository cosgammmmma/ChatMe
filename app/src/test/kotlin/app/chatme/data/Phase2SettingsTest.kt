package app.chatme.data

import org.junit.Assert.*
import org.junit.Test

class Phase2SettingsTest {
    @Test fun normalizeConversationTitleValidatesAndTrims() {
        assertEquals("实验对话", normalizeConversationTitle("  实验对话  "))
        assertThrows(IllegalArgumentException::class.java) { normalizeConversationTitle("   ") }
        assertThrows(IllegalArgumentException::class.java) { normalizeConversationTitle("a\nb") }
        assertThrows(IllegalArgumentException::class.java) { normalizeConversationTitle("x".repeat(121)) }
    }

    @Test fun normalizeSystemPromptAllowsEmptyAndEnforcesLimit() {
        assertEquals("", normalizeSystemPrompt("   "))
        assertEquals("严谨回答", normalizeSystemPrompt("  严谨回答  "))
        assertThrows(IllegalArgumentException::class.java) { normalizeSystemPrompt("a".repeat(MAX_SYSTEM_PROMPT_CHARS + 1)) }
    }

    @Test fun parseEffortsInputHandlesChineseCommasAndRejectsDuplicates() {
        assertEquals("", parseEffortsInput("  "))
        assertEquals("low,medium,high,max", parseEffortsInput("low， medium, high\nmax"))
        assertThrows(IllegalArgumentException::class.java) { parseEffortsInput("low,low") }
        assertThrows(IllegalArgumentException::class.java) { parseEffortsInput("high level") }
    }

    @Test fun manualModelInputValidatesFieldsAndFallsBackDisplayName() {
        val parsed = ManualModelInput.parse(" deepseek-flash ", "  ", "YES", "none,low,high,max")
        assertEquals("deepseek-flash", parsed.remoteId)
        assertEquals("deepseek-flash", parsed.displayName)
        assertEquals("YES", parsed.vision)
        assertEquals("none,low,high,max", parsed.efforts)
        assertThrows(IllegalArgumentException::class.java) { ManualModelInput.parse("bad id", "Name", "YES", "") }
        assertThrows(IllegalArgumentException::class.java) { ManualModelInput.parse("ok", "Name", "MAYBE", "") }
    }

    @Test fun routeModeInputValidatesCasesAndRejectsDuplicates() {
        val input = RouteModeInput.parse(
            " 实验 ",
            listOf(
                RouteCaseInput(null, " low ", "p1", "m1", "high"),
                RouteCaseInput(null, "max", "p2", "m2", "default"),
            ),
        )
        assertEquals("实验", input.name)
        assertEquals(listOf("low", "max"), input.cases.map { it.caseName })

        assertThrows(IllegalArgumentException::class.java) { RouteModeInput.parse("   ", input.cases) }
        assertThrows(IllegalArgumentException::class.java) { RouteModeInput.parse("空模式", emptyList()) }
        assertThrows(IllegalArgumentException::class.java) {
            RouteModeInput.parse(
                "重复",
                listOf(
                    RouteCaseInput(null, "Low", "p1", "m1", "high"),
                    RouteCaseInput(null, "low", "p2", "m2", "high"),
                ),
            )
        }
    }
}
