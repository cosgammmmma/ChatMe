package app.chatme.ui

import app.chatme.runtime.*

import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.chatme.core.SkillFormat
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
import app.chatme.skills.SkillManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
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
class SkillIntegrationTest {
    private val store = ViewModelStore()
    private lateinit var db: AppDb
    private lateinit var root: File
    private lateinit var manager: SkillManager
    private lateinit var vm: ChatViewModel
    private val sent = Channel<List<ChatTurn>>(Channel.UNLIMITED)
    private var pauseBeforeSend: suspend () -> Unit = {}
    private val instruction = "SKILL_ONLY_只列三条结论"

    @Before fun setup(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        root = File(context.cacheDir, "skills-${UUID.randomUUID()}").apply { check(mkdirs()) }
        manager = SkillManager(File(root, "skills"))
        manager.start()
        manager.save(SkillFormat.create("summary", "META_ONLY_整理笔记", instruction))
        manager.setEnabled(manager.state.value.entries.single(), true)
        db = Room.inMemoryDatabaseBuilder(context, AppDb::class.java).build()
        db.providers().upsert(ProviderEntity("p", "本地测试", "http://127.0.0.1/v1", "openai", 1, 1))
        db.models().upsert(listOf(ModelEntity("m", "p", "model", "测试", "NO", "manual", null, null, "", false, 1)))
        db.chat().upsertConversation(ConversationEntity("a", "笔记", "p", "m", 1, 1, systemPrompt = "我的会话提示词"))
        // Keep real database admission and session planning, but never enqueue a network request.
        val transport = object : ModelTransport by ProviderAdapter(db, Api(), { null }) {
            override suspend fun stream(
                binding: Binding, model: ModelEntity, messages: List<ChatTurn>, effort: String,
                options: ChatOptions, onUsage: (ChatUsage) -> Unit, onReasoningDelta: (String) -> Unit,
                onDelta: (String) -> Unit, beforeSend: () -> Unit,
            ): String {
                pauseBeforeSend()
                binding.admit(db, model) {
                    beforeSend()
                    sent.trySend(messages).getOrThrow()
                }
                onDelta("收到")
                return "收到"
            }
        }
        val picked = File(root, "picked").apply { check(mkdirs()) }
        withContext(Dispatchers.Main) {
            vm = ChatViewModel(db, transport, { "" }, picked, { "" }, tools = testCapabilities().tools, skillAccess = SkillAccess(manager.state))
            store.put("chat", vm)
            vm.open("a")
        }
        withTimeout(5000) { vm.state.first { it.conversationId == "a" && !it.loading && !it.recovering } }
    }

    @After fun cleanup(): Unit = runBlocking {
        store.clearAndJoin()
        if (::db.isInitialized) db.close()
        if (::root.isInitialized) check(root.deleteRecursively())
    }

    private suspend fun select(keep: Boolean) = withContext(Dispatchers.Main) {
        vm.chooseSkills(vm.state.value.sessionInstance, manager.state.value.entries, keep)
        assertNotNull(vm.state.value.skillSelection)
    }

    private suspend fun start(action: () -> Unit) = withContext(Dispatchers.Main) {
        action()
        checkNotNull(vm.activeRun.value) { vm.state.value.notice }.job
    }

    private suspend fun send(
        text: String, selected: Boolean, action: () -> Unit = { vm.editDraft(text); vm.send() },
    ) = withTimeout(5000) {
        start(action).join()
        vm.state.first { !it.sending }
        val turns = checkNotNull(sent.tryReceive().getOrNull()) { vm.state.value.notice }
        if (vm.state.value.conversationId == "a") assertEquals(ChatTurn("system", "我的会话提示词"), turns.first())
        assertEquals("user", turns.last().role)
        assertEquals(text, turns.last().text)
        assertFalse(turns.last().text.contains(instruction))
        val systemTurns = turns.filter { it.role == "system" }
        assertEquals(selected, systemTurns.any { instruction in it.text })
        assertTrue(turns.none { "META_ONLY" in it.text })
        assertEquals("complete", vm.state.value.messages.last().status)
    }

    @Test fun editingAndRegeneratingDoNotWriteInstructionsToEitherBranch(): Unit = runBlocking {
        send("原问题", selected = false)
        val first = vm.state.value.messages.first()
        select(keep = false)
        send("修改后的问题", selected = true) { vm.editMessage(first.id, "修改后的问题") }
        assertNull(vm.state.value.skillSelection)
        select(keep = false)
        send("修改后的问题", selected = true) { vm.regenerate(vm.state.value.messages.last().id) }
        assertNull(vm.state.value.skillSelection)
        val users = db.chat().messages("a").filter { it.role == "user" }
        assertEquals(listOf("原问题", "修改后的问题"), users.map { it.text })
    }

    @Test fun oneShotOnlyAffectsTheOutgoingUserTurn(): Unit = runBlocking {
        send("空选择", selected = false)
        select(keep = false)
        send("第一份笔记", selected = true)
        assertNull(vm.state.value.skillSelection)
        send("第二份笔记", selected = false)
        val rows = db.chat().messages("a")
        assertEquals(listOf("空选择", "第一份笔记", "第二份笔记"), rows.filter { it.role == "user" }.map { it.text })
        assertEquals("我的会话提示词", db.chat().conversation("a")!!.systemPrompt)
    }

    @Test fun retainedSelectionStopsAtNewChatAndRejectsOldPicker(): Unit = runBlocking {
        select(keep = true)
        send("甲", selected = true)
        send("乙", selected = true)
        val old = vm.state.value.sessionInstance
        withContext(Dispatchers.Main) {
            vm.newChat()
            assertNotSame(old, vm.state.value.sessionInstance)
            assertNull(vm.state.value.skillSelection)
            vm.chooseSkills(old, manager.state.value.entries, true)
            assertNull(vm.state.value.skillSelection)
        }
        send("新对话", selected = false)
    }

    @Test fun disablingSkillOrCenterRevokesSelection(): Unit = runBlocking {
        select(keep = true)
        manager.setEnabled(manager.state.value.entries.single(), false)
        withTimeout(5000) { vm.state.first { it.skillSelection == null } }
        manager.setEnabled(manager.state.value.entries.single(), true)
        send("需要重选", selected = false)
        select(keep = true)
        manager.setActive(false)
        withTimeout(5000) { vm.state.first { it.skillSelection == null } }
        send("中心已关闭", selected = false)
    }

    @Test fun independentTrialSendsOnlyPreviewAndKeepsChatAndUsageUntouched(): Unit = runBlocking {
        send("旧对话", selected = false)
        val dbBefore = db.chat().messages("a")
        val entry = manager.state.value.entries.single()
        val preview = SkillTrial(entry, "测试新问题", vm.state.value.restoreEpoch)
        val choice = vm.hostModels.choices().single()
        val result = vm.hostModels.trial(preview, choice)
        assertEquals("收到", result.first)
        val turns = sent.tryReceive().getOrThrow()
        assertEquals(preview.turns, turns)
        assertEquals(2, turns.size)
        assertEquals("system", turns[0].role)
        assertTrue(instruction in turns[0].text)
        assertEquals("user", turns[1].role)
        assertEquals("测试新问题", turns[1].text)
        assertFalse(turns.any { "旧对话" in it.text || "META_ONLY" in it.text || "我的会话提示词" in it.text })
        assertEquals(dbBefore, db.chat().messages("a"))
        manager.setEnabled(entry, false)
        assertTrue(runCatching { vm.hostModels.trial(preview, choice) }.isFailure)
        assertTrue(sent.tryReceive().isFailure)
    }

    @Test fun revocationBetweenPlanningAndEnqueuePreventsSending(): Unit = runBlocking {
        val prepared = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        pauseBeforeSend = { prepared.complete(Unit); resume.await() }
        select(keep = false)
        val job = start { vm.editDraft("撤销测试"); vm.send() }
        try {
            withTimeout(5000) { prepared.await() }
            manager.setEnabled(manager.state.value.entries.single(), false)
        } finally {
            resume.complete(Unit)
        }
        withTimeout(5000) { job.join() }
        assertTrue(sent.tryReceive().isFailure)
    }
}
