package app.chatme.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ChatScreen(
    state: ChatState,
    modifier: Modifier = Modifier,
    onSend: () -> Unit,
    onDraft: (String) -> Unit,
    onStop: () -> Unit,
    onPickModel: () -> Unit,
    onAttach: (String, Context, List<Uri>, Boolean) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onConfigureDocument: (String, PdfMode, String) -> Unit,
    onConfirmedSend: () -> Unit,
) {
    val context = LocalContext.current
    var imageSession by remember { mutableStateOf(state.sessionKey) }
    var fileSession by remember { mutableStateOf(state.sessionKey) }
    var confirming by remember(state.sessionKey) { mutableStateOf(false) }
    var previewPendingPath by remember(state.sessionKey) { mutableStateOf<String?>(null) }
    var previewHistory by remember(state.sessionKey) { mutableStateOf<PendingFile?>(null) }
    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_FILES)) { uris ->
        onAttach(imageSession, context.applicationContext, uris, true)
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        onAttach(fileSession, context.applicationContext, uris, false)
    }
    Column(modifier.fillMaxSize().imePadding()) {
        val model = state.model
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            if (state.providerName.isNotBlank()) {
                Text(state.providerName, color = Color.Gray, fontSize = 12.sp)
            }
            Row {
                TextButton(onClick = onPickModel, enabled = !state.loading) {
                    Text(model?.displayName ?: "选择模型")
                }
                if (model != null) {
                    AssistChip(
                        onClick = {},
                        label = { Text(visionLabel(model.vision)) },
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
        if (state.notice.isNotBlank()) {
            Text(state.notice, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        if (state.importing) Text("正在读取附件…", Modifier.padding(horizontal = 16.dp))
        LazyColumn(
            Modifier
                .weight(1f)
                .padding(horizontal = 16.dp),
        ) {
            items(state.messages, key = { it.id }) { message ->
                Column(Modifier.padding(vertical = 8.dp).fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = if (message.role == "user") "我" else "meme",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (message.text.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    copyToClipboard(context, if (message.role == "user") "message" else "reply", message.text)
                                    Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                                },
                            ) {
                                Icon(Icons.Default.ContentCopy, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("复制", fontSize = 12.sp)
                            }
                        }
                    }
                    if (message.role == "assistant" && message.reasoning.isNotBlank()) {
                        ReasoningCard(
                            reasoning = message.reasoning,
                            streaming = message.status == "streaming",
                        )
                    }
                    if (message.role == "assistant") {
                        if (message.text.isNotEmpty()) {
                            MessageMarkdown(
                                text = message.text,
                                onCopyCode = { code ->
                                    copyToClipboard(context, "code", code)
                                    Toast.makeText(context, "已复制代码", Toast.LENGTH_SHORT).show()
                                },
                            )
                        } else if (message.status == "streaming" && message.reasoning.isBlank()) {
                            Text("正在生成…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else if (message.text.isNotEmpty()) {
                        SelectionContainer {
                            Text(message.text, Modifier.fillMaxWidth())
                        }
                    }
                    val statusHint = when (message.status) {
                        "failed" -> "[失败，此轮不会进入后续请求]"
                        "stopped" -> "[已停止]"
                        "interrupted" -> "[已中断，此轮不会进入后续请求]"
                        else -> ""
                    }
                    if (statusHint.isNotEmpty()) {
                        Text(
                            statusHint,
                            fontSize = 12.sp,
                            color = if (message.status == "failed" || message.status == "interrupted") Color(0xFFB3261E) else Color.Gray,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    state.attachments.filter { it.messageId == message.id }.forEach { attachment ->
                        TextButton(onClick = { previewHistory = PendingFile(attachment.name, attachment.mime, attachment.localPath) }) {
                            Text("查看附件：${attachment.name}")
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }
        }
        if (state.pending.isNotEmpty()) {
            Text("图片/PDF/DOCX ≤5 MiB，UTF-8 文本 ≤128 KiB；最多 4 个/12 MiB（请求含历史图片）。", Modifier.padding(horizontal = 16.dp), fontSize = 12.sp, color = Color.Gray)
            state.pending.forEach { file ->
                TextButton(onClick = { previewPendingPath = file.path }) {
                    Text(pendingLabel(file))
                }
                val doc = file.doc
                if (doc != null) {
                    val detail = if (!doc.ready) doc.blockingReason else doc.notes.joinToString("；")
                    if (detail.isNotEmpty()) {
                        Text(
                            detail,
                            Modifier.padding(horizontal = 16.dp),
                            fontSize = 12.sp,
                            color = if (!doc.ready) Color(0xFFB3261E) else Color.Gray,
                        )
                    }
                }
                TextButton(enabled = !state.sending, onClick = { onRemoveAttachment(file.path) }) { Text("移除：${file.name}") }
            }
        }
        Row(Modifier.padding(horizontal = 4.dp)) {
            IconButton(enabled = !state.loading && !state.recovering && !state.importing, onClick = {
                imageSession = state.sessionKey
                images.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }) {
                Icon(Icons.Default.Image, "加载图片")
            }
            IconButton(enabled = !state.loading && !state.recovering && !state.importing, onClick = {
                fileSession = state.sessionKey
                files.launch(arrayOf("*/*"))
            }) { Icon(Icons.Default.AttachFile, "加载文件") }
        }
        Row(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
            OutlinedTextField(
                value = state.draft,
                onValueChange = onDraft,
                modifier = Modifier.weight(1f),
                placeholder = { Text("给 meme 发消息") },
                maxLines = 6,
                enabled = !state.loading && !state.recovering,
            )
            if (state.sending) {
                Button(onClick = onStop, Modifier.padding(start = 8.dp)) { Text("停止") }
            } else {
                Button(
                    onClick = {
                        val ids = ChatViewModel.includedHistory(state.messages).map { it.id }.toSet()
                        val needsConfirmation = state.model?.vision == "UNKNOWN" &&
                            (state.pending.any { it.attachedImages().isNotEmpty() } || state.attachments.any { it.messageId in ids && it.mime.startsWith("image/") })
                        if (needsConfirmation) confirming = true else onSend()
                    },
                    Modifier.padding(start = 8.dp),
                    enabled = (state.draft.isNotBlank() || state.pending.isNotEmpty()) && !state.loading && !state.recovering && !state.importing,
                ) { Text("发送") }
            }
        }
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false }, title = { Text("确认附件限制") },
        text = { Text("本次请求包含当前或历史图片，但模型看图能力未确认，可能拒绝图片；不会自动切换模型。确认后继续发送？") },
        confirmButton = { TextButton(onClick = { confirming = false; onConfirmedSend() }) { Text("确认发送") } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("取消") } },
    )
    previewPendingPath?.let { path ->
        val file = state.pending.firstOrNull { it.path == path }
        if (file == null) {
            previewPendingPath = null
        } else {
            AttachmentPreview(
                file = file,
                editable = file.doc != null && !state.sending,
                busy = state.importing,
                onConfigure = { mode, range -> onConfigureDocument(file.path, mode, range) },
                onClose = { previewPendingPath = null },
            )
        }
    }
    previewHistory?.let { AttachmentPreview(it) { previewHistory = null } }
}

private fun pendingLabel(file: PendingFile): String {
    val doc = file.doc
    if (doc != null) {
        return when {
            !doc.ready -> "${file.name} · ${file.bytes} 字节 · 点击设置范围/模式"
            doc.kind == "docx" -> "${file.name} · ${file.bytes} 字节 · DOCX 第 ${doc.rangeSpec}/${doc.totalUnits} 段 · ${file.text?.length ?: 0} 字符"
            doc.pdfMode == PdfMode.IMAGES -> "${file.name} · ${file.bytes} 字节 · PDF 图片模式（第 ${doc.rangeSpec}/${doc.totalUnits} 页 · ${doc.renderedImages.size} 张）"
            else -> "${file.name} · ${file.bytes} 字节 · PDF ${doc.pdfMode.label}（第 ${doc.rangeSpec}/${doc.totalUnits} 页 · ${file.text?.length ?: 0} 字符）"
        }
    }
    return "${file.name} · ${file.bytes} 字节" + (file.text?.let { " · UTF-8 ${it.length} 字符" } ?: if (file.bytes == 0L) " · 不可读，请重选" else " · 图片已读取")
}

private fun visionLabel(vision: String) = when (vision) {
    "YES" -> "可看图"
    "NO" -> "仅文字"
    else -> "看图未确认"
}

internal fun copyToClipboard(context: Context, label: String, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    manager.setPrimaryClip(ClipData.newPlainText(label, text))
}
