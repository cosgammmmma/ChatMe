package app.chatme.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.data.MessageEntity

private sealed interface PendingVisionAction {
    data object Send : PendingVisionAction
    data class Edit(val messageId: String, val text: String) : PendingVisionAction
    data class Regenerate(val assistantMessageId: String) : PendingVisionAction
}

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
    onEditMessage: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onRegenerate: (String, Boolean) -> Unit = { _, _ -> },
    onSwitchBranch: (String) -> Unit = {},
    onDeleteMessage: (String) -> Unit = {},
    onPickTier: (String) -> Unit,
    onPickEffort: (String) -> Unit,
) {
    val context = LocalContext.current
    var imageSession by remember { mutableStateOf(state.sessionKey) }
    var fileSession by remember { mutableStateOf(state.sessionKey) }
    var pendingVisionAction by remember(state.sessionKey) { mutableStateOf<PendingVisionAction?>(null) }
    var editingMessage by remember(state.sessionKey) { mutableStateOf<MessageEntity?>(null) }
    var editText by remember(state.sessionKey) { mutableStateOf("") }
    var deletingMessage by remember(state.sessionKey) { mutableStateOf<MessageEntity?>(null) }
    var previewPendingPath by remember(state.sessionKey) { mutableStateOf<String?>(null) }
    var previewHistory by remember(state.sessionKey) { mutableStateOf<PendingFile?>(null) }
    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_FILES)) { uris ->
        onAttach(imageSession, context.applicationContext, uris, true)
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        onAttach(fileSession, context.applicationContext, uris, false)
    }
    val colors = MaterialTheme.colorScheme
    val terminal = LocalTerminal.current
    val attachmentsByMessage = remember(state.attachments) { state.attachments.groupBy { it.messageId } }
    val canMutateHistory = !state.sending && !state.loading && !state.recovering && !state.importing
    Column(modifier.fillMaxSize().imePadding()) {
        val model = state.model
        if (state.notice.isNotBlank()) {
            Text(state.notice, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        if (state.importing) Text("正在读取附件…", Modifier.padding(horizontal = 16.dp))
        Box(Modifier.fillMaxWidth().weight(1f).then(if (terminal)
            Modifier.terminalGrid(colors.outline.copy(alpha = .24f)) else Modifier)) {
            if (terminal && state.messages.isEmpty() && !state.loading) {
                TerminalWelcome(state.providers.isNotEmpty(), model != null, Modifier.align(Alignment.Center))
            } else LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp),
                contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(state.messages, key = { it.id }) { message ->
                    val branch = state.branches[message.id]
                    MessageBubble(message, attachmentsByMessage[message.id].orEmpty(), onPreview = { file ->
                        previewHistory = PendingFile(file.name, file.mime, file.localPath)
                    }, onCopyCode = { code ->
                        copyToClipboard(context, "code", code)
                        Toast.makeText(context, "已复制代码", Toast.LENGTH_SHORT).show()
                    }, branchControls = {
                        if (branch != null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { branch.prevId?.let(onSwitchBranch) },
                                    enabled = branch.canPrev && canMutateHistory,
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(Icons.Default.ChevronLeft, "上一分支", Modifier.size(18.dp))
                                }
                                Text(
                                    text = "${branch.currentIndex + 1}/${branch.count}",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                IconButton(
                                    onClick = { branch.nextId?.let(onSwitchBranch) },
                                    enabled = branch.canNext && canMutateHistory,
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(Icons.Default.ChevronRight, "下一分支", Modifier.size(18.dp))
                                }
                            }
                        }
                    }, actions = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (message.text.isNotEmpty()) {
                                IconButton(
                                    onClick = {
                                        copyToClipboard(context, if (message.role == "user") "message" else "reply", message.text)
                                        Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                                    },
                                ) {
                                    Icon(Icons.Default.ContentCopy, "复制", Modifier.size(18.dp))
                                }
                            }
                            if (message.role == "user") {
                                IconButton(
                                    enabled = canMutateHistory,
                                    onClick = {
                                        editingMessage = message
                                        editText = message.text
                                    },
                                ) {
                                    Icon(Icons.Default.Edit, "编辑", Modifier.size(18.dp))
                                }
                            } else {
                                val retryLabel = if (message.status == "failed" || message.status == "interrupted") "重试" else "重新生成"
                                IconButton(
                                    enabled = canMutateHistory,
                                    onClick = {
                                        val userPrefix = state.messages.takeWhile { it.id != message.id }
                                        val ids = ChatViewModel.includedHistory(userPrefix).map { it.id }.toSet()
                                        val needsConfirm = state.targetModel?.vision == "UNKNOWN" &&
                                            state.attachments.any { it.messageId in ids && it.mime.startsWith("image/") }
                                        if (needsConfirm) {
                                            pendingVisionAction = PendingVisionAction.Regenerate(message.id)
                                        } else {
                                            onRegenerate(message.id, false)
                                        }
                                    },
                                ) {
                                    Icon(Icons.Default.Refresh, retryLabel, Modifier.size(18.dp))
                                }
                            }
                            IconButton(
                                enabled = canMutateHistory,
                                onClick = { deletingMessage = message },
                            ) {
                                Icon(Icons.Default.DeleteOutline, "删除", Modifier.size(18.dp))
                            }
                        }
                    })
                }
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
        Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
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
                val enabled = !state.loading
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                    if (model != null && model.tiers.isNotEmpty()) {
                        SystemRouteButton(model, state.tierId, enabled, Modifier.weight(0.42f, fill = false), onPickTier)
                        Spacer(Modifier.width(4.dp))
                    }
                    TextButton(onClick = onPickModel, enabled = enabled, modifier = Modifier.weight(0.58f, fill = false),
                        contentPadding = PaddingValues(horizontal = 6.dp)) {
                        if (model != null) ModelAvatar(model.avatar, state.providerName, 22.dp)
                        Text(if (state.sending && model != null) "下轮 · " + model.displayName else model?.displayName ?: "选择模型",
                            Modifier.weight(1f, fill = false).padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Outlined.ExpandMore, null, Modifier.size(16.dp))
                    }
                }
            }
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = colors.surface.chatFill(),
                contentColor = colors.onSurface,
                border = BorderStroke(1.dp, colors.outlineVariant)) {
                Column {
                    TextField(
                        value = state.draft,
                        onValueChange = onDraft,
                        modifier = Modifier.fillMaxWidth(),
                        colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent),
                        placeholder = { Text("输入消息") },
                        leadingIcon = if (terminal) {
                            { Text("›", color = colors.primary, style = MaterialTheme.typography.titleLarge) }
                        } else null,
                        maxLines = 6,
                        enabled = !state.loading && !state.recovering,
                    )
                    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 10.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        if (model != null) ReasoningEffortButton(state, Modifier.weight(1f, fill = false), onPickEffort)
                        else Spacer(Modifier.weight(1f))
                        if (state.sending) {
                            Button(onClick = onStop, Modifier.padding(start = 8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = colors.primary.chatFill(), contentColor = colors.onPrimary),
                                shape = if (terminal) MaterialTheme.shapes.medium else ButtonDefaults.shape) { Text("停止") }
                        } else {
                            Button(
                                onClick = {
                                    val ids = ChatViewModel.includedHistory(state.messages).map { it.id }.toSet()
                                    val needsConfirmation = state.targetModel?.vision == "UNKNOWN" &&
                                        (state.pending.any { it.attachedImages().isNotEmpty() } || state.attachments.any { it.messageId in ids && it.mime.startsWith("image/") })
                                    if (needsConfirmation) pendingVisionAction = PendingVisionAction.Send else onSend()
                                },
                                Modifier.padding(start = 8.dp),
                                shape = if (terminal) MaterialTheme.shapes.medium else ButtonDefaults.shape,
                                colors = ButtonDefaults.buttonColors(containerColor = colors.primary.chatFill(), contentColor = colors.onPrimary,
                                    disabledContainerColor = colors.onSurface.copy(alpha = .12f).chatFill()),
                                enabled = (state.draft.isNotBlank() || state.pending.isNotEmpty()) && !state.loading && !state.recovering && !state.importing,
                            ) { Text("发送") }
                        }
                    }
                }
            }
        }
    }
    pendingVisionAction?.let { action ->
        AlertDialog(
            onDismissRequest = { pendingVisionAction = null },
            title = { Text("确认附件限制") },
            text = { Text("本次请求包含当前或历史图片，但模型看图能力未确认，可能拒绝图片；不会自动切换模型。确认后继续发送？") },
            confirmButton = {
                TextButton(onClick = {
                    pendingVisionAction = null
                    when (action) {
                        PendingVisionAction.Send -> onConfirmedSend()
                        is PendingVisionAction.Edit -> onEditMessage(action.messageId, action.text, true)
                        is PendingVisionAction.Regenerate -> onRegenerate(action.assistantMessageId, true)
                    }
                }) { Text("确认发送") }
            },
            dismissButton = { TextButton(onClick = { pendingVisionAction = null }) { Text("取消") } },
        )
    }
    editingMessage?.let { message ->
        val hasAttachments = state.attachments.any { it.messageId == message.id }
        AlertDialog(
            onDismissRequest = { editingMessage = null },
            title = { Text("编辑问题并重新生成") },
            text = {
                Column {
                    Text(
                        "原问题及其后续回复会保留为独立分支，可随时切回。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    OutlinedTextField(
                        value = editText,
                        onValueChange = { editText = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 8,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = editText.isNotBlank() || hasAttachments,
                    onClick = {
                        val submitted = editText
                        editingMessage = null
                        val ancestorPrefix = state.messages.takeWhile { it.id != message.id }
                        val ids = ChatViewModel.includedHistory(ancestorPrefix).map { it.id }.toSet() + message.id
                        val needsConfirm = state.targetModel?.vision == "UNKNOWN" &&
                            state.attachments.any { it.messageId in ids && it.mime.startsWith("image/") }
                        if (needsConfirm) {
                            pendingVisionAction = PendingVisionAction.Edit(message.id, submitted)
                        } else {
                            onEditMessage(message.id, submitted, false)
                        }
                    },
                ) { Text("发送新分支") }
            },
            dismissButton = { TextButton(onClick = { editingMessage = null }) { Text("取消") } },
        )
    }
    deletingMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { deletingMessage = null },
            title = { Text("删除消息") },
            text = { Text("将删除此消息及其后续分支回复，其他分支不受影响。确定删除？") },
            confirmButton = {
                TextButton(onClick = {
                    val targetId = message.id
                    deletingMessage = null
                    onDeleteMessage(targetId)
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deletingMessage = null }) { Text("取消") } },
        )
    }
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

internal fun copyToClipboard(context: Context, label: String, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    manager.setPrimaryClip(ClipData.newPlainText(label, text))
}
