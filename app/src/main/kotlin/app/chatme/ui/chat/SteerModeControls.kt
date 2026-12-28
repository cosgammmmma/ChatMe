package app.chatme.ui.chat

import app.chatme.ui.theme.chatFill
import app.chatme.runtime.*

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Shape

@Composable
@NonRestartableComposable
internal fun SteerModeControls(
    state: ChatState,
    steerMode: Boolean,
    travels: Boolean,
    rhine: Boolean,
    buttonShape: Shape,
    colors: ColorScheme,
    onSteer: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    when {
        steerMode -> {
            Button(
                onClick = onSteer,
                shape = buttonShape,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.padding(bottom = 4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (rhine) colors.onBackground else colors.primary.chatFill(),
                    contentColor = if (rhine) colors.background else colors.onPrimary,
                    disabledContainerColor = colors.onSurface.copy(alpha = .12f).chatFill(),
                ),
                enabled = (state.steerInput.isNotBlank() || state.steerPending.isNotEmpty()) && !state.loading && !state.recovering && !state.importing,
            ) { Text("追加", maxLines = 1) }
            Spacer(Modifier.width(4.dp))
            Button(
                onClick = onStop,
                shape = buttonShape,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.padding(bottom = 4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.error.chatFill(),
                    contentColor = colors.onError,
                ),
            ) { Text("停止", maxLines = 1) }
        }
        state.sending -> {
            Button(
                onClick = onStop,
                shape = buttonShape,
                modifier = Modifier.padding(bottom = 4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.error.chatFill(),
                    contentColor = colors.onError,
                ),
            ) { Text("停止", maxLines = 1) }
        }
        else -> {
            Button(
                onClick = onSend,
                shape = buttonShape,
                contentPadding = if (travels || rhine) PaddingValues(10.dp) else ButtonDefaults.ContentPadding,
                modifier = Modifier.padding(bottom = 4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (rhine) colors.onBackground else colors.primary.chatFill(),
                    contentColor = if (rhine) colors.background else colors.onPrimary,
                    disabledContainerColor = colors.onSurface.copy(alpha = .12f).chatFill(),
                ),
                enabled = (state.draft.isNotBlank() || state.pending.isNotEmpty()) && !state.loading && !state.recovering && !state.importing,
            ) {
                if (travels || rhine) Icon(Icons.AutoMirrored.Outlined.Send, "发送", Modifier.size(20.dp))
                else Text("发送")
            }
        }
    }
}
