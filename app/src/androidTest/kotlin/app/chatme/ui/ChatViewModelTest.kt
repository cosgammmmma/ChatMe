package app.chatme.ui

import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.chatme.data.ModelTier
import app.chatme.data.PromptEntity
import app.chatme.data.SYSTEM_PROMPT_ID
import app.chatme.data.mergeModels
import app.chatme.data.AppDb
import app.chatme.data.ConversationEntity
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.net.Api
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ChatViewModelTest {
    private lateinit var db: AppDb
    private lateinit var server: MockWebServer
    private lateinit var api: Api
    private lateinit var vm: ChatViewModel
    private var store = ViewModelStore()
    private lateinit var pickedDir: File
    private val model1 = ModelEntity("m1", "p", "model-one", "模型一", "UNKNOWN", "unknown", null, null, "low,high", false, 1)
    private val model2 = model1.copy(id = "m2", remoteId = "model-two", displayName = "模型二")

    @Before
    fun setup() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        pickedDir = File(context.cacheDir, "test-picked-${UUID.randomUUID()}").apply { check(mkdirs()) }
        db = Room.inMemoryDatabaseBuilder(context, AppDb::class.java).addCallback(AppDb.DEFAULT_PROMPTS).build()
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        server = MockWebServer()
        server.useHttps(serverCertificates.sslSocketFactory(), false)
        server.start()
        api = Api(OkHttpClient.Builder().sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
            .readTimeout(0, TimeUnit.MILLISECONDS).build())
        db.providers().upsert(ProviderEntity("p", "测试供应商", server.url("/v1").toString(), "openai", 1, 1))
        db.models().upsert(listOf(model1, model2))
        db.chat().upsertConversation(ConversationEntity("a", "对话A", "p", "m1", 1, 1, "high"))
        db.chat().upsertConversation(ConversationEntity("b", "对话B", "p", "m2", 2, 2, "low"))
        createVm()
    }

    private suspend fun createVm() = withContext(Dispatchers.Main) {
        vm = ChatViewModel(db, api, { "test-key" }, { "" }, pickedDir, { "" })
        store.put("chat", vm)
    }

    @After
    fun cleanup() = runBlocking {
        withContext(Dispatchers.Main) { store.clear() }
        server.shutdown()
        db.close()
        pickedDir.listFiles()!!.forEach { check(it.delete()) }
        check(pickedDir.delete())
    }

    private suspend fun attach(session: String, name: String) {
        val file = File(pickedDir, UUID.randomUUID().toString()).apply { writeText("attachment $name") }
        withContext(Dispatchers.Main) { vm.attach(session, PendingFile(name, "text/plain", file.path)) }
        withTimeout(5000) { while (db.chat().attachments(session).none { it.localPath == file.path }) delay(10) }
        if (vm.state.value.sessionKey == session) waitFor { it.pending.any { pending -> pending.path == file.path } }
    }

    private suspend fun waitFor(predicate: (ChatState) -> Boolean): ChatState =
        withTimeout(5000) { vm.state.first(predicate) }

    private suspend fun open(id: String) {
        withContext(Dispatchers.Main) { vm.open(id) }
        waitFor { it.conversationId == id && !it.loading }
    }

    @Test
    fun compiledPromptsReachTheNextRequestAcrossChatsAndCanAllBeDisabled() = runBlocking {
        suspend fun sendAndReadSystem(text: String): List<String> {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: [DONE]\n\n"))
            withContext(Dispatchers.Main) { vm.editDraft(text); vm.send() }
            val request = server.takeRequest(5, TimeUnit.SECONDS)!!
            val messages = JSONObject(request.body.readUtf8()).getJSONArray("messages")
            waitFor { !it.sending && it.messages.lastOrNull()?.role == "assistant" }
            return (0 until messages.length()).map { messages.getJSONObject(it) }
                .filter { it.getString("role") == "system" }.map { it.getString("content") }
        }
        val prompts = db.prompts()
        open("a")
        assertEquals(listOf("你是 meme，当前模型是 模型一。"), sendAndReadSystem("first"))
        prompts.edit(SYSTEM_PROMPT_ID, "角色", "你好，{模型显示名称}")
        val style = prompts.insert(PromptEntity(name = "风格", body = "一行\n两行"))
        val unused = prompts.insert(PromptEntity(name = "备用", body = "备用内容"))
        prompts.setEnabled(unused, false)
        open("b")
        assertEquals(listOf("你好，模型二\n\n一行\n两行"), sendAndReadSystem("second"))
        prompts.delete(style)
        prompts.setEnabled(SYSTEM_PROMPT_ID, false)
        assertEquals(emptyList<String>(), sendAndReadSystem("third"))
    }

    @Test
    fun customTierRoutesRequestsPreservesHistoryAndBlocksMissingTargets() = runBlocking {
        val low = ModelTier("fast", "低", model1.remoteId)
        val high = ModelTier("deep", "高", model2.remoteId)
        val profile = model1.copy(id = "assistant", displayName = "日常助手", isProfile = true,
            tiers = listOf(low, high), defaultTierId = low.id)
        db.models().upsert(listOf(profile, model2.copy(efforts = "default")))
        open("a")
        withContext(Dispatchers.Main) { vm.pickModel("p", profile.id) }
        waitFor { it.tierId == low.id && it.targetModel?.id == model1.id }

        suspend fun sendAndCheck(remoteId: String, effort: String? = null) {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
            withContext(Dispatchers.Main) { vm.editDraft("测试"); vm.send() }
            waitFor { !it.sending && it.messages.lastOrNull()?.actualModelId == remoteId }
            val json = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
            assertEquals(remoteId, json.getString("model"))
            if (effort == null) assertFalse(json.has("reasoning_effort"))
            else assertEquals(effort, json.getString("reasoning_effort"))
        }
        assertEquals("default", vm.state.value.effort)
        assertEquals(listOf("default", "low", "high"), vm.state.value.availableEfforts)
        withContext(Dispatchers.Main) { vm.pickEffort("high") }
        waitFor { !it.loading && it.effort == "high" }
        open("b")
        open("a")
        assertEquals(low.id, vm.state.value.tierId)
        assertEquals("high", vm.state.value.effort)
        sendAndCheck(model1.remoteId, "high")
        withContext(Dispatchers.Main) { vm.pickTier(high.id) }
        waitFor { it.tierId == high.id }
        open("b")
        open("a")
        assertEquals(high.id, vm.state.value.tierId)
        assertEquals(listOf("default"), vm.state.value.availableEfforts)
        assertEquals("default", vm.state.value.effort)
        sendAndCheck(model2.remoteId)
        assertEquals(listOf(model1.remoteId, model2.remoteId),
            db.chat().messages("a").filter { it.role == "assistant" }.map { it.actualModelId })
        mergeModels(db, "p", emptyList(), 20)
        waitFor { it.model?.id == profile.id && it.targetModel == null }
        assertEquals("日常助手", vm.state.value.model!!.displayName)
        withContext(Dispatchers.Main) { vm.editDraft("保留输入"); vm.send() }
        assertTrue(vm.state.value.notice.contains("不可用"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun changingNextModelAndBothStrengthsDuringAStreamKeepsTheCurrentRequest() = runBlocking {
        val low = ModelTier("fast", "快速", model1.remoteId)
        val high = ModelTier("deep", "深入", model2.remoteId)
        val nextProfile = model1.copy(id = "next", isProfile = true, tiers = listOf(low, high), defaultTierId = low.id)
        db.models().upsert(listOf(nextProfile))
        open("a")
        val started = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                started.countDown()
                if (!finish.await(12, TimeUnit.SECONDS)) return MockResponse().setResponseCode(504)
                return MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\ndata: [DONE]\n\n")
            }
        }
        try {
            withContext(Dispatchers.Main) { vm.editDraft("第一轮"); vm.send() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            withContext(Dispatchers.Main) { vm.pickModel("p", nextProfile.id) }
            waitFor { it.sending && it.model?.id == nextProfile.id && it.tierId == low.id }
            withContext(Dispatchers.Main) { vm.pickTier(high.id) }
            waitFor { it.sending && it.tierId == high.id }
            withContext(Dispatchers.Main) { vm.pickEffort("low") }
            waitFor { it.sending && it.effort == "low" }
            assertEquals(1, server.requestCount)
        } finally {
            finish.countDown()
        }
        waitFor { !it.sending && it.messages.last().status == "complete" }
        val first = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(model1.remoteId, first.getString("model"))
        assertEquals("high", first.getString("reasoning_effort"))
        open("b")
        open("a")
        assertEquals(nextProfile.id, vm.state.value.model?.id)
        assertEquals(high.id, vm.state.value.tierId)
        assertEquals("low", vm.state.value.effort)
        withContext(Dispatchers.Main) { vm.editDraft("第二轮"); vm.send() }
        waitFor { !it.sending && it.messages.size == 4 }
        val next = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(model2.remoteId, next.getString("model"))
        assertEquals("low", next.getString("reasoning_effort"))
        assertEquals(listOf(model1.remoteId, model2.remoteId),
            vm.state.value.messages.filter { it.role == "assistant" }.map { it.actualModelId })
    }

    @Test
    fun selectionsPersistImmediatelyAndRestoreInFreshViewModel() = runBlocking {
        open("a")
        assertEquals("high", vm.state.value.effort)
        withContext(Dispatchers.Main) { vm.pickModel("p", "m2") }
        waitFor { it.model?.id == "m2" }
        assertEquals("high", vm.state.value.effort)
        withContext(Dispatchers.Main) { vm.pickEffort("low") }
        waitFor { it.effort == "low" }
        assertEquals("m2", db.chat().conversation("a")!!.modelId)
        assertEquals("low", db.chat().conversation("a")!!.effort)
        open("b")
        assertEquals("m2", vm.state.value.model!!.id)
        assertEquals("low", vm.state.value.effort)
        withContext(Dispatchers.Main) { vm.pickModel("p", "m1") }
        waitFor { it.model?.id == "m1" }
        withContext(Dispatchers.Main) { store.clear(); store = ViewModelStore() }
        createVm()
        open("a")
        assertEquals("m2", vm.state.value.model!!.id)
        assertEquals("low", vm.state.value.effort)
        open("b")
        assertEquals("m1", vm.state.value.model!!.id)
        assertEquals("low", vm.state.value.effort)
        db.models().upsert(listOf(model2.copy(removed = true)))
        open("a")
        assertTrue(vm.state.value.notice.contains("已不再列出"))
        assertEquals("m2", vm.state.value.model!!.id)
    }

    @Test
    fun interruptedReplyIsSavedAndNeverLeaksIntoAnotherConversation() = runBlocking {
        open("a")
        val chunk = "data: {\"choices\":[{\"delta\":{\"content\":\"保留片段\"}}]}\n\n"
        val first = chunk + ":".padEnd(1024, ' ') + "\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(first + chunk).throttleBody(first.toByteArray().size.toLong(), 3, TimeUnit.SECONDS))
        withContext(Dispatchers.Main) { vm.editDraft("只出现一次"); vm.send() }
        waitFor { it.messages.lastOrNull()?.text == "保留片段" }
        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        val payload = JSONObject(request.body.readUtf8())
        assertEquals("high", payload.getString("reasoning_effort"))
        assertEquals(2, payload.getJSONArray("messages").length())
        withContext(Dispatchers.Main) {
            vm.editDraft("A的草稿")
        }
        attach("a", "a.txt")
        open("b")
        assertEquals("", vm.state.value.draft)
        assertTrue(vm.state.value.pending.isEmpty())
        assertTrue(vm.state.value.messages.isEmpty())
        attach("a", "late.txt")
        assertTrue(vm.state.value.pending.isEmpty())
        open("a")
        assertEquals("A的草稿", vm.state.value.draft)
        assertEquals(2, vm.state.value.pending.size)
        assertEquals("保留片段", vm.state.value.messages.last().text)
        assertEquals("保留片段", db.chat().messages("a").last().text)
        assertFalse(vm.state.value.sending)
    }

    @Test
    fun missingModelOrNetworkFailureDoesNotLoseInput() = runBlocking {
        withContext(Dispatchers.Main) { vm.editDraft("未选模型的草稿"); vm.send() }
        assertEquals("未选模型的草稿", vm.state.value.draft)
        open("a")
        server.enqueue(MockResponse().setResponseCode(401).setBody("bad key"))
        withContext(Dispatchers.Main) { vm.editDraft("失败后还在"); vm.send() }
        waitFor { !it.sending && it.notice.contains("401") }
        assertEquals("失败后还在", vm.state.value.draft)
        assertEquals("", db.chat().messages("a").last().text)
    }

    @Test
    fun rapidConversationChangesAndNewChatDoNotApplyStaleState() = runBlocking {
        withContext(Dispatchers.Main) { vm.open("a"); vm.open("b"); vm.newChat() }
        delay(300)
        assertNull(vm.state.value.conversationId)
        assertNull(vm.state.value.model)
        assertTrue(vm.state.value.messages.isEmpty())
    }

    @Test
    fun selectionStillSavesWhenImmediatelyLeavingConversation() = runBlocking {
        open("a")
        withContext(Dispatchers.Main) { vm.pickModel("p", "m2"); vm.open("b") }
        waitFor { it.conversationId == "b" && !it.loading }
        open("a")
        assertEquals("m2", vm.state.value.model!!.id)
        withContext(Dispatchers.Main) { vm.pickEffort("low"); vm.open("b") }
        waitFor { it.conversationId == "b" && !it.loading }
        open("a")
        assertEquals("low", vm.state.value.effort)
    }

    @Test
    fun changedAvailableEffortsNeverReplaceSavedValue() = runBlocking {
        db.models().upsert(listOf(model1.copy(efforts = "low")))
        open("a")
        assertEquals("high", vm.state.value.effort)
        assertTrue(vm.state.value.notice.contains("重新选择档位"))
        withContext(Dispatchers.Main) { vm.editDraft("不要切换"); vm.send() }
        assertEquals("不要切换", vm.state.value.draft)
        assertFalse(vm.state.value.sending)
        assertEquals("high", db.chat().conversation("a")!!.effort)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun quickNewChatInheritsSelectionButNotMessagesOrInput() = runBlocking {
        open("a")
        withContext(Dispatchers.Main) {
            vm.editDraft("旧草稿")
        }
        attach("a", "old.txt")
        withContext(Dispatchers.Main) { vm.newChat() }
        val fresh = vm.state.value
        assertNull(fresh.conversationId)
        assertEquals("", fresh.conversationTitle)
        assertEquals("p", fresh.providerId)
        assertEquals("测试供应商", fresh.providerName)
        assertEquals("m1", fresh.model!!.id)
        assertEquals("high", fresh.effort)
        assertTrue(fresh.messages.isEmpty())
        assertTrue(fresh.pending.isEmpty())
        assertEquals("", fresh.draft)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.editDraft("自动标题"); vm.send() }
        waitFor { !it.sending && it.conversationId != null }
        val saved = db.chat().conversation(vm.state.value.conversationId!!)!!
        assertEquals("自动标题", saved.title)
        assertEquals("m1", saved.modelId)
        assertEquals("high", saved.effort)
        open("a")
        assertEquals("旧草稿", vm.state.value.draft)
        assertEquals(1, vm.state.value.pending.size)
    }

    @Test
    fun savedDraftUsesFirstSentSentenceAndRenameSurvivesLaterTurnsAndReopen() = runBlocking {
        open("a")
        withContext(Dispatchers.Main) { vm.newChat(); vm.editDraft("最初的草稿") }
        val id = vm.state.value.sessionKey
        withTimeout(5000) { while (db.chat().conversation(id)?.draftText != "最初的草稿") delay(10) }
        assertEquals("", db.chat().conversation(id)!!.title)
        suspend fun send(text: String) {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
            withContext(Dispatchers.Main) { vm.editDraft(text); vm.send() }
            waitFor { !it.sending && it.messages.any { msg -> msg.text == text } }
        }
        send("周末去海边吗？想带上画板。")
        assertEquals("周末去海边吗？", db.chat().conversation(id)!!.title)
        assertEquals("周末去海边吗？", vm.state.value.conversationTitle)
        withContext(Dispatchers.Main) { vm.renameChat(id, "  海边速写计划  ") }
        assertEquals("海边速写计划", vm.state.value.conversationTitle)
        send("再帮我列个清单。")
        open("b")
        open(id)
        assertEquals("海边速写计划", vm.state.value.conversationTitle)
        assertEquals("周末去海边吗？想带上画板。", vm.state.value.messages.first().text)
    }

    @Test
    fun namedNewChatIsSavedBeforeSendingAndKeepsItsName() = runBlocking {
        open("b")
        withContext(Dispatchers.Main) { vm.newChat("  周末计划  ") }
        val named = waitFor { !it.loading && it.conversationId != null && it.conversationId != "b" }
        val id = named.conversationId!!
        assertEquals("周末计划", db.chat().conversation(id)!!.title)
        assertEquals("m2", db.chat().conversation(id)!!.modelId)
        assertEquals("low", db.chat().conversation(id)!!.effort)
        assertTrue(db.chat().messages(id).isEmpty())
        open("a")
        open(id)
        assertEquals("周末计划", vm.state.value.conversationTitle)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.editDraft("不替换自定义标题"); vm.send() }
        waitFor { !it.sending && it.messages.isNotEmpty() }
        assertEquals("周末计划", db.chat().conversation(id)!!.title)
    }

    @Test
    fun newChatDoesNotReplaceUnavailableInheritedEffort() = runBlocking {
        db.models().upsert(listOf(model1.copy(efforts = "low")))
        open("a")
        withContext(Dispatchers.Main) { vm.newChat() }
        assertEquals("m1", vm.state.value.model!!.id)
        assertEquals("high", vm.state.value.effort)
        assertTrue(vm.state.value.notice.contains("重新选择档位"))
    }

    @Test
    fun streamFailureKeepsPartialReplyAndRestoresDraft() = runBlocking {
        open("a")
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"已经收到\"}}]}\n\n" +
                "data: {\"error\":{\"message\":\"stream failed\"}}\n\n"
        ))
        withContext(Dispatchers.Main) { vm.editDraft("失败的提问"); vm.send(); vm.send() }
        waitFor { !it.sending && it.notice.contains("流式错误") }
        assertEquals("已经收到", vm.state.value.messages.last().text)
        assertEquals("已经收到", db.chat().messages("a").last().text)
        assertEquals("失败的提问", vm.state.value.draft)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun deletingStreamingConversationWaitsForFinalSave() = runBlocking {
        open("a")
        val chunk = "data: {\"choices\":[{\"delta\":{\"content\":\"片段\"}}]}\n\n"
        val first = chunk + ":".padEnd(1024, ' ') + "\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(first + chunk).throttleBody(first.toByteArray().size.toLong(), 3, TimeUnit.SECONDS))
        withContext(Dispatchers.Main) { vm.editDraft("即将删除"); vm.send() }
        waitFor { it.messages.lastOrNull()?.text == "片段" }
        withContext(Dispatchers.Main) { vm.deleteChat("a") }
        withTimeout(5000) { db.chat().observeConversations().first { rows -> rows.none { it.id == "a" } } }
        assertTrue(db.chat().messages("a").isEmpty())
        assertNull(vm.state.value.conversationId)
        assertTrue(vm.state.value.messages.isEmpty())
    }

    @Test
    fun retryAfter401SendsQuestionOnlyOnceAndPersistsStatus() = runBlocking {
        open("a")
        server.enqueue(MockResponse().setResponseCode(401))
        withContext(Dispatchers.Main) { vm.editDraft("重试问题"); vm.send() }
        waitFor { !it.sending && it.notice.contains("401") }
        assertEquals("failed", db.chat().messages("a").last().status)
        server.takeRequest(5, TimeUnit.SECONDS)!!
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"成功\"}}]}\n\ndata: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.send() }
        waitFor { !it.sending && it.messages.last().status == "complete" }
        val messages = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("重试问题", messages.getJSONObject(1).getString("content"))
        assertEquals("complete", db.chat().messages("a").last().status)
    }

    @Test
    fun noVisionBlocksImagesAndUnknownRequiresConfirmation() = runBlocking {
        db.models().upsert(listOf(model1.copy(vision = "NO")))
        open("a")
        val file = imageFile()
        withContext(Dispatchers.Main) { vm.attach("a", PendingFile("x.webp", "image/webp", file.path)) }
        waitFor { it.pending.isNotEmpty() }
        withContext(Dispatchers.Main) { vm.editDraft("图片"); vm.send() }
        assertTrue(vm.state.value.notice.contains("不能发送图片"))
        assertEquals(0, server.requestCount)
        db.models().upsert(listOf(model1))
        open("b"); open("a")
        withContext(Dispatchers.Main) { vm.send() }
        assertTrue(vm.state.value.notice.contains("确认"))
        assertEquals(0, server.requestCount)
    }

    private fun imageFile(): File {
        val file = File(pickedDir, UUID.randomUUID().toString())
        val bitmap = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
        try { file.outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
        return file
    }

    @Test
    fun deletingChatRemovesOwnedFilesAndRejectsLateAttachment() = runBlocking {
        open("a")
        attach("a", "private.txt")
        val path = vm.state.value.pending.single().path
        withContext(Dispatchers.Main) { vm.deleteChat("a") }
        withTimeout(5000) { while (File(path).exists()) delay(10) }
        assertTrue(db.chat().attachments("a").isEmpty())
        val late = File(pickedDir, "late").apply { writeText("private") }
        withContext(Dispatchers.Main) { vm.attach("a", PendingFile("late.txt", "text/plain", late.path)) }
        withTimeout(5000) { while (late.exists()) delay(10) }
        assertTrue(db.chat().attachments("a").isEmpty())
    }

    @Test fun textContentsAreSentAndDraftSurvivesViewModelRecreation() = runBlocking {
        open("a")
        withContext(Dispatchers.Main) { vm.editDraft("检查代码") }
        attach("a", "example.kt")
        val path = vm.state.value.pending.single().path
        withTimeout(5000) { while (db.chat().conversation("a")!!.draftText != "检查代码") delay(10) }
        withContext(Dispatchers.Main) { store.clear(); store = ViewModelStore() }
        createVm()
        waitFor { it.conversationId == "a" && !it.loading }
        assertEquals("检查代码", vm.state.value.draft)
        assertEquals(path, vm.state.value.pending.single().path)
        assertEquals("attachment example.kt", vm.state.value.pending.single().text)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.send() }
        waitFor { !it.sending && it.messages.isNotEmpty() }
        val json = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
        assertTrue(json.getJSONArray("messages").getJSONObject(1).getString("content").contains("attachment example.kt"))
        assertEquals("", db.chat().conversation("a")!!.draftText)
        assertTrue(db.chat().attachments("a").all { it.messageId != null })
    }

    @Test fun imageOnlyThenReopenedHistoryResendsImageAndDeletesIt() = runBlocking {
        db.models().upsert(listOf(model1.copy(vision = "YES")))
        open("a")
        val file = imageFile()
        withContext(Dispatchers.Main) { vm.attach("a", PendingFile("x.png", "image/png", file.path)) }
        waitFor { it.pending.isNotEmpty() }
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"一张图\"}}]}\n\ndata: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.send() }
        waitFor { !it.sending && it.messages.lastOrNull()?.text == "一张图" }
        val first = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
        assertTrue(first.getJSONArray("messages").getJSONObject(1).getJSONArray("content").getJSONObject(1).getJSONObject("image_url").getString("url").startsWith("data:image/png;base64,"))
        open("b"); open("a")
        assertEquals(1, vm.state.value.attachments.size)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.editDraft("再看看"); vm.send() }
        waitFor { !it.sending && it.messages.size == 4 }
        val next = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).getJSONArray("messages")
        assertTrue(next.getJSONObject(1).getJSONArray("content").getJSONObject(1).getJSONObject("image_url").getString("url").startsWith("data:image/png;base64,"))
        assertEquals("再看看", next.getJSONObject(3).getString("content"))
        withContext(Dispatchers.Main) { vm.deleteChat("a") }
        withTimeout(5000) { while (file.exists()) delay(10) }
    }

    @Test fun missingHistoryImageBlocksRequestInsteadOfDroppingIt() = runBlocking {
        db.models().upsert(listOf(model1.copy(vision = "YES")))
        db.chat().upsertMessage(app.chatme.data.MessageEntity("u", "a", null, "user", "old image", 1, true))
        db.chat().upsertAttachment(app.chatme.data.AttachmentEntity("image", "u", "a", "x.png", "image/png", File(pickedDir, "missing").path, 1))
        open("a")
        withContext(Dispatchers.Main) { vm.editDraft("不能丢图"); vm.send() }
        waitFor { !it.sending && it.notice.contains("缺失") }
        assertEquals(0, server.requestCount)
        assertEquals("不能丢图", vm.state.value.draft)
    }

    @Test fun duplicateContentRejectedWithoutDeletingOriginal() = runBlocking {
        open("a")
        attach("a", "same.txt")
        val original = vm.state.value.pending.single()
        val duplicate = File(pickedDir, UUID.randomUUID().toString()).apply { writeText("attachment same.txt") }
        withContext(Dispatchers.Main) { vm.attach("a", PendingFile("renamed.txt", "text/plain", duplicate.path)) }
        waitFor { it.notice.contains("重复") }
        withTimeout(5000) { while (duplicate.exists()) delay(10) }
        assertTrue(File(original.path).exists())
        assertEquals(1, db.chat().attachments("a").size)
    }

    @Test fun attachmentDatabaseFailureCleansCopyWithoutAddingPendingState() = runBlocking {
        open("a")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_attachment BEFORE INSERT ON attachments BEGIN SELECT RAISE(ABORT, 'disk write failure'); END")
        val file = File(pickedDir, "failed-write").apply { writeText("text") }
        withContext(Dispatchers.Main) { vm.attach("a", PendingFile("a.txt", "text/plain", file.path)) }
        waitFor { it.notice.contains("未添加") }
        withTimeout(5000) { while (file.exists()) delay(10) }
        assertTrue(vm.state.value.pending.isEmpty())
        assertTrue(db.chat().attachments("a").isEmpty())
    }

    @Test fun checkpointPersistsBeforeStreamCompletes() = runBlocking {
        open("a")
        val chunk = "data: {\"choices\":[{\"delta\":{\"content\":\"检查点\"}}]}\n\n"
        val first = chunk + ":".padEnd(1024, ' ') + "\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(first + chunk).throttleBody(first.toByteArray().size.toLong(), 3, TimeUnit.SECONDS))
        withContext(Dispatchers.Main) { vm.editDraft("慢回复"); vm.send() }
        waitFor { it.messages.lastOrNull()?.text == "检查点" }
        withTimeout(5000) {
            while (db.chat().messages("a").last().text != "检查点") delay(20)
        }
        assertEquals("streaming", db.chat().messages("a").last().status)
        withContext(Dispatchers.Main) { vm.stop() }
        waitFor { !it.sending }
        Unit
    }

    @Test fun excessiveHistoryFailsBeforeSavingOrSendingNewTurn() = runBlocking {
        db.chat().upsertMessage(app.chatme.data.MessageEntity("u", "a", null, "user", "x".repeat(MAX_REQUEST_CHARS), 1, true))
        open("a")
        withContext(Dispatchers.Main) { vm.editDraft("too long"); vm.send() }
        waitFor { !it.sending && it.notice.contains("新建对话") }
        assertEquals(0, server.requestCount)
        assertEquals(1, db.chat().messages("a").size)
        assertEquals("too long", vm.state.value.draft)
    }

    @Test fun quickDraftWithoutSendIsListedAndRestoresSelection() = runBlocking {
        open("a")
        withContext(Dispatchers.Main) { vm.newChat(); vm.editDraft("新会话的未发草稿") }
        val id = vm.state.value.sessionKey
        withTimeout(5000) { while (db.chat().conversation(id)?.draftText != "新会话的未发草稿") delay(10) }
        assertEquals("m1", db.chat().conversation(id)!!.modelId)
        withContext(Dispatchers.Main) { vm.pickModel("p", "m2") }
        waitFor { it.model?.id == "m2" }
        withTimeout(5000) { while (db.chat().conversation(id)?.modelId != "m2") delay(10) }
        withContext(Dispatchers.Main) { store.clear(); store = ViewModelStore() }
        createVm()
        waitFor { it.conversationId == id && !it.loading }
        assertEquals("新会话的未发草稿", vm.state.value.draft)
        assertEquals("m2", vm.state.value.model!!.id)
    }

    @Test fun draftFailureDoesNotEraseInput() = runBlocking {
        open("a")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_draft BEFORE UPDATE ON conversations BEGIN SELECT RAISE(ABORT, 'disk full simulation'); END")
        withContext(Dispatchers.Main) { vm.editDraft("磁盘失败仍保留") }
        waitFor { it.notice.contains("草稿保存失败") }
        assertEquals("磁盘失败仍保留", vm.state.value.draft)
        assertEquals("", db.chat().conversation("a")!!.draftText)
    }

    @Test fun firstSendReusesPersistedDraftConversation() = runBlocking {
        open("a")
        withContext(Dispatchers.Main) { vm.newChat(); vm.editDraft("首次发送") }
        val id = vm.state.value.sessionKey
        withTimeout(5000) { while (db.chat().conversation(id)?.draftText != "首次发送") delay(10) }
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_reinsert BEFORE INSERT ON conversations WHEN NEW.id='$id' BEGIN SELECT RAISE(ABORT, 'must reuse draft'); END")
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.send() }
        waitFor { !it.sending }
        assertEquals(1, server.requestCount)
        assertEquals(2, db.chat().messages(id).size)
        assertEquals("", db.chat().conversation(id)!!.draftText)
        assertTrue(vm.state.value.notice.isEmpty())
    }

    @Test fun removingFailedRetryDraftRetainsOriginalMessageFile() = runBlocking {
        open("a")
        attach("a", "retry.txt")
        val file = vm.state.value.pending.single()
        server.enqueue(MockResponse().setResponseCode(401))
        withContext(Dispatchers.Main) { vm.send() }
        waitFor { !it.sending && it.notice.contains("401") }
        assertEquals(2, db.chat().attachments("a").size)
        withContext(Dispatchers.Main) { vm.removeAttachment(file.path) }
        waitFor { it.pending.isEmpty() }
        assertTrue(File(file.path).exists())
        assertEquals(1, db.chat().attachments("a").size)
        withContext(Dispatchers.Main) { vm.deleteChat("a") }
        withTimeout(5000) { while (File(file.path).exists()) delay(10) }
    }

    @Test fun restoredDraftWithMissingFileStaysVisibleAndCannotSend() = runBlocking {
        open("a")
        attach("a", "missing.txt")
        val path = vm.state.value.pending.single().path
        assertTrue(File(path).delete())
        withContext(Dispatchers.Main) { store.clear(); store = ViewModelStore() }
        createVm()
        waitFor { it.conversationId == "a" && !it.loading }
        assertTrue(vm.state.value.notice.contains("不可读"))
        assertEquals(path, vm.state.value.pending.single().path)
        withContext(Dispatchers.Main) { vm.send() }
        waitFor { !it.sending && it.notice.contains("缺失") }
        assertEquals(0, server.requestCount)
        withContext(Dispatchers.Main) { vm.removeAttachment(path) }
        waitFor { it.pending.isEmpty() }
        assertTrue(db.chat().attachments("a").isEmpty())
    }

    @Test fun historyImageAlsoRequiresVisionConfirmation() = runBlocking {
        val file = imageFile()
        db.chat().upsertMessage(app.chatme.data.MessageEntity("u", "a", null, "user", "旧图", 1, true))
        db.chat().upsertAttachment(app.chatme.data.AttachmentEntity("image", "u", "a", "x.png", "image/png", file.path, 1))
        open("a")
        withContext(Dispatchers.Main) { vm.editDraft("继续看"); vm.send() }
        assertTrue(vm.state.value.notice.contains("确认"))
        assertEquals(0, server.requestCount)
        db.models().upsert(listOf(model1.copy(vision = "NO")))
        waitFor { it.model?.vision == "NO" }
        withContext(Dispatchers.Main) { vm.send(confirmed = true) }
        assertTrue(vm.state.value.notice.contains("不能发送图片"))
        assertEquals(0, server.requestCount)
    }
}
