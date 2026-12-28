package app.chatme.ui

import app.chatme.ui.chat.ChatMessageList
import app.chatme.ui.chat.ResultCard
import app.chatme.core.CalendarEventArtifactPayload
import app.chatme.core.DraftArtifactPayload
import app.chatme.ui.settings.ADVANCED_SECTION_PARAMS_WEB
import app.chatme.ui.settings.ADVANCED_SECTION_ROUTES
import app.chatme.ui.settings.PromptScreen
import app.chatme.ui.settings.SETTINGS_TAB_ADVANCED
import app.chatme.ui.settings.SETTINGS_TAB_DATA
import app.chatme.ui.settings.SettingsScreen
import app.chatme.ui.settings.ToolSettingsFields
import app.chatme.runtime.*

import app.chatme.data.ProviderAdapter

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.provider.CalendarContract
import android.provider.CalendarContract.Events
import androidx.compose.ui.platform.LocalContext
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.*
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.chatme.ChatMeApp
import app.chatme.data.*
import app.chatme.secure.Keys
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class RestorePageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = ChatMeApp()
    private val db get() = app.db
    private lateinit var activity: ComponentActivity
    private lateinit var window: ActivityScenario<ComponentActivity>
    private lateinit var vm: ChatViewModel
    private val server = MockWebServer()
    private val provider = UUID.randomUUID().toString()
    private val picker = object : ActivityResultRegistryOwner {
        var code = -1
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                code = requestCode
            }
        }
    }

    private fun page(test: suspend () -> Unit) = runBlocking {
        app.db = Room.inMemoryDatabaseBuilder(context, AppDb::class.java).build()
        app.keys = Keys(context)
        app.appearance = (context.applicationContext as ChatMeApp).appearance
        server.start()
        val dir = File(context.filesDir, "picked")
        try {
            db.providers().upsert(ProviderEntity(provider, "local", "http://127.0.0.1:${server.port}/v1", "openai", 1, 1))
            db.models().upsert(listOf(ModelEntity("m", provider, "model", "model", "UNKNOWN", "unknown", null, null, "low,high", false, 1)))
            db.chat().upsertConversation(ConversationEntity("a", "before", provider, "m", 1, 1, "low", draftText = "local draft"))
            db.settings().upsert(AppSettingEntity(KEY_LAST_CHAT, "a"))
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                window = scenario
                scenario.onActivity {
                    activity = it
                    vm = ViewModelProvider(it, object : ViewModelProvider.Factory {
                        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                            modelClass.cast(ChatViewModel(db, ProviderAdapter(db, app.api) { null }, { "" }, dir, { "" }, tools = testCapabilities().tools))!!
                    })[ChatViewModel::class.java]
                }
                withTimeout(5000) { vm.state.first { it.conversationId == "a" && !it.loading } }
                db.admission.writes.withLock { Unit }
                test()
            }
        } finally {
            db.chat().allAttachments().forEach { deletePickedFile(dir, it.localPath) }
            db.close()
            server.shutdown()
        }
    }

    private suspend fun show(content: @Composable () -> Unit) = withContext(Dispatchers.Main) {
        activity.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker, content = content) }
    }

    private fun View.nodes(): List<SemanticsNode> {
        fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)
        if (this is RootForTest) return tree(semanticsOwner.rootSemanticsNode)
        return if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).nodes() } else emptyList()
    }

    private suspend fun <T : Any> find(label: String, read: (SemanticsConfiguration) -> T?): T =
        withTimeoutOrNull(5000) {
            var value: T? = null
            while (value == null) {
                value = withContext(Dispatchers.Main) {
                    val roots = if (android.os.Build.VERSION.SDK_INT >= 29) android.view.inspector.WindowInspector.getGlobalWindowViews()
                        else listOf(activity.window.decorView)
                    roots.flatMap { it.nodes() }.firstNotNullOfOrNull { read(it.config) }
                }
                if (value == null) delay(16)
            }
            value
        } ?: error("Missing $label")

    private suspend fun button(label: String) = find(label) { c ->
        if (c.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
            c.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true)
            c.getOrNull(SemanticsActions.OnClick)?.action?.takeUnless { c.contains(SemanticsProperties.Disabled) }
        else null
    }

    private suspend fun field(text: String) = find(text) { c ->
        if (c.getOrNull(SemanticsProperties.EditableText)?.text == text) c.getOrNull(SemanticsActions.SetText)?.action else null
    }

    @Test fun artifactCardsOnlyOpenEditorsOnClickAndHandleMissingApps() = page {
        val intents = mutableListOf<Intent>()
        var missing = false
        val monitor = object : ContextWrapper(activity) {
            override fun startActivity(intent: Intent) {
                intents += intent
                if (missing) throw ActivityNotFoundException()
            }
        }
        var copied: String? = null
        suspend fun render(type: String, json: String) = show {
            CompositionLocalProvider(LocalContext provides monitor) {
                ResultCard(ArtifactEntity("a", "x", type, "fallback", 1, json, updatedAt = 1),
                    { _, _ -> error("unexpected toggle") }, { copied = it })
            }
        }
        val draft = DraftArtifactPayload("回复邀请", "谢谢，我会准时到达。")
        render(ARTIFACT_TYPE_DRAFT, draft.toJson())
        text(draft.title)
        text(draft.body)
        assertTrue(intents.isEmpty())
        click(button("复制"))
        assertEquals(draft.body, copied)
        assertTrue(intents.isEmpty())
        click(button("分享"))
        val chooser = intents.single()
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val send = checkNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals(draft.title, send.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals(draft.body, send.getStringExtra(Intent.EXTRA_TEXT))
        assertFalse(send.hasExtra(Intent.EXTRA_STREAM))
        assertNull(send.data)
        missing = true
        click(button("分享"))
        assertEquals(2, intents.size)
        missing = false
        intents.clear()

        val event = CalendarEventArtifactPayload("元旦聚餐", 1735689600000L, 1735776000000L, true, "家中", "自备餐具")
        render(ARTIFACT_TYPE_CALENDAR_EVENT, event.toJson())
        text(event.title)
        text(event.timeRange())
        text("家中")
        text("自备餐具")
        assertTrue(intents.isEmpty())
        click(button("加入日历"))
        val insert = intents.single()
        assertEquals(Intent.ACTION_INSERT, insert.action)
        assertEquals(Events.CONTENT_URI, insert.data)
        assertEquals(event.title, insert.getStringExtra(Events.TITLE))
        assertEquals(event.startEpochMillis, insert.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1))
        assertEquals(event.endEpochMillis, insert.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1))
        assertTrue(insert.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false))
        assertEquals(event.startEpochMillis, insert.getLongExtra(Events.DTSTART, -1))
        assertEquals(event.endEpochMillis, insert.getLongExtra(Events.DTEND, -1))
        assertTrue(insert.getBooleanExtra(Events.ALL_DAY, false))
        assertEquals(event.location, insert.getStringExtra(Events.EVENT_LOCATION))
        assertEquals(event.description, insert.getStringExtra(Events.DESCRIPTION))
        missing = true
        click(button("加入日历"))
        assertEquals(2, intents.size)
        render(ARTIFACT_TYPE_DRAFT, "{}")
        text("草稿数据格式异常")
        render(ARTIFACT_TYPE_CALENDAR_EVENT, "{}")
        text("日历事件数据格式异常")
        render("unknown", "{}")
        text("暂不支持的产物类型：unknown")
        assertEquals(2, intents.size)
    }

    private suspend fun restore() {
        val backup = exportKeylessBackup(db)
        vm.restoreBackup(serializeKeylessBackup(backup.copy(conversations = listOf(backup.conversations.single().copy(title = "after")))))
        assertEquals(1L, db.admission.restored.value)
        withTimeout(5000) { vm.state.first { it.conversationTitle == "after" && !it.loading } }
        db.admission.writes.withLock { Unit }
    }

    private suspend fun click(action: () -> Boolean) = withContext(Dispatchers.Main) { assertTrue(action()) }
    private suspend fun text(part: String) = find(part) { c ->
        c.getOrNull(SemanticsProperties.Text)?.firstOrNull { it.text.contains(part) }
    }
    private suspend fun replace(from: String, to: String) {
        val edit = field(from)
        withContext(Dispatchers.Main) { assertTrue(edit(AnnotatedString(to))) }
        field(to)
    }

    // Keep the original form alive during restore, as in a second window before recomposition.
    private suspend fun settings(
        tab: Int,
        capture: suspend () -> (() -> Boolean),
        rejected: String = "数据已恢复",
        advancedSection: Int = ADVANCED_SECTION_PARAMS_WEB,
    ) {
        val generation = mutableIntStateOf(0)
        show {
            key(generation.intValue) {
                SettingsScreen(
                    app.uiHost,
                    vm::restoreBackup,
                    initialTab = tab,
                    initialAdvancedSection = advancedSection,
                    onClose = {},
                )
            }
        }
        val old = capture()
        restore()
        val before = exportKeylessBackup(db)
        click(old)
        text(rejected)
        assertEquals(before, exportKeylessBackup(db, before.exportedAt))
        assertEquals(0, server.requestCount)
        withContext(Dispatchers.Main) { generation.intValue++ }
        withTimeout(5000) {
            while (withContext(Dispatchers.Main) { activity.window.decorView.nodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(rejected) } == true
            } }) delay(16)
        }
        click(capture())
    }

    @Test fun settingsNavigationLabelsAndReturn() = page {
        var closed = false
        show { SettingsScreen(app.uiHost, vm::restoreBackup, onClose = { closed = true }) }
        for (label in listOf("设置", "外观", "服务", "数据", "高级")) {
            find(label) { c -> c.getOrNull(SemanticsProperties.Text)?.firstOrNull { it.text == label } }
        }
        click(button("返回聊天"))
        assertTrue(closed)
    }

    @Test fun streamingFollowsUntilDragAndResumesOnReturn() = page {
        val row = MessageEntity("reply", "a", null, "assistant", "line\n".repeat(80), 1, true, "streaming")
        val state = mutableStateOf(ChatState(sessionKey = "a", messages = listOf(row), sending = true, recovering = false))
        show {
            ChatMessageList(state.value, welcome = false, blueprint = false, travels = false, rhine = false,
                terminal = false, canMutateHistory = false, onboarding = null, onPreview = {},
                onRequestEdit = {}, onRequestRegenerate = {}, onRequestDelete = {}, onSwitchBranch = {})
        }
        suspend fun atBottom() = find("list at bottom") { c ->
            c.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.takeIf { it.value() == it.maxValue() && it.value() > 0 }
        }
        suspend fun append() = withContext(Dispatchers.Main) {
            val current = state.value.messages.single()
            state.value = state.value.copy(messages = listOf(current.copy(text = current.text + "more\n".repeat(15))))
        }
        atBottom()
        append()
        text("more")
        atBottom()
        val view = activity.window.decorView
        val x = view.width / 2
        val drag = "input swipe $x ${view.height / 4} $x ${view.height * 3 / 4} 500"
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(drag)
        ).use { it.readBytes() }
        button("回到底部")
        append()
        text("more\n".repeat(25))
        click(button("回到底部"))
        atBottom()
    }

    @Test fun globalPrompt() = page {
        saveGlobalSystemPrompt(db, "original")
        settings(SETTINGS_TAB_DATA, { replace("original", "edited"); button("保存全局提示词") })
        text("已保存全局背景提示词")
        assertEquals("edited", db.settings().get(KEY_GLOBAL_SYSTEM_PROMPT))
    }

    @Test fun parameters() = page {
        saveChatParameters(db, ChatParameters(maxTokens = 100))
        settings(SETTINGS_TAB_ADVANCED, { replace("100", "200"); button("保存参数") }, advancedSection = ADVANCED_SECTION_PARAMS_WEB)
        text("已保存高级参数")
        assertEquals(200, loadChatParameters(db).maxTokens)
    }

    @Test fun defaults() = page {
        saveChatDefaults(db, ChatDefaults("m", "low"))
        settings(SETTINGS_TAB_DATA, { click(button("无")); button("保存默认配置") })
        text("已保存，下次新建对话时生效")
        assertEquals(ChatDefaults(), db.settings().all().chatDefaults())
    }

    @Test fun route() = page {
        settings(SETTINGS_TAB_ADVANCED, { replace("", "route"); button("保存模式") }, advancedSection = ADVANCED_SECTION_ROUTES)
        text("已保存模式")
        assertEquals("route", db.routes().allModes().single().name)
        assertEquals("m", db.routes().allCases().single().modelId)
    }

    @Test fun model() = page {
        settings(1, { click(button("local")); button("隐藏") })
        withTimeout(5000) { db.models().observeAll().first { it.single().hidden } }
        assertTrue(db.models().get("m")!!.hidden)
    }

    private fun models() = MockResponse().setBody("""{"data":[{"id":"model"},{"id":"other"}]}""")

    @Test fun providerSave() = page {
        server.enqueue(models())
        settings(1, { click(button("local")); replace("local", "new name"); button("保存服务") })
        text("已更新 2 个模型")
        assertEquals("new name", db.providers().get(provider)!!.name)
        assertEquals(1, server.requestCount)
    }

    @Test fun refresh() = page {
        server.enqueue(models())
        settings(1, { click(button("local")); button("刷新模型") }, "恢复后请重新刷新")
        text("已更新 2 个模型")
        assertEquals(2, db.models().all().size)
        assertEquals(1, server.requestCount)
    }

    @Test fun refreshResponseAfterRestore() = page {
        val arrived = CompletableDeferred<Unit>()
        val resume = java.util.concurrent.CountDownLatch(1)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                arrived.complete(Unit)
                check(resume.await(10, java.util.concurrent.TimeUnit.SECONDS))
                return models()
            }
        }
        show { SettingsScreen(app.uiHost, vm::restoreBackup, initialTab = 1, onClose = {}) }
        click(button("local"))
        click(button("刷新模型"))
        try {
            withTimeout(5000) { arrived.await() }
            restore()
        } finally { resume.countDown() }
        text("数据已恢复")
        assertEquals("model", db.models().all().single().remoteId)
        assertEquals(1, server.requestCount)
        assertTrue(refreshOne(db, app.keys, app.api, db.providers().all().single()).ok)
        assertEquals(2, server.requestCount)
        assertEquals(2, db.models().all().size)
    }

    @Test fun admittedPageWriteRefusesRestore() = page {
        show { Root(app.uiHost) }
        val change = button("low")
        val preview = previewRestore(db, serializeKeylessBackup(exportKeylessBackup(db)))
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        coroutineScope {
            val busy = launch(Dispatchers.IO) {
                db.withTransaction { entered.complete(Unit); resume.await() }
            }
            try {
                entered.await()
                click(change)
                val failure = withTimeout(5000) { runCatching { vm.restoreBackup(preview, null) }.exceptionOrNull() }
                assertTrue(failure is IllegalStateException && failure.message!!.contains("正在写入"))
                assertEquals(0L, db.admission.restored.value)
            } finally { resume.complete(Unit); busy.join() }
        }
        db.admission.writes.withLock { assertEquals("high", db.chat().conversation("a")!!.effort) }
        restore()
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun promptSwitch() = page {
        db.prompts().insert(PromptEntity(name = "one", body = "test"))
        val generation = mutableIntStateOf(0)
        show { key(generation.intValue) { PromptScreen(db, null, onClose = {}) } }
        val old = button("启用one")
        restore()
        click(old)
        text("数据已恢复")
        assertTrue(db.prompts().all().single().enabled)
        withContext(Dispatchers.Main) { generation.intValue++ }
        val fresh = find("new switch") { c ->
            c.getOrNull(SemanticsActions.OnClick)?.action?.takeIf {
                it !== old && c.getOrNull(SemanticsProperties.ContentDescription)?.contains("启用one") == true
            }
        }
        click(fresh)
        withTimeout(5000) { db.prompts().observe().first { !it.single().enabled } }
        assertFalse(db.prompts().all().single().enabled)
    }

    @Test fun unsavedRetryCannotCrossRestore() = page {
        show { Root(app.uiHost) }
        val preview = previewRestore(db, serializeKeylessBackup(exportKeylessBackup(db)))
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_final BEFORE UPDATE OF status ON messages BEGIN SELECT RAISE(ABORT,'final'); END")
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"answer\"}}]}\n\ndata: [DONE]\n\n"))
        withContext(Dispatchers.Main) { vm.send() }
        val retry = button("重试本地保存")
        val row = checkNotNull(vm.unsaved.value)
        assertEquals("streaming", db.chat().messages("a").last().status)
        val failure = runCatching { vm.restoreBackup(preview, null) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException && failure.message!!.contains("未落盘"))
        assertEquals(0L, db.admission.restored.value)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_final")
        click(retry)
        db.admission.writes.withLock { assertEquals(row, db.chat().messages("a").last()) }
        assertNull(vm.unsaved.value)
        val backup = exportKeylessBackup(db)
        val replacement = row.copy(text = "restored")
        val raw = serializeKeylessBackup(backup.copy(messages = backup.messages.map { if (it.id == row.id) replacement else it }))
        vm.restoreBackup(previewRestore(db, raw), ConflictChoice.BACKUP)
        withTimeout(5000) { vm.state.first { !it.loading && it.messages.lastOrNull()?.text == "restored" } }
        click(retry)
        db.admission.writes.withLock { assertEquals(replacement, db.chat().messages("a").last()) }
        assertNull(vm.unsaved.value)
        assertEquals(1, server.requestCount)
    }

    @Test fun retainedDraftAndEffort() = page {
        show { Root(app.uiHost) }
        val edit = field("local draft")
        val effort = button("low")
        restore()
        find("after") { it.getOrNull(SemanticsProperties.Text)?.firstOrNull { t -> t.text == "after" } }
        withContext(Dispatchers.Main) { assertTrue(edit(AnnotatedString("late"))); assertTrue(effort()) }
        db.admission.writes.withLock {
            val row = db.chat().conversation("a")!!
            assertEquals("local draft", row.draftText)
            assertEquals("low", row.effort)
        }
        val fresh = field("local draft")
        val cycle = button("low")
        withContext(Dispatchers.Main) { assertTrue(fresh(AnnotatedString("fresh"))); assertTrue(cycle()) }
        db.admission.writes.withLock {
            val row = db.chat().conversation("a")!!
            assertEquals("fresh", row.draftText)
            assertEquals("high", row.effort)
        }
    }

    @Test fun toolFieldFollowsWindowAcrossRecreation() = page {
        val fields = app.capabilities.fields
        val field = fields.single { it.id == "local.units" }
        suspend fun display() = show {
            val state by vm.state.collectAsState()
            androidx.compose.foundation.layout.Column {
                ToolSettingsFields(fields, state.enabledTools, !state.loading, vm::toggleTool)
            }
        }
        display()
        click(button(field.label))
        assertFalse(field.id in vm.state.value.enabledTools)
        window.recreate()
        window.onActivity { activity = it; assertSame(vm, ViewModelProvider(it)[ChatViewModel::class.java]) }
        display()
        find(field.label) { c ->
            c.getOrNull(SemanticsProperties.ToggleableState)?.takeIf {
                it == androidx.compose.ui.state.ToggleableState.Off && c.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == field.label } == true
            }
        }
        click(button(field.label))
        assertTrue(field.id in vm.state.value.enabledTools)
    }

    @Test fun documentResultSurvivesActivityRecreation() = page {
        val file = File.createTempFile("recreate", ".txt", context.cacheDir).apply { writeText("selected") }
        try {
            withContext(Dispatchers.Main) { vm.newChat() }
            val source = vm.state.value.sessionKey
            // Match MainActivity's single Compose call site so saved launcher keys survive recreation.
            suspend fun showRoot() = show { Root(app.uiHost) }
            showRoot()
            val click = button("加载文件")
            withContext(Dispatchers.Main) { assertTrue(click()) }
            val code = picker.code
            val old = activity
            window.recreate()
            window.onActivity {
                assertNotSame(old, it)
                assertSame(vm, ViewModelProvider(it)[ChatViewModel::class.java])
                activity = it
            }
            showRoot()
            button("加载文件")
            val data = Intent().setData(FileProvider.getUriForFile(context, "${context.packageName}.files", file))
            withContext(Dispatchers.Main) {
                assertTrue(picker.activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, data))
                assertTrue("successful result did not start import", vm.state.value.importing)
            }
            val state = withTimeout(5000) { vm.state.first { !it.importing } }
            val row = db.chat().allAttachments().single()
            assertEquals(source, row.conversationId)
            assertEquals(row.localPath, state.pending.single().path)
            assertEquals("selected", File(row.localPath).readText())
        } finally { file.delete() }
    }

    @Test fun oldActivityResultCannotConsumeNewPicker() = page {
        val file = File.createTempFile("picker", ".txt", context.cacheDir).apply { writeText("selected") }
        try {
            val data = Intent().setData(FileProvider.getUriForFile(context, "${context.packageName}.files", file))
            show { Root(app.uiHost) }
            suspend fun launch(): Int {
                val click = button("加载文件")
                return withContext(Dispatchers.Main) { assertTrue(click()); picker.code.also { check(it != -1) } }
            }
            val old = launch()
            restore()
            find("after") { it.getOrNull(SemanticsProperties.Text)?.firstOrNull { t -> t.text == "after" } }
            val fresh = launch()
            assertNotEquals(old, fresh)
            withContext(Dispatchers.Main) {
                picker.activityResultRegistry.dispatchResult(old, Activity.RESULT_OK, data)
                assertFalse(vm.state.value.importing)
                assertTrue(picker.activityResultRegistry.dispatchResult(fresh, Activity.RESULT_OK, data))
            }
            withTimeout(5000) { vm.state.first { !it.importing && it.pending.isNotEmpty() } }
            assertEquals("selected", File(db.chat().allAttachments().single().localPath).readText())
        } finally { file.delete() }
    }
}
