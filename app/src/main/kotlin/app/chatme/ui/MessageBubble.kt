package app.chatme.ui

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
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
private val replyShape = RoundedCornerShape(18.dp, 18.dp, 18.dp, 5.dp)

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
    // Image-only turns also store filename lines in the request text. The buttons show those names.
    val body = if (fromUser && attachments.isNotEmpty() && attachments.all { it.mime.startsWith("image/") }) {
        message.text.removeSuffix(attachments.joinToString("") { "\n图片：${it.name}" })
    } else message.text
    val status = when (message.status) {
        "streaming" -> if (body.isEmpty()) "正在等待回复…" else "正在回复…"
        "stopped" -> "已停止"
        "failed" -> "回复失败 · 此轮不会进入后续请求"
        "interrupted" -> "回复中断 · 此轮不会进入后续请求"
        "complete" -> if (!fromUser && body.isEmpty() && attachments.isEmpty()) "未收到回复正文" else null
        else -> null
    }
    Column(
        modifier = Modifier.fillMaxWidth()
            .padding(start = if (fromUser) 48.dp else 0.dp, end = if (fromUser) 0.dp else 20.dp)
            .semantics {
                isTraversalGroup = true
                contentDescription = if (fromUser) "我的消息" else "助手的回复"
            },
        horizontalAlignment = if (fromUser) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        branchControls()
        if (message.role == "assistant" && message.reasoning.isNotBlank()) {
            ReasoningCard(reasoning = message.reasoning, streaming = message.status == "streaming")
        }
        if (body.isNotEmpty() || attachments.isNotEmpty()) {
            Surface(
                modifier = Modifier.widthIn(max = if (fromUser) 480.dp else 640.dp),
                shape = if (terminal) CutCornerShape(topStart = if (fromUser) 0.dp else 8.dp,
                    bottomEnd = if (fromUser) 8.dp else 0.dp) else if (fromUser) userShape else replyShape,
                border = if (terminal) BorderStroke(1.dp, if (fromUser) colors.primary.copy(alpha = .56f)
                    else colors.outlineVariant) else null,
                color = if (fromUser) colors.primaryContainer else colors.surface,
                contentColor = if (fromUser) colors.onPrimaryContainer else colors.onSurface,
            ) {
                Column(
                    Modifier.padding(horizontal = 14.dp, vertical = if (body.isEmpty()) 2.dp else 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (body.isNotEmpty()) {
                        if (fromUser) SelectionContainer { Text(body, style = MaterialTheme.typography.bodyLarge) }
                        else MessageMarkdown(text = body, onCopyCode = onCopyCode)
                    }
                    attachments.forEach { file ->
                        Row(
                            Modifier.clickable(role = Role.Button, onClickLabel = "预览附件") { onPreview(file) }
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                if (file.mime.startsWith("image/")) Icons.Outlined.Image else Icons.Outlined.AttachFile,
                                contentDescription = null, modifier = Modifier.size(20.dp),
                            )
                            Text(file.name, style = MaterialTheme.typography.labelLarge,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        message.actualModelId?.let {
            Text(it, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant)
        }
        if (status != null) {
            Text(
                status, Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.labelMedium,
                color = if (message.status == "failed") colors.error else colors.onSurfaceVariant,
            )
        }
        actions()
    }
}
