package app.chatme

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.chatme.data.ConversationEntity
import app.chatme.data.LoopPhase
import app.chatme.data.LoopStatus
import app.chatme.data.PendingDraft
import app.chatme.data.ReplyRun
import app.chatme.ui.ChatViewModel
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ReplyRunServiceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ChatMeApp
    private val manager = app.getSystemService(NotificationManager::class.java)!!
    private val activities = app.getSystemService(ActivityManager::class.java)!!
    private fun notification() = manager.activeNotifications.singleOrNull { it.notification.channelId == REPLY_CHANNEL }?.notification
    private fun service() = activities.getRunningServices(Int.MAX_VALUE).firstOrNull { it.service.className == ReplyRunService::class.java.name }
    private fun running() = service() != null
    private suspend fun await(condition: () -> Boolean) = withTimeout(10_000) {
        while (!condition()) delay(50)
    }

    private fun grantNotifications() {
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
            assertEquals(PackageManager.PERMISSION_GRANTED, app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    private suspend fun withActivity(block: suspend (ActivityScenario<MainActivity>, ChatViewModel) -> Unit) {
        assertEquals("", app.storageReady.await())
        // Match consumeIntent's component-only Intent so ActivityScenario tracks lifecycle events after the click.
        val launch = Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ActivityScenario.launch<MainActivity>(launch).use { scenario ->
            lateinit var vm: ChatViewModel
            scenario.onActivity { activity ->
                vm = ViewModelProvider(activity, ChatViewModel.factory(app.uiHost))[ChatViewModel::class.java]
            }
            withTimeout(10_000) { vm.state.first { !it.recovering && !it.loading } }
            block(scenario, vm)
        }
    }

    @Test fun progressClickAndShutdownAreReadOnly() = runBlocking {
        grantNotifications()
        withActivity { scenario, vm ->
            val delivered = CompletableFuture<Pair<String?, String?>>()
            scenario.onActivity { activity ->
                activity.addOnNewIntentListener {
                    delivered.complete(it.getStringExtra(EXTRA_REPLY_ID) to it.getStringExtra(EXTRA_REPLY_SESSION))
                }
            }
            val state = vm.state.value
            val run = ReplyRun(state.sessionKey, null, Job())
            val admission = app.db.admission
            val path = requireNotNull(app.db.openHelper.writableDatabase.path)
            SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { reader ->
                fun version() = reader.rawQuery("PRAGMA data_version", null).use { it.moveToFirst(); it.getLong(0) }
                val before = version()
                assertTrue(admission.claim(run))
                try {
                    await { running() && notification() != null }
                    assertNotNull(manager.getNotificationChannel(REPLY_CHANNEL))
                    assertEquals(0, notification()!!.extras.getInt(Notification.EXTRA_PROGRESS))
                    run.loopStatus.value = LoopStatus(LoopPhase.EXECUTING, 3, 2, 9, 1)
                    await { notification()?.extras?.getInt(Notification.EXTRA_PROGRESS) == 2 }
                    val updated = notification()!!
                    assertEquals(Notification.VISIBILITY_PRIVATE, updated.visibility)
                    assertEquals("执行中 · 第 3 轮 · 2/9 步 · 1 条插话待处理", updated.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
                    val click = requireNotNull(updated.contentIntent)
                    if (Build.VERSION.SDK_INT >= 31) assertTrue(click.isImmutable)
                    scenario.onActivity { click.send() }
                    assertEquals(run.replyId to run.session, delivered.get(10, TimeUnit.SECONDS))
                    scenario.onActivity {
                        assertFalse(it.intent.hasExtra(EXTRA_REPLY_ID))
                        assertFalse(it.intent.hasExtra(EXTRA_REPLY_SESSION))
                    }
                    await { app.pendingReplyId.value == null }
                    assertTrue(run.job.isActive)
                } finally {
                    admission.release(run)
                    run.job.cancel()
                    await { !running() && notification() == null }
                }
                assertEquals(before, version())
            }
        }
    }

    private suspend fun withForegroundRun(session: String, block: suspend (ReplyRun) -> Unit) {
        val admission = app.db.admission
        val job = Job()
        val run = ReplyRun(session, null, job)
        assertTrue(admission.claim(run))
        try {
            await { service()?.foreground == true }
            block(run)
            assertSame(run, admission.active.value)
            assertTrue(run.job.isActive)
            assertTrue(service()?.foreground == true)
            assertTrue(job.complete())
            assertTrue(job.isCompleted && !job.isCancelled)
        } finally {
            admission.release(run)
            run.job.cancel()
            await { !running() && notification() == null }
        }
    }

    private suspend fun withOtherSession(block: suspend (ActivityScenario<MainActivity>, ChatViewModel, ReplyRun) -> Unit) {
        grantNotifications()
        withActivity { scenario, vm ->
            scenario.onActivity { vm.newChat() }
            val owner = vm.state.value.sessionKey
            val admission = app.db.admission
            // SessionQuery needs a real row or a pending quick draft to reopen A.
            val draft = PendingDraft(ConversationEntity(owner, "运行会话", null, null, 0, 0), quick = true)
            assertTrue(admission.editing(draft, admission.ticket()))
            val revision = admission.revision(owner)
            try {
                withForegroundRun(owner) { run ->
                    await { notification()?.contentIntent != null }
                    scenario.onActivity { vm.newChat() }
                    await { vm.state.value.let { it.sessionKey != owner && !it.loading && it.activeRunSession == owner } }
                    assertNull(app.pendingReplyId.value)
                    block(scenario, vm, run)
                    scenario.onActivity {
                        assertFalse(it.intent.hasExtra(EXTRA_REPLY_ID))
                        assertFalse(it.intent.hasExtra(EXTRA_REPLY_SESSION))
                    }
                }
            } finally {
                admission.draftSaved(owner, revision)
            }
        }
    }

    @Test fun notificationClickReturnsToRunningSession() = runBlocking {
        withOtherSession { scenario, vm, run ->
            val click = requireNotNull(notification()?.contentIntent)
            scenario.onActivity { click.send() }
            await { vm.state.value.let { it.sessionKey == run.session && !it.loading } }
            assertEquals("运行会话", vm.state.value.conversationTitle)
            assertNull(app.pendingReplyId.value)
        }
    }

    @Test fun staleReplyClickDoesNotNavigateOrCancel() = runBlocking {
        withOtherSession { scenario, vm, run ->
            val other = vm.state.value.sessionKey
            val stale = Intent(app, MainActivity::class.java)
                .putExtra(EXTRA_REPLY_ID, "stale-${run.replyId}")
                .putExtra(EXTRA_REPLY_SESSION, run.session)
            scenario.onActivity { activity ->
                instrumentation.callActivityOnNewIntent(activity, stale)
                // Check before Compose can consume an erroneously accepted id.
                assertNull(app.pendingReplyId.value)
                assertFalse(stale.hasExtra(EXTRA_REPLY_ID))
                assertFalse(stale.hasExtra(EXTRA_REPLY_SESSION))
            }
            instrumentation.waitForIdleSync()
            assertEquals(other, vm.state.value.sessionKey)
            assertNull(app.pendingReplyId.value)
        }
    }
}
