package app.chatme.ui.chat

import app.chatme.markdown.MAX_MATH_CHARS
import android.content.Context
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.ratex.DisplayList
import io.ratex.RaTeXEngine
import io.ratex.RaTeXFontLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil

internal sealed interface MathRenderResult {
    data class Ready(val displayList: DisplayList) : MathRenderResult {
        fun renderer(fontSizePx: Float) = io.ratex.RaTeXRenderer(displayList, fontSizePx, RaTeXFontLoader::getTypeface)
    }
    data class Failed(val reason: String) : MathRenderResult
}

internal val mathCache = LruCache<String, MathRenderResult>(256)

internal suspend fun renderLatexCached(
    context: Context,
    latex: String,
    displayMode: Boolean,
    colorArgb: Int,
    cacheable: Boolean = true,
): MathRenderResult {
    val trimmed = latex.trim()
    if (trimmed.isEmpty()) return MathRenderResult.Failed("公式为空")
    if (trimmed.length > MAX_MATH_CHARS) return MathRenderResult.Failed("公式超过长度限制")
    val key = "$displayMode|$colorArgb|$trimmed"
    mathCache.get(key)?.let { return it }
    val result = withContext(Dispatchers.Default) {
        try {
            RaTeXFontLoader.ensureLoaded(context.applicationContext)
            MathRenderResult.Ready(RaTeXEngine.parseBlocking(trimmed, displayMode, colorArgb))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MathRenderResult.Failed(e.message ?: "公式语法错误")
        }
    }
    if (cacheable) mathCache.put(key, result)
    return result
}

@Composable
internal fun BlockMathView(latex: String, cacheable: Boolean) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val textColor = MaterialTheme.colorScheme.onSurface
    val colorArgb = textColor.toArgb()
    val fontSizePx = with(density) { 18.sp.toPx() }
    var state by remember(latex, colorArgb) { mutableStateOf<MathRenderResult?>(null) }

    LaunchedEffect(latex, colorArgb, cacheable) {
        state = renderLatexCached(context, latex, displayMode = true, colorArgb = colorArgb, cacheable = cacheable)
    }

    when (val current = state) {
        is MathRenderResult.Ready -> {
            val renderer = remember(current.displayList, fontSizePx) {
                current.renderer(fontSizePx)
            }
            val widthDp = with(density) { ceil(renderer.widthPx.toDouble()).toFloat().coerceAtLeast(1f).toDp() }
            val heightDp = with(density) { ceil(renderer.totalHeightPx.toDouble()).toFloat().coerceAtLeast(1f).toDp() }
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Canvas(Modifier.size(width = widthDp, height = heightDp)) {
                    drawIntoCanvas { canvas ->
                        renderer.draw(canvas.nativeCanvas)
                    }
                }
            }
        }
        is MathRenderResult.Failed -> {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f))
                    .padding(10.dp),
            ) {
                Text(
                    "公式解析失败，已显示原文",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SelectionContainer {
                    Text(
                        "\$\$$latex\$\$",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        modifier = Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp),
                    )
                }
            }
        }
        null -> {
            Text(
                "\$\$$latex\$\$",
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
    }
}
