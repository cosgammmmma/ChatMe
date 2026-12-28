package app.chatme.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.data.LoopPhase
import app.chatme.data.LoopStatus

internal fun formatLoopStatusLabel(status: LoopStatus): String {
    val phaseLabel = when (status.phase) {
        LoopPhase.PLANNING -> "规划中"
        LoopPhase.EXECUTING -> "执行中"
        LoopPhase.STEERED -> "已吸收新要求"
        LoopPhase.DELIVERING -> "整理交付"
    }
    return buildString {
        append(phaseLabel)
        append(" · 第 ").append(status.roundIndex).append(" 轮")
        if (status.completedSteps > 0) {
            append(" · 已完成 ").append(status.completedSteps).append('/').append(status.maxSteps).append(" 步")
        }
    }
}

internal fun formatQueuedSteersLabel(queuedSteers: Int, queuedSteerAttachments: Int = 0): String? = when {
    queuedSteers <= 0 -> null
    queuedSteerAttachments > 0 -> "已排队 $queuedSteers 条补充指令（含 $queuedSteerAttachments 个附件，等待当前步完成）"
    else -> "已排队 $queuedSteers 条补充指令（等待当前步完成）"
}

@Composable
internal fun LiveLoopStatusBar(
    status: LoopStatus,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val headline = remember(status) { formatLoopStatusLabel(status) }
    val queuedLabel = remember(status.queuedSteers, status.queuedSteerAttachments) {
        formatQueuedSteersLabel(status.queuedSteers, status.queuedSteerAttachments)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = colors.surfaceVariant.copy(alpha = 0.55f),
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 2.dp,
                    color = colors.primary,
                )
                Text(
                    text = headline,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (queuedLabel != null) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = colors.primaryContainer.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Outlined.ChatBubbleOutline,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = colors.onPrimaryContainer,
                    )
                    Text(
                        text = queuedLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
