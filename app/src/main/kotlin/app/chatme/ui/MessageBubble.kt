package app.chatme.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.data.AttachmentEntity
import app.chatme.data.MessageEntity

private val userShape = RoundedCornerShape(18.dp, 18.dp, 5.dp, 18.dp)

internal fun bubbleInk(fill: Color): Color = if (fill.luminance() > 0.179f) Color.Black else Color.White

@Composable
internal fun MessageBubble(
    message: MessageEntity,
    attachments: List<AttachmentEntity>,
    onPreview: (AttachmentEntity) -> Unit,
    onCopyCode: (String) -> Unit,
    branchControls: @Composable () -> Unit,
    actions: @Composable () -> Unit,
) {
    val fromUser = message.role == "user"
    val colors = MaterialTheme.colorScheme
    val terminal = LocalTerminal.current
    val body = if (fromUser && attachments.isNotEmpty() && attachments.all { it.mime.startsWith("image/") }) {
        message.text.removeSuffix(attachments.joinToString("") { "\n图片：${it.name}" })
    } else {
        message.text
    }
    val status = when (message.status) {
        "streaming" -> if (body.isEmpty() && message.reasoning.isBlank()) "正在等待回复…" else "正在回复…"
        "stopped" -> "已停止"
        "failed" -> "回复失败 · 此轮不会进入后续请求"
        "interrupted" -> "回复中断 · 此轮不会进入后续请求"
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
        if (!fromUser && message.reasoning.isNotBlank()) {
            ReasoningCard(reasoning = message.reasoning, streaming = message.status == "streaming")
        }
        if (body.isNotEmpty() || attachments.isNotEmpty()) {
            if (fromUser) {
                val fill = LocalBubbleColor.current
                Surface(
                    modifier = Modifier.widthIn(max = 480.dp),
                    shape = if (terminal) CutCornerShape(bottomEnd = 8.dp) else userShape,
                    border = if (terminal) BorderStroke(1.dp, colors.primary.copy(alpha = .56f)) else null,
                    color = (if (fill == Color.Unspecified) colors.primaryContainer else fill).chatFill(),
                    contentColor = if (fill == Color.Unspecified) colors.onPrimaryContainer else bubbleInk(fill),
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = if (body.isEmpty()) 2.dp else 10.dp)) {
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
