package app.chatme.ui.theme

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun TravelsMasthead(title: String, modifier: Modifier) {
    val compact = LocalConfiguration.current.screenWidthDp - 230 < 128 * LocalDensity.current.fontScale
    Column(modifier) {
        Text(
            title.ifBlank { "CHATME" },
            fontWeight = FontWeight.Bold,
            fontSize = if (compact) 14.sp else 17.sp,
            lineHeight = 22.sp,
            letterSpacing = if (title.isBlank() && !compact) 3.sp else .4.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            if (compact) "众生行迹" else "THE MASSES’ TRAVELS",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 8.sp,
            lineHeight = 12.sp,
            letterSpacing = 1.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun TravelsImprint(text: String, modifier: Modifier = Modifier) {
    val blue = MaterialTheme.colorScheme.primary
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = blue, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.8.sp)
        Spacer(Modifier.width(10.dp))
        Canvas(Modifier.size(18.dp)) {
            val r = size.minDimension * .5f
            drawCircle(blue, r * .7f, style = Stroke(.7.dp.toPx()))
            drawCircle(blue, r * .22f)
            drawLine(blue, Offset(r, 0f), Offset(r, r * 2), .7.dp.toPx())
            drawLine(blue, Offset(0f, r), Offset(r * 2, r), .7.dp.toPx())
        }
    }
}

@Composable
internal fun TravelsRule() {
    val colors = MaterialTheme.colorScheme
    Canvas(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp)) {
        drawLine(colors.outlineVariant, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx())
        drawLine(colors.primary, Offset.Zero, Offset(28.dp.toPx(), 0f), 1.5.dp.toPx())
    }
}

@Composable
internal fun BlueprintSwitch(blueprint: Boolean, onClick: () -> Unit) {
    TextButton(onClick, Modifier.padding(end = 12.dp), shape = RectangleShape) {
        Icon(Icons.Outlined.Layers, null, Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(if (blueprint) "彩色图版" else "构造线", style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun TravelsWelcome(blueprint: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Crossfade(
            blueprint, Modifier.widthIn(max = 540.dp).fillMaxSize(),
            tween(420), label = "Travels plate",
        ) { drawing ->
            TravelsPlate(colors, drawing, Modifier.fillMaxSize())
        }
    }
}
