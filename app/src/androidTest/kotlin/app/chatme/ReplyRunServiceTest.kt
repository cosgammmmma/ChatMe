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
import app.chatme.data.LoopPhase
import app.chatme.data.LoopStatus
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
    @Test fun progressClickAndShutdownAreReadOnly() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as ChatMeApp
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
            assertEquals(PackageManager.PERMISSION_GRANTED, app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS))
        }
        val manager = app.getSystemService(NotificationManager::class.java)!!
        fun notification() = manager.activeNotifications.singleOrNull { it.notification.channelId == REPLY_CHANNEL }?.notification
        val activities = app.getSystemService(ActivityManager::class.java)!!
        fun running() = activities.getRunningServices(Int.MAX_VALUE).any { it.service.className == ReplyRunService::class.java.name }
        suspend fun await(condition: () -> Boolean) = withTimeout(10_000) {
            while (!condition()) delay(50)
        }
        assertEquals("", app.storageReady.await())
        // Match consumeIntent's component-only Intent so ActivityScenario tracks lifecycle events after the click.
        val launch = Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ActivityScenario.launch<MainActivity>(launch).use { scenario ->
            val delivered = CompletableFuture<Pair<String?, String?>>()
            lateinit var vm: ChatViewModel
            scenario.onActivity { activity ->
                vm = ViewModelProvider(activity, ChatViewModel.factory(app.uiHost))[ChatViewModel::class.java]
                activity.addOnNewIntentListener {
                    delivered.complete(it.getStringExtra(EXTRA_REPLY_ID) to it.getStringExtra(EXTRA_REPLY_SESSION))
                }
            }
            val state = withTimeout(10_000) { vm.state.first { !it.recovering && !it.loading } }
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
}
