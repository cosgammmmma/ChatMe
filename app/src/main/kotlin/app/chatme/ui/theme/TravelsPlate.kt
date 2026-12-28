package app.chatme.ui.theme

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser
import androidx.core.graphics.withSave
import kotlin.math.cos
import kotlin.math.sin

/** All layers share a 380 × 350 frame. Keep the recorded paths through
 * transitions, keyboard resizing and draft edits. */
@Composable
internal fun TravelsPlate(
    colors: ColorScheme,
    blueprint: Boolean,
    modifier: Modifier,
    miniature: Boolean = false,
) {
    val layers = remember(colors, blueprint) {
        listOf(
            record(colors, blueprint) { backdrop() },
            record(colors, blueprint) { dial() },
            record(colors, blueprint) { medallion(); halo() },
            record(colors, blueprint) { dispatches(); flock(); if (blueprint) measurements() },
        )
    }
    val entrance = remember { Animatable(if (miniature) 1f else 0f) }
    if (!miniature) LaunchedEffect(entrance) {
        entrance.animateTo(1f, tween(720))
    }
    Box(modifier.clipToBounds().drawWithCache {
        val scale = minOf(size.width / 380f, size.height / 350f) * if (miniature) 1.17f else 1f
        onDrawBehind {
            val offset = 1f - entrance.value
            if (scale > 0f) drawIntoCanvas { target ->
                target.nativeCanvas.withSave {
                    translate(size.width / 2f, size.height / 2f)
                    scale(scale, scale)
                    layers.forEachIndexed { index, picture ->
                        withSave {
                            when (index) {
                                1 -> rotate(offset * -22f)
                                2 -> scale(1f - .12f * offset, 1f - .12f * offset)
                                3 -> translate(-12f * offset, 15f * offset)
                            }
                            translate(-190f, -175f)
                            drawPicture(picture)
                        }
                    }
                }
            }
        }
    })
}

private fun record(colors: ColorScheme, plan: Boolean, draw: Plate.() -> Unit): Picture {
    val picture = Picture()
    val canvas = picture.beginRecording(380, 350)
    canvas.translate(190f, 175f)
    Plate(canvas, colors, plan).apply(draw)
    picture.endRecording()
    return picture
}

internal fun Modifier.travelPostmark(colors: ColorScheme) = clipToBounds().drawWithCache {
    val mark = record(colors, true) { postmark() }
    val zoom = minOf(size.width, 360.dp.toPx()) / 570f
    onDrawBehind {
        if (zoom > 0f) drawIntoCanvas { target ->
            target.nativeCanvas.withSave {
                translate(size.width - 250f * zoom, size.height - 179f * zoom)
                scale(zoom, zoom)
                drawPicture(mark)
            }
        }
    }
}

private class Plate(private val c: Canvas, colors: ColorScheme, private val plan: Boolean) {
    private val dark = colors.background.luminance() < .5f
    private val ink = colors.onBackground
    private val blue = colors.primary
    private val paper = colors.background
    private val disc = if (dark) Color(0xFF4969DF) else Color(0xFF3959C6)
    private val silver = Color(0xFFC3D1FF)
    private val light = if (plan) blue else Color.White
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mono = Typeface.create("monospace", Typeface.BOLD)

    private fun paint(color: Color, width: Float = 0f): Paint = pen.apply {
        this.color = color.toArgb()
        strokeWidth = width
        style = if (width > 0f) Paint.Style.STROKE else Paint.Style.FILL
    }

    private fun line(x: Float, y: Float, x2: Float, y2: Float, color: Color, w: Float = .65f) =
        c.drawLine(x, y, x2, y2, paint(color, w))

    private fun circle(x: Float, y: Float, radius: Float, color: Color, w: Float = 0f) =
        c.drawCircle(x, y, radius, paint(color, w))

    private fun path(data: String, color: Color, w: Float = 0f) =
        c.drawPath(PathParser.createPathFromPathData(data), paint(color, w))

    private fun type(color: Color, size: Float) = paint(color).apply {
        typeface = mono
        textSize = size
        letterSpacing = .11f
    }

    private fun caption(text: String, x: Float, y: Float, color: Color = ink, size: Float = 6f) =
        c.drawText(text, x, y, type(color, size))

    private fun cross(x: Float, y: Float, r: Float, color: Color) {
        line(x - r, y, x + r, y, color)
        line(x, y - r, x, y + r, color)
        circle(x, y, r * .6f, color, .45f)
    }

    private fun glint(x: Float, y: Float, r: Float, color: Color) = c.withSave {
        translate(x, y)
        scale(r / 9, r / 9)
        path("M0 -10 Q1 -1 8 0 Q1 1 0 10 Q-1 1 -8 0 Q-1 -1 0 -10 Z", color)
    }

    fun postmark() {
        val tint = blue.copy(alpha = .09f)
        circle(0f, 0f, 141f, tint, 1.5f)
        circle(0f, 0f, 110f, tint, 1f)
        circle(0f, 0f, 103f, tint, 2f)
        repeat(36) {
            c.rotate(10f)
            circle(0f, -129f, 2f, tint)
        }
        path("M-62 -28 L42 -62 L-22 -10 L-38 22 L-35 -5 Z M-38 22 L-22 -10 L6 2 L42 -62", tint, 2f)
        glint(-5f, -78f, 10f, tint)
        glint(-82f, -46f, 5f, tint)
    }

    fun backdrop() {
        val faint = blue.copy(alpha = if (plan) .1f else .052f)
        // A receding colonnade behind the registration marks.
        for (i in 0..5) {
            val x = -188f + i * 34
            val y = -92f + i * 14
            val arch = Path().apply {
                moveTo(x, 134f)
                lineTo(x, y)
                quadTo(x + 1, y - 32, x + 17, y - 49)
                quadTo(x + 33, y - 32, x + 34, y)
                lineTo(x + 34, 128f)
            }
            c.drawPath(arch, paint(faint, 4f))
            line(x + 4, y, x + 4, 115f, faint, 1f)
        }
        for (s in listOf(-1f, 1f)) {
            val x = 143f * s
            val y = 144f * s
            line(-175f, y, 169f, y, ink.copy(alpha = .18f), .45f)
            line(x, -164f, x, 158f, ink.copy(alpha = .16f), .45f)
            for (v in listOf(-1f, 1f)) {
                line(x, v * 144f, x - s * 10, v * 144f, ink, 1f)
                line(x, v * 144f, x, v * 133f, ink, 1f)
            }
            cross(s * 170, -s * 119, 5f, blue)
        }
        // Off-register halftone patches.
        for (row in 0..18) for (col in 0..17) {
            val d = (row - 9) * (row - 9) + (col - 8) * (col - 8)
            if (d < 83) {
                val radius = (1f - d / 84f) * 1.4f
                circle(-160f + 6 * col, 29f + row * 6, radius, ink.copy(alpha = .37f))
                circle(66f + 6 * col, -147f + row * 6, radius, blue.copy(alpha = .42f))
            }
        }
        val subtle = blue.copy(alpha = .19f)
        c.drawArc(-201f, -166f, 201f, 236f, 207f, 135f, false, paint(subtle, .65f))
        c.drawArc(-198f, -165f, 198f, 232f, 229f, 91f, false, paint(subtle, .35f))
        c.withSave {
            rotate(-28f)
            drawOval(-221f, -51f, 221f, 51f, paint(subtle, 1.2f))
            drawOval(-212f, -47f, 212f, 47f, paint(subtle, .5f))
        }
    }

    fun dial() {
        val hair = ink.copy(alpha = .45f)
        circle(0f, 0f, 141f, blue.copy(alpha = .35f), .55f)
        circle(1f, 0f, 111f, hair, .65f)
        circle(0f, 0f, 108f, hair, .35f)
        repeat(120) { i ->
            val a = Math.PI * i / 60
            val x = cos(a).toFloat()
            val y = sin(a).toFloat()
            val major = i % 5 == 0
            val length = when {
                i % 15 == 0 -> 39f
                major -> 18f
                else -> 4f
            }
            line(109 * x, 109 * y, (109 + length) * x, (109 + length) * y,
                if (major) ink.copy(alpha = .72f) else hair, if (major) .95f else .44f)
            circle(x * 134, y * 134, if (major) 1.25f else .62f, blue.copy(alpha = .72f))
        }
        val ring = Path().apply { addCircle(0f, 0f, 97f, Path.Direction.CW) }
        val imprint = type(if (plan) blue else ink, 5.8f)
        c.drawTextOnPath("C O R R E S P O N D E N C E     /     C H A T M E", ring, 16f, 0f, imprint)
        c.drawTextOnPath("T H E   M A S S E S ’   T R A V E L S", ring, 313f, 0f, imprint)
        c.drawArc(-122f, -122f, 122f, 122f, 111f, 60f, false, paint(blue.copy(alpha = .64f), 3f))
        c.drawArc(-122f, -122f, 122f, 122f, 12f, 23f, false, paint(ink, 1.6f))
        cross(-138f, -52f, 6f, ink)
        cross(152f, 83f, 6f, blue)
        glint(-109f, 78f, 10f, ink)
        glint(118f, -4f, 12f, blue)
    }

    fun medallion() {
        circle(1.8f, 2.2f, 86f, ink.copy(alpha = .17f))
        circle(0f, 0f, 86f, if (plan) paper else disc)
        circle(0f, 0f, 86f, if (plan) blue else ink, .9f)
        circle(-1f, .4f, 83.5f, light.copy(alpha = .46f), .5f)
        for (row in -13..13) for (col in -13..13) {
            if (row * row + col * col < 181) {
                circle(col * 6f, row * 6f, .52f, light.copy(alpha = .36f))
            }
        }
        // Compass and the two creases of a letter folded into flight.
        val wire = light.copy(alpha = .7f)
        circle(0f, 0f, 44f, wire, .5f)
        circle(0f, 0f, 39.5f, wire, .75f)
        line(-67f, 0f, 67f, 0f, wire, .6f)
        line(0f, -69f, 0f, 69f, wire, .6f)
        line(-41f, -41f, 41f, 41f, wire, .5f)
        line(-46f, 46f, 46f, -46f, wire, .5f)
        val sheen = if (plan) blue else silver
        path("M-115 63 C-13 34 53 -29 122 -68 C65 -40 -14 39 -115 63Z", sheen)
        glint(0f, -58f, 8f, light)
        glint(-44f, 35f, 5f, light)
        c.withSave {
            rotate(-9f)
            val stroke = if (plan) 1f else 0f
            path("M-56 -9 L58 -31 L-18 9Z", light, stroke)
            path("M-18 9 L58 -31 L-12 34Z", sheen, stroke)
            path("M-12 34 L-6 12 L10 18Z", if (plan) blue else Color(0xFF152D76), stroke)
            path("M-8 11 L58 -31 L23 34Z", light, stroke)
        }
    }

    fun halo() {
        c.withSave {
            rotate(6f)
            val halo = Path().apply {
                addOval(-72f, -118f, 74f, -85f, Path.Direction.CW)
                addOval(-64f, -115f, 66f, -89f, Path.Direction.CCW)
            }
            if (!plan) drawPath(halo, paint(disc))
            drawPath(halo, paint(ink, .85f))
            drawOval(-72f, -119.5f, 74f, -85.5f, paint(blue, .6f))
            line(0f, -129f, 0f, -93f, ink.copy(alpha = .4f))
        }
        glint(-64f, -112f, 9f, blue)
    }

    fun dispatches() {
        // A dispatch slip, an envelope and a perforated ticket.
        c.withSave {
            translate(-155f, 18f)
            rotate(-6f)
            drawRect(2f, 3f, 76f, 37f, paint(blue.copy(alpha = .25f)))
            drawRect(0f, 0f, 73f, 34f, paint(paper))
            drawRect(0f, 0f, 73f, 34f, paint(blue, .9f))
            line(0f, 9f, 73f, 9f, blue)
            caption("■  LETTER  /  01", 3f, 6.5f, ink, 5f)
            caption("×", 65f, 7f, blue)
            repeat(3) { index ->
                val y = 14f + index * 6f
                line(5f, y, listOf(34f, 63f, 47f)[index], y, ink.copy(alpha = .47f), 1.8f)
            }
            glint(66f, 29f, 5f, ink)
        }
        c.withSave {
            translate(74f, 111f)
            rotate(5f)
            drawRect(0f, 0f, 80f, 28f, paint(paper))
            drawRect(0f, 0f, 80f, 28f, paint(blue, .8f))
            caption("CHATME  /  POST", 4f, 9f, blue, 6.5f)
            line(3f, 12f, 76f, 12f, blue)
            var l = 4f
            for (w in "13112111321121421121") {
                line(l, 15f, l, 24f, ink, w.digitToInt() * .73f)
                l += w.digitToInt() + 1f
            }
            glint(69f, 19f, 5f, blue)
        }
        for ((x, y, angle) in listOf(Triple(80f, -63f, 11f), Triple(-100f, -59f, -18f), Triple(97f, 65f, 16f))) {
            c.withSave {
                translate(x, y)
                rotate(angle)
                drawRect(-10f, -6f, 10f, 6f, paint(paper))
                drawRect(-10f, -6f, 10f, 6f, paint(blue, .8f))
                path("M-10 -6 L0 2 L10 -6 M-10 6 L-3 0 M10 6 L3 0", blue, .7f)
            }
        }
        for (i in 0..14) {
            val x = if (i < 7) -125f + 5 * (i % 4) else 118f + 5 * (i % 3)
            val y = if (i < 7) -29f + 5 * ((i * 3) % 5) else 32f + 5 * ((i * 7) % 6)
            c.drawRect(x, y, x + 4.5f, y + 4.5f, paint(
                when (i % 3) { 0 -> blue; 1 -> ink; else -> silver },
                if (i % 2 == 0 || plan) .6f else 0f,
            ))
        }
    }

    fun flock() {
        fun bird(x: Float, y: Float, scale: Float, angle: Float, color: Color, outlined: Boolean) =
            c.withSave {
                translate(x, y)
                rotate(angle)
                scale(scale, scale)
                val wings = "M-20 9 L-9 2 Q-18 -1 -22 -14 Q-13 -8 -8 -8 Q-1 -8 3 -1 " +
                    "Q6 -14 20 -18 Q14 -13 12 -3 Q16 -6 18 -3 L22 -3 L17 -1 " +
                    "Q11 7 -4 6 L-16 14 L-14 9 Z"
                if (outlined) path(wings, paper)
                path(wings, color, if (outlined || plan) 1.4f else 0f)
            }
        bird(134f, -103f, 1.23f, -16f, if (dark) blue else disc, false)
        bird(91f, -81f, .62f, 12f, ink, false)
        bird(161f, -58f, .73f, 20f, blue, true)
        bird(78f, -135f, .48f, -12f, ink, false)
        bird(-108f, -96f, .82f, -8f, blue, true)
        bird(-63f, 106f, .48f, 14f, ink, false)
        bird(-126f, 120f, .92f, -16f, blue, false)
        glint(56f, 111f, 7f, ink)
    }

    fun measurements() {
        line(-86f, -20f, -86f, 162f, blue)
        line(86f, -20f, 86f, 162f, blue)
        line(-86f, 155f, 86f, 155f, blue)
        caption("Ø 172", -15f, 166f, blue, 8f)
        for (x in listOf(-86f, 86f)) {
            line(x - 4f, 159f, x + 4f, 151f, blue, 1.1f)
            cross(x, 0f, 5f, blue)
        }
        line(0f, 0f, 114f, -114f, blue)
        c.drawArc(-61f, -61f, 61f, 61f, -45f, 45f, false, paint(blue, 1f))
        caption("45°", 65f, -23f, blue, 8f)
    }
}
