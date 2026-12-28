package app.chatme.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

internal fun Modifier.terminalGrid(color: Color) = drawWithCache {
    val step = 20.dp.toPx()
    val columns = (size.width / step).toInt()
    val rows = (size.height / step).toInt()
    val dots = buildList {
        for (x in 0..columns) {
            for (y in 0..rows) add(Offset((x + .5f) * step, (y + .5f) * step))
        }
    }
    val width = 1.dp.toPx()
    onDrawBehind { drawPoints(dots, PointMode.Points, color, strokeWidth = width) }
}

@Composable
internal fun TerminalWelcome(hasProviders: Boolean, hasModel: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(width = 184.dp, height = 74.dp)) {
            val unit = size.width / 184f
            fun pt(x: Int, y: Int) = Offset(x * unit, y * unit)
            val panel = Path().apply {
                moveTo(61 * unit, 6 * unit); lineTo(119 * unit, 6 * unit); lineTo(131 * unit, 18 * unit)
                lineTo(131 * unit, 60 * unit); lineTo(123 * unit, 68 * unit); lineTo(53 * unit, 68 * unit)
                lineTo(53 * unit, 14 * unit); close()
            }
            drawLine(colors.outlineVariant, pt(4, 37), pt(53, 37), unit)
            drawLine(colors.outlineVariant, pt(131, 37), pt(180, 37), unit)
            drawCircle(colors.secondary, 2 * unit, pt(4, 37))
            drawCircle(colors.secondary, 2 * unit, pt(180, 37))
            drawPath(panel, colors.surface)
            drawPath(panel, colors.primary, style = Stroke(1.5f * unit))
            drawLine(colors.primary, pt(71, 26), pt(83, 37), 3 * unit)
            drawLine(colors.primary, pt(83, 37), pt(71, 48), 3 * unit)
            drawLine(colors.tertiary, pt(90, 48), pt(105, 48), 3 * unit)
        }
        Spacer(Modifier.height(10.dp))
        Text("新对话", style = MaterialTheme.typography.titleLarge)
        Text(
            when {
                !hasProviders -> "在设置中添加服务与模型后即可开始对话"
                !hasModel -> "选择下方的模型，开始对话"
                else -> "在下方输入第一条消息"
            },
            Modifier.padding(top = 4.dp),
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
