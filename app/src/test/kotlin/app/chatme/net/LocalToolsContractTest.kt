package app.chatme.net

import app.chatme.capability.ToolRegistry
import app.chatme.capability.ToolResult
import app.chatme.core.Json
import app.chatme.core.RiskLevel
import app.chatme.features.localtools.localToolsPlugin
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class LocalToolsContractTest {
    private val catalogTools = app.chatme.testCapabilities().tools

    @Test fun localPluginContributesSixReadOnlyTemplatesInOrder() {
        val definitions = localToolsPlugin().tools.map { it.definition }
        assertEquals(listOf("calculator", "local.units", "local.datetime", "local.checklist", "local.draft", "local.calendar_event"), definitions.map { it.id })
        assertEquals(definitions, catalogTools.definitions.take(6))
        assertTrue(definitions.all { it.readOnly && it.defaultEnabled && it.riskLevel == RiskLevel.SAFE_LOCAL })
    }

    @Test fun calculatorExpressionModeEvaluatesAndReplaysCleanlyAcrossProtocols() = runBlocking {
        val tools = catalogTools.select(setOf("calculator"))
        val exprArgs = Json.parse("""{"expression":"(12.5 + 3.5) * -2 / 4"}""") as Json.Obj
        val call = tools.parse("c_expr", "calculator", exprArgs)
        assertEquals("(12.5 + 3.5) * -2 / 4", call.preview)
        assertEquals(RiskLevel.SAFE_LOCAL, call.definition.riskLevel)
        assertEquals("-8", call.execute(true).value)
        assertThrows(IllegalStateException::class.java) { runBlocking { call.execute(true) } }

        // Invalid expression & division by zero rejected before approval
        for (bad in listOf("""{"expression":"1 / (2 - 2)"}""", """{"expression":"1e9"}""", """{"expression":"(1+2"}""", """{"expression":"1+1","a":"1"}""")) {
            assertTrue("Expected failure for $bad", runCatching {
                tools.parse("c_bad", "calculator", Json.parse(bad) as Json.Obj)
            }.isFailure)
        }

        // Verify replay serialization works cleanly for expression arguments
        val round = ToolRound(listOf(ToolCallEntry(ToolResult(call, "-8"), null)), "")
        for (kind in listOf(PROVIDER_OPENAI, PROVIDER_ANTHROPIC, PROVIDER_GEMINI)) {
            val encoded = Buffer().apply { writeRounds(kind, listOf(round)) }.readUtf8()
            assertTrue("$kind should contain tool name", encoded.contains("calculator"))
            assertTrue("$kind should contain result", encoded.contains("-8"))
        }
    }

    @Test fun dateTimeToolSupportsAllActionsWithInjectedClockAndOneShotExecution(): Unit = runBlocking {
        val fixedClock = Clock.fixed(Instant.parse("2026-12-20T07:00:00Z"), ZoneId.of("Asia/Shanghai"))
        val registry = ToolRegistry(localToolsPlugin(fixedClock).tools).select(setOf("local.datetime"))
        val def = registry.definitions.single()
        assertEquals("local.datetime", def.id)
        assertEquals(RiskLevel.SAFE_LOCAL, def.riskLevel)
        assertTrue(def.defaultEnabled)

        val nowCall = registry.parse("dt1", "date_time", Json.parse("""{"action":"now","timezone":"Asia/Shanghai"}""") as Json.Obj)
        val nowJson = Json.parse(nowCall.execute(true).value) as Json.Obj
        assertEquals(Json.Str("2026-12-20"), nowJson.map["date"])
        assertEquals(Json.Str("星期日"), nowJson.map["weekday_zh"])
        assertThrows(IllegalStateException::class.java) { runBlocking { nowCall.execute(true) } }

        val diffCall = registry.parse("dt2", "date_time", Json.parse("""{"action":"diff","start_date":"2026-12-21","end_date":"2026-12-25"}""") as Json.Obj)
        val diffJson = Json.parse(diffCall.execute(true).value) as Json.Obj
        assertEquals(Json.Num(4.0), diffJson.map["days"])
        assertEquals(Json.Num(4.0), diffJson.map["workdays_between"])

        assertThrows(IllegalArgumentException::class.java) {
            registry.parse("dt3", "date_time", Json.parse("""{"action":"weekday","date":"not-a-date"}""") as Json.Obj)
        }
    }

    @Test fun checklistToolOrganizesLocallyWithOneShotExecution(): Unit = runBlocking {
        val registry = catalogTools.select(setOf("local.checklist"))
        val def = registry.definitions.single()
        assertEquals("organize_checklist", def.name)
        assertEquals(RiskLevel.SAFE_LOCAL, def.riskLevel)
        assertTrue(def.defaultEnabled)

        val call = registry.parse(
            "cl1",
            "organize_checklist",
            Json.parse("""{"title":"周末采购","raw_text":"- 牛奶\n- 紧急买药\n- 牛奶\n- [x] 拿快递"}""") as Json.Obj,
        )
        assertTrue(call.preview.contains("周末采购"))
        val out = Json.parse(call.execute(true).value) as Json.Obj
        assertEquals(Json.Num(3.0), out.map["total"])
        assertEquals(Json.Num(1.0), out.map["duplicates_removed"])
        assertTrue((out.map["markdown"] as Json.Str).value.contains("- [ ] 紧急买药（高优先）"))
        assertThrows(IllegalStateException::class.java) { runBlocking { call.execute(true) } }

        assertThrows(IllegalArgumentException::class.java) {
            registry.parse("cl2", "organize_checklist", Json.parse("""{"items":[]}""") as Json.Obj)
        }
    }
}
