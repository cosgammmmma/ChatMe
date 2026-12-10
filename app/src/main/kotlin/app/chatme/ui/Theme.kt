package app.chatme.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Ink = Color(0xFF1C1C1E)
private val Paper = Color(0xFFF7F7F8)
private val Blue = Color(0xFF4D6BFE)

@Composable
fun ChatMeTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = if (dark) {
            darkColorScheme(primary = Blue, background = Color(0xFF212121), surface = Color(0xFF2B2B2B))
        } else {
            lightColorScheme(primary = Blue, onPrimary = Color.White, background = Paper, surface = Color.White, onSurface = Ink)
        },
        content = content,
    )
}
