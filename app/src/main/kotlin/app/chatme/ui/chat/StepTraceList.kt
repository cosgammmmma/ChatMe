package app.chatme.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.chatme.data.STEP_KIND_DOCUMENT
import app.chatme.data.STEP_KIND_SKILL
import app.chatme.data.STEP_KIND_STEER
import app.chatme.data.STEP_STATUS_FAILED
import app.chatme.data.STEP_STATUS_RUNNING
import app.chatme.data.STEP_STATUS_STOPPED
import app.chatme.data.ToolRecord
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.material3.ColorScheme

@Composable
@NonRestartableComposable
internal fun StepTraceList(records: List<ToolRecord>, colors: ColorScheme) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))
        records.forEach { step ->
            StepDetailRow(step)
        }
    }
}

@Composable
private fun StepDetailRow(step: ToolRecord) {
    val colors = MaterialTheme.colorScheme
    val kindLabel = when (step.kind) {
        STEP_KIND_SKILL -> "技能"
        STEP_KIND_DOCUMENT -> "文档"
        STEP_KIND_STEER -> "插话"
        else -> "工具"
    }
    val statusLabel = when (step.status) {
        STEP_STATUS_RUNNING -> "进行中"
        STEP_STATUS_FAILED -> "失败"
        STEP_STATUS_STOPPED -> "已停止"
        else -> "已完成"
    }
    val statusColor = when (step.status) {
        STEP_STATUS_RUNNING -> colors.primary
        STEP_STATUS_FAILED -> colors.error
        STEP_STATUS_STOPPED -> colors.tertiary
        else -> colors.secondary
    }
    val kindIcon = when (step.kind) {
        STEP_KIND_SKILL -> Icons.Outlined.AutoAwesome
        STEP_KIND_DOCUMENT -> Icons.Outlined.Description
        STEP_KIND_STEER -> Icons.Outlined.ChatBubbleOutline
        else -> Icons.Outlined.Build
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(kindIcon, contentDescription = null, modifier = Modifier.size(14.dp), tint = colors.onSurfaceVariant)
            Text(
                text = "[$kindLabel] ${step.summary}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.labelSmall,
                color = statusColor,
                fontWeight = FontWeight.SemiBold,
            )
        }
        val detail = when (step.status) {
            STEP_STATUS_FAILED -> step.error.ifBlank { step.result }.ifBlank { "执行失败" }
            STEP_STATUS_STOPPED -> step.error.ifBlank { "步骤未完成（已停止）" }
            STEP_STATUS_RUNNING -> "正在执行中…"
            else -> step.result
        }
        if (detail.isNotBlank()) {
            Text(
                text = detail.take(400) + if (detail.length > 400) "…" else "",
                style = MaterialTheme.typography.bodySmall,
                color = if (step.status == STEP_STATUS_FAILED) colors.error else colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 20.dp),
            )
        }
    }
}
