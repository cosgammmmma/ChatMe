package app.chatme

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import app.chatme.ui.theme.ChatMeTheme
import app.chatme.ui.Root
import app.chatme.runtime.extractShareIntent

class MainActivity : ComponentActivity() {
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private var requestedNotifications = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as ChatMeApp
        if (savedInstanceState == null) {
            consumeIntent(app, intent)
        }
        lifecycleScope.launch {
            // Ignore the initial snapshot (including rotation) and never replay a background claim.
            app.db.admission.active.drop(1).collect { run ->
                if (run == null || lifecycle.currentState != Lifecycle.State.RESUMED) return@collect
                try {
                    startForegroundService(Intent(this@MainActivity, ReplyRunService::class.java)
                        .putExtra(EXTRA_REPLY_ID, run.replyId))
                } catch (e: IllegalStateException) {
                    // Android may revoke foreground eligibility between the check and the IPC.
                    android.util.Log.w("ReplyRunService", "Foreground start denied", e)
                    return@collect
                }
                if (Build.VERSION.SDK_INT >= 33 && !requestedNotifications &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    requestedNotifications = true
                    notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
        setContent {
            LaunchedEffect(Unit) {
                app.skills.start()
            }
            val dark = app.appearance.mode.isDark(isSystemInDarkTheme())
            LaunchedEffect(dark) {
                val clear = android.graphics.Color.TRANSPARENT
                val bars = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            ChatMeTheme(app.appearance.style, dark) {
                Root(app.uiHost, app.pendingReplyId)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeIntent(application as ChatMeApp, intent)
    }

    private fun consumeIntent(app: ChatMeApp, incoming: Intent?) {
        if (incoming?.hasExtra(EXTRA_REPLY_ID) == true) {
            val id = incoming.getStringExtra(EXTRA_REPLY_ID)
            val session = incoming.getStringExtra(EXTRA_REPLY_SESSION)
            incoming.removeExtra(EXTRA_REPLY_ID)
            incoming.removeExtra(EXTRA_REPLY_SESSION)
            setIntent(Intent(this, MainActivity::class.java))
            val run = app.db.admission.active.value ?: return
            if (run.replyId == id && run.session == session) app.pendingReplyId.value = id
            return
        }
        enqueueShare(app, incoming)
    }

    private fun enqueueShare(app: ChatMeApp, incoming: Intent?) {
        val share = extractShareIntent(incoming) ?: return
        app.pendingShare.value = share
        // Clear the delivered share intent so config changes or recents never re-import it.
        setIntent(Intent(this, MainActivity::class.java))
    }
}
