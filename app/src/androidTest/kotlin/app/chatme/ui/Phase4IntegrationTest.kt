package app.chatme.ui

import app.chatme.ui.chat.BuiltInFormat
import app.chatme.ui.chat.MathRenderResult
import app.chatme.ui.chat.clearMarkdownCachesForTest
import app.chatme.ui.chat.copyToClipboard
import app.chatme.ui.chat.exportAttachmentToUri
import app.chatme.ui.chat.exportSnapshot
import app.chatme.ui.chat.markdownCacheSizeForTest
import app.chatme.ui.chat.parseMarkdownCached
import app.chatme.ui.chat.renderLatexCached
import app.chatme.runtime.*
import app.chatme.data.ProviderAdapter
import app.chatme.data.ModelTransport
import app.chatme.capability.ArtifactToolBinding
import app.chatme.capability.ToolRegistry
import app.chatme.data.history
import app.chatme.data.toolLabels
import org.json.JSONObject

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.chatme.MainActivity
import app.chatme.core.CapabilitySource
import app.chatme.core.SkillFormat
import app.chatme.data.AppDb
import app.chatme.data.ChatParameters
import app.chatme.data.ConversationEntity
import app.chatme.data.MessageEntity
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.exportKeylessBackup
import app.chatme.data.importKeylessBackup
import app.chatme.data.recoverStorage
import app.chatme.data.saveChatParameters
import app.chatme.data.serializeKeylessBackup
import app.chatme.net.Api
import app.chatme.skills.SkillEntry
import app.chatme.skills.SkillState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class Phase4IntegrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDb
    private lateinit var server: MockWebServer
    private lateinit var api: Api
    private lateinit var vm: ChatViewModel
    private var store = ViewModelStore()
    private lateinit var pickedDir: File
    private val model = ModelEntity("m1", "p", "reasoner", "推理模型", "NO", "unknown", null, null, "low,high", false, 1)

    @Before
    fun setup() = runBlocking {
        pickedDir = File(context.cacheDir, "phase4-picked-${UUID.randomUUID()}").apply { check(mkdirs()) }
        db = Room.inMemoryDatabaseBuilder(context, AppDb::class.java).build()
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverCerts = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientCerts = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server = MockWebServer()
        server.useHttps(serverCerts.sslSocketFactory(), false)
        server.start()
        api = Api(
            OkHttpClient.Builder()
                .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build(),
        )
        db.providers().upsert(ProviderEntity("p", "测试供应商", server.url("/v1").toString(), "openai", 1, 1))
        db.models().upsert(listOf(model))
        db.chat().upsertConversation(ConversationEntity("c1", "初始对话", "p", "m1", 1, 1, "high"))
        createVm()
    }

    private suspend fun createVm(
        tools: ToolRegistry = testCapabilities().tools,
        skillAccess: SkillAccess? = null,
        artifactToolBindings: List<ArtifactToolBinding> = emptyList(),
    ) = withContext(Dispatchers.Main) {
        vm = ChatViewModel(db, ProviderAdapter(db, api) { "test-key" }, { "" }, pickedDir, { "" },
            tools = tools, skillAccess = skillAccess, artifactToolBindings = artifactToolBindings)
        store.put("chat", vm)
    }

    @After
    fun cleanup() = runBlocking {
        store.clearAndJoin()
        server.shutdown()
        db.close()
        pickedDir.listFiles().orEmpty().forEach { check(it.delete()) }
        check(pickedDir.delete())
    }

    private suspend fun waitFor(predicate: (ChatState) -> Boolean): ChatState =
        withTimeout(5000) { vm.state.first(predicate) }

    private suspend fun openForSend(): ChatState {
        withContext(Dispatchers.Main) { vm.open("c1") }
        return waitFor { it.conversationId == "c1" && !it.loading && !it.recovering }
    }

    private val fixture = TextToolFixture()

    private fun events(vararg chunks: String) = server.enqueue(MockResponse()
        .setHeader("Content-Type", "text/event-stream").setBody(chunks.joinToString("") { "data: $it\n\n" }))

    private suspend fun startText(kind: String = "openai", text: String = fixture.input,
        name: String = "repeat_upper", enabled: Boolean = true, copies: Int = 2,
        registry: ToolRegistry = fixture.registry) {
        startTool(kind, registry, name, JSONObject().put("text", text).put("copies", copies).toString())
        withContext(Dispatchers.Main) {
            if (enabled) vm.toggleTool("test.upper") else vm.toggleTool("calculator")
            vm.editDraft("转换")
            vm.send()
        }
    }

    private suspend fun startTool(kind: String, registry: ToolRegistry, name: String, args: String) {
        store.clearAndJoin()
        db.providers().upsert(checkNotNull(db.providers().get("p")).copy(kind = kind))
        createVm(registry)
        assertEquals(registry.defaultEnabledIds, openForSend().enabledTools)
        when (kind) {
            "openai" -> events("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"t1","function":{"name":"$name","arguments":${JSONObject.quote(args)}}}]},"finish_reason":"tool_calls"}]}""", "[DONE]")
            "anthropic" -> events("""{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","name":"$name","id":"t1","input":$args}}""",
                """{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""", """{"type":"message_stop"}""")
            "gemini" -> events("""{"candidates":[{"content":{"parts":[{"functionCall":{"name":"$name","args":$args},"thoughtSignature":"s"}]},"finishReason":"STOP"}]}""")
            else -> error(kind)
        }
    }

    private fun body(kind: String = "openai"): JSONObject {
        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        when (kind) {
            "gemini" -> assertEquals("test-key", request.getHeader("x-goog-api-key"))
            "anthropic" -> assertEquals("test-key", request.getHeader("x-api-key"))
            else -> assertEquals("Bearer test-key", request.getHeader("Authorization"))
        }
        val json = request.body.readUtf8()
        assertFalse(json.contains("test-key"))
        return JSONObject(json)
    }

    @Test fun productionWindowsShareTheApplicationRegistry() = runBlocking {
        val app = context.applicationContext as app.chatme.ChatMeApp
        val factory = ChatViewModel.factory(app.uiHost)
        val ids = setOf("local.units")
        withContext(Dispatchers.Main) {
            val selections = List(2) { index ->
                val window = factory.create(ChatViewModel::class.java)
                store.put("window-$index", window)
                assertSame(app.capabilities.tools, window.tools)
                window.tools.select(ids)
            }
            val job = kotlinx.coroutines.Job()
            selections.first().releaseAfter(job)
            job.complete()
            assertTrue(selections.first().isRevoked)
            assertFalse(selections.last().isRevoked)
        }
        assertEquals(8, app.capabilities.tools.definitions.size)
        assertTrue(app.capabilities.tools.available("local.draft"))
        assertTrue(app.capabilities.tools.available("local.calendar_event"))
        assertTrue(app.capabilities.tools.available("local.units"))
        assertTrue(app.capabilities.tools.available("web.search"))
    }

    @Test fun damagedSearchSettingsAllowPlainChatAndRepair() = runBlocking {
        store.clearAndJoin()
        db.providers().upsert(checkNotNull(db.providers().get("p")).copy(kind = "anthropic"))
        db.settings().upsert(app.chatme.data.AppSettingEntity(app.chatme.data.KEY_WEB_SEARCH_BACKEND, "broken"))
        val keys = app.chatme.secure.Keys(context)
        val runner = app.chatme.data.createWebSearchRunner(db, keys)
        createVm(testCapabilities(runner).tools)
        openForSend()
        events("""{"type":"content_block_delta","delta":{"type":"text_delta","text":"plain"}}""", """{"type":"message_stop"}""")
        withContext(Dispatchers.Main) { vm.editDraft("hello"); vm.send() }
        assertEquals("plain", waitFor { !it.sending && it.messages.isNotEmpty() }.messages.lastOrNull()?.text)
        assertEquals(1, server.requestCount)
        val declarations = body("anthropic").getJSONArray("tools").toString()
        assertFalse(declarations.contains("web_search_20250305"))
        assertFalse(declarations.contains("search_web"))
        val repaired = app.chatme.core.WebSearchConfig(nativeWebSearch = false)
        app.chatme.data.saveWebSearchSettings(db, keys, db.admission.ticket(), repaired, null)
        assertEquals(repaired, app.chatme.data.loadWebSearchConfig(db))
    }

    @Test fun changingNativeSearchStopsAnInFlightReply() = runBlocking {
        store.clearAndJoin()
        db.providers().upsert(checkNotNull(db.providers().get("p")).copy(kind = "anthropic"))
        createVm(ToolRegistry.empty)
        openForSend()
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
        withContext(Dispatchers.Main) { vm.editDraft("hello"); vm.send() }
        assertTrue(body("anthropic").getJSONArray("tools").toString().contains("web_search_20250305"))
        app.chatme.data.saveWebSearchSettings(db, app.chatme.secure.Keys(context), db.admission.ticket(),
            app.chatme.core.WebSearchConfig(nativeWebSearch = false), null)
        assertEquals("stopped", waitFor { !it.sending }.messages.last().status)
        assertEquals(1, server.requestCount)
    }

    @Test fun searchReadinessFiltersDeclarationsWithoutChangingSelectionOrNativeSearch() = runBlocking {
        store.clearAndJoin()
        db.providers().upsert(checkNotNull(db.providers().get("p")).copy(kind = "anthropic"))
        var ready = false
        val registry = testCapabilities(webSearchRunner = object : app.chatme.net.WebSearchRunner {
            override suspend fun bind() = if (ready) this else null
            override suspend fun search(query: String, maxResults: Int) = error("纯文本不应执行搜索")
        }).tools
        createVm(registry)
        openForSend()

        suspend fun reply(expected: List<String>) {
            val before = server.requestCount
            val answer = "reply-${before + 1}"
            events("""{"type":"content_block_delta","delta":{"type":"text_delta","text":"$answer"}}""", """{"type":"message_stop"}""")
            withContext(Dispatchers.Main) { vm.editDraft("你好"); vm.send() }
            val end = waitFor { !it.sending && it.messages.isNotEmpty() }
            assertEquals(answer, end.messages.last().text)
            assertEquals("complete", end.messages.last().status)
            assertEquals(before + 1, server.requestCount)
            val declarations = functionToolDeclarations("anthropic", body("anthropic").getJSONArray("tools"))
            assertEquals(expected, declarations.map { it.getString("name") })
        }

        val names = registry.definitions.map { it.name }
        val withoutSearch = names - "search_web"
        reply(withoutSearch)
        assertTrue("web.search" in vm.state.value.enabledTools)
        withContext(Dispatchers.Main) { vm.toggleTool("web.search") }
        ready = true
        reply(withoutSearch)
        assertFalse("web.search" in vm.state.value.enabledTools)
        withContext(Dispatchers.Main) { vm.toggleTool("web.search") }
        reply(names)
    }

    @Test fun plainChatWithAllToolsDeselectedAndAMatchedSkillUsesOneRequest() = runBlocking {
        store.clearAndJoin()
        val greeting = SkillEntry(SkillFormat.create("greeting", "打招呼", "请简短回应"),
            enabled = true, source = CapabilitySource.FIRST_PARTY, keywords = setOf("打招呼"))
        val access = SkillAccess(MutableStateFlow(SkillState(ready = true, builtInEntries = listOf(greeting))))
        createVm(testCapabilities { _, _ -> error("不应执行搜索") }.tools, access)
        openForSend()
        events("""{"choices":[{"delta":{"content":"你好"}}]}""", "[DONE]")
        withContext(Dispatchers.Main) {
            vm.state.value.enabledTools.forEach { vm.toggleTool(it) }
            vm.editDraft("打招呼")
            vm.send()
        }
        val end = waitFor { !it.sending }
        assertTrue(end.enabledTools.isEmpty())
        assertEquals("你好", end.messages.last().text)
        assertEquals("complete", end.messages.last().status)
        assertEquals(1, server.requestCount)
        val request = body()
        assertFalse(request.has("tools"))
        val messages = request.getJSONArray("messages")
        assertTrue((0 until messages.length()).map(messages::getJSONObject).any {
            it.getString("role") == "system" && greeting.skill.body in it.getString("content")
        })
    }

    @Test fun textOpenAi() = textReplay("openai")
    @Test fun textAnthropic() = textReplay("anthropic")
    @Test fun textGemini() = textReplay("gemini")

    @Test fun unitsOpenAi() = unitsReplay("openai")
    @Test fun unitsAnthropic() = unitsReplay("anthropic")
    @Test fun unitsGemini() = unitsReplay("gemini")

    @Test fun disabledUnitsRejectsUnadvertisedCall() = runBlocking {
        val registry = testCapabilities { _, _ -> error("换算不应执行搜索") }.tools
        startTool("openai", registry, "convert_units", """{"value":"1","from":"米","to":"厘米"}""")
        withContext(Dispatchers.Main) {
            vm.toggleTool("local.units")
            vm.editDraft("换算长度")
            vm.send()
        }
        val end = waitFor { !it.sending }
        assertNull(end.toolRequest)
        assertEquals("failed", end.messages.last().status)
        assertEquals("[]", end.messages.last().toolTrace)
        assertEquals(1, server.requestCount)
        val declarations = functionToolDeclarations("openai", body().getJSONArray("tools"))
        assertFalse(declarations.any { it.getJSONObject("function").getString("name") == "convert_units" })
    }

    private fun unitsReplay(kind: String): Unit = runBlocking {
        val registry = testCapabilities { _, _ -> error("换算不应执行搜索") }.tools
        startTool(kind, registry, "convert_units",
            """{"value":"-40.00","from":"摄氏度","to":"华氏度"}""")
        when (kind) {
            "openai" -> events("""{"choices":[{"delta":{"content":"continued"}}]}""", "[DONE]")
            "anthropic" -> events("""{"type":"content_block_delta","delta":{"type":"text_delta","text":"continued"}}""", """{"type":"message_stop"}""")
            "gemini" -> events("""{"candidates":[{"content":{"parts":[{"text":"continued"}]},"finishReason":"STOP"}]}""")
        }
        withContext(Dispatchers.Main) {
            vm.state.value.enabledTools.filter { it != "local.units" }.forEach { vm.toggleTool(it) }
            vm.editDraft("换算温度")
            vm.send()
        }
        val end = waitFor { !it.sending }
        assertNull(end.toolRequest)
        assertEquals(setOf("local.units"), end.enabledTools)
        val tools = body(kind).getJSONArray("tools")
        val items = functionToolDeclarations(kind, tools)
        assertEquals(1, items.size)
        val definition = items[0].let { if (kind == "openai") it.getJSONObject("function") else it }
        assertEquals("convert_units", definition.getString("name"))
        val schema = definition.getJSONObject(if (kind == "anthropic") "input_schema" else "parameters")
        val required = schema.getJSONArray("required")
        assertEquals(setOf("value", "from", "to"), (0 until required.length()).map(required::getString).toSet())
        val fields = schema.getJSONObject("properties")
        assertEquals("string", fields.getJSONObject("value").getString("type"))
        val expectedUnits = app.chatme.core.LocalUnitConverter.canonicalUnits.size
        for (field in listOf("from", "to")) assertEquals(expectedUnits, fields.getJSONObject(field).getJSONArray("enum").length())
        assertEquals(2, server.requestCount)
        verifyReplay(kind, null, "-40.00 摄氏度 → 华氏度", "convert_units", "local.units", "单位换算", "-40 华氏度") { args ->
            assertEquals("-40.00", args.getString("value"))
            assertEquals("摄氏度", args.getString("from"))
            assertEquals("华氏度", args.getString("to"))
        }
    }

    private fun functionToolDeclarations(kind: String, tools: org.json.JSONArray): List<JSONObject> = when (kind) {
        "gemini" -> {
            val groups = (0 until tools.length()).map(tools::getJSONObject)
            assertTrue(groups.first().has("functionDeclarations"))
            val functions = groups.single { it.has("functionDeclarations") }.getJSONArray("functionDeclarations")
            (0 until functions.length()).map(functions::getJSONObject)
        }
        "anthropic" -> {
            val all = (0 until tools.length()).map(tools::getJSONObject)
            assertTrue(all.any { it.optString("type") == "web_search_20250305" })
            all.filter { !it.has("type") }
        }
        else -> (0 until tools.length()).map(tools::getJSONObject)
    }

    private fun textReplay(kind: String): Unit = runBlocking {
        startText(kind)
        val call = checkNotNull(waitFor { it.toolRequest != null }.toolRequest)
        assertEquals("大写 × 2：${fixture.input}", call.preview)
        assertEquals(0, fixture.calls.get())
        val tools = body(kind).getJSONArray("tools")
        val items = functionToolDeclarations(kind, tools)
        assertEquals(2, items.size)
        fun definition(index: Int) = items[index].let { if (kind == "openai") it.getJSONObject("function") else it }
        fun fields(index: Int) = definition(index).getJSONObject(if (kind == "anthropic") "input_schema" else "parameters").getJSONObject("properties")
        assertEquals("calculator", definition(0).getString("name"))
        assertEquals("string", fields(0).getJSONObject("a").getString("type"))
        assertEquals("repeat_upper", definition(1).getString("name"))
        assertEquals(fixture.definition.description, definition(1).getString("description"))
        assertEquals("integer", fields(1).getJSONObject("copies").getString("type"))
        verifyReplay(kind, call, call.preview, "repeat_upper", "test.upper", "重复大写", fixture.output) { args ->
            assertEquals(fixture.input, args.getString("text"))
            assertEquals(2.0, (args.get("copies") as Number).toDouble(), 0.0)
        }
        assertEquals(1, fixture.calls.get())
    }

    private suspend fun verifyReplay(kind: String, call: app.chatme.capability.ToolCall?, preview: String, name: String, id: String,
        label: String, output: String, checkArgs: (JSONObject) -> Unit) {
        if (call != null) {
            when (kind) {
                "openai" -> events("""{"choices":[{"delta":{"content":"continued"}}]}""", "[DONE]")
                "anthropic" -> events("""{"type":"content_block_delta","delta":{"type":"text_delta","text":"continued"}}""", """{"type":"message_stop"}""")
                "gemini" -> events("""{"candidates":[{"content":{"parts":[{"text":"continued"}]},"finishReason":"STOP"}]}""")
            }
            withContext(Dispatchers.Main) { vm.decideTool(call, true); vm.decideTool(call, true) }
        }
        val end = waitFor { !it.sending }
        val row = end.messages.last()
        assertEquals("continued", row.text)
        assertEquals("complete", row.status)
        val turns = body(kind).getJSONArray(if (kind == "gemini") "contents" else "messages")
        val request = turns.getJSONObject(turns.length() - 2)
        val result = turns.getJSONObject(turns.length() - 1)
        val args = when (kind) {
            "openai" -> {
                assertEquals(output, result.getString("content"))
                assertEquals("t1", result.getString("tool_call_id"))
                val toolCall = request.getJSONArray("tool_calls").getJSONObject(0)
                assertEquals("t1", toolCall.getString("id"))
                val fn = toolCall.getJSONObject("function")
                assertEquals(name, fn.getString("name"))
                JSONObject(fn.getString("arguments"))
            }
            "anthropic" -> {
                val response = result.getJSONArray("content").getJSONObject(0)
                assertEquals("t1", response.getString("tool_use_id"))
                assertEquals(output, response.getString("content"))
                val fn = request.getJSONArray("content").getJSONObject(0)
                assertEquals("t1", fn.getString("id"))
                assertEquals(name, fn.getString("name"))
                fn.getJSONObject("input")
            }
            else -> {
                val response = result.getJSONArray("parts").getJSONObject(0).getJSONObject("functionResponse")
                assertEquals(name, response.getString("name"))
                assertFalse(response.has("id"))
                assertEquals(output, response.getJSONObject("response").getString("result"))
                val part = request.getJSONArray("parts").getJSONObject(0)
                assertEquals("s", part.getString("thoughtSignature"))
                val fn = part.getJSONObject("functionCall")
                assertFalse(fn.has("id"))
                assertEquals(name, fn.getString("name"))
                fn.getJSONObject("args")
            }
        }
        checkArgs(args)
        assertEquals(row, db.chat().messages("c1").single { it.id == row.id })
        val record = row.history().single()
        assertEquals(if (kind == "gemini") "gemini-0" else "t1", record.id)
        assertEquals("completed", record.status)
        assertEquals(id, record.tool)
        assertEquals(output, record.result)
        assertEquals("$label · $preview", record.summary)
        val backup = serializeKeylessBackup(exportKeylessBackup(db))
        assertFalse(backup.contains("test-key"))
        assertFalse(end.exportSnapshot().format(BuiltInFormat.JSON).content.contains("test-key"))
        store.clearAndJoin()
        if (id == fixture.definition.id) fixture.tool.revoke()
        db.close()
        db = Room.inMemoryDatabaseBuilder(context, AppDb::class.java).build()
        importKeylessBackup(db, backup)
        createVm(ToolRegistry.empty)
        withContext(Dispatchers.Main) { vm.open("c1") }
        val restored = waitFor { !it.loading && it.messages.lastOrNull()?.id == row.id }
        assertEquals(record, restored.messages.last().history().single())
        assertTrue(restored.exportSnapshot().format(BuiltInFormat.MARKDOWN).content.contains(row.toolLabels().prependIndent()))
        val json = JSONObject(restored.exportSnapshot().format(BuiltInFormat.JSON).content)
        val trace = json.getJSONArray("messages").getJSONObject(1).getJSONArray("toolTrace").getJSONObject(0)
        assertEquals(record.summary, trace.getString("summary"))
        assertEquals(record.result, trace.getString("result"))
        assertEquals(2, server.requestCount)
    }

    @Test fun textConflicts() {
        for (other in listOf(fixture.definition.copy(name = "other"), fixture.definition.copy(id = "other"))) {
            assertThrows(IllegalArgumentException::class.java) {
                ToolRegistry(listOf(fixture.tool, app.chatme.capability.LocalTool(other, prepare = fixture.tool.prepare)))
            }
        }
    }

    @Test fun textDisabled() = textBlocked("disabled")
    @Test fun textUnknown() = textBlocked("unknown")
    @Test fun textInvalid() = textBlocked("invalid")
    @Test fun textRefused() = textBlocked("refuse")
    @Test fun textRevoked() = textBlocked("revoke")
    @Test fun textCancelledDuringExecution() = textBlocked("pause")
    @Test fun textExecutionFailure() = textBlocked("fail")
    @Test fun textResultTooLong() = textBlocked("large")

    @Test fun revokedApprovalCannotApproveANewCallWithTheSameId() = runBlocking {
        startText()
        val old = checkNotNull(waitFor { it.toolRequest != null }.toolRequest)
        fixture.tool.revoke()
        val stopped = waitFor { !it.sending }
        assertNull(stopped.toolRequest)
        assertEquals("stopped", stopped.messages.last().status)
        assertTrue(old.registry.isRevoked)
        assertEquals(1, server.requestCount)

        val fresh = TextToolFixture()
        startText(registry = fresh.registry)
        val current = checkNotNull(waitFor { it.toolRequest != null }.toolRequest)
        assertEquals(old.id, current.id)
        events("""{"choices":[{"delta":{"content":"denied"}}]}""", "[DONE]")
        withContext(Dispatchers.Main) {
            vm.decideTool(old, true)
            vm.decideTool(current, false)
        }
        val reply = waitFor { !it.sending }.messages.last()
        assertEquals("denied", reply.text)
        assertTrue(reply.toolTrace.contains("user_denied"))
        assertEquals(0, fixture.calls.get())
        assertEquals(0, fresh.calls.get())
        assertEquals(3, server.requestCount)
    }

    @Test fun revocationStopsInFlightModelReplayAndKeepsCompletedTool() = runBlocking {
        startText()
        val call = checkNotNull(waitFor { it.toolRequest != null }.toolRequest)
        assertTrue(body().has("tools"))
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
        withContext(Dispatchers.Main) { vm.decideTool(call, true) }
        val turns = body().getJSONArray("messages")
        val result = turns.getJSONObject(turns.length() - 1)
        assertEquals(call.id, result.getString("tool_call_id"))
        assertEquals(fixture.output, result.getString("content"))
        fixture.tool.revoke()
        val end = waitFor { !it.sending }
        assertNull(end.toolRequest)
        val reply = end.messages.last()
        assertEquals("stopped", reply.status)
        assertEquals(reply, db.chat().messages("c1").single { it.id == reply.id })
        val record = reply.history().single()
        assertEquals("completed", record.status)
        assertEquals(fixture.output, record.result)
        assertEquals(1, fixture.calls.get())
        assertEquals(2, server.requestCount)
    }

    @Test fun modelChangeWhileApprovingPreventsExecution() = runBlocking {
        startText()
        val call = checkNotNull(waitFor { it.toolRequest != null }.toolRequest)
        db.models().upsert(listOf(model.copy(providerId = "other")))
        withContext(Dispatchers.Main) { vm.decideTool(call, true) }
        assertEquals("failed", waitFor { !it.sending }.messages.last().status)
        assertEquals(0, fixture.calls.get())
        assertEquals(1, server.requestCount)
    }

    @Test fun changeDuringExecutionBlocksReplay() = runBlocking {
        startText(text = "hold")
        val call = checkNotNull(waitFor { it.toolRequest != null }.toolRequest)
        withContext(Dispatchers.Main) { vm.decideTool(call, true) }
        withTimeout(3000) { fixture.started.await() }
        db.models().upsert(listOf(model.copy(remoteId = "different")))
        fixture.release.complete(Unit)
        val reply = waitFor { !it.sending }.messages.last()
        assertEquals("failed", reply.status)
        assertEquals("done", reply.history().single().result)
        assertEquals(1, server.requestCount)
    }

    @Test fun staleTargetsNeverReadAnotherCredentialOrEnqueue() = runBlocking {
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val transport = ProviderAdapter(db, api) { reads.incrementAndGet(); "synthetic" }
        val binding = transport.bind("p", db.admission.ticket())
        suspend fun rejected() {
            val result = runCatching {
                transport.stream(binding, model, listOf(app.chatme.net.ChatTurn("user", "test")), "default",
                    app.chatme.net.ChatOptions(), {}, {}, {}, { fail("stale admission") })
            }
            assertTrue(result.exceptionOrNull() is IllegalStateException)
            assertEquals(1, reads.get())
            assertEquals(0, server.requestCount)
        }
        val provider = binding.provider
        db.models().upsert(listOf(model.copy(remoteId = "new")))
        rejected()
        db.models().upsert(listOf(model))
        db.providers().upsert(provider.copy(kind = "anthropic"))
        rejected()
        db.providers().upsert(provider.copy(baseUrl = server.url("/other").toString()))
        rejected()
        db.providers().delete(provider.id)
        rejected()
        db.providers().upsert(provider)
        importKeylessBackup(db, serializeKeylessBackup(exportKeylessBackup(db)))
        assertEquals(provider, db.providers().get(provider.id))
        rejected()
    }

    private fun textBlocked(mode: String): Unit = runBlocking {
        startText(text = mode, name = if (mode == "unknown") "missing" else "repeat_upper",
            enabled = mode != "disabled", copies = if (mode == "invalid") 0 else 2)
        val structuredErrorCode = when (mode) {
            "refuse" -> "user_denied"
            "fail" -> "execution_failed"
            "large" -> "result_too_long"
            else -> null
        }
        val execute = mode in setOf("pause", "fail", "large")
        if (structuredErrorCode != null) {
            events("""{"choices":[{"delta":{"content":"fallback"}}]}""", "[DONE]")
        }
        if (execute || mode == "refuse" || mode == "revoke") {
            val call = checkNotNull(waitFor { it.toolRequest != null }.toolRequest)
            withContext(Dispatchers.Main) {
                if (mode == "revoke") fixture.tool.revoke()
                vm.decideTool(call, mode != "refuse")
            }
            if (mode == "pause") {
                withTimeout(3000) { fixture.started.await() }
                withContext(Dispatchers.Main) { vm.stop() }
            }
        }
        val end = waitFor { !it.sending }
        assertNull(end.toolRequest)
        if (structuredErrorCode != null) {
            assertEquals("complete", end.messages.last().status)
            assertEquals("fallback", end.messages.last().text)
            assertTrue(end.messages.last().toolTrace.contains(structuredErrorCode))
            assertEquals(if (execute) 1 else 0, fixture.calls.get())
            assertEquals(2, server.requestCount)
            assertTrue(body().has("tools"))
            assertTrue(body().toString().contains(structuredErrorCode))
        } else {
            assertEquals(if (mode in setOf("pause", "revoke")) "stopped" else "failed", end.messages.last().status)
            if (mode == "pause") {
                assertTrue(end.messages.last().toolTrace.contains("\"status\":\"stopped\""))
                assertTrue(end.messages.last().toolTrace.contains("已手动停止"))
            } else {
                assertEquals("[]", end.messages.last().toolTrace)
            }
            assertEquals(if (execute) 1 else 0, fixture.calls.get())
            assertEquals(1, server.requestCount)
            assertEquals(mode != "disabled", body().has("tools"))
        }
    }

    private fun requestCalculation(id: Int, usage: String = "") {
        val event = """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"calc$id","function":{"name":"calculator","arguments":"{\"a\":\"6\",\"op\":\"*\",\"b\":\"7\"}"}}]},"finish_reason":"tool_calls"}]}"""
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: $event\n\n${usage}data: [DONE]\n\n"))
    }

    @Test fun secondRoundCountsToolsAndDoesNotFillMissingUsageWithZero() = runBlocking {
        db.models().upsert(listOf(model.copy(contextWindow = 1000)))
        requestCalculation(1, "data: {\"usage\":{\"prompt_tokens\":14,\"completion_tokens\":3}}\n\n")
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}],\"usage\":{\"prompt_tokens\":25}}\n\ndata: [DONE]\n\n"))
        startCalculation()
        val done = waitFor { !it.sending && it.messages.isNotEmpty() }.messages.last()
        assertEquals(39, done.promptTokens)
        assertNull(done.completionTokens)
        fun body() = org.json.JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
        val first = body().getInt("max_tokens")
        assertTrue(first < 900)
        assertTrue(body().getInt("max_tokens") < first)
    }

    @Test fun exhaustedReplayBudgetStopsBeforeSecondRequest() = runBlocking {
        val round1Plan = planChat(
            model.copy(contextWindow = 1000),
            "high",
            app.chatme.domain.defaultSystemPromptFor(model),
            ChatParameters(null, null, null, null),
            testCapabilities().tools.select(setOf("calculator")),
            true,
            emptyList(),
            emptyList(),
            "openai",
            "6 * 7",
        )
        val round1Used = 1000 - checkNotNull(round1Plan.params.maxTokens)
        db.models().upsert(listOf(model.copy(contextWindow = round1Used + 20)))
        requestCalculation(1)
        startCalculation()
        val end = waitFor { !it.sending && it.messages.isNotEmpty() }
        assertTrue(end.notice.contains("上下文"))
        assertTrue(end.messages.last().toolTrace.contains("42"))
        assertEquals(1, server.requestCount)
    }

    @Test fun repeatedCallIdNeverGetsSecondApproval() = runBlocking {
        repeat(2) { requestCalculation(1) }
        startCalculation()
        val end = waitFor { !it.sending && it.messages.isNotEmpty() }
        assertTrue(end.notice.contains("ID 重复"))
        assertNull(end.toolRequest)
        assertEquals(2, server.requestCount)
    }

    private suspend fun startCalculation() {
        withContext(Dispatchers.Main) { vm.open("c1") }
        val opened = waitFor { it.conversationId == "c1" && !it.loading }
        withContext(Dispatchers.Main) {
            opened.enabledTools.filter { it != "calculator" }.forEach { vm.toggleTool(it) }
            vm.editDraft("6 * 7")
            vm.send()
        }
    }

    @Test fun calculationFollowsOriginalBranchAfterRegeneration() = runBlocking {
        startText()
        val peer = withContext(Dispatchers.Main) {
            ChatViewModel(db, ProviderAdapter(db, api) { "test-key" }, { "" }, pickedDir, { "" }, tools = fixture.registry)
                .also { store.put("peer", it); it.open("c1") }
        }
        withTimeout(5000) { peer.state.first { it.conversationId == "c1" && !it.loading } }
        repeat(2) { server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"answer$it\"}}]}\n\ndata: [DONE]\n\n")) }
        val call = checkNotNull(waitFor { it.toolRequest != null }.toolRequest)
        assertEquals(1, server.requestCount)
        withTimeout(5000) { peer.state.first { it.toolRequest === call } }
        withContext(Dispatchers.Main) { peer.decideTool(call, true); vm.decideTool(call, false) }
        val original = waitFor { !it.sending }.messages.last()
        assertEquals(2, server.requestCount)
        assertEquals(original, peer.state.value.messages.last())
        assertEquals("answer0", original.text)
        assertTrue(original.toolTrace.contains("repeat_upper") || original.toolTrace.contains("重复大写"))
        withContext(Dispatchers.Main) { vm.regenerate(original.id) }
        val second = waitFor { !it.sending && it.messages.last().text == "answer1" }
        assertEquals("[]", second.messages.last().toolTrace)
        withContext(Dispatchers.Main) { vm.switchBranch(original.id) }
        assertEquals(original.toolTrace, waitFor { it.messages.lastOrNull()?.id == original.id }.messages.last().toolTrace)
    }

    @Test fun approvalStaysWithOwnerAndInvalidBindingStopsNextRound() = runBlocking {
        startText()
        val call = checkNotNull(waitFor { it.toolRequest != null }.toolRequest)
        withContext(Dispatchers.Main) {
            vm.newChat()
            assertEquals(null, vm.state.value.toolRequest)
            vm.decideTool(call, true)
            vm.open("c1")
        }
        waitFor { !it.loading && it.toolRequest === call }
        withContext(Dispatchers.Main) {
            db.admission.keyEpoch++
            vm.decideTool(call, true)
        }
        assertEquals("failed", waitFor { !it.sending }.messages.last().status)
        assertEquals(0, fixture.calls.get())
        assertEquals(1, server.requestCount)
    }

    @Test fun refusalAndStopNeverSendResults() = runBlocking {
        startText()
        events("""{"choices":[{"delta":{"content":"after_deny"}}]}""", "[DONE]")
        val first = checkNotNull(waitFor { it.toolRequest != null }.toolRequest)
        withContext(Dispatchers.Main) { vm.decideTool(first, false) }
        val denied = waitFor { !it.sending }.messages.last()
        assertEquals("complete", denied.status)
        assertEquals("after_deny", denied.text)
        assertEquals(0, fixture.calls.get())
        assertTrue(denied.toolTrace.contains("user_denied"))
        assertEquals(2, server.requestCount)

        // Enqueue a second tool call for regenerate, then stop while awaiting confirmation.
        events("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"t2","function":{"name":"repeat_upper","arguments":${JSONObject.quote(JSONObject().put("text", fixture.input).put("copies", 2).toString())}}}]},"finish_reason":"tool_calls"}]}""", "[DONE]")
        withContext(Dispatchers.Main) { vm.regenerate(denied.id) }
        waitFor { it.toolRequest != null }
        withContext(Dispatchers.Main) { vm.stop() }
        assertEquals("[]", waitFor { !it.sending && it.toolRequest == null }.messages.last().toolTrace)
        assertEquals(0, fixture.calls.get())
        assertEquals(3, server.requestCount)
    }

    @Test fun fourthCalculationIsBlocked() = runBlocking {
        store.clearAndJoin()
        val tightRegistry = ToolRegistry(
            listOf(fixture.calculator),
            app.chatme.core.CapabilityBudget(softStepBudget = 2, maxSteps = 3),
        )
        createVm(tightRegistry)
        repeat(5) { requestCalculation(it) }
        startCalculation()
        val end = waitFor { !it.sending && it.messages.isNotEmpty() }
        assertTrue(end.messages.last().text.contains("上限"))
        assertEquals(3, Regex("\"result\":\"42\"").findAll(end.messages.last().toolTrace).count())
        assertTrue(end.messages.last().toolTrace.contains("max_steps_reached"))
        assertEquals(5, server.requestCount)
    }

    @Test
    fun historySearchMatchesTitleAndActiveBodyEscapesWildcardsAndScales() = runBlocking {
        db.chat().upsertConversation(ConversationEntity("t-title", "量子力学笔记", "p", "m1", 10, 10))
        db.chat().upsertConversation(ConversationEntity("t-body", "日常记录", "p", "m1", 20, 20))
        db.chat().upsertMessage(MessageEntity("m-active", "t-body", null, "assistant", "这里提到了 100% 折扣和 _下划线_ 与 C:\\路径", 21, true, "complete"))
        db.chat().upsertMessage(MessageEntity("m-inactive", "t-title", null, "assistant", "隐藏失效关键词INACTIVE_ONLY", 11, false, "complete"))

        // Seed 200 extra conversations to verify long history search stays fast
        for (i in 1..200) {
            val id = "bulk-$i"
            db.chat().upsertConversation(ConversationEntity(id, "归档对话 $i", "p", "m1", 100L + i, 100L + i))
            db.chat().upsertMessage(MessageEntity("bm-$i", id, null, "assistant", "普通历史消息内容第 $i 条", 100L + i, true, "complete"))
        }

        val startMs = System.currentTimeMillis()
        val byTitle = vm.searchHistory("量子力学").first()
        assertEquals(listOf("t-title"), byTitle.map { it.id })
        assertNull(byTitle.single().matchedText)

        val byBody = vm.searchHistory("100%").first()
        assertEquals(listOf("t-body"), byBody.map { it.id })
        assertTrue(byBody.single().matchedText!!.contains("100%"))

        // Bare `%` must be escaped and NOT match all 200+ conversations
        val percentOnly = vm.searchHistory("%").first()
        assertEquals(listOf("t-body"), percentOnly.map { it.id })

        val underscoreOnly = vm.searchHistory("_下划线_").first()
        assertEquals(listOf("t-body"), underscoreOnly.map { it.id })

        val backslashOnly = vm.searchHistory("""C:\路径""").first()
        assertEquals(listOf("t-body"), backslashOnly.map { it.id })

        // Inactive historical branch messages are now searchable and carry branch metadata
        val inactiveHits = vm.searchHistory("INACTIVE_ONLY").first()
        assertEquals(listOf("t-title"), inactiveHits.map { it.id })
        val inactiveHit = inactiveHits.single()
        assertEquals("m-inactive", inactiveHit.matchedMessageId)
        assertFalse(inactiveHit.matchedActive)
        assertTrue(inactiveHit.matchedText!!.contains("INACTIVE_ONLY"))

        // Opening a conversation with a matched historical branch message switches to that branch
        db.chat().upsertMessage(MessageEntity("m-active-branch", "t-title", null, "assistant", "当前活跃分支内容", 12, true, "complete"))
        db.chat().updateCurrentLeaf("t-title", "m-active-branch", 12)
        withContext(Dispatchers.Main) { vm.open("t-title", inactiveHit.matchedMessageId) }
        val switched = waitFor { it.conversationId == "t-title" && !it.loading }
        assertTrue(switched.messages.any { it.id == "m-inactive" })
        assertEquals("m-inactive", switched.currentLeafId)

        // Abnormal queries: control chars, blank, overlong
        val allOnBlank = vm.searchHistory("  \u0000  ").first()
        assertEquals(203, allOnBlank.size)
        assertTrue(vm.searchHistory("x".repeat(500)).first().isEmpty())

        val elapsedMs = System.currentTimeMillis() - startMs
        assertTrue("search over 200+ chats took too long: ${elapsedMs}ms", elapsedMs < 3000)
    }

    @Test
    fun streamingDoesNotPolluteMarkdownCacheAndCoalescesUiUpdates() = runBlocking {
        clearMarkdownCachesForTest()
        assertEquals(0, markdownCacheSizeForTest())
        for (i in 1..40) {
            parseMarkdownCached("正在流式输出第 $i 段内容 **加粗**", cacheable = false)
        }
        assertEquals("streaming frames must not pollute markdownCache", 0, markdownCacheSizeForTest())
        parseMarkdownCached("最终完成正文 **加粗**", cacheable = true)
        assertEquals(1, markdownCacheSizeForTest())
        clearMarkdownCachesForTest()

        withContext(Dispatchers.Main) { vm.open("c1") }
        waitFor { it.conversationId == "c1" && !it.loading }
        val burstBody = buildString {
            for (i in 1..60) {
                append("data: {\"choices\":[{\"delta\":{\"content\":\"T$i \"}}]}\n\n")
            }
            append("data: [DONE]\n\n")
        }
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(burstBody))
        val observedTextSnapshots = mutableListOf<String>()
        // A separate first() subscriber may resume before the UI collector receives its last frame.
        val finalFrame = kotlinx.coroutines.CompletableDeferred<Unit>()
        val collector = launch {
            vm.state.collect { s ->
                val streamingText = s.messages.lastOrNull()?.text.orEmpty()
                if (streamingText.isNotEmpty() && observedTextSnapshots.lastOrNull() != streamingText) {
                    observedTextSnapshots.add(streamingText)
                }
                if (!s.sending && s.messages.lastOrNull()?.status == "complete" &&
                    s.messages.lastOrNull()?.role == "assistant") finalFrame.complete(Unit)
            }
        }
        try {
            withContext(Dispatchers.Main) {
                vm.editDraft("高频流式测试")
                vm.send()
            }
            val expected = (1..60).joinToString("") { "T$it " }
            waitFor { !it.sending && it.messages.any { m -> m.text == expected && m.status == "complete" } }
            withTimeout(5000) { finalFrame.await() }
            assertEquals(expected, observedTextSnapshots.last())
            assertTrue(
                "expected throttled UI updates (< 30 snapshots for 60 rapid tokens), got ${observedTextSnapshots.size}",
                observedTextSnapshots.size < 30,
            )
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun reasoningStreamsCheckpointsPersistsWithoutFabricationAndSurvivesStop() = runBlocking {
        withContext(Dispatchers.Main) { vm.open("c1") }
        waitFor { it.conversationId == "c1" && !it.loading }

        // 1. Real reasoning + answer stored separately, restored in fresh VM, not sent back as content
        server.enqueue(
            MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"先检查边界条件\"}}]}\n\n" +
                    "data: {\"choices\":[{\"delta\":{\"content\":\"最终结论是 42\"}}]}\n\n" +
                    "data: [DONE]\n\n",
            ),
        )
        withContext(Dispatchers.Main) {
            vm.editDraft("问题一")
            vm.send()
        }
        waitFor { !it.sending && it.messages.any { m -> m.text == "最终结论是 42" && m.status == "complete" } }
        val reply1 = db.chat().messages("c1").last()
        assertEquals("先检查边界条件", reply1.reasoning)
        assertEquals("最终结论是 42", reply1.text)

        // 2. Ordinary reply without reasoning never fabricates reasoning; previous reasoning not stuffed into request
        server.enqueue(
            MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                "data: {\"choices\":[{\"delta\":{\"content\":\"普通回答\"}}]}\n\n" +
                    "data: [DONE]\n\n",
            ),
        )
        withContext(Dispatchers.Main) {
            vm.editDraft("问题二")
            vm.send()
        }
        waitFor { !it.sending && it.messages.any { m -> m.text == "普通回答" && m.status == "complete" } }
        server.takeRequest(5, TimeUnit.SECONDS) // first request
        val secondReqBody = server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(secondReqBody.contains("最终结论是 42"))
        assertFalse("reasoning must not leak into history content", secondReqBody.contains("先检查边界条件"))
        assertEquals("", db.chat().messages("c1").last().reasoning)

        // 3. Reopen in a fresh ViewModel restores separate reasoning
        store.clearAndJoin()
        store = ViewModelStore()
        createVm()
        withContext(Dispatchers.Main) { vm.open("c1") }
        val restored = waitFor { it.conversationId == "c1" && !it.loading }
        assertEquals("先检查边界条件", restored.messages.first { it.text == "最终结论是 42" }.reasoning)

        // 4. Streaming stop preserves checkpointed reasoning & partial answer
        // MockWebServer applies throttleBody to the request body too, so chunk1 must exceed the tool-enabled request size.
        val chunk1 = "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"正在推理中\"}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{\"content\":\"部分正文\"}}]}\n\n" +
            ":".padEnd(4096, ' ') + "\n\n"
        val chunk2 = "data: {\"choices\":[{\"delta\":{\"content\":\"后续内容\"}}]}\n\ndata: [DONE]\n\n"
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(chunk1 + chunk2)
                .throttleBody(chunk1.toByteArray().size.toLong(), 4, TimeUnit.SECONDS),
        )
        withContext(Dispatchers.Main) {
            vm.editDraft("会停止的问题")
            vm.send()
        }
        waitFor { it.sending && it.messages.any { m -> m.reasoning == "正在推理中" && m.text == "部分正文" } }
        // Wait for 1s checkpoint to flush reasoning + text to Room before stopping
        withTimeout(3000) {
            while (db.chat().messages("c1").lastOrNull()?.reasoning != "正在推理中") delay(50)
        }
        withContext(Dispatchers.Main) { vm.stop() }
        waitFor { !it.sending }
        val stopped = db.chat().messages("c1").last()
        assertEquals("stopped", stopped.status)
        assertEquals("正在推理中", stopped.reasoning)
        assertEquals("部分正文", stopped.text)

        // 5. Recovery marks unfinished streaming message interrupted while preserving reasoning + text
        db.chat().upsertMessage(MessageEntity("inflight", "c1", null, "assistant", "已落盘正文", 999, true, "streaming", "已落盘推理"))
        recoverStorage(db, pickedDir)
        val recovered = db.chat().messages("c1").first { it.id == "inflight" }
        assertEquals("interrupted", recovered.status)
        assertEquals("已落盘推理", recovered.reasoning)
        assertEquals("已落盘正文", recovered.text)
    }

    @Test
    fun ratexRendersValidMathAndDegradesGracefullyOnInvalidLatex() = runBlocking {
        val inlineRes = renderLatexCached(context, "a_1 + b_1 = c^2", displayMode = false, colorArgb = Color.BLACK)
        assertTrue("expected inline LaTeX Ready, got $inlineRes", inlineRes is MathRenderResult.Ready)
        for (latex in listOf("""\overline{CS}""", """\boxed{A_0=0,\ A_1\text{任意}}""")) {
            val result = renderLatexCached(context, latex, displayMode = false, colorArgb = Color.BLACK)
            assertTrue("$latex: $result", result is MathRenderResult.Ready)
        }
        val blockRes = renderLatexCached(context, """\int_0^1 \frac{x^2}{2}\,dx = \frac{1}{6}""", displayMode = true, colorArgb = Color.BLACK)
        assertTrue("expected block LaTeX Ready, got $blockRes", blockRes is MathRenderResult.Ready)

        val renderer = (inlineRes as MathRenderResult.Ready).renderer(36f)
        assertTrue(renderer.widthPx > 0f)
        assertTrue(renderer.totalHeightPx > 0f)
        val bitmap = Bitmap.createBitmap(
            renderer.widthPx.toInt().coerceAtLeast(1) + 4,
            renderer.totalHeightPx.toInt().coerceAtLeast(1) + 4,
            Bitmap.Config.ARGB_8888,
        )
        try {
            renderer.draw(Canvas(bitmap))
            assertTrue("Glyph-only formula rendered blank", (0 until bitmap.height).any { y ->
                (0 until bitmap.width).any { x -> bitmap.getPixel(x, y) != Color.TRANSPARENT }
            })
        } finally {
            bitmap.recycle()
        }

        val broken = renderLatexCached(context, """\frac{1}{""", displayMode = true, colorArgb = Color.BLACK)
        assertTrue("unclosed brace must degrade to Failed", broken is MathRenderResult.Failed)

        val unknownCmd = renderLatexCached(context, """\definitelynotacommand{x}""", displayMode = false, colorArgb = Color.BLACK)
        assertTrue("unknown command must degrade to Failed", unknownCmd is MathRenderResult.Failed)

        val tooLong = renderLatexCached(context, "x+".repeat(1500) + "1", displayMode = true, colorArgb = Color.BLACK)
        assertTrue("overlong formula must degrade to Failed", tooLong is MathRenderResult.Failed)
    }

    @Test
    fun copyToClipboardPreservesExactAnswerAndCodeFormatting() = runBlocking {
        val answer = "第一行答案\n\n公式：\$a_1 + b_1\$"
        val code = "fun demo() {\n    val x = 1\n    println(x)\n}"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var focused = false
            withTimeout(5000) {
                while (!focused) {
                    scenario.onActivity { activity -> focused = activity.hasWindowFocus() }
                    if (!focused) delay(50)
                }
            }
            var copiedAnswer: String? = null
            var copiedCode: String? = null
            scenario.onActivity { activity ->
                val manager = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                copyToClipboard(activity, "reply", answer)
                copiedAnswer = manager.primaryClip?.getItemAt(0)?.text?.toString()
                copyToClipboard(activity, "code", code)
                copiedCode = manager.primaryClip?.getItemAt(0)?.text?.toString()
            }
            assertEquals(answer, copiedAnswer)
            assertEquals(code, copiedCode)
        }
    }

    @Test
    fun imageExportCopiesPersistedFileAndPrivateFilesDirIsNotExposedByFileProvider() = runBlocking {
        val privateDir = File(context.filesDir, "picked").apply { mkdirs() }
        val privateImage = File(privateDir, "export-test-${UUID.randomUUID()}.png")
        val targetFile = File(context.cacheDir, "exported-${UUID.randomUUID()}.png")
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        try {
            privateImage.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }

            // Security check: FileProvider must NOT expose filesDir/picked
            try {
                FileProvider.getUriForFile(context, "${context.packageName}.files", privateImage)
                fail("FileProvider must not expose private filesDir")
            } catch (_: IllegalArgumentException) {
                // expected
            }

            // Export through ContentResolver URI (same mechanism as SAF CreateDocument)
            val copied = withContext(Dispatchers.IO) {
                exportAttachmentToUri(context, privateImage.path, Uri.fromFile(targetFile))
            }
            assertEquals(privateImage.length(), copied)
            assertArrayEquals(privateImage.readBytes(), targetFile.readBytes())

            // Missing file must fail explicitly
            try {
                withContext(Dispatchers.IO) {
                    exportAttachmentToUri(context, File(privateDir, "missing-${UUID.randomUUID()}.png").path, Uri.fromFile(targetFile))
                }
                fail("missing source must fail")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.contains("缺失"))
            }
        } finally {
            bitmap.recycle()
            if (privateImage.exists()) assertTrue(privateImage.delete())
            if (targetFile.exists()) assertTrue(targetFile.delete())
        }
    }

    @Test
    fun chatParametersUsageExportAndKeylessBackupRoundTrip() = runBlocking {
        // Test local HTTP provider (no TLS, optional blank API key) + params + context limit + usage + export + backup restore
        val server = MockWebServer()
        try {
            server.start()
            val localUrl = server.url("/v1").toString()
            db.providers().upsert(ProviderEntity("p-local", "Ollama", localUrl, "openai", 1, 1))
            val model = ModelEntity("m-local", "p-local", "llama3", "Llama 3", "NO", "manual", 8192, 2048, "default", false, 1, manual = true)
            db.models().upsert(listOf(model))
            // Pre-populate 1 prior completed turn and set contextMessages = 1 (single-turn mode)
            db.chat().upsertConversation(ConversationEntity("c-p4", "阶段4测试", "p-local", "m-local", 1, 2, "default", currentLeafId = "a-old"))
            db.chat().upsertMessage(MessageEntity("u-old", "c-p4", null, "user", "OLD_SHOULD_BE_TRIMMED", 1, true, "complete"))
            db.chat().upsertMessage(MessageEntity("a-old", "c-p4", "u-old", "assistant", "OLD_REPLY", 2, true, "complete"))
            saveChatParameters(db, ChatParameters(temperature = 0.4f, topP = 0.85f, maxTokens = 256, contextMessages = 1))

            server.enqueue(
                MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"本地响应\"},\"finish_reason\":\"stop\"}]}\n\n" +
                        "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":21,\"completion_tokens\":14}}\n\n" +
                        "data: [DONE]\n\n",
                ),
            )

            // Key returns null -> local HTTP works without API key
            val localVm = withContext(Dispatchers.Main) {
                ChatViewModel(db, ProviderAdapter(db, Api()) { null }, { "" }, pickedDir, { "" }, tools = testCapabilities().tools).also { store.put("local", it) }
            }
            withTimeout(5000) { localVm.state.first { !it.recovering } }
            localVm.open("c-p4")
            withTimeout(5000) { localVm.state.first { it.conversationId == "c-p4" && !it.loading } }
            localVm.editDraft("NEW_TURN_ONLY")
            localVm.send()
            val settled = withTimeout(5000) {
                localVm.state.first { s -> !s.sending && s.messages.any { it.text == "本地响应" && it.status == "complete" } }
            }
            val replyMsg = settled.messages.last()
            assertEquals(21, replyMsg.promptTokens)
            assertEquals(14, replyMsg.completionTokens)

            val req = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertNull(req.getHeader("Authorization"))
            val body = req.body.readUtf8()
            assertTrue(body.contains("\"temperature\":0.4"))
            assertTrue(body.contains("\"top_p\":0.85"))
            assertTrue(body.contains("\"max_tokens\":256"))
            assertTrue(body.contains("NEW_TURN_ONLY"))
            assertFalse("contextMessages=1 must trim prior turns", body.contains("OLD_SHOULD_BE_TRIMMED"))

            // Verify conversation export (Markdown & JSON)
            val (mdName, mdText) = localVm.state.value.exportSnapshot().format(BuiltInFormat.MARKDOWN)
            assertTrue(mdName.endsWith(".md"))
            assertTrue(mdText.contains("本地响应"))
            assertTrue(mdText.contains("输入 21 / 输出 14 tokens"))
            val (jsonName, jsonText) = localVm.state.value.exportSnapshot().format(BuiltInFormat.JSON)
            assertTrue(jsonName.endsWith(".json"))
            assertTrue(jsonText.contains("\"promptTokens\":21"))

            // Verify keyless backup & restore into a brand new database
            val backupJson = serializeKeylessBackup(exportKeylessBackup(db))
            assertTrue(backupJson.contains("\"includesKeys\":false"))
            val restoredDb = Room.inMemoryDatabaseBuilder(context, AppDb::class.java).build()
            try {
                val summary = importKeylessBackup(restoredDb, backupJson)
                assertEquals(2, summary.providers)
                assertEquals(2, summary.models)
                assertEquals(2, summary.conversations)
                assertEquals(4, summary.messages)
                assertNotNull(restoredDb.providers().get("p-local"))
                val restoredReply = restoredDb.chat().messages("c-p4").first { it.text == "本地响应" }
                assertEquals(21, restoredReply.promptTokens)
                assertEquals(14, restoredReply.completionTokens)
                assertEquals("0.4", restoredDb.settings().get("chat_temperature"))
            } finally {
                restoredDb.close()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test fun plainChatBaselineUsesOneRequestAndToolContinuationUsesTwoRequests() = runBlocking {
        val registry = testCapabilities { _, _ -> error("基线不应触发搜索") }.tools
        store.clearAndJoin()
        createVm(registry)
        openForSend()

        // 1. Plain Q&A: strictly 1 model request
        events("""{"choices":[{"delta":{"content":"普通回答"}}]}""", "[DONE]")
        withContext(Dispatchers.Main) { vm.editDraft("你好，直接回答"); vm.send() }
        val plainEnd = waitFor { !it.sending && it.messages.lastOrNull()?.text == "普通回答" }
        assertEquals("complete", plainEnd.messages.last().status)
        assertEquals(1, server.requestCount)
        assertEquals(0, plainEnd.messages.last().history().size)
        body("openai")

        // 2. Single tool call + continuation: strictly 2 additional model requests (total 3)
        val calcArgs = """{"a":"6","op":"*","b":"7"}"""
        events("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"calc-1","function":{"name":"calculator","arguments":${JSONObject.quote(calcArgs)}}}]},"finish_reason":"tool_calls"}]}""", "[DONE]")
        events("""{"choices":[{"delta":{"content":"结果是 42"}}]}""", "[DONE]")
        withContext(Dispatchers.Main) { vm.editDraft("算 6*7"); vm.send() }
        val toolEnd = waitFor { !it.sending && it.messages.lastOrNull()?.text == "结果是 42" }
        assertEquals("complete", toolEnd.messages.last().status)
        assertEquals(3, server.requestCount)
        assertEquals(1, toolEnd.messages.last().history().size)
        assertEquals("42", toolEnd.messages.last().history().single().result)
    }

    @Test fun productCharterChapter4ExplicitUrlChecklistAndMultimodalSteerScenario() = runBlocking {
        store.clearAndJoin()
        db.models().upsert(listOf(model.copy(vision = "YES")))
        val explicitUrl = "https" + "://notice.example.edu/2026/checkin?term=fall"
        val normalizedExplicitUrl = app.chatme.core.validatePublicHttpsUrl(explicitUrl)
        val fetchStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseFetch = kotlinx.coroutines.CompletableDeferred<Unit>()
        var fetchCalls = 0
        val fakeFetchDef = app.chatme.capability.ToolDefinition(
            id = "web.fetch",
            name = "fetch_webpage",
            label = "读取网页",
            description = "读取指定公网网页正文",
            schema = """{"type":"object","properties":{"url":{"type":"string"}},"required":["url"]}""",
            riskLevel = app.chatme.core.RiskLevel.READ_NETWORK,
            defaultEnabled = true,
        )
        val fakeFetchTool = app.chatme.capability.LocalTool(fakeFetchDef) { args ->
            val rawUrl = (args.map["url"] as app.chatme.core.Json.Str).value
            val normalized = app.chatme.core.validatePublicHttpsUrl(rawUrl)
            app.chatme.capability.PreparedTool(
                preview = "读取网页：$normalized",
                targetUrl = normalized,
            ) {
                fetchCalls++
                fetchStarted.complete(Unit)
                releaseFetch.await()
                "报道通知：请携带身份证与录取通知书。"
            }
        }
        val cap = testCapabilities()
        val checklistDef = cap.tools.definitions.first { it.id == "local.checklist" }
        val registry = ToolRegistry(listOf(fakeFetchTool, app.chatme.capability.LocalTool(checklistDef) { error("unused") }))
        createVm(registry, artifactToolBindings = cap.artifactToolBindings)
        openForSend()

        val fetchArgs = JSONObject().put("url", explicitUrl).toString()
        val checklistV1Args = JSONObject()
            .put("artifact_id", "checkin-prep")
            .put("title", "报道准备清单")
            .put("items", org.json.JSONArray()
                .put(JSONObject().put("text", "携带身份证").put("category", "required"))
                .put(JSONObject().put("text", "携带录取通知书").put("category", "required")))
            .toString()
        val checklistV2Args = JSONObject()
            .put("artifact_id", "checkin-prep")
            .put("title", "报道准备清单")
            .put("items", org.json.JSONArray()
                .put(JSONObject().put("text", "携带身份证").put("category", "required"))
                .put(JSONObject().put("text", "携带录取通知书").put("category", "required"))
                .put(JSONObject().put("text", "准备一寸证件照").put("category", "extra")))
            .toString()

        // Round 1: model calls web.fetch on the user's explicit URL (must auto-allow without dialog)
        events("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call-fetch","function":{"name":"fetch_webpage","arguments":${JSONObject.quote(fetchArgs)}}}]},"finish_reason":"tool_calls"}]}""", "[DONE]")
        // Round 2: model creates v1 checklist artifact
        events("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call-v1","function":{"name":"upsert_checklist","arguments":${JSONObject.quote(checklistV1Args)}}}]},"finish_reason":"tool_calls"}]}""", "[DONE]")
        // Round 3: model absorbs multimodal steer and updates checklist in place to include photo item
        events("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call-v2","function":{"name":"upsert_checklist","arguments":${JSONObject.quote(checklistV2Args)}}}]},"finish_reason":"tool_calls"}]}""", "[DONE]")
        // Round 4: final summary reply
        events("""{"choices":[{"delta":{"content":"已根据通知链接与补充图片更新报道准备清单。"}}]}""", "[DONE]")

        withContext(Dispatchers.Main) {
            vm.editDraft("帮我整理这个通知的报道准备清单：$explicitUrl")
            vm.send()
        }

        // Wait until fakeFetchTool actually executes -> proves explicit URL auto-allowed without approval dialog
        withTimeout(5000) { fetchStarted.await() }
        assertNull(vm.state.value.toolRequest)
        assertEquals(1, fetchCalls)

        // While running, user attaches an image as a multimodal steer and queues it
        val imgFile = File(context.cacheDir, "charter-steer-${UUID.randomUUID()}.png")
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.BLUE)
        imgFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        try {
            val imgUri = FileProvider.getUriForFile(context, "${context.packageName}.files", imgFile)
            withContext(Dispatchers.Main) {
                vm.importSteerFiles("c1", context, listOf(imgUri), image = true)
            }
            waitFor { it.steerPending.size == 1 }
            val queued = withContext(Dispatchers.Main) {
                vm.steer("再补上一寸证件照，见截图")
            }
            assertTrue(queued)
            releaseFetch.complete(Unit)

            // Wait for v1 checklist artifact to appear, then user toggles "id-card" while reply continues or completes
            val endState = waitFor { !it.sending && it.messages.lastOrNull()?.text == "已根据通知链接与补充图片更新报道准备清单。" }
            assertEquals("complete", endState.messages.last().status)
            assertEquals(4, server.requestCount)

            val firstReq = body("openai")
            val secondReq = body("openai")
            val thirdReq = body("openai")
            val fourthReq = body("openai")
            assertTrue(firstReq.toString().replace("\\/", "/").contains(normalizedExplicitUrl))
            // Multimodal steer text + image_url payload must be sent in the continuation request
            val combinedContinuations = secondReq.toString() + thirdReq.toString() + fourthReq.toString()
            assertTrue(combinedContinuations.contains("再补上一寸证件照"))
            assertTrue(combinedContinuations.contains("image_url"))

            // Artifact exists and has all 3 items (v2 from model), verify user toggle persists across version bump
            val artifact = endState.artifacts.single { it.artifactId == "checkin-prep" }
            assertEquals(2, artifact.version)
            val beforeToggle = app.chatme.core.ChecklistArtifactPayload.parse(artifact.payloadJson)
            assertEquals(3, beforeToggle.items.size)
            val firstItemId = beforeToggle.items.first { it.text == "携带身份证" }.id
            assertFalse(beforeToggle.items.first { it.id == firstItemId }.done)

            withContext(Dispatchers.Main) {
                vm.toggleChecklistItem("checkin-prep", firstItemId)
            }
            val toggledState = waitFor { st ->
                st.artifacts.any { it.artifactId == "checkin-prep" && it.version == 3 }
            }
            val afterToggle = app.chatme.core.ChecklistArtifactPayload.parse(
                toggledState.artifacts.single { it.artifactId == "checkin-prep" }.payloadJson,
            )
            assertTrue(afterToggle.items.first { it.id == firstItemId }.done)

            // Trace contains fetch, checklist updates, and steer summary without base64
            val trace = endState.messages.last().history()
            assertTrue(trace.any { it.tool == "web.fetch" })
            assertTrue(trace.any { it.tool == "local.checklist.upsert" })
            assertTrue(trace.any { it.kind == app.chatme.data.STEP_KIND_STEER })
            assertFalse(endState.messages.last().toolTrace.contains("data:image/"))
        } finally {
            imgFile.delete()
        }
    }
}
