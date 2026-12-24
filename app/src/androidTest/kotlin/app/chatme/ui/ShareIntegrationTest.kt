package app.chatme.ui

import app.chatme.runtime.*

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.chatme.core.ShareMode
import app.chatme.data.AppDb
import app.chatme.data.Binding
import app.chatme.data.ConversationEntity
import app.chatme.data.ModelEntity
import app.chatme.data.ModelTransport
import app.chatme.data.ProviderAdapter
import app.chatme.data.ProviderEntity
import app.chatme.net.Api
import app.chatme.net.ChatOptions
import app.chatme.net.ChatTurn
import app.chatme.net.ChatUsage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ShareIntegrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ViewModelStore()
    private lateinit var db: AppDb
    private lateinit var root: File
    private lateinit var pickedDir: File

    @Before fun setup() {
        root = File(context.cacheDir, "share-${UUID.randomUUID()}").apply { check(mkdirs()) }
        pickedDir = File(root, "picked").apply { check(mkdirs()) }
        db = Room.inMemoryDatabaseBuilder(context, AppDb::class.java).build()
    }

    @After fun cleanup() = runBlocking {
        store.clearAndJoin()
        if (::db.isInitialized) db.close()
        if (::root.isInitialized) check(root.deleteRecursively())
    }

    @Test fun extractShareIntentHandlesSingleMultipleAndIgnoresHistoryRelaunch() {
        val single = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "周五通知")
            putExtra(Intent.EXTRA_TEXT, "请按时参会")
        }
        val parsedSingle = extractShareIntent(single)
        assertNotNull(parsedSingle)
        assertEquals(ShareMode.SINGLE, parsedSingle!!.mode)
        assertEquals("text/plain", parsedSingle.declaredMime)
        assertEquals("周五通知", parsedSingle.subject)
        assertEquals("请按时参会", parsedSingle.text)
        assertTrue(parsedSingle.uris.isEmpty())

        val uri1 = Uri.parse("content://example.provider/doc/1")
        val uri2 = Uri.parse("content://example.provider/doc/2")
        val multi = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri1))
            clipData = ClipData.newRawUri("docs", uri1).apply { addItem(ClipData.Item(uri2)) }
        }
        val parsedMulti = extractShareIntent(multi)
        assertNotNull(parsedMulti)
        assertEquals(ShareMode.MULTIPLE, parsedMulti!!.mode)
        assertEquals(listOf(uri1.toString(), uri2.toString()), parsedMulti.uris)

        val fromHistory = Intent(single).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertNull(extractShareIntent(fromHistory))
        assertNull(extractShareIntent(Intent(Intent.ACTION_MAIN)))
    }

    @Test fun receiveShareOpensNewDraftWithoutInterruptingActiveReplyRun() = runBlocking {
        db.providers().upsert(ProviderEntity("p", "本地测试", "http://127.0.0.1/v1", "openai", 1, 1))
        db.models().upsert(listOf(ModelEntity("m", "p", "model", "测试", "YES", "manual", null, null, "", false, 1)))
        db.chat().upsertConversation(ConversationEntity("conv-1", "旧对话", "p", "m", 1, 1))

        val streamStarted = CompletableDeferred<Unit>()
        val allowFinish = CompletableDeferred<Unit>()
        val transport = object : ModelTransport by ProviderAdapter(db, Api(), { null }) {
            override suspend fun stream(
                binding: Binding, model: ModelEntity, messages: List<ChatTurn>, effort: String,
                options: ChatOptions, onUsage: (ChatUsage) -> Unit, onReasoningDelta: (String) -> Unit,
                onDelta: (String) -> Unit, beforeSend: () -> Unit,
            ): String {
                binding.admit(db, model) { beforeSend() }
                onDelta("处理中")
                streamStarted.complete(Unit)
                allowFinish.await()
                onDelta("完成")
                return "处理中完成"
            }
        }

        val vm = withContext(Dispatchers.Main) {
            ChatViewModel(db, transport, { "" }, pickedDir, { "" }, tools = testCapabilities().tools).also {
                store.put("share", it)
                it.open("conv-1")
            }
        }
        withTimeout(5000) { vm.state.first { it.conversationId == "conv-1" && !it.loading && !it.recovering } }

        // Start a streaming ReplyRun in conv-1
        withContext(Dispatchers.Main) {
            vm.editDraft("原始提问")
            vm.send()
        }
        withTimeout(5000) { streamStarted.await() }
        val activeRun = checkNotNull(vm.activeRun.value)
        assertEquals("conv-1", activeRun.session)

        // Incoming share arrives while conv-1 is streaming -> switches to a new blank draft without cancelling activeRun
        val incoming = IncomingShare(
            mode = ShareMode.SINGLE,
            declaredMime = "text/plain",
            subject = "系统分享",
            text = "请整理这段通知",
            uris = emptyList(),
        )
        withContext(Dispatchers.Main) { vm.receiveShare(context, incoming) }
        val afterShare = withTimeout(5000) {
            vm.state.first { it.sessionKey != "conv-1" && it.draft.contains("请整理这段通知") }
        }
        assertNull(afterShare.conversationId)
        assertEquals("系统分享\n请整理这段通知", afterShare.draft)
        assertTrue(activeRun.job.isActive)

        // Invalid file:// share reports clear error and preserves current draft
        val badShare = IncomingShare(
            mode = ShareMode.SINGLE,
            declaredMime = "image/png",
            subject = null,
            text = null,
            uris = listOf("file:///data/local/tmp/nope.png"),
        )
        withContext(Dispatchers.Main) { vm.receiveShare(context, badShare) }
        val afterBad = withTimeout(5000) { vm.state.first { it.notice.contains("content://") } }
        assertEquals("系统分享\n请整理这段通知", afterBad.draft)

        // Unreadable content:// URI surfaces IO error cleanly without crashing or dropping draft text
        val unreadableShare = IncomingShare(
            mode = ShareMode.SINGLE,
            declaredMime = "application/pdf",
            subject = null,
            text = "附带说明",
            uris = listOf("content://app.chatme.nonexistent.provider/missing.pdf"),
        )
        withContext(Dispatchers.Main) { vm.receiveShare(context, unreadableShare) }
        withTimeout(5000) { vm.state.first { !it.importing && it.notice.contains("附件读取失败") } }
        assertTrue(vm.state.value.draft.contains("附带说明"))

        // Let the original ReplyRun complete and verify its answer was persisted to conv-1
        allowFinish.complete(Unit)
        withTimeout(5000) { activeRun.job.join() }
        val savedConv1Messages = db.chat().messages("conv-1")
        assertEquals("处理中完成", savedConv1Messages.last().text)
        assertEquals("complete", savedConv1Messages.last().status)
    }
}
