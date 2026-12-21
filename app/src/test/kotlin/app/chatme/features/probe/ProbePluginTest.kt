package app.chatme.features.probe

import app.chatme.builtInPlugins
import app.chatme.capability.CapabilityHost
import app.chatme.core.Json
import app.chatme.net.*
import app.chatme.testPlugins
import app.chatme.ui.executeToolBatch
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ProbePluginTest {
    private val base = builtInPlugins(null)
    private val host = CapabilityHost(base + testPlugins)
    private val id = "probe.count"
    private val args = Json.parse("""{"text":"雪🌙"}""") as Json.Obj

    @Test fun registrationControlsDiscoverySelectionAndRevocation() = runBlocking {
        assertTrue(host.capabilities.all().any { it.id == id })
        assertEquals("字符计数", host.fields.single { it.id == id }.label)
        val selected = host.tools.defaultEnabledIds
        assertTrue(id in selected)
        val disabled = host.tools.select(selected - id)
        assertThrows(IllegalArgumentException::class.java) { disabled.parse("p", "probe_count", args) }
        val tools = host.tools.select(setOf(id))
        assertThrows(IllegalArgumentException::class.java) { tools.parse("p", "probe_count", Json.Obj(emptyMap())) }
        val pending = tools.parse("p", "probe_count", args)
        tools.revoke()
        assertThrows(IllegalStateException::class.java) { runBlocking { pending.execute(true) } }
        val removed = CapabilityHost(base)
        assertFalse(removed.tools.available(id))
        assertFalse(removed.fields.any { it.id == id })
        assertFalse(removed.capabilities.all().any { it.id == id })
    }

    @Test fun threeProtocolsReplayOneApprovedInvocationEach() = runBlocking {
        val streams = mapOf(
            PROVIDER_OPENAI to """{"choices":[{"delta":{"tool_calls":[{"id":"p","function":{"name":"probe_count","arguments":"{\"text\":\"雪🌙\"}"}}]},"finish_reason":"tool_calls"}]}""",
            PROVIDER_ANTHROPIC to """{"index":0,"content_block":{"type":"tool_use","id":"p","name":"probe_count","input":{"text":"雪🌙"}},"delta":{"stop_reason":"tool_use"}}""",
            PROVIDER_GEMINI to """{"candidates":[{"content":{"parts":[{"functionCall":{"name":"probe_count","args":{"text":"雪🌙"}},"thoughtSignature":"sig"}]},"finishReason":"STOP"}]}""",
        )
        for ((protocol, event) in streams) {
            val tools = host.tools.bindForRequest(setOf(id))
            val stream = ToolStream(protocol, 0)
            stream.accept(Json.parse(event) as Json.Obj)
            val calls = stream.completeBatch(tools)
            val batch = executeToolBatch(calls, tools, 0, requestApproval = { error("纯本地工具不应弹窗") })
            assertEquals("2", batch.entries.single().result.value)
            assertThrows(IllegalStateException::class.java) { runBlocking { calls.single().first.execute(true) } }
            val wire = Buffer().apply { writeRounds(protocol, listOf(ToolRound(batch.entries, ""))) }.readUtf8()
            assertTrue(wire.contains("\"probe_count\""))
            assertTrue(wire.contains("\"2\""))
            when (protocol) {
                PROVIDER_OPENAI -> assertTrue(wire.contains("\"tool_call_id\":\"p\""))
                PROVIDER_ANTHROPIC -> assertTrue(wire.contains("\"tool_use_id\":\"p\""))
                PROVIDER_GEMINI -> {
                    assertTrue(wire.contains("\"thoughtSignature\":\"sig\""))
                    assertTrue(wire.contains("\"functionResponse\":{\"name\":\"probe_count\""))
                    assertFalse(wire.contains("gemini-0"))
                }
            }
        }
    }
}
