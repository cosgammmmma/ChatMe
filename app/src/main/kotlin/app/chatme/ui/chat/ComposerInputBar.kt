package app.chatme.ui.chat

import app.chatme.ui.theme.chatFill
import app.chatme.ui.theme.rhineBrackets
import app.chatme.runtime.*

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.material3.ColorScheme

@Composable
@NonRestartableComposable
internal fun ComposerInputBar(
    field: Modifier,
    state: ChatState,
    compact: Boolean,
    inline: Boolean,
    imeOpen: Boolean,
    travels: Boolean,
    rhine: Boolean,
    terminal: Boolean,
    colors: ColorScheme,
    steerMode: Boolean,
    otherSessionBusy: Boolean,
    onDraft: (String) -> Unit,
    onSteerInput: (String) -> Unit,
    onSteer: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    val composerShape = when {
        travels -> MaterialTheme.shapes.extraSmall
        rhine -> RoundedCornerShape(10.dp)
        terminal -> CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
        else -> RoundedCornerShape(22.dp)
    }
    val buttonShape = if (travels) MaterialTheme.shapes.extraSmall else ButtonDefaults.shape
    Surface(
        modifier = if (rhine) field.rhineBrackets() else field,
        shape = composerShape,
        color = colors.surface.chatFill(),
        border = BorderStroke(
            1.dp,
            when {
                steerMode -> colors.primary.copy(alpha = 0.72f)
                travels -> colors.outline
                terminal -> colors.primary.copy(alpha = 0.56f)
                else -> colors.outlineVariant.chatFill()
            },
        ),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            val placeholderText = when {
                steerMode && (compact || inline) -> "补充要求或附件…"
                steerMode -> "补充要求或附件（当前步完成后生效）…"
                otherSessionBusy -> "其他会话生成中，可先编辑草稿…"
                rhine -> "输入消息…"
                travels -> "写下消息…"
                else -> "给 meme 发消息"
            }
            TextField(
                value = if (steerMode) state.steerInput else state.draft,
                onValueChange = if (steerMode) onSteerInput else onDraft,
                modifier = Modifier.weight(1f),
                placeholder = { Text(placeholderText, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                maxLines = when { compact -> 1; inline -> 2; imeOpen -> 3; else -> 6 },
                enabled = !state.loading && !state.recovering,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                ),
            )
            Spacer(Modifier.width(4.dp))
            SteerModeControls(
                state = state,
                steerMode = steerMode,
                travels = travels,
                rhine = rhine,
                buttonShape = buttonShape,
                colors = colors,
                onSteer = onSteer,
                onSend = onSend,
                onStop = onStop,
            )
        }
    }
}
