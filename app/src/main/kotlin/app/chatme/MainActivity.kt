package app.chatme

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import app.chatme.ui.theme.ChatMeTheme
import app.chatme.ui.Root
import app.chatme.runtime.extractShareIntent

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as ChatMeApp
        if (savedInstanceState == null) {
            enqueueShare(app, intent)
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
                Root(app.uiHost)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        enqueueShare(application as ChatMeApp, intent)
    }

    private fun enqueueShare(app: ChatMeApp, incoming: Intent?) {
        val share = extractShareIntent(incoming) ?: return
        app.pendingShare.value = share
        // Clear the delivered share intent so config changes or recents never re-import it.
        setIntent(Intent(this, MainActivity::class.java))
    }
}
