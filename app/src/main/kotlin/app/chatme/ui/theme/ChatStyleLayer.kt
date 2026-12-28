package app.chatme.ui.theme

import android.graphics.BitmapFactory
import android.graphics.Typeface
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalChatOpacity = staticCompositionLocalOf { 1f }
internal val LocalBubbleColor = staticCompositionLocalOf { Color.Unspecified }

@Composable
internal fun Color.chatFill(): Color = copy(alpha = alpha * LocalChatOpacity.current)

@Composable
internal fun ChatStyleLayer(
    appearance: Appearance,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val custom = appearance.style == UiStyle.CUSTOM
    val wallpaper = appearance.wallpaper.takeIf { custom }
    val fontFile = appearance.font.takeIf { custom }
    var loadedImage by remember(wallpaper) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(wallpaper) {
        if (wallpaper != null) loadedImage = withContext(Dispatchers.IO) {
            BitmapFactory.decodeFile(wallpaper.path)?.asImageBitmap()
        }
    }
    var loadedFont by remember(fontFile) { mutableStateOf<FontFamily?>(null) }
    LaunchedEffect(fontFile) {
        if (fontFile != null) loadedFont = withContext(Dispatchers.IO) {
            Typeface.Builder(fontFile).build()?.let { FontFamily(it) }
        }
    }
    val wallpaperImage = loadedImage
    val family = loadedFont
    val base = MaterialTheme.colorScheme.background
    val opacity = if (wallpaperImage == null) 1f else 1f - appearance.transparency / 100f
    val bubble = appearance.bubbleRgb?.takeIf { custom }?.let { Color(it or 0xff000000.toInt()) } ?: Color.Unspecified
    val type = MaterialTheme.typography
    val chatType = remember(type, family) {
        if (family == null) {
            type
        } else {
            type.copy(
                bodyLarge = type.bodyLarge.copy(fontFamily = family),
                bodyMedium = type.bodyMedium.copy(fontFamily = family),
                bodySmall = type.bodySmall.copy(fontFamily = family),
            )
        }
    }
    Box(modifier.background(base)) {
        if (wallpaperImage != null) {
            Image(wallpaperImage, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            Box(Modifier.matchParentSize().background(base.copy(alpha = opacity)))
        }
        CompositionLocalProvider(LocalChatOpacity provides opacity, LocalBubbleColor provides bubble) {
            MaterialTheme(typography = chatType) {
                ProvideTextStyle(chatType.bodyLarge, content)
            }
        }
    }
}
