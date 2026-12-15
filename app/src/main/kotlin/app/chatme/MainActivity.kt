package app.chatme

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import app.chatme.ui.ChatMeTheme
import app.chatme.ui.Root

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as ChatMeApp
        setContent {
            LaunchedEffect(Unit) {
                val safe = intent.action == "$packageName.action.SAFE_MODE"
                if (safe) intent.action = android.content.Intent.ACTION_MAIN
                app.plugins.start(safe)
                app.skills.start()
            }
            val dark = app.appearance.mode.isDark(isSystemInDarkTheme())
            LaunchedEffect(dark) {
                val clear = android.graphics.Color.TRANSPARENT
                val bars = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            ChatMeTheme(app.appearance.style, dark) {
                Root(app)
            }
        }
    }
}
