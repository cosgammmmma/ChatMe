package app.chatme.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.data.LoopPhase
import app.chatme.data.LoopStatus
import app.chatme.data.MessageEntity
import app.chatme.data.STEP_KIND_DOCUMENT
import app.chatme.data.STEP_KIND_SKILL
import app.chatme.data.STEP_KIND_STEER
import app.chatme.data.STEP_STATUS_COMPLETED
import app.chatme.data.STEP_STATUS_FAILED
import app.chatme.data.STEP_STATUS_RUNNING
import app.chatme.data.STEP_STATUS_STOPPED
import app.chatme.data.ToolRecord
import app.chatme.data.history
import app.chatme.data.summarizeSteps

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

internal fun formatCollapsedStepLabel(records: List<ToolRecord>): String {
    val summary = records.summarizeSteps()
    if (summary.total == 0) return ""
    val running = records.firstOrNull { it.status == STEP_STATUS_RUNNING }
    if (running != null) {
        val extra = if (summary.running > 1) " 等 ${summary.running} 项" else ""
        return "正在执行：${running.summary}$extra…"
    }
    if (summary.stopped > 0) {
        return buildString {
            append("已停止")
            if (summary.completed > 0) append(" · 已完成 ${summary.completed} 步")
            append("，${summary.stopped} 步未完成")
            if (summary.failed > 0) append("，${summary.failed} 步失败")
        }
    }
    if (summary.failed > 0) {
        return if (summary.completed > 0) {
            "已完成 ${summary.completed} 步，${summary.failed} 步失败"
        } else {
            "${summary.failed} 步执行失败"
        }
    }
    if (summary.steerCount == summary.total) {
        return "已吸收 ${summary.steerCount} 条补充要求"
    }
    if (summary.skillCount == summary.total) {
        return "已自动挂载 ${summary.skillCount} 项技能"
    }
    if (summary.documentCount == summary.total) {
        return "已自动处理 ${summary.documentCount} 份文档"
    }
    val parts = buildList {
        if (summary.documentCount > 0) add("文档 ${summary.documentCount}")
        if (summary.skillCount > 0) add("技能 ${summary.skillCount}")
        if (summary.toolCount > 0) add("工具 ${summary.toolCount}")
        if (summary.steerCount > 0) add("插话 ${summary.steerCount}")
    }
    return "已完成 ${summary.completed} 步（${parts.joinToString(" · ")}）"
}

@Composable
internal fun StepTraceCard(
    message: MessageEntity,
    onToggleExpand: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (message.role != "assistant" || message.toolTrace == "[]") return
    val parsed = remember(message.role, message.toolTrace) {
        runCatching { message.history() }
    }
    val records = parsed.getOrNull()
    val colors = MaterialTheme.colorScheme
    if (records == null) {
        Text(
            "执行步骤记录损坏或版本不受支持",
            color = colors.error,
            style = MaterialTheme.typography.labelMedium,
            modifier = modifier.padding(vertical = 2.dp),
        )
        return
    }
    if (records.isEmpty()) return

    var expanded by rememberSaveable(message.id) { mutableStateOf(false) }
    val summary = remember(records) { records.summarizeSteps() }
    val headline = remember(records) { formatCollapsedStepLabel(records) }
    val accent = when {
        summary.failed > 0 -> colors.error
        summary.stopped > 0 -> colors.tertiary
        summary.running > 0 -> colors.primary
        else -> colors.onSurfaceVariant
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        expanded = !expanded
                        onToggleExpand()
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (summary.running > 0) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = colors.primary,
                    )
                } else {
                    val icon = when {
                        summary.failed > 0 -> Icons.Outlined.ErrorOutline
                        summary.stopped > 0 -> Icons.Outlined.PauseCircleOutline
                        summary.steerCount == summary.total -> Icons.Outlined.ChatBubbleOutline
                        summary.skillCount == summary.total -> Icons.Outlined.AutoAwesome
                        summary.documentCount == summary.total -> Icons.Outlined.Description
                        else -> Icons.Outlined.CheckCircle
                    }
                    Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = accent)
                }
                Text(
                    text = headline,
                    style = MaterialTheme.typography.labelMedium,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (expanded) "收起" else "明细",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary,
                )
                Icon(
                    if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "收起步骤明细" else "展开步骤明细",
                    modifier = Modifier.size(16.dp),
                    tint = colors.onSurfaceVariant,
                )
            }
            AnimatedVisibility(visible = expanded) {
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
