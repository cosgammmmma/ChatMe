package app.chatme.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

internal fun hexColor(rgb: Int) = "#%06X".format(rgb and 0xffffff)

internal fun parseBubbleColor(input: String): Int? {
    val hex = input.trim().removePrefix("#")
    return if (hex.length == 6 && hex.all { it in "0123456789abcdefABCDEF" }) hex.toInt(16) else null
}

@Composable
internal fun BubbleColorDialog(initial: Color, onDismiss: () -> Unit, onApply: (Int) -> Unit) {
    val initialHsv = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(initial.toArgb(), it) } }
    var hue by rememberSaveable { mutableFloatStateOf(initialHsv[0]) }
    var saturation by rememberSaveable { mutableFloatStateOf(initialHsv[1]) }
    var value by rememberSaveable { mutableFloatStateOf(initialHsv[2]) }
    var hex by rememberSaveable { mutableStateOf(hexColor(initial.toArgb())) }
    fun pick(h: Float, s: Float, v: Float) {
        hue = h
        saturation = s
        value = v
        hex = hexColor(Color.hsv(h, s, v).toArgb())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("气泡颜色") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BoxWithConstraints(
                    Modifier
                        .fillMaxWidth()
                        .height(148.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .semantics { contentDescription = "饱和度和明度调色盘" }
                        .background(Brush.horizontalGradient(listOf(Color.White, Color.hsv(hue, 1f, 1f))))
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                        .pointerInput(hue) {
                            fun update(position: Offset) {
                                pick(
                                    hue,
                                    (position.x / size.width).coerceIn(0f, 1f),
                                    1f - (position.y / size.height).coerceIn(0f, 1f),
                                )
                            }
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                down.consume()
                                update(down.position)
                                do {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    update(change.position)
                                    change.consume()
                                } while (change.pressed)
                            }
                        },
                ) {
                    val x = maxWidth * saturation - 7.dp
                    val y = maxHeight * (1f - value) - 7.dp
                    Box(
                        Modifier
                            .offset { IntOffset(x.roundToPx(), y.roundToPx()) }
                            .size(14.dp)
                            .border(2.dp, Color.White, CircleShape)
                            .padding(2.dp)
                            .border(1.dp, Color.Black, CircleShape),
                    )
                }
                Text("色相", style = MaterialTheme.typography.labelLarge)
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(CircleShape)
                            .background(Brush.horizontalGradient((0..6).map { Color.hsv(it * 60f, 1f, 1f) })),
                    )
                    Slider(
                        value = hue,
                        onValueChange = { pick(it, saturation, value) },
                        valueRange = 0f..360f,
                        modifier = Modifier.semantics { contentDescription = "色相" },
                        colors = SliderDefaults.colors(
                            thumbColor = Color.hsv(hue, 1f, 1f),
                            activeTrackColor = Color.Transparent,
                            inactiveTrackColor = Color.Transparent,
                        ),
                    )
                }
                OutlinedTextField(
                    value = hex,
                    onValueChange = { input ->
                        hex = input
                        parseBubbleColor(input)?.let {
                            val hsv = FloatArray(3)
                            android.graphics.Color.colorToHSV(it or 0xff000000.toInt(), hsv)
                            hue = hsv[0]
                            saturation = hsv[1]
                            value = hsv[2]
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("色号 #RRGGBB") },
                    singleLine = true,
                    isError = parseBubbleColor(hex) == null,
                    trailingIcon = {
                        Box(
                            Modifier
                                .size(24.dp)
                                .background(Color.hsv(hue, saturation, value), CircleShape)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                        )
                    },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { parseBubbleColor(hex)?.let(onApply) },
                enabled = parseBubbleColor(hex) != null,
            ) { Text("应用") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
