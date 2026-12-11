package app.chatme.ui

import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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

@RunWith(AndroidJUnit4::class)
class ChatViewModelTest {
    private lateinit var db: AppDb
    private lateinit var server: MockWebServer
    private lateinit var api: Api
    private lateinit var vm: ChatViewModel
    private var store = ViewModelStore()
    private val model1 = ModelEntity("m1", "p", "model-one", "模型一", "UNKNOWN", "unknown", null, null, "low,high", false, 1)
    private val model2 = model1.copy(id = "m2", remoteId = "model-two", displayName = "模型二")

    @Before
    fun setup() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, AppDb::class.java).build()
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
        vm = ChatViewModel(db, api, { "test-key" }, { "" })
        store.put("chat", vm)
    }

    @After
    fun cleanup() = runBlocking {
        withContext(Dispatchers.Main) { store.clear() }
        server.shutdown()
        db.close()
    }

    private suspend fun waitFor(predicate: (ChatState) -> Boolean): ChatState =
        withTimeout(5000) { vm.state.first(predicate) }

    private suspend fun open(id: String) {
        withContext(Dispatchers.Main) { vm.open(id) }
        waitFor { it.conversationId == id && !it.loading }
    }

    @Test
    fun selectionsPersistImmediatelyAndRestoreInFreshViewModel() = runBlocking {
        open("a")
        assertEquals("high", vm.state.value.effort)
        withContext(Dispatchers.Main) { vm.pickModel("p", "m2") }
        waitFor { it.model?.id == "m2" }
        assertEquals("high", vm.state.value.effort)
        withContext(Dispatchers.Main) { vm.cycleEffort() }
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
        server.enqueue(MockResponse().setBody(first + chunk).throttleBody(first.toByteArray().size.toLong(), 3, TimeUnit.SECONDS))
        withContext(Dispatchers.Main) { vm.editDraft("只出现一次"); vm.send() }
        waitFor { it.messages.lastOrNull()?.text == "保留片段" }
        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        val payload = JSONObject(request.body.readUtf8())
        assertEquals("high", payload.getString("reasoning_effort"))
        assertEquals(2, payload.getJSONArray("messages").length())
        withContext(Dispatchers.Main) {
            vm.editDraft("A的草稿")
            vm.attach("a", PendingFile("a.txt", "text/plain", "/a.txt"))
        }
        open("b")
        assertEquals("", vm.state.value.draft)
        assertTrue(vm.state.value.pending.isEmpty())
        assertTrue(vm.state.value.messages.isEmpty())
        withContext(Dispatchers.Main) { vm.attach("a", PendingFile("late.txt", "text/plain", "/late.txt")) }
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
        withContext(Dispatchers.Main) { vm.cycleEffort(); vm.open("b") }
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
            vm.attach("a", PendingFile("old.txt", "text/plain", "/old.txt"))
            vm.newChat()
        }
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
        server.enqueue(MockResponse().setBody("data: [DONE]\n\n"))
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
        server.enqueue(MockResponse().setBody("data: [DONE]\n\n"))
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
        server.enqueue(MockResponse().setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"已经收到\"}}]}\n\n" +
                "data: {\"error\":{\"message\":\"stream failed\"}}\n\n"
        ))
        withContext(Dispatchers.Main) { vm.editDraft("失败的提问"); vm.send(); vm.send() }
        waitFor { !it.sending && it.notice.contains("stream failed") }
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
        server.enqueue(MockResponse().setBody(first + chunk).throttleBody(first.toByteArray().size.toLong(), 3, TimeUnit.SECONDS))
        withContext(Dispatchers.Main) { vm.editDraft("即将删除"); vm.send() }
        waitFor { it.messages.lastOrNull()?.text == "片段" }
        withContext(Dispatchers.Main) { vm.deleteChat("a") }
        withTimeout(5000) { db.chat().observeConversations().first { rows -> rows.none { it.id == "a" } } }
        assertTrue(db.chat().messages("a").isEmpty())
        assertNull(vm.state.value.conversationId)
        assertTrue(vm.state.value.messages.isEmpty())
    }
}
