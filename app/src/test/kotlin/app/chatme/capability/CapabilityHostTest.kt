package app.chatme.capability

import app.chatme.core.CapabilityKind
import app.chatme.core.ArtifactStore
import app.chatme.core.CalendarEventArtifactUpsertRequest
import app.chatme.core.ChecklistArtifactUpsertRequest
import app.chatme.core.ChecklistArtifactMerge
import app.chatme.core.DraftArtifactUpsertRequest
import app.chatme.core.RiskLevel
import app.chatme.core.Json
import app.chatme.capability.LocalTool
import app.chatme.capability.PreparedTool
import app.chatme.capability.ToolDefinition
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

    @Test fun activateSkillToolIsBoundPerRequestWithoutAddingSettingsToggle() = runBlocking {
        val host = app.chatme.testCapabilities()
        assertEquals(7, host.fields.size)
        assertEquals(7, host.tools.definitions.size)
        assertTrue(host.fields.none { it.id.contains("activate_skill") })

        val seen = mutableListOf<String>()
        val bound = checkNotNull(host.createActivateSkillTool { name ->
            seen += name
            app.chatme.core.SkillActivationResult(ok = true, name = name, summary = "已激活技能「$name」")
        })
        assertEquals("activate_skill", bound.definition.name)
        assertTrue(bound.definition.readOnly)
        assertEquals("skill", bound.definition.stepKind)

        val perRequest = host.tools.select(setOf("local.units")).withExtraTool(bound)
        val parsed = perRequest.parse("c1", "activate_skill", Json.Obj(mapOf("name" to Json.Str("daily-writing"))))
        val result = parsed.execute(approved = true)
        assertEquals(listOf("daily-writing"), seen)
        assertEquals(app.chatme.capability.ToolResult.STATUS_OK, result.status)
        assertTrue(result.value.contains("daily-writing"))

        // Duplicate activateSkillFactory must be rejected at host registration time
        rejects("s1", "s2") {
            CapabilityHost(listOf(
                CapabilityPlugin("s1", emptyList(), activateSkillFactory = { bound }),
                CapabilityPlugin("s2", emptyList(), activateSkillFactory = { bound }),
            ))
        }
    }

    @Test fun artifactFactoriesAreUniqueByTargetAndProbedAgainstOtherTools() {
        val checklist = app.chatme.testCapabilities().artifactToolBindings.single { it.capabilityId == "local.checklist" }
        val first = CapabilityPlugin("first", listOf(tool("local.checklist", "checklist")), artifactToolBindings = listOf(checklist))
        val second = CapabilityPlugin("second", emptyList(), artifactToolBindings = listOf(checklist))
        rejects("second.upsertChecklistFactory", "local.checklist", "来源：未声明") { CapabilityHost(listOf(second)) }
        rejects("清单产物工具工厂重复：first 与 second") { CapabilityHost(listOf(first, second)) }

        val other = ArtifactToolBinding("local.other", "其他", "otherFactory") { units }
        val third = CapabilityPlugin("third", listOf(tool("local.other", "other")), artifactToolBindings = listOf(other))
        assertEquals(listOf(checklist, other), CapabilityHost(listOf(first, third)).artifactToolBindings)
        rejects("能力 ID 重复", "third.otherFactory") { CapabilityHost(listOf(local, third)) }
    }

    @Test fun artifactBindingCannotTargetAnotherPluginOrMissingTool() {
        val binding = ArtifactToolBinding("local.units", "单位", "unitsFactory") { error("无权绑定时不能探测工厂") }
        val foreign = CapabilityPlugin("foreign", listOf(tool("local.other", "other")), artifactToolBindings = listOf(binding))
        for (plugins in listOf(listOf(local, foreign), listOf(foreign, local))) {
            rejects("foreign.unitsFactory", "local.units", "来源：localtools") { CapabilityHost(plugins) }
        }
        rejects("foreign.unitsFactory", "local.units", "来源：未声明") { CapabilityHost(listOf(foreign)) }
    }

    private class RecordingStore : ArtifactStore {
        val checklists = mutableListOf<ChecklistArtifactUpsertRequest>()
        val drafts = mutableListOf<DraftArtifactUpsertRequest>()
        val events = mutableListOf<CalendarEventArtifactUpsertRequest>()
        override suspend fun upsertChecklist(request: ChecklistArtifactUpsertRequest) =
            ChecklistArtifactMerge.merge(null, request).also { checklists += request }
        override suspend fun upsertDraft(request: DraftArtifactUpsertRequest): Int {
            drafts += request
            return 2
        }
        override suspend fun upsertCalendarEvent(request: CalendarEventArtifactUpsertRequest): Int {
            events += request
            return 3
        }
    }

    @Test fun artifactSchemasAndResultsAreLocalAndRedacted(): Unit = runBlocking {
        val host = app.chatme.testCapabilities()
        val store = RecordingStore()
        val tools = host.artifactToolBindings.map { checkNotNull(it.factory(store)) }
        val definitions = host.tools.definitions + tools.map { it.definition }
        assertEquals(definitions.size, definitions.distinctBy { it.id }.size)
        assertEquals(definitions.size, definitions.distinctBy { it.name }.size)
        val registry = ToolRegistry(tools)
        fun schema(name: String, required: List<String>, optional: Set<String>) {
            val def = registry.definitions.single { it.name == "upsert_$name" }
            assertEquals("local.$name.upsert", def.id)
            assertEquals(RiskLevel.SAFE_LOCAL, def.riskLevel)
            assertTrue(!def.readOnly && def.defaultEnabled)
            val schema = Json.parse(def.schema) as Json.Obj
            assertEquals(required.map { Json.Str(it) }, (schema.map["required"] as Json.Arr).items)
            assertEquals(required.toSet() + optional + "artifact_id", (schema.map["properties"] as Json.Obj).map.keys)
        }
        schema("draft", listOf("title", "body"), emptySet())
        schema("calendar_event", listOf("title", "startEpochMillis", "endEpochMillis"), setOf("location", "description", "allDay"))
        val draft = registry.parse("d", "upsert_draft", Json.parse("""{"title":"标题","body":"私密草稿","artifact_id":"a"}""") as Json.Obj)
        val event = registry.parse("e", "upsert_calendar_event", Json.parse(
            """{"title":"私密会谈","startEpochMillis":1800000000000,"endEpochMillis":1800003600000,"location":"密室"}"""
        ) as Json.Obj)
        assertTrue(store.drafts.isEmpty() && store.events.isEmpty())
        assertEquals("a", draft.preview)
        assertEquals("calendar-event-main", event.preview)
        assertEquals("""{"artifact_id":"a","version":2}""", draft.execute(true).value)
        assertEquals("""{"artifact_id":"calendar-event-main","version":3}""", event.execute(true).value)
        assertEquals("私密草稿", store.drafts.single().payload.body)
        assertEquals("密室", store.events.single().payload.location)
        assertThrows(IllegalArgumentException::class.java) {
            registry.parse("x", "upsert_draft", Json.parse("""{"title":"标题","body":"内容","send":true}""") as Json.Obj)
        }
    }

    @Test fun upsertChecklistReplacesRedundantOrganizeToolAndParsesRawText(): Unit = runBlocking {
        val host = app.chatme.testCapabilities()
        val store = RecordingStore()
        val binding = host.artifactToolBindings.single { it.capabilityId == "local.checklist" }
        val upsert = checkNotNull(binding.factory(store))
        val perRequest = host.tools.select(setOf("local.units", "local.checklist")).replaceTool(binding.capabilityId, upsert)
        assertEquals(listOf("local.units", "local.checklist.upsert"), perRequest.definitions.map { it.id })
        assertTrue(perRequest.definitions.none { it.name == "organize_checklist" })

        val call = perRequest.parse(
            "u1",
            "upsert_checklist",
            Json.parse("""{"title":"周末采购","raw_text":"- 牛奶\n- 紧急买药\n- 牛奶\n- [x] 拿快递"}""") as Json.Obj,
        )
        val result = call.execute(approved = true)
        assertEquals(ToolResult.STATUS_OK, result.status)
        val req = store.checklists.single()
        assertEquals(3, req.items.size)
        assertEquals("紧急买药", req.items[0].text)
        assertEquals("high", req.items[0].priority)
        assertTrue(req.items.last().done)

        // When local.checklist is disabled, replaceTool must be a no-op and never expose upsert_checklist
        val withoutChecklist = host.tools.select(setOf("local.units")).replaceTool(binding.capabilityId, upsert)
        assertEquals(listOf("local.units"), withoutChecklist.definitions.map { it.id })

        // Reject ambiguous or invalid upsert_checklist inputs
        assertThrows(IllegalArgumentException::class.java) {
            perRequest.parse("u2", "upsert_checklist", Json.parse("""{"title":"冲突","items":["a"],"raw_text":"- b"}""") as Json.Obj)
        }
        assertThrows(IllegalArgumentException::class.java) {
            perRequest.parse("u3", "upsert_checklist", Json.parse("""{"title":"空"}""") as Json.Obj)
        }
        assertThrows(IllegalArgumentException::class.java) {
            perRequest.parse("u4", "upsert_checklist", Json.parse("""{"title":"错排序","raw_text":"- a","sort_by":"invalid"}""") as Json.Obj)
        }
    }

    @Test fun jsonEncodedEscapesControlCharactersAndRejectsLoneSurrogates() {
        val sample = Json.Obj(
            linkedMapOf(
                "text" to Json.Str("a\"b\\c\b\u000C\n\r\t\u0001\u001F中文"),
                "num" to Json.Num(42.0),
                "ok" to Json.Bool(true),
                "nil" to Json.Null,
            ),
        )
        val encoded = sample.encoded()
        assertEquals("""{"text":"a\"b\\c\b\f\n\r\t\u0001\u001f中文","num":42.0,"ok":true,"nil":null}""", encoded)
        assertEquals(sample, Json.parse(encoded))

        assertThrows(CharacterCodingException::class.java) {
            Json.Str("\uD800").encoded()
        }
    }

    private fun rejects(vararg details: String, build: () -> CapabilityHost) {
        val message = assertThrows(IllegalArgumentException::class.java) { build() }.message.orEmpty()
        for (detail in details) assertTrue(message, detail in message)
    }
}
