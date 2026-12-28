package app.chatme.ui.chat

import app.chatme.ui.theme.ModelAvatar
import app.chatme.ui.theme.rhineTray
import app.chatme.runtime.*

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.data.gearsOf
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.material3.ColorScheme

@Composable
@NonRestartableComposable
internal fun ComposerTools(
    bar: Modifier,
    state: ChatState,
    rhine: Boolean,
    inline: Boolean,
    colors: ColorScheme,
    steerMode: Boolean,
    onPickImage: () -> Unit,
    onPickFile: () -> Unit,
    onCycleEffort: () -> Unit,
    onPickModel: () -> Unit,
) {
    val model = state.model
    val routeMode = state.routeMode
    Row(
        bar.then(if (rhine && !inline) Modifier.rhineTray(colors) else Modifier).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            enabled = !state.loading && !state.recovering && !state.importing,
            onClick = onPickImage,
        ) {
            Icon(Icons.Default.Image, if (steerMode) "追加图片" else "加载图片")
        }
        IconButton(
            enabled = !state.loading && !state.recovering && !state.importing,
            onClick = onPickFile,
        ) {
            Icon(Icons.Default.AttachFile, if (steerMode) "追加文件" else "加载文件")
        }
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            val showGear = state.routeModeId != null || (model != null && gearsOf(model).size > 1)
            if (showGear) {
                TextButton(
                    onClick = onCycleEffort,
                    enabled = !state.loading,
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) {
                    Text(
                        state.activeGearLabel,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val modelLabel = when {
                state.routeModeId != null -> routeMode?.name ?: "模式已删除"
                model != null -> if (state.sending) "下轮 · ${model.displayName}" else model.displayName
                else -> "选择模型"
            }
            TextButton(
                onClick = onPickModel,
                enabled = !state.loading,
                modifier = Modifier.weight(1f, fill = false),
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) {
                if (state.routeModeId != null) {
                    Icon(Icons.AutoMirrored.Outlined.AltRoute, null, Modifier.size(18.dp))
                } else if (model != null) {
                    ModelAvatar(state.providerName, 22.dp)
                }
                Text(
                    modelLabel,
                    Modifier.weight(1f, fill = false).padding(start = 6.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Outlined.ExpandMore, null, Modifier.size(16.dp))
            }
        }
    }
}
