package app.chatme.ui.theme

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.graphics.withSave
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun RhineWatermark(
    modifier: Modifier,
    animate: Boolean,
    miniature: Boolean = false,
    colors: ColorScheme = MaterialTheme.colorScheme,
) {
    // Only the empty chat needs a frame clock. The transcript, settings and
    // style picker keep a still print with no animation or pointer handlers.
    val cycle = if (animate) {
        rememberInfiniteTransition(label = "Pioneer").animateFloat(
            0f, 1f, infiniteRepeatable(tween(12500, easing = LinearEasing)), label = "Fold cycle",
        )
    } else null
    val opacity by animateFloatAsState(
        if (miniature) .65f else if (animate) .16f else .066f, tween(500), label = "Watermark opacity",
    )
    val ink = colors.onBackground
    Box(modifier.clipToBounds().instrumentGrid(ink), contentAlignment = Alignment.Center) {
        Box(
            Modifier.widthIn(max = 650.dp).fillMaxSize()
                .graphicsLayer { alpha = opacity }
                .drawWithCache {
                    val ribbon = FoldedRibbon(ink)
                    val scale = minOf(size.width / 372f, size.height / 192f)
                    onDrawBehind {
                        if (scale > 0) drawIntoCanvas { canvas ->
                            canvas.nativeCanvas.withSave {
                                translate(size.width / 2, size.height / 2)
                                scale(scale, scale)
                                ribbon.render(this, cycle?.value ?: .18f)
                            }
                        }
                    }
                },
        )
    }
}

private fun Modifier.instrumentGrid(ink: Color) = drawWithCache {
    val grid = ink.copy(alpha = .026f)
    val tick = ink.copy(alpha = .15f)
    val cell = 32.dp.toPx()
    val radius = minOf(size.width * .22f, 108.dp.toPx())
    val origin = Offset(size.width * .977f, size.height * .86f)
    val ring = Stroke(.75.dp.toPx())
    val dash = Stroke(.6.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx())))
    onDrawBehind {
        for (column in 0..(size.width / cell).toInt()) {
            val x = column * cell
            drawLine(grid, Offset(x, 0f), Offset(x, size.height), 1f)
        }
        for (row in 0..(size.height / cell).toInt()) {
            val y = row * cell
            drawLine(grid, Offset(0f, y), Offset(size.width, y), 1f)
        }
        val x = size.width - 10.dp.toPx()
        for (i in 1..(size.height / (cell / 3f)).toInt()) {
            val y = i * cell / 3f
            val w = if (i % 5 == 0) 10.dp else 4.dp
            drawLine(tick, Offset(x - w.toPx(), y), Offset(x, y), 1f)
        }
        drawCircle(tick, radius, origin, style = ring)
        drawCircle(tick, radius * .83f, origin, style = dash)
    }
}

/**
 * The strip follows a figure eight. Each segment has two projected edges
 * perpendicular to its tangent. Alternate pleats turn toward the light and
 * then settle into one flat band. Drawing from the right extremity keeps the
 * foreground crossing continuous.
 */
private class FoldedRibbon(ink: Color) {
    private val count = 160
    private val face = Path()
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink.toArgb() }
    private val axis = Array(count) { i ->
        val t = (2 * PI * i / count + PI / 2).toFloat()
        val s = sin(t)
        val c = cos(t)
        Offset(146f * s / (1 + .32f * c * c), 75f * sin(2f * t) / (1 + .36f * c * c))
    }
    private val normals = Array(count) { i ->
        val tangent = axis[(i + 1) % count] - axis[(i + count - 1) % count]
        Offset(-tangent.y, tangent.x) / tangent.getDistance()
    }
    private val a = FloatArray(count * 2)
    private val b = FloatArray(count * 2)
    private val light = IntArray(count)

    private fun ease(t: Float): Float {
        val s = t.coerceIn(0f, 1f)
        return s * s * (3 - 2 * s)
    }

    fun render(canvas: Canvas, time: Float) {
        val flat = ease((time - .34f) / .135f) * ease((.96f - time) / .14f)
        val turn = (time * 4 * PI).toFloat()
        for (i in 0 until count) {
            val angle = (4 * PI * i / count).toFloat() - turn
            val side = if (i % 2 == 0) 1f else -1f
            val fold = (1f - flat) * side
            val spread = 14f + 4f * flat + (1f - flat) * 5f * abs(cos(angle))
            val normal = normals[i]
            val middle = axis[i] + normal * (fold * 3f * cos(angle))
            val edge = normal * spread + Offset(-normal.y, normal.x) * (fold * 3.6f * sin(angle))
            a[2 * i] = middle.x - edge.x
            a[2 * i + 1] = middle.y - edge.y
            b[2 * i] = middle.x + edge.x
            b[2 * i + 1] = middle.y + edge.y
            light[i] = (158 + 88 * flat + (1 - flat) * 39 * sin(angle) + 45 * fold * cos(angle)).toInt()
        }
        brush.style = Paint.Style.FILL
        val gap = (time * 2 * count).toInt()
        for (i in 0 until count) {
            val j = (i + 1) % count
            val distance = (i - gap + count * 2) % count
            if (distance < 4 * flat && flat > .8f) continue
            face.rewind()
            face.moveTo(a[i * 2], a[i * 2 + 1])
            face.lineTo(a[j * 2], a[j * 2 + 1])
            face.lineTo(b[j * 2], b[j * 2 + 1])
            face.lineTo(b[i * 2], b[i * 2 + 1])
            face.close()
            brush.alpha = light[i]
            canvas.drawPath(face, brush)
        }
        if (flat > 0f) {
            brush.alpha = (flat * 255).toInt()
            brush.strokeWidth = 6f
            canvas.withSave {
                translate(-91f, 0f)
                rotate(90 * flat)
                scale(flat, flat)
                drawLine(-13f, 0f, 13f, 0f, brush)
                drawLine(0f, -13f, 0f, 13f, brush)
            }
            canvas.drawLine(91 - flat * 13, 0f, 91 + flat * 13, 0f, brush)
        }
    }
}
