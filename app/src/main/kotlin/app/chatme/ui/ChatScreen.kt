package app.chatme.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.data.MessageEntity
import app.chatme.data.sanitizeExportFileName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    onUpdateSystemPrompt: (String) -> Unit = {},
    onBuildExport: (suspend (Boolean) -> Pair<String, String>)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var imageSession by remember { mutableStateOf(state.sessionKey) }
    var fileSession by remember { mutableStateOf(state.sessionKey) }
    var pendingVisionAction by remember(state.sessionKey) { mutableStateOf<PendingVisionAction?>(null) }
    var editingMessage by remember(state.sessionKey) { mutableStateOf<MessageEntity?>(null) }
    var editText by remember(state.sessionKey) { mutableStateOf("") }
    var deletingMessage by remember(state.sessionKey) { mutableStateOf<MessageEntity?>(null) }
    var editingPrompt by remember(state.sessionKey) { mutableStateOf(false) }
    var promptDraft by remember(state.sessionKey) { mutableStateOf("") }
    var exportingDialog by remember(state.sessionKey) { mutableStateOf(false) }

    val saveMarkdown = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null && onBuildExport != null) {
            scope.launch {
                val msg = try {
                    val (_, content) = onBuildExport(true)
                    writeUtf8ToUri(context, uri, content)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "导出失败：${e.message}"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }
    val saveJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null && onBuildExport != null) {
            scope.launch {
                val msg = try {
                    val (_, content) = onBuildExport(false)
                    writeUtf8ToUri(context, uri, content)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "导出失败：${e.message}"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }
    var previewPendingPath by remember(state.sessionKey) { mutableStateOf<String?>(null) }
    var previewHistory by remember(state.sessionKey) { mutableStateOf<PendingFile?>(null) }
    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_FILES)) { uris ->
        onAttach(imageSession, context.applicationContext, uris, true)
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        onAttach(fileSession, context.applicationContext, uris, false)
    }
    val canMutateHistory = !state.sending && !state.loading && !state.recovering && !state.importing
    val listState = rememberLazyListState()
    var followBottom by remember(state.sessionKey) { mutableStateOf(true) }
    var programmaticScrolling by remember(state.sessionKey) { mutableStateOf(false) }
    val isAtBottom by remember(listState) { derivedStateOf { !listState.canScrollForward } }
    LaunchedEffect(listState, state.sessionKey) {
        snapshotFlow { listState.isScrollInProgress to listState.canScrollForward }.collect { (scrolling, canScrollDown) ->
            if (!programmaticScrolling) {
                if (scrolling && canScrollDown) {
                    followBottom = false
                } else if (!canScrollDown) {
                    followBottom = true
                }
            }
        }
    }
    LaunchedEffect(state.sending) {
        if (state.sending) followBottom = true
    }
    val lastMessage = state.messages.lastOrNull()
    LaunchedEffect(
        state.sessionKey,
        state.messages.size,
        lastMessage?.id,
        lastMessage?.text?.length,
        lastMessage?.reasoning?.length,
        followBottom,
    ) {
        if (followBottom && state.messages.isNotEmpty()) {
            programmaticScrolling = true
            try {
                listState.scrollToItem(state.messages.size)
            } finally {
                programmaticScrolling = false
            }
        }
    }
    Column(modifier.fillMaxSize().imePadding()) {
        val model = state.model
        val routeMode = state.routeMode
        val routeCase = state.routeCase
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            if (state.routeModeId != null) {
                val targetSummary = if (routeCase != null && model != null) {
                    "情况：${routeCase.caseName} → ${state.providerName.ifBlank { "未知服务" }} / ${model.displayName} (${state.effort})"
                } else {
                    "自定义模式 · 当前情况未就绪"
                }
                Text(targetSummary, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            } else if (state.providerName.isNotBlank()) {
                Text(state.providerName, color = Color.Gray, fontSize = 12.sp)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                TextButton(onClick = onPickModel, enabled = !state.loading) {
                    Text(
                        if (state.routeModeId != null) "模式：${routeMode?.name ?: "已删除"}"
                        else model?.displayName ?: "选择模型",
                    )
                }
                if (model != null) {
                    AssistChip(
                        onClick = {},
                        label = { Text(visionLabel(model.vision)) },
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                TextButton(
                    onClick = {
                        promptDraft = state.systemPrompt
                        editingPrompt = true
                    },
                    enabled = !state.loading,
                    modifier = Modifier.padding(start = 4.dp),
                ) {
                    Text(if (state.systemPrompt.isNotBlank()) "提示词*" else "提示词")
                }
                if (onBuildExport != null && state.conversationId != null && state.messages.isNotEmpty()) {
                    TextButton(
                        onClick = { exportingDialog = true },
                        enabled = !state.loading && !state.sending,
                        modifier = Modifier.padding(start = 2.dp),
                    ) {
                        Text("导出")
                    }
                }
            }
        }
        if (state.notice.isNotBlank()) {
            Text(state.notice, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        if (state.importing) Text("正在读取附件…", Modifier.padding(horizontal = 16.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
            ) {
                items(state.messages, key = { it.id }) { message ->
                val branch = state.branches[message.id]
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
                                streaming = message.status == "streaming",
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
                    if (message.role == "assistant" && (message.promptTokens != null || message.completionTokens != null)) {
                        val usageLabel = buildString {
                            append("用量：")
                            message.promptTokens?.let { append("输入 $it") }
                            if (message.promptTokens != null && message.completionTokens != null) append(" / ")
                            message.completionTokens?.let { append("输出 $it") }
                            append(" tokens")
                        }
                        Text(
                            usageLabel,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    state.attachments.filter { it.messageId == message.id }.forEach { attachment ->
                        TextButton(onClick = { previewHistory = PendingFile(attachment.name, attachment.mime, attachment.localPath) }) {
                            Text("查看附件：${attachment.name}")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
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
                        if (message.role == "user") {
                            TextButton(
                                enabled = canMutateHistory,
                                onClick = {
                                    editingMessage = message
                                    editText = message.text
                                },
                            ) {
                                Icon(Icons.Default.Edit, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("编辑", fontSize = 12.sp)
                            }
                        } else {
                            val retryLabel = if (message.status == "failed" || message.status == "interrupted") "重试" else "重新生成"
                            TextButton(
                                enabled = canMutateHistory,
                                onClick = {
                                    val userPrefix = state.messages.takeWhile { it.id != message.id }
                                    val ids = ChatViewModel.includedHistory(userPrefix).map { it.id }.toSet()
                                    val needsConfirm = state.model?.vision == "UNKNOWN" &&
                                        state.attachments.any { it.messageId in ids && it.mime.startsWith("image/") }
                                    if (needsConfirm) {
                                        pendingVisionAction = PendingVisionAction.Regenerate(message.id)
                                    } else {
                                        onRegenerate(message.id, false)
                                    }
                                },
                            ) {
                                Icon(Icons.Default.Refresh, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(retryLabel, fontSize = 12.sp)
                            }
                        }
                        TextButton(
                            enabled = canMutateHistory,
                            onClick = { deletingMessage = message },
                        ) {
                            Icon(Icons.Default.DeleteOutline, null, Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("删除", fontSize = 12.sp)
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }
            if (state.messages.isNotEmpty()) {
                item(key = "__bottom_anchor__") {
                    Spacer(Modifier.height(1.dp))
                }
            }
        }
            if (state.messages.isNotEmpty() && !followBottom && !isAtBottom) {
                SmallFloatingActionButton(
                    onClick = { followBottom = true },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp),
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, "回到底部")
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
                        if (needsConfirmation) pendingVisionAction = PendingVisionAction.Send else onSend()
                    },
                    Modifier.padding(start = 8.dp),
                    enabled = (state.draft.isNotBlank() || state.pending.isNotEmpty()) && !state.loading && !state.recovering && !state.importing,
                ) { Text("发送") }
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
                        val needsConfirm = state.model?.vision == "UNKNOWN" &&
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
    if (editingPrompt) {
        AlertDialog(
            onDismissRequest = { editingPrompt = false },
            title = { Text("本对话背景提示词") },
            text = {
                Column {
                    val hint = if (state.globalSystemPrompt.isNotBlank()) {
                        "留空则继承全局提示词：${state.globalSystemPrompt.take(48)}" +
                            if (state.globalSystemPrompt.length > 48) "…" else ""
                    } else {
                        "留空则使用全局/默认背景提示词。"
                    }
                    Text(
                        hint,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    OutlinedTextField(
                        value = promptDraft,
                        onValueChange = { promptDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("例如：你是一位严谨的技术顾问，回答直接给结论。") },
                        minLines = 3,
                        maxLines = 8,
                    )
                    if (promptDraft.isNotEmpty()) {
                        TextButton(onClick = { promptDraft = "" }) { Text("清空（跟随全局）") }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onUpdateSystemPrompt(promptDraft)
                    editingPrompt = false
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editingPrompt = false }) { Text("取消") } },
        )
    }
    if (exportingDialog && onBuildExport != null) {
        AlertDialog(
            onDismissRequest = { exportingDialog = false },
            title = { Text("导出当前对话分支") },
            text = { Text("仅导出当前展示的活跃分支，不包含任何 API 密钥或本地附件原文件。") },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        exportingDialog = false
                        saveMarkdown.launch(sanitizeExportFileName(state.conversationTitle, "md"))
                    }) { Text("Markdown (.md)") }
                    TextButton(onClick = {
                        exportingDialog = false
                        saveJson.launch(sanitizeExportFileName(state.conversationTitle, "json"))
                    }) { Text("JSON (.json)") }
                }
            },
            dismissButton = { TextButton(onClick = { exportingDialog = false }) { Text("取消") } },
        )
    }
}

internal suspend fun writeUtf8ToUri(context: Context, uri: Uri, content: String): String =
    withContext(Dispatchers.IO) {
        try {
            val out = context.contentResolver.openOutputStream(uri, "wt")
                ?: context.contentResolver.openOutputStream(uri)
                ?: error("无法写入目标文件")
            out.use { it.write(content.toByteArray(Charsets.UTF_8)) }
            "导出成功"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "写入失败：${e.message}"
        }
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
