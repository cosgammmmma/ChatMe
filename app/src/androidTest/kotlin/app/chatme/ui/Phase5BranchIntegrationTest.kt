package app.chatme.ui

import android.graphics.Bitmap
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.chatme.data.ProviderInput
import app.chatme.data.saveConfiguredModel
import app.chatme.secure.Keys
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
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class Phase5BranchIntegrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDb
    private lateinit var server: MockWebServer
    private lateinit var api: Api
    private lateinit var vm: ChatViewModel
    private var store = ViewModelStore()
    private lateinit var pickedDir: File
    private val visionModel = ModelEntity("m1", "p", "vision-model", "多模态模型", "YES", "manual", null, null, "default", false, 1)
    private val textOnlyModel = ModelEntity("m2", "p", "text-model", "纯文字模型", "NO", "manual", null, null, "default", false, 1)

    @Before
    fun setup(): Unit = runBlocking {
        pickedDir = File(context.cacheDir, "phase5-picked-${UUID.randomUUID()}").apply { check(mkdirs()) }
        db = Room.inMemoryDatabaseBuilder(context, AppDb::class.java).addCallback(AppDb.DEFAULT_PROMPTS).build()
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
        db.models().upsert(listOf(visionModel, textOnlyModel))
        db.chat().upsertConversation(ConversationEntity("c1", "分支测试", "p", "m1", 1, 1, "default"))
        createVm()
    }

    private suspend fun createVm(keyFor: (String) -> String? = { "test-key" }) = withContext(Dispatchers.Main) {
        vm = ChatViewModel(db, api, keyFor, { "" }, pickedDir, { "" })
        store.put("chat", vm)
    }

    @After
    fun cleanup(): Unit = runBlocking {
        withContext(Dispatchers.Main) { store.clear() }
        server.shutdown()
        db.close()
        pickedDir.listFiles().orEmpty().forEach { check(it.delete()) }
        check(pickedDir.delete())
    }

    private suspend fun waitFor(predicate: (ChatState) -> Boolean): ChatState =
        withTimeout(5000) { vm.state.first(predicate) }

    private fun sse(content: String) = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"$content\"}}]}\n\ndata: [DONE]\n\n")

    @Test
    fun routedEditsAndRetriesUseTheSelectedModelEffortAndPrompt(): Unit = runBlocking {
        val route = app.chatme.data.ModelTier("deep", "深入", textOnlyModel.remoteId)
        val profile = visionModel.copy(id = "profile", isProfile = true, tiers = listOf(route), defaultTierId = route.id)
        db.models().upsert(listOf(profile, textOnlyModel.copy(efforts = "low,high")))
        db.prompts().edit(app.chatme.data.SYSTEM_PROMPT_ID, "角色", "使用{模型显示名称}")
        withContext(Dispatchers.Main) { vm.open("c1") }
        waitFor { it.conversationId == "c1" && !it.loading }
        withContext(Dispatchers.Main) { vm.pickModel("p", profile.id) }
        waitFor { it.tierId == route.id && !it.loading }
        withContext(Dispatchers.Main) { vm.pickEffort("high") }
        waitFor { it.effort == "high" && !it.loading }

        suspend fun verify(reply: String, action: () -> Unit) {
            server.enqueue(sse(reply))
            withContext(Dispatchers.Main) { action() }
            val state = waitFor { !it.sending && it.messages.lastOrNull()?.text == reply }
            val body = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
            assertEquals(textOnlyModel.remoteId, body.getString("model"))
            assertEquals("high", body.getString("reasoning_effort"))
            assertEquals("使用纯文字模型", body.getJSONArray("messages").getJSONObject(0).getString("content"))
            assertEquals(textOnlyModel.remoteId, state.messages.last().actualModelId)
        }
        verify("原回复") { vm.editDraft("原问题"); vm.send() }
        verify("编辑回复") { vm.editMessage(vm.state.value.messages.first().id, "新问题") }
        verify("重试回复") { vm.regenerate(vm.state.value.messages.last().id) }
        assertEquals(listOf("新问题", "重试回复"), vm.currentBranchExport("c1").messages.map { it.text })
    }

    @Test
    fun imageOverrideUsesOnlyImagesIncludedInEachRequest(): Unit = runBlocking {
        val tier = app.chatme.data.ModelTier("pro", "高", textOnlyModel.remoteId)
        val profile = textOnlyModel.copy(id = "profile", tiers = listOf(tier), defaultTierId = tier.id,
            visionModelId = visionModel.remoteId)
        db.models().upsert(listOf(textOnlyModel.copy(efforts = "high")))
        app.chatme.data.saveModelProfile(db, profile, editing = false)
        withContext(Dispatchers.Main) { vm.open("c1") }
        waitFor { it.conversationId == "c1" && !it.loading }
        withContext(Dispatchers.Main) { vm.pickModel("p", profile.id) }
        waitFor { it.tierId == tier.id && !it.loading }
        withContext(Dispatchers.Main) { vm.pickEffort("high") }
        waitFor { it.effort == "high" && !it.loading }

        suspend fun verify(reply: String, images: Boolean, action: () -> Unit) {
            server.enqueue(sse(reply))
            withContext(Dispatchers.Main) { action() }
            val state = waitFor { !it.sending && it.messages.lastOrNull()?.text == reply }
            val body = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
            val expected = if (images) visionModel.remoteId else textOnlyModel.remoteId
            assertEquals(expected, body.getString("model"))
            assertEquals(expected, state.messages.last().actualModelId)
            assertEquals(images, body.getJSONArray("messages").toString().contains("image_url"))
            if (images) assertFalse(body.has("reasoning_effort")) else assertEquals("high", body.getString("reasoning_effort"))
            assertEquals(tier.id, state.tierId)
        }
        verify("文本回答", false) { vm.editDraft("纯文字"); vm.send() }
        val originalReply = vm.state.value.messages.last().id
        val file = createImageFile("vision")
        withContext(Dispatchers.Main) { vm.attach("c1", PendingFile("图.png", "image/png", file.path)) }
        val pending = waitFor { it.pending.isNotEmpty() && !it.importing }
        assertEquals(visionModel.remoteId, pending.targetModel?.remoteId)
        assertEquals("default", pending.displayedEffort)
        verify("图片回答", true) { vm.send() }
        val imageQuestion = vm.state.value.messages.last { it.role == "user" }.id
        verify("历史图片回答", true) { vm.editDraft("上一张图里有什么"); vm.send() }
        verify("编辑图片回答", true) { vm.editMessage(imageQuestion, "仔细看看") }
        verify("重新识图", true) { vm.regenerate(vm.state.value.messages.last().id) }
        verify("重新回答纯文字", false) { vm.regenerate(originalReply) }
        assertEquals("high", vm.state.value.displayedEffort)
    }

    @Test
    fun editingSharedConnectionKeepsActiveAndReopenedChatsOnTheirOwnKeys(): Unit = runBlocking {
        val keys = Keys(context)
        val source = db.providers().get("p")!!
        val a = visionModel.copy(id = "a", isProfile = true, visionModelId = visionModel.remoteId)
        val b = textOnlyModel.copy(id = "b", isProfile = true)
        db.models().upsert(listOf(a, b))
        db.chat().upsertConversation(ConversationEntity("a-chat", "A", source.id, a.id, 1, 1))
        db.chat().upsertConversation(ConversationEntity("b-chat", "B", source.id, b.id, 1, 1))
        keys.put(source.id, "key-b")
        var newConnection: String? = null
        try {
            withContext(Dispatchers.Main) { store.clear(); store = ViewModelStore() }
            createVm(keys::get)
            withContext(Dispatchers.Main) { vm.open("a-chat") }
            waitFor { it.model?.id == a.id && !it.loading && !it.recovering }
            val saved = saveConfiguredModel(db, keys, source, a.id, ProviderInput.parse(source.name, source.baseUrl, "key-a"), null) {
                a.copy(providerId = it)
            }
            newConnection = saved.id
            assertNotEquals(source.id, saved.id)
            val active = waitFor { it.model?.id == a.id && it.providerId == saved.id }
            assertEquals(visionModel.remoteId, active.targetFor(true)?.remoteId)
            assertEquals(saved.id, db.chat().conversation("a-chat")!!.providerId)
            assertEquals(source.id, db.chat().conversation("b-chat")!!.providerId)
            suspend fun sendAndCheck(reply: String, key: String) {
                server.enqueue(sse(reply))
                withContext(Dispatchers.Main) { vm.editDraft("hello"); vm.send() }
                waitFor { !it.sending && it.messages.lastOrNull()?.text == reply }
                assertEquals("Bearer $key", server.takeRequest(5, TimeUnit.SECONDS)!!.getHeader("Authorization"))
            }
            sendAndCheck("first", "key-a")
            withContext(Dispatchers.Main) { vm.open("b-chat") }
            waitFor { it.model?.id == b.id && !it.loading }
            sendAndCheck("second", "key-b")
            withContext(Dispatchers.Main) { vm.open("a-chat") }
            waitFor { it.model?.id == a.id && !it.loading }
            sendAndCheck("third", "key-a")
        } finally {
            newConnection?.let(keys::delete)
            keys.delete(source.id)
        }
    }

    private fun createImageFile(name: String): File {
        val file = File(pickedDir, "$name-${UUID.randomUUID()}.png")
        val bmp = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { check(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bmp.recycle()
        }
        return file
    }

    @Test
    fun twoRepliesToSameQuestionNeverLeakIntoEachOtherRequests(): Unit = runBlocking {
        withContext(Dispatchers.Main) { vm.open("c1") }
        waitFor { it.conversationId == "c1" && !it.loading }

        // Turn 1: Q1 -> R1
        server.enqueue(sse("回复版本A"))
        withContext(Dispatchers.Main) { vm.editDraft("同一个问题"); vm.send() }
        waitFor { !it.sending && it.messages.lastOrNull()?.text == "回复版本A" }
        server.takeRequest(5, TimeUnit.SECONDS)!!
        val r1Id = vm.state.value.messages.last().id

        // Regenerate R1 -> R2 (sibling of R1 under same Q1)
        server.enqueue(sse("回复版本B"))
        withContext(Dispatchers.Main) { vm.regenerate(r1Id) }
        waitFor { !it.sending && it.messages.lastOrNull()?.text == "回复版本B" }
        val regenBody = server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(regenBody.contains("同一个问题"))
        assertFalse("R1 must never leak into R2 regeneration", regenBody.contains("回复版本A"))
        val r2Id = vm.state.value.messages.last().id
        assertEquals(2, vm.state.value.branches[r2Id]?.count)
        assertEquals(1, vm.state.value.branches[r2Id]?.currentIndex)

        // Follow-up on branch B -> must contain R2 and NEVER R1
        server.enqueue(sse("基于B的追问回答"))
        withContext(Dispatchers.Main) { vm.editDraft("追问B"); vm.send() }
        waitFor { !it.sending && it.messages.lastOrNull()?.text == "基于B的追问回答" }
        val followBBody = server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(followBBody.contains("回复版本B"))
        assertFalse("R1 must not leak into branch B follow-up", followBBody.contains("回复版本A"))

        // Switch back to branch A -> follow-up must contain R1 and NEVER R2 or B's follow-up
        withContext(Dispatchers.Main) { vm.switchBranch(r1Id) }
        waitFor { it.messages.lastOrNull()?.id == r1Id }
        server.enqueue(sse("基于A的追问回答"))
        withContext(Dispatchers.Main) { vm.editDraft("追问A"); vm.send() }
        waitFor { !it.sending && it.messages.lastOrNull()?.text == "基于A的追问回答" }
        val followABody = server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(followABody.contains("回复版本A"))
        assertFalse("R2 must not leak into branch A follow-up", followABody.contains("回复版本B"))
        assertFalse("B follow-up must not leak into branch A", followABody.contains("追问B"))
    }

    @Test
    fun editMiddleQuestionPreservesOriginalPathAndRestoresSelectedBranchOnReopen(): Unit = runBlocking {
        withContext(Dispatchers.Main) { vm.open("c1") }
        waitFor { it.conversationId == "c1" && !it.loading }

        // Build Q1 -> R1 -> Q2 -> R2 -> Q3 -> R3
        server.enqueue(sse("R1"))
        withContext(Dispatchers.Main) { vm.editDraft("Q1"); vm.send() }
        waitFor { !it.sending && it.messages.size == 2 && it.messages.last().text == "R1" }
        server.takeRequest(5, TimeUnit.SECONDS)!!

        server.enqueue(sse("R2旧"))
        withContext(Dispatchers.Main) { vm.editDraft("Q2旧"); vm.send() }
        waitFor { !it.sending && it.messages.size == 4 && it.messages.last().text == "R2旧" }
        server.takeRequest(5, TimeUnit.SECONDS)!!
        val q2OldId = vm.state.value.messages[2].id

        server.enqueue(sse("R3旧"))
        withContext(Dispatchers.Main) { vm.editDraft("Q3旧"); vm.send() }
        waitFor { !it.sending && it.messages.size == 6 && it.messages.last().text == "R3旧" }
        server.takeRequest(5, TimeUnit.SECONDS)!!

        // Edit middle question Q2 -> Q2新
        server.enqueue(sse("R2新"))
        withContext(Dispatchers.Main) { vm.editMessage(q2OldId, "Q2新") }
        waitFor { !it.sending && it.messages.size == 4 && it.messages.last().text == "R2新" }
        val editReq = server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(editReq.contains("Q1") && editReq.contains("R1") && editReq.contains("Q2新"))
        assertFalse("old Q2 must not leak into edited branch", editReq.contains("Q2旧"))
        assertFalse("old R2 must not leak into edited branch", editReq.contains("R2旧"))
        assertFalse("old Q3 must not leak into edited branch", editReq.contains("Q3旧"))
        val editedLeafId = vm.state.value.currentLeafId!!
        val q2NewId = vm.state.value.messages[2].id
        assertEquals(2, vm.state.value.branches[q2NewId]?.count)

        // Manually corrupt active flags in DB to prove reopen + export follow currentLeafId, NOT active flags!
        db.chat().deactivateAllMessages("c1")
        db.chat().activateMessages("c1", listOf(q2OldId))

        // Reopen in fresh ViewModel -> must still restore edited branch [Q1, R1, Q2新, R2新]
        withContext(Dispatchers.Main) { store.clear(); store = ViewModelStore() }
        createVm()
        withContext(Dispatchers.Main) { vm.open("c1") }
        val reopened = waitFor { it.conversationId == "c1" && !it.loading }
        assertEquals(editedLeafId, reopened.currentLeafId)
        assertEquals(listOf("Q1", "R1", "Q2新", "R2新"), reopened.messages.map { it.text })

        // Export helper also reads strictly along currentLeafId
        val exported = vm.currentBranchExport("c1")
        assertEquals(listOf("Q1", "R1", "Q2新", "R2新"), exported.messages.map { it.text })

        // Switch back to Q2旧 -> full original path [Q1, R1, Q2旧, R2旧, Q3旧, R3旧] restored
        withContext(Dispatchers.Main) { vm.switchBranch(q2OldId) }
        val backToOld = waitFor { it.messages.size == 6 }
        assertEquals(listOf("Q1", "R1", "Q2旧", "R2旧", "Q3旧", "R3旧"), backToOld.messages.map { it.text })
    }

    @Test
    fun attachmentsStayIsolatedPerBranchAndSharedFilesSurviveSingleBranchDelete(): Unit = runBlocking {
        withContext(Dispatchers.Main) { vm.open("c1") }
        waitFor { it.conversationId == "c1" && !it.loading }

        val imgA = createImageFile("branch-a")
        val imgB = createImageFile("branch-b")

        // Branch 1: Q1 with imgA -> R1
        withContext(Dispatchers.Main) { vm.attach("c1", PendingFile("a.png", "image/png", imgA.path)) }
        waitFor { it.pending.size == 1 }
        server.enqueue(sse("看了图A"))
        withContext(Dispatchers.Main) { vm.editDraft("看图A"); vm.send() }
        waitFor { !it.sending && it.messages.lastOrNull()?.text == "看了图A" }
        val req1 = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).getJSONArray("messages")
        assertTrue(req1.getJSONObject(1).getJSONArray("content").getJSONObject(1).getJSONObject("image_url").getString("url").startsWith("data:image/png;base64,"))
        val q1Id = vm.state.value.messages.first().id

        // Edit Q1 -> Q1_edited clones imgA reference so edited branch also sends imgA
        server.enqueue(sse("再次看图A"))
        withContext(Dispatchers.Main) { vm.editMessage(q1Id, "重新问图A") }
        waitFor { !it.sending && it.messages.lastOrNull()?.text == "再次看图A" }
        val reqEdit = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).getJSONArray("messages")
        assertTrue(reqEdit.getJSONObject(1).getJSONArray("content").getJSONObject(1).getJSONObject("image_url").getString("url").startsWith("data:image/png;base64,"))
        val q1EditedId = vm.state.value.messages.first().id

        // Add Q2 with imgB on Q1_edited branch
        withContext(Dispatchers.Main) { vm.attach("c1", PendingFile("b.png", "image/png", imgB.path)) }
        waitFor { it.pending.size == 1 }
        server.enqueue(sse("看了图B"))
        withContext(Dispatchers.Main) { vm.editDraft("看图B"); vm.send() }
        waitFor { !it.sending && it.messages.lastOrNull()?.text == "看了图B" }
        server.takeRequest(5, TimeUnit.SECONDS)!!

        // Export on Q1_edited branch has both imgA and imgB
        assertEquals(2, vm.currentBranchExport("c1").attachments.size)

        // Switch back to original Q1 branch -> ONLY imgA is in state & export, NOT imgB
        withContext(Dispatchers.Main) { vm.switchBranch(q1Id) }
        val onOrigBranch = waitFor { it.messages.size == 2 && it.messages.first().id == q1Id }
        assertEquals(listOf(imgA.path), onOrigBranch.attachments.map { it.localPath })
        assertEquals(listOf(imgA.path), vm.currentBranchExport("c1").attachments.map { it.localPath })

        // Follow-up on original Q1 branch sends ONLY imgA (1 image total, not 2)
        server.enqueue(sse("仅含图A"))
        withContext(Dispatchers.Main) { vm.editDraft("追问原分支"); vm.send() }
        waitFor { !it.sending && it.messages.lastOrNull()?.text == "仅含图A" }
        val followBody = server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()
        assertEquals(1, Regex("data:image/png;base64,").findAll(followBody).count())

        // Delete Q1_edited branch -> imgB is removed from disk, while imgA SURVIVES because Q1 still references it!
        withContext(Dispatchers.Main) { vm.switchBranch(q1EditedId) }
        waitFor { it.messages.firstOrNull()?.id == q1EditedId }
        withContext(Dispatchers.Main) { vm.deleteMessage(q1EditedId) }
        waitFor { it.messages.firstOrNull()?.id == q1Id }
        assertFalse("unreferenced imgB must be deleted", imgB.exists())
        assertTrue("shared imgA referenced by remaining branch must survive", imgA.exists())

        // Deleting remaining Q1 deletes imgA too; and text-only model can now send on empty chat
        withContext(Dispatchers.Main) { vm.deleteMessage(q1Id) }
        waitFor { it.messages.isEmpty() }
        assertFalse("last reference removed so imgA must be deleted", imgA.exists())
        withContext(Dispatchers.Main) { vm.pickModel("p", "m2") }
        waitFor { it.model?.id == "m2" }
        server.enqueue(sse("纯文本正常"))
        withContext(Dispatchers.Main) { vm.editDraft("纯文本问题"); vm.send() }
        waitFor { !it.sending && it.messages.lastOrNull()?.text == "纯文本正常" }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
    }

    @Test
    fun failedRetryStopAndDeleteAncestorWorkCleanlyAcrossBranches(): Unit = runBlocking {
        withContext(Dispatchers.Main) { vm.open("c1") }
        waitFor { it.conversationId == "c1" && !it.loading }

        // Q1 -> R1 (complete)
        server.enqueue(sse("R1完成"))
        withContext(Dispatchers.Main) { vm.editDraft("基础问题"); vm.send() }
        waitFor { !it.sending && it.messages.lastOrNull()?.text == "R1完成" }
        server.takeRequest(5, TimeUnit.SECONDS)!!
        val q1Id = vm.state.value.messages[0].id
        val r1Id = vm.state.value.messages[1].id

        // Regenerate fails (HTTP 500) -> R2 is saved as failed, R1 untouched
        server.enqueue(MockResponse().setResponseCode(500))
        withContext(Dispatchers.Main) { vm.regenerate(r1Id) }
        waitFor { !it.sending && it.messages.lastOrNull()?.status == "failed" }
        server.takeRequest(5, TimeUnit.SECONDS)!!
        val r2FailedId = vm.state.value.messages.last().id
        assertEquals(2, vm.state.value.branches[r2FailedId]?.count)

        // Retry from failed R2 -> creates R3 (3/3), request contains only Q1 (no R1, no failed R2)
        server.enqueue(sse("R3重试成功"))
        withContext(Dispatchers.Main) { vm.regenerate(r2FailedId) }
        waitFor { !it.sending && it.messages.lastOrNull()?.text == "R3重试成功" }
        val retryReq = server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(retryReq.contains("基础问题"))
        assertFalse(retryReq.contains("R1完成"))
        val r3Id = vm.state.value.messages.last().id
        assertEquals(3, vm.state.value.branches[r3Id]?.count)

        // Edit Q1 with throttled stream and stop mid-way -> stopped branch saved without affecting R1/R3
        val part1 = "data: {\"choices\":[{\"delta\":{\"content\":\"半截编辑回复\"}}]}\n\n" + ":".padEnd(512, ' ') + "\n\n"
        val part2 = "data: {\"choices\":[{\"delta\":{\"content\":\"尾巴\"}}]}\n\ndata: [DONE]\n\n"
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(part1 + part2)
                .throttleBody(part1.toByteArray().size.toLong(), 4, TimeUnit.SECONDS),
        )
        withContext(Dispatchers.Main) { vm.editMessage(q1Id, "编辑后被停止的问题") }
        waitFor { it.sending && it.messages.lastOrNull()?.text == "半截编辑回复" }
        withContext(Dispatchers.Main) { vm.stop() }
        waitFor { !it.sending && it.messages.lastOrNull()?.status == "stopped" }
        assertEquals("半截编辑回复", vm.state.value.messages.last().text)
        server.takeRequest(5, TimeUnit.SECONDS)!!

        // Switch back to Q1 -> original replies R1/R2/R3 are all still preserved
        withContext(Dispatchers.Main) { vm.switchBranch(q1Id) }
        waitFor { it.messages.firstOrNull()?.id == q1Id }
        assertEquals(r3Id, vm.state.value.currentLeafId)

        // Add child Q2 -> R4 under R3, then delete ancestor R3 -> deletes [R3, Q2, R4], falls back to sibling R2
        server.enqueue(sse("R4子节点"))
        withContext(Dispatchers.Main) { vm.editDraft("子节点问题"); vm.send() }
        waitFor { !it.sending && it.messages.lastOrNull()?.text == "R4子节点" }
        server.takeRequest(5, TimeUnit.SECONDS)!!
        withContext(Dispatchers.Main) { vm.deleteMessage(r3Id) }
        val afterDeleteAncestor = waitFor { it.currentLeafId == r2FailedId }
        assertEquals(listOf(q1Id, r2FailedId), afterDeleteAncestor.messages.map { it.id })
        assertTrue(db.chat().messages("c1").none { it.text == "R4子节点" || it.id == r3Id })
    }
}
