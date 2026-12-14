package app.chatme.ui

import android.app.Activity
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
                scenario.onActivity {
                    activity = it
                    vm = ViewModelProvider(it, object : ViewModelProvider.Factory {
                        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                            modelClass.cast(ChatViewModel(db, app.api, { null }, { "" }, dir, { "" }))!!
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
                    activity.window.decorView.nodes().firstNotNullOfOrNull { read(it.config) }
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

    private suspend fun restore() {
        val backup = exportKeylessBackup(db)
        vm.restoreBackup(serializeKeylessBackup(backup.copy(conversations = listOf(backup.conversations.single().copy(title = "after")))))
        assertEquals(1L, db.admission.restored.value)
        withTimeout(5000) { vm.state.first { it.conversationTitle == "after" && !it.loading } }
        db.admission.writes.withLock { Unit }
    }

    @Test fun retainedDraftAndEffort() = page {
        show { Root(app) }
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

    @Test fun oldActivityResultCannotConsumeNewPicker() = page {
        val file = File.createTempFile("picker", ".txt", context.cacheDir).apply { writeText("selected") }
        try {
            val data = Intent().setData(FileProvider.getUriForFile(context, "${context.packageName}.files", file))
            show { Root(app) }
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
