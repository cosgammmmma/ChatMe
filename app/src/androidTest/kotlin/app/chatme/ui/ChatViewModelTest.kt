package app.chatme.ui

import app.chatme.ui.chat.BuiltInFormat
import app.chatme.ui.chat.exportSnapshot
import app.chatme.runtime.*
import app.chatme.data.ProviderAdapter

import app.chatme.data.ChatDefaults
import app.chatme.data.saveChatDefaults

import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.chatme.data.AppDb
import app.chatme.data.ConversationEntity
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseInput
import app.chatme.data.RouteModeInput
import app.chatme.data.deleteRouteMode
import app.chatme.data.saveGlobalSystemPrompt
import app.chatme.data.saveRouteMode
import app.chatme.documents.DOCX_MIME
import app.chatme.documents.PdfMode
import app.chatme.net.Api
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
    private val defaultTools = testCapabilities().tools.defaultEnabledIds
    private val model1 = ModelEntity("m1", "p", "model-one", "模型一", "UNKNOWN", "unknown", null, null, "low,high", false, 1)
    private val model2 = model1.copy(id = "m2", remoteId = "model-two", displayName = "模型二")

    @Before
    fun setup() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        pickedDir = File(context.cacheDir, "test-picked-${UUID.randomUUID()}").apply { check(mkdirs()) }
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
        vm = ChatViewModel(db, ProviderAdapter(db, api) { "test-key" }, { "" }, pickedDir, { "" }, tools = testCapabilities().tools)
        store.put("chat", vm)
    }

    @After
    fun cleanup() = runBlocking {
        store.clearAndJoin()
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

    @Test fun clearedDraftOwnerMustNotOrphanRestoreFence(): Unit = runBlocking {
        open("a")
        db.admission.writes.withLock {
            withContext(Dispatchers.Main) { vm.editDraft("queued") }
            assertTrue(db.admission.draftPending("a"))
            store.clearAndJoin()
        }
        store = ViewModelStore()
        createVm()
        open("a")
        assertTrue("draft must be recoverable or fence released", vm.state.value.draft == "queued" || !db.admission.draftPending("a"))
        assertEquals("queued", vm.state.value.draft)
        assertEquals("queued", db.chat().conversation("a")!!.draftText)
        assertFalse(db.admission.draftPending("a"))
        val raw = app.chatme.data.serializeKeylessBackup(app.chatme.data.exportKeylessBackup(db))
        val epoch = db.admission.ticket()
        vm.restoreBackup(raw)
        waitFor { it.restoreEpoch > epoch && !it.loading }
        assertEquals("queued", vm.state.value.draft)
        assertEquals("queued", db.chat().conversation("a")!!.draftText)
    }

    @Test fun queuedDraftFollowsSurvivingPeerAndRejectsClearedCallback(): Unit = runBlocking {
        open("a")
        val old = vm
        val previous = store
        store = ViewModelStore()
        createVm()
        open("a")
        db.admission.writes.withLock {
            withContext(Dispatchers.Main) { old.editDraft("old") }
            assertEquals("old", vm.state.value.draft)
            previous.clearAndJoin()
            withContext(Dispatchers.Main) { vm.editDraft("new"); old.editDraft("late") }
        }
        withTimeout(5000) { while (db.chat().conversation("a")?.draftText != "new") delay(10) }
        db.admission.writes.withLock { assertEquals("new", db.chat().conversation("a")!!.draftText) }
        assertEquals("new", vm.state.value.draft)
        assertFalse(db.admission.draftPending("a"))
    }

    @Test fun queuedQuickDraftSurvivesClearBeforeFirstInsert(): Unit = runBlocking {
        open("a")
        val id = db.admission.writes.withLock {
            withContext(Dispatchers.Main) { vm.newChat(); vm.editDraft("first") }
            val id = vm.state.value.sessionKey
            store.clearAndJoin()
            assertNull(db.chat().conversation(id))
            id
        }
        db.admission.writes.withLock { assertEquals("first", db.chat().conversation(id)!!.draftText) }
        store = ViewModelStore()
        createVm()
        val reopened = waitFor { it.conversationId == id && !it.loading }
        assertEquals("first", reopened.draft)
        assertEquals("m1", reopened.model?.id)
    }

    @Test fun failedQuickDraftCanBeTakenOverWithoutRoomRow(): Unit = runBlocking {
        open("a")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_first BEFORE INSERT ON conversations BEGIN SELECT RAISE(ABORT, 'full'); END")
        withContext(Dispatchers.Main) { vm.newChat(); vm.editDraft("recover me") }
        val id = waitFor { it.notice.contains("草稿保存失败") }.sessionKey
        store.clearAndJoin()
        store = ViewModelStore()
        createVm()
        val recovered = waitFor { it.sessionKey == id && !it.loading && it.draft == "recover me" }
        assertTrue(recovered.notice.contains("草稿"))
        assertNull(db.chat().conversation(id))
        assertTrue(db.admission.draftPending(id))
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_first")
        withContext(Dispatchers.Main) { vm.editDraft("recovered") }
        withTimeout(5000) { while (db.chat().conversation(id)?.draftText != "recovered") delay(10) }
        db.admission.writes.withLock { assertEquals("recovered", db.chat().conversation(id)!!.draftText) }
        assertFalse(db.admission.draftPending(id))
    }

    @Test fun queuedDraftKeepsDocumentSelectionAcrossDiskReopen(): Unit = runBlocking {
        store.clearAndJoin()
        db.close()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "draft-${UUID.randomUUID()}.db"
        fun disk() = Room.databaseBuilder(context, AppDb::class.java, name).build()
        db = disk()
        try {
            db.chat().upsertConversation(ConversationEntity("a", "doc", null, null, 1, 1))
            store = ViewModelStore()
            createVm()
            open("a")
            val source = File(pickedDir, "selected.docx").apply {
                writeBytes(app.chatme.core.docxOf(listOf("first", "second").map { app.chatme.core.DocBlock(it) }))
            }
            withContext(Dispatchers.Main) { vm.attach("a", PendingFile(source.name, DOCX_MIME, source.path)) }
            waitFor { it.pending.isNotEmpty() && !it.importing }
            withContext(Dispatchers.Main) { vm.configureDocument(source.path, PdfMode.TEXT, "2") }
            waitFor { it.pending.single().doc?.selectedUnits == listOf(2) && !it.importing }
            db.admission.writes.withLock {
                withContext(Dispatchers.Main) { vm.editDraft("with selection") }
                store.clearAndJoin()
            }
            db.admission.writes.withLock { assertFalse(db.admission.draftPending("a")) }
            db.close()
            db = disk()
            app.chatme.data.recoverStorage(db, pickedDir)
            store = ViewModelStore()
            createVm()
            open("a")
            assertEquals("with selection", vm.state.value.draft)
            assertEquals(listOf(2), vm.state.value.pending.single().doc!!.selectedUnits)
            assertTrue(source.exists())
        } finally {
            store.clearAndJoin()
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun deletingWithQueuedSaveCannotResurrectConversation(): Unit = runBlocking {
        open("a")
        db.admission.writes.withLock {
            withContext(Dispatchers.Main) { vm.editDraft("queued"); vm.deleteChat("a") }
        }
        waitFor { it.sessionKey != "a" }
        db.admission.writes.withLock { assertNull(db.chat().conversation("a")) }
        assertFalse(db.admission.draftPending("a"))
    }

    @Test fun pausedDocxAllowsStopFinishAndRemoval() = pausedDocx("remove")

    @Test fun chatAndRestoreWithoutAnyRegisteredTools(): Unit = runBlocking {
        suspend fun fresh() {
            store.clearAndJoin()
            store = ViewModelStore()
            withContext(Dispatchers.Main) {
                vm = ChatViewModel(db, ProviderAdapter(db, api) { "test-key" }, { "" }, pickedDir, { "" }, tools = app.chatme.capability.ToolRegistry.empty)
                store.put("chat", vm)
            }
        }
        suspend fun reply(text: String, send: () -> Unit): ChatState {
            val event = "data: {\"choices\":[{\"delta\":{\"content\":\"$text\"}}]}\n\n"
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(event + "data: [DONE]\n\n"))
            withContext(Dispatchers.Main) { send() }
            val end = waitFor { !it.sending && it.messages.lastOrNull()?.text == text }
            assertFalse(JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).has("tools"))
            return end
        }
        fresh()
        open("b")
        withContext(Dispatchers.Main) { vm.newChat("Offline") }
        val id = waitFor { !it.loading && it.conversationTitle == "Offline" && it.conversationId != null }.conversationId!!
        withContext(Dispatchers.Main) { vm.pickModel("p", "m1") }
        waitFor { it.model?.id == "m1" }
        attach(id, "local.txt")
        val first = reply("alpha") { vm.editDraft("question"); vm.send() }
        val edit = reply("beta") { vm.editMessage(first.messages.first().id, "edited") }
        reply("gamma") { vm.regenerate(edit.messages.last().id) }
        withContext(Dispatchers.Main) { vm.switchBranch(first.messages.last().id) }
        waitFor { it.messages.lastOrNull()?.text == "alpha" }
        fresh()
        open(id)
        assertTrue(vm.searchHistory("alpha").first().isNotEmpty())
        val md = vm.state.value.exportSnapshot().format(BuiltInFormat.MARKDOWN).content
        assertTrue(md.contains("alpha") && !md.contains("gamma"))
        val raw = app.chatme.data.serializeKeylessBackup(app.chatme.data.exportKeylessBackup(db))
        vm.restoreBackup(raw)
        assertTrue(db.chat().messages(id).any { it.text == "gamma" })
    }
    @Test fun pausedDocxCannotUndoDelete() = pausedDocx("delete")
    @Test fun pausedDocxCannotUndoNewSelection() = pausedDocx("replace")
    @Test fun pausedDocxCannotCrossRestore() = pausedDocx("restore")
    @Test fun pausedDocxKeepsOriginalSessionAndLatestDraft() = pausedDocx("switch")

    private fun pausedDocx(operation: String): Unit = runBlocking {
        open("b")
        val scanned = kotlinx.coroutines.CompletableDeferred<Unit>()
        val resume = kotlinx.coroutines.CompletableDeferred<Unit>()
        val source = File(pickedDir, "slow.docx").apply {
            writeBytes(app.chatme.core.docxOf(listOf("first", "second", "third").map { app.chatme.core.DocBlock(it) }))
        }
        val a = withContext(Dispatchers.Main) {
            ChatViewModel(db, ProviderAdapter(db, api) { "test-key" }, { "" }, pickedDir, { "" }, tools = testCapabilities().tools, afterDocxScan = {
                scanned.complete(Unit); resume.await()
            }).also { store.put("parser", it); it.open("a") }
        }
        try {
            withTimeout(10000) {
                a.state.first { !it.loading && it.conversationId == "a" }
                withContext(Dispatchers.Main) { a.attach("a", PendingFile(source.name, DOCX_MIME, source.path)) }
                a.state.first { it.pending.isNotEmpty() }
                withContext(Dispatchers.Main) { a.configureDocument(source.path, PdfMode.TEXT, "2") }
                scanned.await()
                if (operation == "switch") {
                    withContext(Dispatchers.Main) {
                        a.editDraft("latest A")
                        a.open("b")
                    }
                    a.state.first { !it.loading && it.sessionKey == "b" }
                    withContext(Dispatchers.Main) { a.editDraft("independent B") }
                    resume.complete(Unit)
                    val current = a.state.first { !it.importing }
                    assertEquals("independent B", current.draft)
                    assertTrue(current.pending.isEmpty())
                    assertTrue(db.chat().attachments("b").isEmpty())
                    open("a")
                    assertEquals("latest A", vm.state.value.draft)
                    assertEquals(listOf(2), vm.state.value.pending.single().doc!!.selectedUnits)
                    return@withTimeout
                }
                if (operation == "remove") {
                    withContext(Dispatchers.Main) { vm.editDraft("independent") }
                    withTimeout(5000) { while (db.chat().conversation("b")?.draftText != "independent") delay(10) }
                    db.admission.writes.withLock { assertEquals("independent", db.chat().conversation("b")!!.draftText) }
                    server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
                    withContext(Dispatchers.Main) { vm.send() }
                    assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                    val run = checkNotNull(vm.activeRun.value)
                    assertEquals("b", run.session)
                    assertEquals("streaming", db.chat().messages("b").last().status)
                    withContext(Dispatchers.Main) { vm.stop(run) }
                    run.job.join()
                    assertNull(vm.activeRun.value)
                    assertEquals("stopped", db.chat().messages("b").single { it.id == run.replyId }.status)
                    server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\ndata: [DONE]\n\n"))
                    val next = withContext(Dispatchers.Main) {
                        vm.editDraft("second"); vm.send(); checkNotNull(vm.activeRun.value)
                    }
                    next.job.join()
                    val rows = db.chat().messages("b")
                    assertEquals(listOf("complete", "stopped", "complete", "complete"), rows.map { it.status })
                    assertEquals("ok", rows.single { it.id == next.replyId }.text)
                    assertNull(vm.activeRun.value)
                    assertNull(vm.unsaved.value)
                    assertFalse(vm.state.value.sending)
                    assertTrue(db.chat().attachments("b").isEmpty())
                    withContext(Dispatchers.Main) { a.removeAttachment(source.path) }
                } else if (operation == "delete") {
                    withContext(Dispatchers.Main) { a.deleteChat("a") }
                } else {
                    if (operation == "restore") {
                        val backup = app.chatme.data.exportKeylessBackup(db)
                        vm.restoreBackup(app.chatme.data.serializeKeylessBackup(backup))
                        assertEquals(1L, db.admission.restored.value)
                    }
                    open("a")
                    withContext(Dispatchers.Main) { vm.configureDocument(source.path, PdfMode.TEXT, "3") }
                    waitFor { !it.importing && it.pending.singleOrNull()?.doc?.selectedUnits == listOf(3) }
                }
                val expected = db.admission.writes.withLock { db.chat().attachments("a") }
                if (operation == "delete" || operation == "remove") assertTrue(expected.isEmpty())
                else {
                    val row = expected.single()
                    assertEquals(source.path, row.localPath)
                    assertEquals(vm.state.value.pending.single().documentJson(), row.draftDocument)
                }
                assertEquals(operation == "delete", db.chat().conversation("a") == null)
                assertTrue(source.exists())
                assertTrue(a.state.value.importing)
                assertFalse(resume.isCompleted)
                assertEquals(if (operation == "remove") 2 else 0, server.requestCount)
                resume.complete(Unit)
                a.state.first { !it.importing }
                assertEquals(expected, db.chat().attachments("a"))
                assertEquals(operation == "delete", db.chat().conversation("a") == null)
                assertTrue(db.chat().messages("a").isEmpty())
                if (expected.isEmpty()) assertTrue(a.state.value.pending.isEmpty())
                else {
                    assertTrue(source.isFile)
                    assertEquals(listOf(3), a.state.value.pending.single().doc!!.selectedUnits)
                }
            }
        } finally { resume.complete(Unit) }
    }

    @Test fun toolSelectionResetsOnSwitchAndReturnAndCannotChangeWhileLoading() = runBlocking {
        assertEquals(defaultTools, waitFor { it.conversationId == "b" && !it.loading }.enabledTools)
        withContext(Dispatchers.Main) {
            vm.toggleTool("calculator")
            assertEquals(defaultTools - "calculator", vm.state.value.enabledTools)
            vm.open("a")
            assertTrue(vm.state.value.loading)
            assertEquals(defaultTools, vm.state.value.enabledTools)
            vm.toggleTool("local.units")
            assertEquals(defaultTools, vm.state.value.enabledTools)
        }
        assertEquals(defaultTools, waitFor { it.conversationId == "a" && !it.loading }.enabledTools)
        withContext(Dispatchers.Main) { vm.toggleTool("local.units") }
        assertEquals(defaultTools - "local.units", vm.state.value.enabledTools)
        open("b")
        assertEquals(defaultTools, vm.state.value.enabledTools)
    }

    @Test fun startupRestoresLastOpenedBeforeDraftAndNewChatUsesDefaults() = runBlocking {
        waitFor { it.conversationId == "b" && !it.loading }
        open("a")
        withContext(Dispatchers.Main) { vm.toggleTool("calculator") }
        assertEquals(defaultTools - "calculator", vm.state.value.enabledTools)
        db.chat().updateDraft("b", "另一段草稿", 999)
        store.clearAndJoin()
        saveChatDefaults(db, ChatDefaults("m2", "low"))
        store = ViewModelStore()
        createVm()
        val restored = waitFor { it.conversationId == "a" && !it.loading }
        assertEquals("m1", restored.model?.id)
        assertEquals("high", restored.effort)
        assertEquals(defaultTools, restored.enabledTools)
        withContext(Dispatchers.Main) {
            vm.toggleTool("calculator")
            assertEquals(defaultTools - "calculator", vm.state.value.enabledTools)
            vm.newChat("默认配置")
        }
        val fresh = waitFor { it.conversationTitle == "默认配置" && !it.loading }
        assertEquals(defaultTools, fresh.enabledTools)
        assertEquals("m2", fresh.model?.id)
        assertEquals("low", db.chat().conversation(fresh.sessionKey)?.effort)
        assertEquals("另一段草稿", db.chat().conversation("b")?.draftText)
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
        store.clearAndJoin()
        store = ViewModelStore()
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
    fun switchingKeepsOriginalReplyUntilExplicitStop() = runBlocking {
        open("a")
        // MockWebServer applies throttleBody to the request body too, so first must exceed the tool-enabled request size.
        val chunk = "data: {\"choices\":[{\"delta\":{\"content\":\"保留片段\"}}]}\n\n"
        val first = chunk + ":".padEnd(8192, ' ') + "\n\n"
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
        assertTrue(vm.state.value.sending)
        withContext(Dispatchers.Main) { vm.stop() }
        waitFor { !it.sending }
        assertEquals("stopped", db.chat().messages("a").last().status)
        open("a")
        assertEquals("A的草稿", vm.state.value.draft)
        assertEquals(2, vm.state.value.pending.size)
        assertEquals("保留片段", vm.state.value.messages.last().text)
        assertEquals("保留片段", db.chat().messages("a").last().text)
        assertFalse(vm.state.value.sending)
    }

    @Test fun stopBeforeCommitAndClearOwnerAfterCommit() = runBlocking {
        open("a")
        withContext(Dispatchers.Main) { vm.editDraft("hold") }
        db.admission.writes.withLock {
            withContext(Dispatchers.Main) { vm.send(); vm.stop() }
        }
        waitFor { !it.sending }
        assertTrue(db.chat().messages("a").isEmpty())
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
        withContext(Dispatchers.Main) { vm.send() }
        checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        store.clearAndJoin()
        assertEquals(null, db.admission.active.value)
        assertEquals(listOf("complete", "stopped"), db.chat().messages("a").map { it.status })
        assertEquals(1, server.requestCount)
    }

    @Test fun stopAtCommitBoundaryFinalizesOnceWithoutStartingNetwork() = runBlocking {
        store.clearAndJoin()
        val committed = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        withContext(Dispatchers.Main) {
            vm = ChatViewModel(db, ProviderAdapter(db, api) { "test-key" }, { "" }, pickedDir, { "" }, tools = testCapabilities().tools, afterReplyCommit = {
                committed.complete(Unit)
                release.await()
            })
            store.put("chat", vm)
        }
        open("a")
        withContext(Dispatchers.Main) { vm.editDraft("A"); vm.send() }
        try {
            withTimeout(5000) { committed.await() }
            assertEquals("streaming", db.chat().messages("a").last().status)
            withContext(Dispatchers.Main) {
                vm.stop()
                vm.editDraft("B")
                vm.editDraft("A")
                vm.send()
                assertTrue(vm.state.value.sending)
            }
        } finally { release.complete(Unit) }
        val done = waitFor { !it.sending }
        assertEquals("A", done.draft)
        assertEquals(listOf("complete", "stopped"), db.chat().messages("a").map { it.status })
        assertEquals(0, server.requestCount)
        waitFor { it.conversations.any { row -> row.id == "a" && row.draftText == "A" } }
        assertEquals("A", db.chat().conversation("a")!!.draftText)
    }

    @Test fun responseCompletesInOriginalBranchWhileBrowsingElsewhere() = runBlocking {
        open("a")
        val release = java.util.concurrent.CountDownLatch(1)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                check(release.await(5, TimeUnit.SECONDS))
                return MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"only A\"}}]}\n\ndata: [DONE]\n\n")
            }
        }
        withContext(Dispatchers.Main) { vm.editDraft("A"); vm.send() }
        checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        val replyId = checkNotNull(vm.activeRun.value).replyId
        open("b")
        withContext(Dispatchers.Main) { vm.editDraft("B"); vm.send() }
        assertTrue(vm.state.value.sending)
        release.countDown()
        val other = waitFor { !it.sending }
        assertEquals("B", other.draft)
        assertTrue(other.messages.isEmpty())
        assertTrue(db.chat().messages("b").isEmpty())
        open("a")
        assertEquals(replyId, vm.state.value.currentLeafId)
        assertEquals("only A", vm.state.value.messages.last().text)
        assertEquals("complete", db.chat().messages("a").last().status)
        assertEquals(1, server.requestCount)
    }

    @Test fun failedDeleteKeepsInputAndReopensWrites() = runBlocking {
        open("a")
        withContext(Dispatchers.Main) { vm.editDraft("before") }
        attach("a", "keep.txt")
        val file = vm.state.value.pending.single()
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_delete BEFORE DELETE ON conversations BEGIN SELECT RAISE(ABORT,'delete'); END")
        withContext(Dispatchers.Main) { vm.deleteChat("a") }
        val current = waitFor { it.notice.contains("删除对话失败") }
        assertEquals("a", current.conversationId)
        assertEquals("before", current.draft)
        assertEquals(file, current.pending.single())
        assertTrue(File(file.path).exists())
        assertEquals(file.path, db.chat().attachments("a").single().localPath)
        withContext(Dispatchers.Main) { vm.editDraft("after") }
        waitFor { it.conversations.any { chat -> chat.id == "a" && chat.draftText == "after" } }
        assertEquals("after", db.chat().conversation("a")!!.draftText)
    }

    @Test fun peerCannotRelabelOldInputOrEraseAttachments() = runBlocking {
        open("a")
        val peer = withContext(Dispatchers.Main) {
            ChatViewModel(db, ProviderAdapter(db, api) { "test-key" }, { "" }, pickedDir, { "" }, tools = testCapabilities().tools).also { store.put("peer", it); it.open("a") }
        }
        withTimeout(5000) { peer.state.first { it.conversationId == "a" && !it.loading && !it.recovering } }
        withContext(Dispatchers.Main) { peer.editDraft("latest") }
        withTimeout(5000) { while (db.chat().conversation("a")?.draftText != "latest") delay(10) }
        db.admission.writes.withLock { assertEquals("latest", db.chat().conversation("a")!!.draftText) }
        open("b")
        open("a")
        assertEquals("latest", vm.state.value.draft)
        attach("a", "peer.txt")
        withContext(Dispatchers.Main) { peer.editDraft("after attach") }
        db.admission.writes.withLock { assertEquals(1, db.chat().attachments("a").size) }
        assertEquals("after attach", vm.state.value.draft)
        withContext(Dispatchers.Main) { peer.removeAttachment(peer.state.value.pending.single().path) }
        db.admission.writes.withLock { assertTrue(db.chat().attachments("a").isEmpty()) }
        assertTrue(vm.state.value.pending.isEmpty())
        withContext(Dispatchers.Main) { vm.deleteChat("a") }
        withTimeout(5000) { peer.state.first { it.sessionKey != "a" } }
        db.admission.writes.withLock { assertEquals(null, db.chat().conversation("a")) }
    }

    @Test fun twoViewModelsShareAdmissionAndStartupFence() = runBlocking {
        open("a")
        val other = withContext(Dispatchers.Main) {
            ChatViewModel(db, ProviderAdapter(db, api) { "test-key" }, { "" }, pickedDir, { "" }, tools = testCapabilities().tools).also { store.put("other", it); it.open("b") }
        }
        withTimeout(5000) { other.state.first { !it.loading && !it.recovering && it.model != null } }
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
        withContext(Dispatchers.Main) {
            vm.editDraft("first")
            other.editDraft("second")
            db.admission.ready = false
            vm.send()
            assertEquals(null, vm.activeRun.value)
            db.admission.ready = true
            vm.send()
            assertTrue(vm.state.value.sending)
            vm.toggleTool("calculator")
            assertEquals(defaultTools, vm.state.value.enabledTools)
            other.toggleTool("calculator")
            assertEquals(defaultTools, other.state.value.enabledTools)
            other.send()
            assertEquals("a", other.activeRun.value?.session)
        }
        checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        withContext(Dispatchers.Main) { other.stop() }
        waitFor { !it.sending }
        assertEquals("stopped", db.chat().messages("a").last().status)
        assertTrue(db.chat().messages("b").isEmpty())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun missingModelOrNetworkFailureDoesNotLoseInput() = runBlocking {
        waitFor { !it.recovering }
        withContext(Dispatchers.Main) { vm.newChat(); vm.editDraft("未选模型的草稿"); vm.send() }
        assertEquals("未选模型的草稿", vm.state.value.draft)
        open("a")
        server.enqueue(MockResponse().setResponseCode(401).setBody("bad key"))
        withContext(Dispatchers.Main) { vm.editDraft("失败后还在"); vm.send() }
        waitFor { !it.sending && it.notice.contains("401") }
        assertEquals("HTTP 401", db.chat().messages("a").last().failureSummary)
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
        }
        attach("a", "old.txt")
        withContext(Dispatchers.Main) {
            vm.toggleTool("calculator")
            assertEquals(defaultTools - "calculator", vm.state.value.enabledTools)
            vm.newChat()
        }
        val fresh = vm.state.value
        assertEquals(defaultTools, fresh.enabledTools)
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
        // MockWebServer applies throttleBody to the request body too, so first must exceed the tool-enabled request size.
        val chunk = "data: {\"choices\":[{\"delta\":{\"content\":\"片段\"}}]}\n\n"
        val first = chunk + ":".padEnd(8192, ' ') + "\n\n"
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
    fun restoreReloadsVisibleBranchWithoutOverwritingDraft() = runBlocking {
        open("a")
        val peer = withContext(Dispatchers.Main) {
            ChatViewModel(db, ProviderAdapter(db, api) { "test-key" }, { "" }, pickedDir, { "" }, tools = vm.tools)
                .also { store.put("peer", it); it.open("a") }
        }
        withTimeout(5000) { peer.state.first { it.conversationId == "a" && !it.loading } }
        withContext(Dispatchers.Main) {
            vm.toggleTool("calculator")
            assertEquals(defaultTools, peer.state.value.enabledTools)
            peer.toggleTool("calculator")
            assertEquals(defaultTools - "calculator", peer.state.value.enabledTools)
            peer.toggleTool("calculator")
            assertEquals(defaultTools, peer.state.value.enabledTools)
            assertEquals(defaultTools - "calculator", vm.state.value.enabledTools)
            peer.toggleTool("local.units")
            vm.editDraft("本机草稿")
            assertEquals(defaultTools - "calculator", vm.state.value.enabledTools)
            assertEquals(defaultTools - "local.units", peer.state.value.enabledTools)
        }
        db.admission.writes.withLock { assertEquals("本机草稿", db.chat().conversation("a")!!.draftText) }
        val backup = app.chatme.data.exportKeylessBackup(db)
        val edited = backup.copy(
            conversations = backup.conversations.map { if (it.id == "a") it.copy(currentLeafId = "m") else it },
            messages = listOf(app.chatme.data.MessageEntity("m", "a", null, "user", "恢复消息", 10, true)),
        )
        vm.restoreBackup(app.chatme.data.serializeKeylessBackup(edited))
        val restored = waitFor { !it.loading && it.currentLeafId == "m" }
        assertEquals("本机草稿", restored.draft)
        val other = withTimeout(5000) { peer.state.first { !it.loading && it.currentLeafId == "m" } }
        assertEquals(defaultTools, restored.enabledTools)
        assertEquals(defaultTools, other.enabledTools)
        assertEquals(restored.messages, other.messages)
        assertEquals(restored.draft, other.draft)
        assertTrue(restored.exportSnapshot().format(BuiltInFormat.MARKDOWN).content.contains("恢复消息"))
    }

    @Test
    fun skillMergeFailureAfterCommitReloadsBothWindowsAndInvalidatesOldTicket() = runBlocking {
        open("a")
        val skillDir = File(pickedDir, "skills-${UUID.randomUUID()}")
        val manager = app.chatme.skills.SkillManager(skillDir)
        try {
            manager.start()
            val source = "---\nname: weekly-brief\ndescription: Summarize weekly updates\n---\nKeep it concise."
            manager.save(app.chatme.core.SkillFormat.parse(source))
            val before = manager.state.value
            val catalog = File(skillDir, "catalog")
            val original = catalog.readBytes()
            val peer = withContext(Dispatchers.Main) {
                ChatViewModel(db, ProviderAdapter(db, api) { "test-key" }, { "" }, pickedDir, { "" }, tools = testCapabilities().tools, skillManager = manager)
                    .also { store.put("peer", it); it.open("a") }
            }
            withTimeout(5000) { peer.state.first { it.conversationId == "a" && !it.loading } }
            val backup = app.chatme.data.exportKeylessBackup(db)
            val edited = backup.copy(
                conversations = backup.conversations.map { if (it.id == "a") it.copy(currentLeafId = "m") else it },
                messages = listOf(app.chatme.data.MessageEntity("m", "a", null, "user", "恢复消息", 10, true)),
                userSkills = listOf(app.chatme.data.BackupSkill("daily-brief", true, source.replace("weekly-brief", "daily-brief"))),
            )
            val epoch = db.admission.ticket()
            val keyEpoch = db.admission.keyEpoch
            // Block the atomic catalog replacement without relying on filesystem permissions.
            val saved = File(skillDir, "original")
            check(catalog.renameTo(saved) && catalog.mkdir())
            val summary = peer.restoreBackup(app.chatme.data.serializeKeylessBackup(edited))
            assertTrue(summary.skillMergeFailed)
            assertEquals(epoch + 1, peer.backup.retryEpoch.first())
            assertEquals("m", db.chat().conversation("a")!!.currentLeafId)
            assertEquals(before, manager.state.value)
            check(catalog.isDirectory && catalog.delete() && saved.renameTo(catalog))
            assertArrayEquals(original, catalog.readBytes())
            val reopened = app.chatme.skills.SkillManager(skillDir)
            reopened.start()
            assertEquals(before.entries, reopened.state.value.entries)
            assertEquals(epoch + 1, db.admission.ticket())
            assertEquals(keyEpoch + 1, db.admission.keyEpoch)
            db.admission.dispatch(epoch) { fail("旧票仍可派发操作") }
            assertTrue(runCatching { db.admission.write(epoch) { Unit } }.exceptionOrNull() is IllegalStateException)
            for (window in listOf(vm, peer)) {
                val state = withTimeout(5000) {
                    window.state.first { it.restoreEpoch == epoch + 1 && !it.loading && !it.recovering }
                }
                assertEquals("a", state.conversationId)
                assertEquals("m", state.currentLeafId)
                assertEquals("恢复消息", state.messages.single().text)
            }
            val newer = app.chatme.core.SkillFormat.create("daily-brief", "新版本", "其他窗口的编辑")
            manager.save(newer)
            assertTrue(runCatching { peer.backup.retrySkills(epoch + 1) }.exceptionOrNull() is IllegalStateException)
            assertEquals(newer, manager.state.value.entries.last().skill)
            manager.delete(manager.state.value.entries.last())
            peer.backup.retrySkills(epoch + 1)
            assertNull(peer.backup.retryEpoch.first())
            assertEquals(listOf("weekly-brief", "daily-brief"), manager.state.value.entries.map { it.skill.name })
            assertEquals(epoch + 1, db.admission.ticket())
        } finally {
            skillDir.deleteRecursively()
        }
    }

    @Test
    fun restoreCoordinatesSkillMergeWithConflictChoice() = runBlocking {
        val skillDir = File(pickedDir, "skills-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val manager = app.chatme.skills.SkillManager(skillDir)
        try {
            store.clearAndJoin()
            store = ViewModelStore()
            val backupVm = withContext(Dispatchers.Main) {
                ChatViewModel(db, ProviderAdapter(db, api) { "test-key" }, { "" }, pickedDir, { "" }, tools = testCapabilities().tools, skillManager = manager)
            }
            store.put("chat", backupVm)
            vm = backupVm
            open("a")
            val source = "---\nname: weekly-brief\ndescription: Summarize weekly updates\n---\nKeep it concise."
            val backup = app.chatme.data.exportKeylessBackup(db)
            val withSkill = backup.copy(userSkills = listOf(app.chatme.data.BackupSkill("weekly-brief", enabled = true, source = source)))
            val raw = app.chatme.data.serializeKeylessBackup(withSkill)
            assertEquals(1, backupVm.restoreBackup(raw).userSkills)
            assertTrue(manager.state.value.entries.single().enabled)
            waitFor { !it.loading }
            val changed = backup.copy(userSkills = listOf(app.chatme.data.BackupSkill(
                "weekly-brief", enabled = true, source = source.replace("Keep it concise.", "Use bullet points."),
            )))
            val rawChanged = app.chatme.data.serializeKeylessBackup(changed)
            fun localSkills() = manager.state.value.entries.map {
                app.chatme.data.BackupSkill(it.skill.name, it.enabled, it.skill.source)
            }
            val keepLocal = app.chatme.data.previewRestore(db, rawChanged, localSkills())
            assertTrue(keepLocal.differences.isNotEmpty())
            assertEquals(0, backupVm.restoreBackup(keepLocal, app.chatme.data.ConflictChoice.LOCAL).userSkills)
            assertTrue(manager.state.value.entries.single().skill.body.contains("Keep it concise."))
            waitFor { !it.loading && !it.recovering }
            val overwrite = app.chatme.data.previewRestore(db, rawChanged, localSkills())
            assertEquals(1, backupVm.restoreBackup(overwrite, app.chatme.data.ConflictChoice.BACKUP).userSkills)
            assertTrue(manager.state.value.entries.single().skill.body.contains("Use bullet points."))
        } finally {
            skillDir.deleteRecursively()
        }
    }

    @Test
    fun droppedStreamCanRetryWithoutDuplicatingQuestion() = runBlocking {
        open("a")
        val chunk = "data: {\"choices\":[{\"delta\":{\"content\":\"第一段\"}}]}\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody(chunk + ":".padEnd(4096) + "\n\ndata: [DONE]\n\n")
            .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        withContext(Dispatchers.Main) { vm.editDraft("断线测试"); vm.send() }
        waitFor { !it.sending && it.messages.lastOrNull()?.status == "failed" }
        assertEquals("断线测试", vm.state.value.draft)
        assertEquals("failed", db.chat().messages("a").last().status)
        server.takeRequest(5, TimeUnit.SECONDS)!!
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody(chunk + "data: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.send() }
        waitFor { !it.sending && it.messages.lastOrNull()?.status == "complete" }
        val turns = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).getJSONArray("messages")
        assertEquals(1, (0 until turns.length()).count { turns.getJSONObject(it).optString("content") == "断线测试" })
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
        store.clearAndJoin()
        store = ViewModelStore()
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

    @Test fun finalWriteFailureIsVisibleAndDoesNotPretendToComplete() = runBlocking {
        open("a")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_final BEFORE UPDATE OF status ON messages BEGIN SELECT RAISE(ABORT,'final'); END")
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"result\"}}]}\n\ndata: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.editDraft("test"); vm.send() }
        val result = waitFor { !it.sending && it.notice.contains("未保存") }.messages.last()
        assertEquals("unsaved", result.status)
        assertTrue(runCatching { db.admission.restore { Unit } }.isFailure)
        assertEquals("result", result.text)
        assertEquals("streaming", db.chat().messages("a").last().status)
        open("b")
        open("a")
        assertEquals(result, vm.state.value.messages.last())
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_final")
        db.admission.writes.withLock {
            withContext(Dispatchers.Main) {
                val row = checkNotNull(vm.unsaved.value)
                vm.retrySave(row)
                vm.retrySave(row)
            }
        }
        db.admission.writes.withLock { Unit }
        withContext(Dispatchers.Main) { assertEquals("回复已保存", vm.state.value.notice) }
        waitFor { it.notice == "回复已保存" }
        assertEquals(result.copy(status = "complete"), db.chat().messages("a").last())
        assertEquals(1, server.requestCount)
    }

    @Test fun checkpointFailureTerminatesAndLateWritesCannotResurrect() = runBlocking {
        open("a")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_checkpoint BEFORE UPDATE OF text ON messages WHEN NEW.status='streaming' BEGIN SELECT RAISE(ABORT,'checkpoint'); END")
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
        withContext(Dispatchers.Main) { vm.editDraft("test"); vm.send() }
        val reply = waitFor { !it.sending && it.messages.lastOrNull()?.status == "failed" }.messages.last()
        suspend fun finishAgain() = db.chat().finish("a", reply.id, "late", "", "[]", "complete", null, null, null)
        assertEquals(0, finishAgain())
        assertEquals(0, db.chat().checkpoint("a", reply.id, "late"))
        db.chat().deleteMessages("a")
        assertEquals(0, finishAgain())
        assertTrue(db.chat().messages("a").isEmpty())
    }

    @Test fun checkpointPersistsBeforeStreamCompletes() = runBlocking {
        open("a")
        val peer = withContext(Dispatchers.Main) {
            ChatViewModel(db, ProviderAdapter(db, api) { "test-key" }, { "" }, pickedDir, { "" }, tools = testCapabilities().tools).also { store.put("peer", it); it.open("a") }
        }
        withTimeout(5000) { peer.state.first { it.conversationId == "a" && !it.loading } }
        // MockWebServer applies throttleBody to the request body too, so first must exceed the tool-enabled request size.
        val chunk = "data: {\"choices\":[{\"delta\":{\"content\":\"检查点\"}}]}\n\n"
        val first = chunk + ":".padEnd(8192, ' ') + "\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(first + chunk).throttleBody(first.toByteArray().size.toLong(), 3, TimeUnit.SECONDS))
        withContext(Dispatchers.Main) { vm.editDraft("慢回复"); vm.send() }
        waitFor { it.messages.lastOrNull()?.text == "检查点" }
        withTimeout(5000) { peer.state.first { it.messages.lastOrNull()?.text == "检查点" && it.draft.isEmpty() } }
        open("b")
        open("a")
        assertEquals("检查点", vm.state.value.messages.last().text)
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
        store.clearAndJoin()
        store = ViewModelStore()
        createVm()
        waitFor { it.conversationId == id && !it.loading }
        assertEquals("新会话的未发草稿", vm.state.value.draft)
        assertEquals("m2", vm.state.value.model!!.id)
    }

    @Test fun failedFirstDraftCannotBeDiscardedByNavigation() = runBlocking {
        open("a")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_first BEFORE INSERT ON conversations BEGIN SELECT RAISE(ABORT, 'disk full simulation'); END")
        withContext(Dispatchers.Main) { vm.newChat(); vm.editDraft("未建行") }
        val id = waitFor { it.notice.contains("草稿保存失败") }.sessionKey
        withContext(Dispatchers.Main) { vm.open("a"); vm.newChat() }
        assertEquals(id, vm.state.value.sessionKey)
        assertEquals("未建行", vm.state.value.draft)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_first")
        withContext(Dispatchers.Main) { vm.editDraft("保存成功") }
        withTimeout(5000) { while (db.chat().conversation(id)?.draftText != "保存成功") delay(10) }
        db.admission.writes.withLock { assertEquals("保存成功", db.chat().conversation(id)!!.draftText) }
        open("a")
    }

    @Test fun draftFailureDoesNotEraseInput() = runBlocking {
        open("a")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_draft BEFORE UPDATE ON conversations BEGIN SELECT RAISE(ABORT, 'disk full simulation'); END")
        withContext(Dispatchers.Main) { vm.editDraft("磁盘失败仍保留") }
        waitFor { it.notice.contains("草稿保存失败") }
        assertEquals("磁盘失败仍保留", vm.state.value.draft)
        assertEquals("", db.chat().conversation("a")!!.draftText)
        store.clearAndJoin()
        store = ViewModelStore()
        createVm()
        open("a")
        assertEquals("磁盘失败仍保留", vm.state.value.draft)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_draft")
        val raw = app.chatme.data.serializeKeylessBackup(app.chatme.data.exportKeylessBackup(db))
        assertTrue(runCatching { vm.restoreBackup(raw) }.exceptionOrNull()?.message?.contains("草稿") == true)
        assertEquals("磁盘失败仍保留", vm.state.value.draft)
        withContext(Dispatchers.Main) { vm.editDraft("重试保存") }
        withTimeout(5000) { while (db.chat().conversation("a")?.draftText != "重试保存") delay(10) }
        db.admission.writes.withLock { assertEquals("重试保存", db.chat().conversation("a")!!.draftText) }
        vm.restoreBackup(raw)
        assertEquals("重试保存", db.chat().conversation("a")!!.draftText)
    }

    @Test fun firstSendReusesPersistedDraftConversation() = runBlocking {
        open("a")
        withContext(Dispatchers.Main) { vm.newChat(); vm.editDraft("首") }
        val id = vm.state.value.sessionKey
        withTimeout(5000) { while (db.chat().conversation(id)?.draftText != "首") delay(10) }
        withContext(Dispatchers.Main) { vm.editDraft("首次发送。第二句不会进入标题。") }
        withTimeout(5000) { while (db.chat().conversation(id)?.draftText != "首次发送。第二句不会进入标题。") delay(10) }
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_reinsert BEFORE INSERT ON conversations WHEN NEW.id='$id' BEGIN SELECT RAISE(ABORT, 'must reuse draft'); END")
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.send() }
        waitFor { !it.sending }
        assertEquals(1, server.requestCount)
        assertEquals(2, db.chat().messages(id).size)
        assertEquals("", db.chat().conversation(id)!!.draftText)
        assertEquals("首次发送。", db.chat().conversation(id)!!.title)
        assertEquals("模型一", db.chat().messages(id).last().actualModelId)
        assertTrue(vm.state.value.notice.isEmpty())
    }

    @Test fun sendConsumesSupersededDiskTextAfterFailedEdit(): Unit = runBlocking {
        open("a")
        withContext(Dispatchers.Main) { vm.editDraft("obsolete") }
        withTimeout(5000) { while (db.chat().conversation("a")?.draftText != "obsolete") delay(10) }
        db.admission.writes.withLock { assertEquals("obsolete", db.chat().conversation("a")!!.draftText) }
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_edit BEFORE UPDATE OF draftText ON conversations WHEN NEW.draftText = 'latest' BEGIN SELECT RAISE(ABORT, 'full'); END")
        withContext(Dispatchers.Main) { vm.editDraft("latest") }
        waitFor { it.notice.contains("草稿保存失败") }
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\ndata: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.send() }
        waitFor { !it.sending && it.messages.lastOrNull()?.text == "ok" }
        assertEquals("latest", db.chat().messages("a").first().text)
        assertEquals("", db.chat().conversation("a")!!.draftText)
        assertFalse(db.admission.draftPending("a"))
    }

    @Test fun failedSendAndFailedRefillKeepFileAfterOwnerAndMessageGone(): Unit = runBlocking {
        open("a")
        attach("a", "retry.txt")
        val file = vm.state.value.pending.single()
        withContext(Dispatchers.Main) { vm.editDraft("retry") }
        withTimeout(5000) { while (db.chat().conversation("a")?.draftText != "retry") delay(10) }
        db.admission.writes.withLock { assertEquals("retry", db.chat().conversation("a")!!.draftText) }
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_refill BEFORE INSERT ON attachments WHEN NEW.messageId IS NULL BEGIN SELECT RAISE(ABORT, 'full'); END")
        server.enqueue(MockResponse().setResponseCode(401))
        withContext(Dispatchers.Main) { vm.send() }
        waitFor { !it.sending && it.notice.contains("草稿保存失败") }
        val user = vm.state.value.messages.first().id
        withContext(Dispatchers.Main) { vm.deleteMessage(user) }
        waitFor { it.messages.isEmpty() }
        assertTrue(db.chat().attachments("a").isEmpty())
        assertTrue(File(file.path).exists())
        store.clearAndJoin()
        store = ViewModelStore()
        createVm()
        open("a")
        assertEquals("retry", vm.state.value.draft)
        assertEquals(file.path, vm.state.value.pending.single().path)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_refill")
        withContext(Dispatchers.Main) { vm.editDraft("retry again") }
        withTimeout(5000) { while (db.chat().conversation("a")?.draftText != "retry again") delay(10) }
        db.admission.writes.withLock {
            assertEquals("retry again", db.chat().conversation("a")!!.draftText)
            assertEquals(file.path, db.chat().attachments("a").single().localPath)
            assertFalse(db.admission.draftPending("a"))
        }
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
        store.clearAndJoin()
        store = ViewModelStore()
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

    @Test fun pickModelResetsIncompatibleEffortToTargetDefault() = runBlocking {
        val defaultOnly = model1.copy(id = "m3", remoteId = "model-default", displayName = "仅默认档", efforts = "")
        db.models().upsert(listOf(defaultOnly))
        open("a")
        assertEquals("high", vm.state.value.effort)
        withContext(Dispatchers.Main) { vm.pickModel("p", "m3") }
        waitFor { it.model?.id == "m3" }
        assertEquals("default", vm.state.value.effort)
        assertEquals("", vm.state.value.notice)
        assertEquals("default", db.chat().conversation("a")!!.effort)
    }

    @Test fun renameConversationPersistsAcrossReloadAndWorksOnPersistedDraft() = runBlocking {
        open("a")
        withContext(Dispatchers.Main) { vm.renameConversation("a", "  项目复盘  ") }
        waitFor { it.conversationTitle == "项目复盘" }
        assertEquals("项目复盘", db.chat().conversation("a")!!.title)
        open("b")
        open("a")
        assertEquals("项目复盘", vm.state.value.conversationTitle)

        // Rename on a brand-new conversation that already wrote a draft row
        withContext(Dispatchers.Main) { vm.newChat(); vm.editDraft("草稿内容") }
        val draftId = vm.state.value.sessionKey
        withTimeout(5000) { while (db.chat().conversation(draftId)?.draftText != "草稿内容") delay(10) }
        withContext(Dispatchers.Main) { vm.renameConversation(null, "草稿自定义标题") }
        waitFor { it.conversationTitle == "草稿自定义标题" }
        withTimeout(5000) { while (db.chat().conversation(draftId)?.title != "草稿自定义标题") delay(10) }
        assertEquals("草稿自定义标题", db.chat().conversation(draftId)!!.title)
    }

    @Test fun systemPromptPrioritySendsConversationOverGlobalOverDefault() = runBlocking {
        open("a")
        // 1. Default prompt when neither global nor conversation prompt is set
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.editDraft("一"); vm.send() }
        waitFor { !it.sending && it.messages.size == 2 }
        val req1 = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
        assertEquals(app.chatme.data.DEFAULT_SYSTEM_TEXT.replace(app.chatme.data.MODEL_NAME_TOKEN, "模型一"), req1.getJSONArray("messages").getJSONObject(0).getString("content"))

        // 2. Global prompt applies when conversation prompt is empty
        saveGlobalSystemPrompt(db, "全局助手指令")
        waitFor { it.globalSystemPrompt == "全局助手指令" }
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.editDraft("二"); vm.send() }
        waitFor { !it.sending && it.messages.size == 4 }
        val req2 = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
        assertEquals("全局助手指令", req2.getJSONArray("messages").getJSONObject(0).getString("content"))

        // 3. Per-conversation prompt overrides global prompt and survives reopen
        withContext(Dispatchers.Main) { vm.updateSystemPrompt("仅限本对话的专业指令") }
        waitFor { it.systemPrompt == "仅限本对话的专业指令" }
        open("b")
        open("a")
        assertEquals("仅限本对话的专业指令", vm.state.value.systemPrompt)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.editDraft("三"); vm.send() }
        waitFor { !it.sending && it.messages.size == 6 }
        val req3 = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
        assertEquals("仅限本对话的专业指令", req3.getJSONArray("messages").getJSONObject(0).getString("content"))
    }

    @Test fun customRouteModeCyclesCasesAcrossProvidersAndRoutesRequests() = runBlocking {
        // Set up 4 distinct providers pointing to different path prefixes on the same MockWebServer
        val pDeepseek = ProviderEntity("p-ds", "deepseek", server.url("/ds/v1").toString(), "openai", 1, 1)
        val pGpt = ProviderEntity("p-gpt", "gpt", server.url("/gpt/v1").toString(), "openai", 2, 2)
        val pGemini = ProviderEntity("p-gem", "gemini", server.url("/gem/v1").toString(), "openai", 3, 3)
        val pThird = ProviderEntity("p-3rd", "第三方供应商", server.url("/third/v1").toString(), "openai", 4, 4)
        db.providers().upsert(pDeepseek)
        db.providers().upsert(pGpt)
        db.providers().upsert(pGemini)
        db.providers().upsert(pThird)

        val mDs = ModelEntity("m-ds", "p-ds", "deepseek-flash", "deepseek flash", "NO", "manual", null, null, "low,high", false, 1, manual = true)
        val mGpt = ModelEntity("m-gpt", "p-gpt", "gpt6.1sol", "gpt6.1sol", "YES", "manual", null, null, "low,high", false, 1, manual = true)
        val mGem = ModelEntity("m-gem", "p-gem", "gemini-4-neon", "gemini-4-neon", "YES", "manual", null, null, "low,max", false, 1, manual = true)
        val mThird = ModelEntity("m-3rd", "p-3rd", "gemini-4-carbon", "gemini-4-carbon", "YES", "manual", null, null, "", false, 1, manual = true)
        db.models().upsert(listOf(mDs, mGpt, mGem, mThird))

        val (mode, cases) = saveRouteMode(
            db,
            null,
            RouteModeInput.parse(
                "实验",
                listOf(
                    RouteCaseInput(null, "low", "p-ds", "m-ds", "high"),
                    RouteCaseInput(null, "medium", "p-gpt", "m-gpt", "high"),
                    RouteCaseInput(null, "high", "p-gem", "m-gem", "max"),
                    RouteCaseInput(null, "max", "p-3rd", "m-3rd", "default"),
                ),
            ),
        )

        open("a")
        withContext(Dispatchers.Main) { vm.pickRouteMode(mode.id) }
        waitFor { it.routeModeId == mode.id && it.routeCaseId == cases[0].id }
        assertEquals("low", vm.state.value.activeGearLabel)
        assertEquals("deepseek", vm.state.value.providerName)
        assertEquals("m-ds", vm.state.value.model!!.id)
        assertEquals("high", vm.state.value.effort)

        // Send under "low" -> hits /ds/v1 with deepseek-flash + high
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.editDraft("问1"); vm.send() }
        waitFor { !it.sending && it.messages.size == 2 }
        val r1 = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertTrue(r1.path!!.startsWith("/ds/v1"))
        val p1 = JSONObject(r1.body.readUtf8())
        assertEquals("deepseek-flash", p1.getString("model"))
        assertEquals("high", p1.getString("reasoning_effort"))

        // Cycle twice: low -> medium -> high (gemini-4-neon, max)
        withContext(Dispatchers.Main) { vm.cycleEffort() }
        waitFor { it.routeCaseId == cases[1].id }
        assertEquals("medium", vm.state.value.activeGearLabel)
        assertEquals("m-gpt", vm.state.value.model!!.id)

        withContext(Dispatchers.Main) { vm.cycleEffort() }
        waitFor { it.routeCaseId == cases[2].id }
        assertEquals("high", vm.state.value.activeGearLabel)
        assertEquals("m-gem", vm.state.value.model!!.id)
        assertEquals("max", vm.state.value.effort)

        // Reopen conversation in fresh ViewModel -> restores mode and "high" case
        store.clearAndJoin()
        store = ViewModelStore()
        createVm()
        open("a")
        assertEquals(mode.id, vm.state.value.routeModeId)
        assertEquals(cases[2].id, vm.state.value.routeCaseId)
        assertEquals("high", vm.state.value.activeGearLabel)
        assertEquals("m-gem", vm.state.value.model!!.id)

        // Cycle to "max" (第三方供应商 / gemini-4-carbon / default) and send
        withContext(Dispatchers.Main) { vm.cycleEffort() }
        waitFor { it.routeCaseId == cases[3].id }
        assertEquals("max", vm.state.value.activeGearLabel)
        assertEquals("第三方供应商", vm.state.value.providerName)
        assertEquals("default", vm.state.value.effort)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.editDraft("问2"); vm.send() }
        waitFor { !it.sending && it.messages.size == 4 }
        val r2 = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertTrue(r2.path!!.startsWith("/third/v1"))
        val p2 = JSONObject(r2.body.readUtf8())
        assertEquals("gemini-4-carbon", p2.getString("model"))
        assertFalse(p2.has("reasoning_effort"))

        // Switching back to a regular model clears routeModeId
        withContext(Dispatchers.Main) { vm.pickModel("p", "m1") }
        waitFor { it.routeModeId == null && it.model?.id == "m1" }
        assertNull(db.chat().conversation("a")!!.routeModeId)
        assertNull(db.chat().conversation("a")!!.routeCaseId)
    }

    @Test fun deletedRouteModeBlocksSendWithoutSilentFallback() = runBlocking {
        val (mode, _) = saveRouteMode(
            db,
            null,
            RouteModeInput.parse("临时模式", listOf(RouteCaseInput(null, "fast", "p", "m1", "low"))),
        )
        open("a")
        withContext(Dispatchers.Main) { vm.pickRouteMode(mode.id) }
        waitFor { it.routeModeId == mode.id }
        deleteRouteMode(db, mode.id)
        waitFor { it.notice.contains("自定义模式已删除") }
        withContext(Dispatchers.Main) { vm.editDraft("不应静默发送"); vm.send() }
        assertEquals("不应静默发送", vm.state.value.draft)
        assertEquals(0, server.requestCount)
        assertEquals(mode.id, db.chat().conversation("a")!!.routeModeId)
    }

    @Test fun switchingSessionsWhileSendingKeepsRunOwnershipAndIsolatesDrafts() = runBlocking {
        open("a")
        val release = java.util.concurrent.CountDownLatch(1)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                check(release.await(5, TimeUnit.SECONDS))
                return MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"done-A\"}}]}\n\ndata: [DONE]\n\n")
            }
        }
        withContext(Dispatchers.Main) { vm.editDraft("问题A"); vm.send() }
        checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        val run = checkNotNull(vm.activeRun.value)
        assertEquals("a", run.session)

        // Switch to session b while session a is actively streaming
        open("b")
        assertEquals("b", vm.state.value.sessionKey)
        assertEquals("a", vm.activeRun.value?.session)
        withContext(Dispatchers.Main) { vm.editDraft("草稿B") }
        withTimeout(5000) { while (db.chat().conversation("b")?.draftText != "草稿B") delay(10) }
        db.admission.writes.withLock {
            assertEquals("草稿B", db.chat().conversation("b")!!.draftText)
            assertEquals("", db.chat().conversation("a")!!.draftText)
        }

        release.countDown()
        waitFor { !it.sending }
        assertEquals("草稿B", vm.state.value.draft)
        assertTrue(db.chat().messages("b").isEmpty())
        open("a")
        assertEquals("done-A", vm.state.value.messages.last().text)
        assertEquals("complete", vm.state.value.messages.last().status)
        assertEquals(1, server.requestCount)
    }

    @Test fun steerIsolatesDraftRejectsCrossSessionAndRefillsOnStop(): Unit = runBlocking {
        open("a")
        val release = java.util.concurrent.CountDownLatch(1)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                check(release.await(5, TimeUnit.SECONDS))
                return MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"done\"}}]}\n\ndata: [DONE]\n\n")
            }
        }
        withContext(Dispatchers.Main) { vm.editDraft("问题A"); vm.send() }
        checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))

        // Steer input stays isolated from ConversationEntity.draftText
        withContext(Dispatchers.Main) { vm.editSteerInput("临时插话草稿") }
        assertEquals("临时插话草稿", vm.state.value.steerInput)
        assertEquals("", vm.state.value.draft)
        assertEquals("", db.chat().conversation("a")!!.draftText)

        // Switching to session b rejects steering
        open("b")
        assertNull(vm.state.value.loopStatus)
        val crossAccepted = withContext(Dispatchers.Main) { vm.steer("跨会话误发") }
        assertFalse(crossAccepted)

        // Back in session a: enqueue steer, then stop -> unconsumed steer refills draft of session a
        open("a")
        assertNotNull(vm.state.value.loopStatus)
        val accepted = withContext(Dispatchers.Main) { vm.steer("停机后应回填的补充") }
        assertTrue(accepted)
        assertEquals(1, vm.state.value.loopStatus?.queuedSteers)

        withContext(Dispatchers.Main) { vm.stop() }
        release.countDown()
        waitFor { !it.sending }
        assertTrue(vm.state.value.draft.contains("停机后应回填的补充"))
        waitFor { it.conversations.any { row -> row.id == "a" && row.draftText.contains("停机后应回填的补充") } }
    }
}
