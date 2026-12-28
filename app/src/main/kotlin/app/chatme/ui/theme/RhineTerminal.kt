package app.chatme.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun RhineRule(modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(2.dp)) {
        val w = size.width
        drawRect(RhineTeal)
        drawRect(RhineYellow, size = Size(w * .72f, size.height))
        drawRect(RhineOrange, size = Size(w * .44f, size.height))
    }
}

@Composable
internal fun RhineLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 14.sp,
        letterSpacing = .6.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun RhineMasthead(title: String, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val compact = LocalConfiguration.current.screenWidthDp < 385 * LocalDensity.current.fontScale
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!compact) {
            Box(Modifier.size(30.dp).background(colors.onBackground), contentAlignment = Alignment.Center) {
                Text(
                    "R.", color = colors.background, fontSize = 20.sp, lineHeight = 22.sp,
                    fontWeight = FontWeight.Black, letterSpacing = (-1.6).sp,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
        }
        Column {
            Text(
                title.ifBlank { "RHINE LAB" },
                fontSize = if (compact) 14.sp else 16.sp, lineHeight = 20.sp,
                letterSpacing = if (compact) 0.sp else .45.sp, fontWeight = FontWeight.Black,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            RhineLabel(if (title.isBlank()) "CHATME" else "RHINE LAB")
        }
    }
}

@Composable
internal fun RhineHeading(modifier: Modifier = Modifier) {
    val type = MaterialTheme.typography.headlineLarge.copy(
        fontWeight = FontWeight.Black, fontSize = 38.sp, lineHeight = 44.sp, letterSpacing = (-1.8).sp,
    )
    Box(modifier.padding(bottom = 6.dp)) {
        Text(
            "Terminal",
            Modifier.clearAndSetSemantics {}.graphicsLayer {
                scaleY = -.42f
                translationY = size.height * .49f
                alpha = .095f
            },
            style = type,
        )
        Text("Terminal", style = type)
    }
}

@Composable
internal fun RhineGreeting() {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val scale = LocalDensity.current.fontScale
        if (maxHeight > 390.dp * scale && maxWidth > 300.dp * scale) {
            Column(Modifier.align(Alignment.TopStart).padding(start = 20.dp, top = 12.dp)) {
                RhineLabel("PIONEER PROJECT  /  RESEARCH")
                RhineHeading()
                RhineRule(Modifier.width(152.dp))
            }
        }
        if (maxHeight > 84.dp * scale) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    Icons.Outlined.Terminal, null, Modifier.size(26.dp),
                    tint = MaterialTheme.colorScheme.onBackground.copy(alpha = .65f),
                )
                Text("今天想聊些什么？", fontWeight = FontWeight.Medium, fontSize = 20.sp, lineHeight = 26.sp)
            }
        }
        if (maxHeight > 320.dp * scale) {
            Row(
                Modifier.align(Alignment.BottomStart).padding(start = 20.dp, bottom = 18.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(Modifier.size(width = 4.dp, height = 11.dp).background(RhineOrange))
                RhineLabel("RHINE LAB  /  STRU")
            }
        }
    }
}

internal fun Modifier.rhineTray(colors: ColorScheme) =
    padding(horizontal = 6.dp).background(colors.surfaceContainer, RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))

/** The orange strokes follow only the four rounded corners of the input panel. */
internal fun Modifier.rhineBrackets() = drawWithCache {
    val diameter = 20.dp.toPx()
    val bounds = Size(diameter, diameter)
    val right = size.width - diameter
    val bottom = size.height - diameter
    val edge = Stroke(1.2.dp.toPx())
    onDrawWithContent {
        drawContent()
        drawArc(RhineOrange, 180f, 90f, false, Offset.Zero, bounds, style = edge)
        drawArc(RhineOrange, 270f, 90f, false, Offset(right, 0f), bounds, style = edge)
        drawArc(RhineOrange, 0f, 90f, false, Offset(right, bottom), bounds, style = edge)
        drawArc(RhineOrange, 90f, 90f, false, Offset(0f, bottom), bounds, style = edge)
    }
}
