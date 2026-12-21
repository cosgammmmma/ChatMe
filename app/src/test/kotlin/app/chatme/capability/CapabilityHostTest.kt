package app.chatme.capability

import app.chatme.core.CapabilityKind
import app.chatme.core.Json
import app.chatme.net.LocalTool
import app.chatme.net.PreparedTool
import app.chatme.net.ToolDefinition
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityHostTest {
    private fun tool(id: String, name: String) = LocalTool(
        ToolDefinition(id, name, id, name, """{"type":"object","properties":{}}"""),
    ) { error("注册时不应准备工具") }

    private val units = tool("local.units", "convert_units")
    private val local = CapabilityPlugin("localtools", listOf(units))

    @Test fun revocationIsPermanentOnlyForTheSelectedRun() = runBlocking {
        val entry = LocalTool(units.definition) { PreparedTool("preview") { "ok" } }
        val catalog = CapabilityHost(listOf(CapabilityPlugin("test", listOf(entry)))).tools
        val ids = setOf(entry.definition.id)
        fun request() = catalog.select(ids)
        val first = request()
        val peer = request()
        val nested = first.select(ids)
        val pending = nested.parse("t1", entry.definition.name, Json.Obj(emptyMap()))
        first.revoke()
        assertThrows(IllegalStateException::class.java) { runBlocking { pending.execute(true) } }
        assertThrows(IllegalStateException::class.java) { first.select(ids) }
        assertEquals(ids, catalog.defaultEnabledIds)
        for (active in listOf(peer, request())) {
            assertEquals("ok", active.parse("t1", entry.definition.name, Json.Obj(emptyMap())).execute(true).value)
        }
    }

    @Test fun bothRegistriesFollowDeclarationOrder() {
        val others = listOf(tool("other.z", "z"), tool("other.a", "a"))
        val host = CapabilityHost(listOf(local, CapabilityPlugin("other", others)))
        val expected = (listOf(units) + others).map { it.definition }
        assertEquals(expected, host.tools.definitions)
        assertEquals(expected.map { ToolSettingField(it.id, it.label, it.description) }, host.fields)
        assertEquals(expected.map { it.descriptor }, host.capabilities.all())
    }

    @Test fun rejectsInvalidAndDuplicatePluginIds() {
        for (id in listOf("", "bad id", "Bad", "1bad")) {
            assertThrows(IllegalArgumentException::class.java) {
                CapabilityHost(listOf(CapabilityPlugin(id, emptyList())))
            }
        }
        rejects("localtools", "[0]", "[1]") {
            CapabilityHost(listOf(local, CapabilityPlugin("localtools", emptyList())))
        }
    }

    @Test fun reportsBothOwnersOfDuplicateIdsAndProtocolNames() {
        rejects("localtools", "other", "local.units") {
            CapabilityHost(listOf(local, CapabilityPlugin("other", listOf(tool("local.units", "other_units")))))
        }
        rejects("localtools", "other", "convert_units", "local.units", "other.units") {
            CapabilityHost(listOf(local, CapabilityPlugin("other", listOf(tool("other.units", "convert_units")))))
        }
    }

    @Test fun checksIdsAcrossKindsAndReservesSkillNamespace() {
        val descriptor = units.definition.descriptor
        rejects("local.units", "localtools", "SKILL") {
            CapabilityHost(listOf(local), listOf(descriptor.copy(kind = CapabilityKind.SKILL)))
        }
        rejects("skill.units") {
            CapabilityHost(listOf(CapabilityPlugin("other", listOf(tool("skill.units", "units")))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CapabilityHost(emptyList(), listOf(descriptor))
        }
    }

    private fun rejects(vararg details: String, build: () -> CapabilityHost) {
        val message = assertThrows(IllegalArgumentException::class.java) { build() }.message.orEmpty()
        for (detail in details) assertTrue(message, detail in message)
    }
}
