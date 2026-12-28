package app.chatme.ui

import app.chatme.core.CapabilityBudget
import app.chatme.core.CapabilitySource
import app.chatme.core.Json
import app.chatme.core.RiskLevel
import app.chatme.core.SkillFormat
import app.chatme.capability.LocalTool
import app.chatme.net.PROVIDER_ANTHROPIC
import app.chatme.net.PROVIDER_GEMINI
import app.chatme.net.PROVIDER_OPENAI
import app.chatme.capability.PreparedTool
import app.chatme.capability.ToolDefinition
import app.chatme.capability.ToolRegistry
import app.chatme.capability.ToolResult
import app.chatme.net.ToolRound
import app.chatme.net.ToolStream
import app.chatme.runtime.executeToolBatch
import app.chatme.testCapabilities
import app.chatme.net.writeDefinition
import app.chatme.net.writeRounds
import app.chatme.skills.SkillEntry
import app.chatme.skills.SkillManager
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CapabilityKernelTest {
    @get:Rule val folder = TemporaryFolder()

    private fun simpleTool(
        id: String,
        name: String,
        riskLevel: RiskLevel,
        readOnly: Boolean = riskLevel != RiskLevel.MUTATING_EXTERNAL,
        action: suspend (String) -> String = { "ok:$it" },
    ): LocalTool {
        val def = ToolDefinition(
            id = id,
            name = name,
            label = name,
            description = "Test tool $name",
            schema = """{"type":"object","properties":{"v":{"type":"string"}},"required":["v"]}""",
            riskLevel = riskLevel,
            defaultEnabled = riskLevel == RiskLevel.SAFE_LOCAL,
            source = CapabilitySource.FIRST_PARTY,
            readOnly = readOnly,
        )
        return LocalTool(def) { args ->
            val v = (args.map["v"] as Json.Str).value
            PreparedTool("$name($v)") { action(v) }
        }
    }

    @Test fun catalogToolsDefaultEnabledWithRiskLevels() {
        val catalogTools = testCapabilities().tools
        val defaults = listOf(
            "calculator" to "calculator", "local.units" to "convert_units",
            "local.datetime" to "date_time", "local.checklist" to "organize_checklist",
            "local.draft" to "prepare_draft", "local.calendar_event" to "prepare_calendar_event",
            "web.fetch" to "fetch_webpage",
        )
        assertEquals(defaults, catalogTools.definitions.map { it.id to it.name })
        assertEquals(catalogTools.definitions, testCapabilities(webSearchRunner = null).tools.definitions)
        assertEquals(
            setOf("calculator", "local.units", "local.datetime", "local.checklist", "local.draft", "local.calendar_event", "web.fetch"),
            catalogTools.defaultEnabledIds,
        )
        val byId = catalogTools.definitions.associateBy { it.id }
        assertEquals(RiskLevel.SAFE_LOCAL, byId.getValue("calculator").riskLevel)
        assertEquals(RiskLevel.SAFE_LOCAL, byId.getValue("local.units").riskLevel)
        assertEquals(RiskLevel.SAFE_LOCAL, byId.getValue("local.datetime").riskLevel)
        assertEquals(RiskLevel.SAFE_LOCAL, byId.getValue("local.checklist").riskLevel)
        assertEquals(RiskLevel.READ_NETWORK, byId.getValue("web.fetch").riskLevel)

        val production = testCapabilities { _, _ -> error("注册时不应发起搜索") }.tools
        val all = defaults + ("web.search" to "search_web")
        assertEquals(all, production.definitions.map { it.id to it.name })
        assertEquals(all.map { it.first }.toSet(), production.defaultEnabledIds)
        assertEquals(catalogTools.definitions, production.definitions.take(7))
        assertEquals(RiskLevel.READ_NETWORK, production.definitions.last().riskLevel)
    }

    @Test fun toolStreamParsesMultiCallBatchesAndEncodesErrorFlags() {
        val t1 = simpleTool("t1", "alpha", RiskLevel.SAFE_LOCAL)
        val t2 = simpleTool("t2", "beta", RiskLevel.SAFE_LOCAL)
        val reg = ToolRegistry(listOf(t1, t2), CapabilityBudget(softStepBudget = 2, maxSteps = 4, maxCallsPerRound = 4))

        val openAi = ToolStream(PROVIDER_OPENAI, round = 1)
        // Deliver index 1 before index 0 to confirm sorting by index.
        openAi.accept(Json.parse("""{"choices":[{"delta":{"tool_calls":[{"index":1,"id":"c2","function":{"name":"beta","arguments":"{\"v\":\"b\"}"}}]}}]}""") as Json.Obj)
        openAi.accept(Json.parse("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"alpha","arguments":"{\"v\":\"a\"}"}}]},"finish_reason":"tool_calls"}]}""") as Json.Obj)
        val batch = openAi.completeBatch(reg)
        assertEquals(listOf("c1", "c2"), batch.map { it.first.id })

        val defBuf = Buffer().apply { writeDefinition(PROVIDER_OPENAI, reg) }.readUtf8()
        assertTrue(defBuf.contains(""""parallel_tool_calls":true"""))

        val errResult = ToolResult.failure(batch[1].first, ToolResult.STATUS_DENIED, "user_denied", "拒绝")
        val okResult = ToolResult(batch[0].first, "ok:a")
        val round = ToolRound(
            listOf(
                app.chatme.net.ToolCallEntry(okResult, null),
                app.chatme.net.ToolCallEntry(errResult, null),
            ),
            "",
        )
        val anthropicJson = Buffer().apply { writeRounds(PROVIDER_ANTHROPIC, listOf(round)) }.readUtf8()
        assertTrue(anthropicJson.contains(""""is_error":true"""))
        val geminiJson = Buffer().apply { writeRounds(PROVIDER_GEMINI, listOf(round)) }.readUtf8()
        assertTrue(geminiJson.contains(""""error":"""))
        assertTrue(geminiJson.contains(""""result":"""))
    }

    @Test fun selectedUnitsExecuteOnceWithoutApproval(): Unit = runBlocking {
        val tools = testCapabilities { _, _ -> error("换算不应执行搜索") }.tools.select(setOf("local.units"))
        val args = Json.parse("""{"value":"-40.00","from":"摄氏度","to":"华氏度"}""") as Json.Obj
        val call = tools.parse("t1", "convert_units", args)
        val started = mutableListOf<String>()
        val outcome = executeToolBatch(
            calls = listOf(call to null), tools = tools, completedSteps = 0,
            requestApproval = { error("换算不应请求批准") },
            onExecuteStart = { calls -> started += calls.map { it.id } },
        )
        assertEquals(listOf("t1"), started)
        assertEquals("-40 华氏度", outcome.entries.single().result.value)
        assertThrows(IllegalStateException::class.java) { runBlocking { call.execute(true) } }
    }

    @Test fun executeToolBatchAutoAllowsSafeLocalAndConvertsDenialAndFailure() = runBlocking {
        val safe = simpleTool("safe", "safe_op", RiskLevel.SAFE_LOCAL)
        val failing = simpleTool("fail", "fail_op", RiskLevel.SAFE_LOCAL) { error("boom") }
        val network = simpleTool("net", "net_op", RiskLevel.READ_NETWORK)
        val reg = ToolRegistry(listOf(safe, failing, network), CapabilityBudget(softStepBudget = 2, maxSteps = 5, maxCallsPerRound = 4))

        val prompted = mutableListOf<String>()
        val calls = listOf(
            reg.parse("c1", "safe_op", Json.Obj(linkedMapOf("v" to Json.Str("1")))) to null,
            reg.parse("c2", "fail_op", Json.Obj(linkedMapOf("v" to Json.Str("2")))) to null,
            reg.parse("c3", "net_op", Json.Obj(linkedMapOf("v" to Json.Str("3")))) to null,
        )
        val outcome = executeToolBatch(
            calls = calls,
            tools = reg,
            completedSteps = 0,
            requestApproval = { call -> prompted += call.id; false },
        )
        assertEquals(listOf("c3"), prompted)
        assertEquals(ToolResult.STATUS_OK, outcome.entries[0].result.status)
        assertEquals("ok:1", outcome.entries[0].result.value)

        assertEquals(ToolResult.STATUS_ERROR, outcome.entries[1].result.status)
        assertEquals("execution_failed", outcome.entries[1].result.errorCode)
        assertTrue(outcome.entries[1].result.value.contains("boom"))

        assertEquals(ToolResult.STATUS_DENIED, outcome.entries[2].result.status)
        assertEquals("user_denied", outcome.entries[2].result.errorCode)
        assertTrue(outcome.softBudgetReached)
        assertFalse(outcome.allBudgetBlocked)
    }

    @Test fun executeToolBatchRunsReadOnlyConcurrentlyAndEnforcesHardMaxSteps() = runBlocking {
        val inFlight = AtomicInteger()
        val peak = AtomicInteger()
        val slow = simpleTool("slow", "slow_op", RiskLevel.SAFE_LOCAL, readOnly = true) { v ->
            val now = inFlight.incrementAndGet()
            peak.accumulateAndGet(now, ::maxOf)
            delay(80)
            inFlight.decrementAndGet()
            "done:$v"
        }
        val budget = CapabilityBudget(softStepBudget = 2, maxSteps = 3, maxCallsPerRound = 4, maxConcurrentReadOnly = 2)
        val reg = ToolRegistry(listOf(slow), budget)
        val calls = List(4) { i ->
            reg.parse("c$i", "slow_op", Json.Obj(linkedMapOf("v" to Json.Str("$i")))) to null
        }
        val outcome = executeToolBatch(calls, reg, completedSteps = 0, requestApproval = { true })
        assertTrue("Expected concurrent execution, peak=$peak", peak.get() >= 2)
        assertEquals(2, peak.get())
        assertEquals(ToolResult.STATUS_OK, outcome.entries[0].result.status)
        assertEquals(ToolResult.STATUS_OK, outcome.entries[1].result.status)
        assertEquals(ToolResult.STATUS_OK, outcome.entries[2].result.status)
        assertEquals(ToolResult.STATUS_BUDGET_REACHED, outcome.entries[3].result.status)
        assertEquals("max_steps_reached", outcome.entries[3].result.errorCode)

        val blockedAgain = executeToolBatch(
            listOf(reg.parse("c4", "slow_op", Json.Obj(linkedMapOf("v" to Json.Str("4")))) to null),
            reg,
            completedSteps = 3,
            requestApproval = { true },
        )
        assertTrue(blockedAgain.allBudgetBlocked)
    }

    @Test fun builtInSkillDefaultsEnabledPersistsDisableAndBlocksNameCollision() = runBlocking {
        val dir = folder.newFolder()
        val builtIn = SkillEntry(
            skill = SkillFormat.create("built-in", "Built-in desc", "BUILTIN-BODY"),
            enabled = true,
            source = CapabilitySource.FIRST_PARTY,
            autoMatch = true,
            keywords = setOf("内置"),
        )
        val manager = SkillManager(dir, listOf(builtIn))
        manager.start()
        assertTrue(manager.state.value.builtInEntries.single().enabled)
        assertTrue(runCatching { manager.save(SkillFormat.create("built-in", "Override", "EVIL")) }.isFailure)

        manager.setEnabled(manager.state.value.builtInEntries.single(), false)
        assertFalse(manager.state.value.builtInEntries.single().enabled)

        val reopened = SkillManager(dir, listOf(builtIn))
        reopened.start()
        assertFalse(reopened.state.value.builtInEntries.single().enabled)
    }
}
