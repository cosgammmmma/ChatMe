package app.chatme.ui.chat

import app.chatme.ui.theme.LocalBubbleColor
import app.chatme.ui.theme.LocalRhine
import app.chatme.ui.theme.LocalTerminal
import app.chatme.ui.theme.LocalTravels
import app.chatme.ui.theme.RhineOrange
import app.chatme.ui.theme.chatFill
import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.data.AttachmentEntity
import app.chatme.data.MessageEntity
import app.chatme.data.history

private val userShape = RoundedCornerShape(18.dp, 18.dp, 5.dp, 18.dp)

internal fun bubbleInk(fill: Color): Color = if (fill.luminance() > 0.179f) Color.Black else Color.White

@Composable
internal fun MessageBubble(
    message: MessageEntity,
    loopStatus: app.chatme.data.LoopStatus? = null,
    onExpandReasoning: () -> Unit,
    attachments: List<AttachmentEntity>,
    onPreview: (AttachmentEntity) -> Unit,
    onCopyCode: (String) -> Unit,
    branchControls: @Composable () -> Unit,
    actions: @Composable () -> Unit,
) {
    val fromUser = message.role == "user"
    val colors = MaterialTheme.colorScheme
    val terminal = LocalTerminal.current
    val travels = LocalTravels.current
    val rhine = LocalRhine.current
    val body = if (fromUser && attachments.isNotEmpty() && attachments.all { it.mime.startsWith("image/") }) {
        message.text.removeSuffix(attachments.joinToString("") { "\n图片：${it.name}" })
    } else {
        message.text
    }
    val hasCompletedSteps = remember(message.role, message.toolTrace) {
        if (message.role != "assistant" || message.toolTrace == "[]") false
        else runCatching { message.history().any { it.status == app.chatme.data.STEP_STATUS_COMPLETED } }.getOrDefault(false)
    }
    val hasPreservedContent = body.isNotEmpty() || message.reasoning.isNotBlank() || hasCompletedSteps
    val status = when (message.status) {
        "streaming" -> if (loopStatus != null) null else if (body.isEmpty() && message.reasoning.isBlank() && message.toolTrace == "[]") "正在等待回复…" else "正在回复…"
        "stopped" -> if (hasPreservedContent) "已停止 · 以上已生成/已提取内容已保留（未完成）" else "已停止 · 未生成回复内容"
        "failed" -> listOfNotNull("回复失败", message.failureSummary, if (hasPreservedContent) "已保留部分内容" else null, "此轮不会进入后续请求").joinToString(" · ")
        "interrupted" -> if (hasPreservedContent) "已中断 · 以上已生成/已提取内容已保留，重启未自动重发（此轮不会进入后续请求）" else "回复中断 · 重启未自动重发（此轮不会进入后续请求）"
        "complete" -> if (!fromUser && body.isEmpty() && attachments.isEmpty()) "未收到回复正文" else null
        else -> null
    }
    val metaLine = if (!fromUser) {
        buildList {
            message.actualModelId?.takeIf { it.isNotBlank() }?.let { add(it) }
            if (message.promptTokens != null || message.completionTokens != null) {
                val usage = buildString {
                    append("用量 ")
                    message.promptTokens?.let { append("输入 $it") }
                    if (message.promptTokens != null && message.completionTokens != null) append(" / ")
                    message.completionTokens?.let { append("输出 $it") }
                    append(" tokens")
                }
                add(usage)
            }
        }.joinToString(" · ")
    } else {
        ""
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = if (fromUser) 40.dp else 0.dp)
            .semantics {
                isTraversalGroup = true
                contentDescription = if (fromUser) "我的消息" else "助手的回复"
            },
        horizontalAlignment = if (fromUser) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        branchControls()
        if ((travels || rhine) && !fromUser) {
            ReplyHeading(message.createdAt, rhine)
        }
        if (!fromUser && message.reasoning.isNotBlank()) {
            ReasoningCard(message.reasoning, message.status == "streaming", onExpandReasoning)
        }
        if (body.isNotEmpty() || attachments.isNotEmpty()) {
            if (fromUser) {
                val fill = LocalBubbleColor.current
                Surface(
                    modifier = Modifier.widthIn(max = 480.dp),
                    shape = when {
                        rhine -> RectangleShape
                        travels -> CutCornerShape(topEnd = 5.dp, bottomEnd = 5.dp)
                        terminal -> CutCornerShape(bottomEnd = 8.dp)
                        else -> userShape
                    },
                    border = when {
                        rhine -> BorderStroke(1.dp, colors.outlineVariant)
                        travels -> BorderStroke(1.dp, colors.primary.copy(alpha = .45f))
                        terminal -> BorderStroke(1.dp, colors.primary.copy(alpha = .56f))
                        else -> null
                    },
                    color = when {
                        rhine -> colors.surface
                        fill == Color.Unspecified -> colors.primaryContainer
                        else -> fill
                    }.chatFill(),
                    contentColor = when {
                        rhine -> colors.onSurface
                        fill == Color.Unspecified -> colors.onPrimaryContainer
                        else -> bubbleInk(fill)
                    },
                ) {
                    val paper = when {
                        rhine -> Modifier.rhineStripe(atEnd = true)
                        travels -> Modifier.ticketEdge(colors.primary).padding(end = 12.dp)
                        else -> Modifier
                    }
                    Column(paper.padding(horizontal = 14.dp, vertical = if (body.isEmpty()) 2.dp else 10.dp)) {
                        if (body.isNotEmpty()) {
                            SelectionContainer { Text(body, style = MaterialTheme.typography.bodyLarge) }
                        }
                        MessageFiles(attachments, onPreview)
                    }
                }
            } else {
                if (body.isNotEmpty()) {
                    MessageMarkdown(
                        text = body,
                        onCopyCode = onCopyCode,
                        streaming = message.status == "streaming",
                    )
                }
                MessageFiles(attachments, onPreview)
            }
        }
        if (metaLine.isNotEmpty()) {
            Text(
                metaLine,
                Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }
        if (status != null) {
            Text(
                status,
                Modifier
                    .padding(horizontal = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.labelMedium,
                color = if (message.status == "failed" || message.status == "interrupted") colors.error else colors.onSurfaceVariant,
            )
        }
        actions()
    }
}

internal fun Modifier.rhineStripe(atEnd: Boolean = false) = drawBehind {
    val width = 3.dp.toPx()
    val inset = 8.dp.toPx()
    val right = atEnd == (layoutDirection == LayoutDirection.Ltr)
    drawRect(
        RhineOrange,
        Offset(if (right) size.width - width - 1.dp.toPx() else 1.dp.toPx(), inset),
        Size(width, (size.height - 2 * inset).coerceAtLeast(0f)),
    )
}

private fun Modifier.ticketEdge(blue: Color) = drawWithCache {
    val rtl = layoutDirection == LayoutDirection.Rtl
    val strip = 5.dp.toPx()
    val x = if (rtl) 12.dp.toPx() else size.width - 12.dp.toPx()
    val dash = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx()))
    onDrawBehind {
        drawRect(blue, Offset(if (rtl) 0f else size.width - strip, 0f), Size(strip, size.height))
        drawLine(blue.copy(alpha = .58f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx(), pathEffect = dash)
    }
}

@Composable
internal fun CorrespondenceMark(modifier: Modifier = Modifier) {
    val ink = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        val r = size.minDimension / 2f
        drawCircle(ink, r * .72f, style = Stroke(.8.dp.toPx()))
        drawPath(
            Path().apply {
                moveTo(r, 0f)
                quadraticTo(r, r, r * 2, r)
                quadraticTo(r, r, r, r * 2)
                quadraticTo(r, r, 0f, r)
                quadraticTo(r, r, r, 0f)
                close()
            },
            ink,
        )
    }
}

@Composable
private fun ReplyHeading(createdAt: Long, rhine: Boolean) {
    val colors = MaterialTheme.colorScheme
    val time = remember(createdAt) { DateFormat.format("HH:mm", createdAt).toString() }
    Row(
        Modifier.fillMaxWidth().padding(bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (rhine) {
            Canvas(Modifier.size(16.dp)) {
                val stroke = 2.dp.toPx()
                drawLine(RhineOrange, Offset(0f, center.y), Offset(size.width, center.y), stroke)
                drawLine(RhineOrange, Offset(center.x, 0f), Offset(center.x, size.height), stroke)
            }
            Text(
                "ASSISTANT",
                color = colors.onSurface,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
            )
        } else {
            CorrespondenceMark(Modifier.size(22.dp))
            Text("回信", style = MaterialTheme.typography.labelLarge, letterSpacing = 1.sp)
            Text(
                "REPLY", color = colors.primary, style = MaterialTheme.typography.labelSmall,
                letterSpacing = 1.6.sp,
            )
        }
        HorizontalDivider(Modifier.weight(1f), thickness = .5.dp, color = colors.outlineVariant)
        Text(time, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun MessageFiles(attachments: List<AttachmentEntity>, onPreview: (AttachmentEntity) -> Unit) {
    attachments.forEach { file ->
        Row(
            Modifier
                .clickable(role = Role.Button, onClickLabel = "预览附件") { onPreview(file) }
                .heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                if (file.mime.startsWith("image/")) Icons.Outlined.Image else Icons.Outlined.AttachFile,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                file.name,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
