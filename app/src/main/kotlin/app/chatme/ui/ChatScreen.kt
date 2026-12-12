package app.chatme.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.text.style.TextOverflow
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

private val imageExtensions = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "avif")

private fun isImageUri(context: Context, uri: Uri): Boolean {
    val mime = context.contentResolver.getType(uri)
    if (mime != null && mime.startsWith("image/", ignoreCase = true)) return true
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment.orEmpty()
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext in imageExtensions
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
    onCycleEffort: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val terminal = LocalTerminal.current
    var imageSession by remember { mutableStateOf(state.sessionKey) }
    var fileSession by remember { mutableStateOf(state.sessionKey) }
    var pendingVisionAction by remember { mutableStateOf<PendingVisionAction?>(null) }
    var nonVisionImageAlert by remember { mutableStateOf(false) }
    var previewPendingPath by remember { mutableStateOf<String?>(null) }
    var previewHistory by remember { mutableStateOf<PendingFile?>(null) }
    var editingMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var editText by remember { mutableStateOf("") }
    var deletingMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var editingPrompt by remember { mutableStateOf(false) }
    var promptDraft by remember { mutableStateOf("") }
    var exportingDialog by remember { mutableStateOf(false) }

    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        if (state.model?.vision == "NO") {
            nonVisionImageAlert = true
            return@rememberLauncherForActivityResult
        }
        onAttach(imageSession, context.applicationContext, uris, true)
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        if (state.model?.vision == "NO") {
            val (imgUris, otherUris) = uris.partition { isImageUri(context, it) }
            if (imgUris.isNotEmpty()) {
                nonVisionImageAlert = true
                if (otherUris.isNotEmpty()) {
                    onAttach(fileSession, context.applicationContext, otherUris, false)
                }
                return@rememberLauncherForActivityResult
            }
        }
        onAttach(fileSession, context.applicationContext, uris, false)
    }
    val saveMarkdown = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri == null || onBuildExport == null) return@rememberLauncherForActivityResult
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
    val saveJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null || onBuildExport == null) return@rememberLauncherForActivityResult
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

    val attachmentsByMessage = remember(state.attachments) { state.attachments.groupBy { it.messageId } }
    val canMutateHistory = !state.sending && !state.loading && !state.recovering && !state.importing
    val listState = rememberLazyListState()
    var followBottom by remember(state.sessionKey) { mutableStateOf(true) }
    var programmaticScrolling by remember(state.sessionKey) { mutableStateOf(false) }
    val isAtBottom by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
            last.index >= info.totalItemsCount - 1 &&
                last.offset + last.size <= info.viewportEndOffset + 48
        }
    }
    LaunchedEffect(listState, state.sessionKey) {
        snapshotFlow { listState.isScrollInProgress to isAtBottom }.collect { (scrolling, atBottom) ->
            if (!programmaticScrolling) {
                if (scrolling && !atBottom) {
                    followBottom = false
                } else if (atBottom) {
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

    val model = state.model
    val routeMode = state.routeMode
    val routeCase = state.routeCase

    Column(modifier.fillMaxSize().imePadding()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (state.routeModeId != null) {
                val targetSummary = if (routeCase != null && model != null) {
                    "情况：${routeCase.caseName} → ${model.displayName}"
                } else {
                    "自定义模式 · 未就绪"
                }
                Text(
                    targetSummary,
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(end = 6.dp),
                )
            } else if (model != null) {
                Text(
                    visionLabel(model.vision),
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            TextButton(
                onClick = {
                    promptDraft = state.systemPrompt
                    editingPrompt = true
                },
                enabled = !state.loading,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text(
                    if (state.systemPrompt.isNotBlank()) "本对话提示词*" else "本对话提示词",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            if (onBuildExport != null && state.conversationId != null && state.messages.isNotEmpty()) {
                TextButton(
                    onClick = { exportingDialog = true },
                    enabled = !state.loading && !state.sending,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text("导出", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        if (state.notice.isNotBlank()) {
            Text(
                state.notice,
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                color = colors.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (state.importing) {
            Text("正在读取附件…", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(if (terminal) Modifier.terminalGrid(colors.outline.copy(alpha = .24f)) else Modifier),
        ) {
            if (terminal && state.messages.isEmpty() && !state.loading) {
                TerminalWelcome(
                    hasProviders = state.providers.isNotEmpty(),
                    hasModel = model != null || state.routeModeId != null,
                    modifier = Modifier.align(Alignment.Center),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(state.messages, key = { it.id }) { message ->
                        val branch = state.branches[message.id]
                        MessageBubble(
                            message = message,
                            attachments = attachmentsByMessage[message.id].orEmpty(),
                            onPreview = { file ->
                                previewHistory = PendingFile(file.name, file.mime, file.localPath)
                            },
                            onCopyCode = { code ->
                                copyToClipboard(context, "code", code)
                                Toast.makeText(context, "已复制代码", Toast.LENGTH_SHORT).show()
                            },
                            branchControls = {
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
                                            color = colors.onSurfaceVariant,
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
                            },
                            actions = {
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
                                                val ids = ChatViewModel.includedHistoryIdsForContext(userPrefix, state.contextMessages)
                                                val needsConfirm = state.model?.vision == "UNKNOWN" &&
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
                            },
                        )
                    }
                    if (state.messages.isNotEmpty()) {
                        item(key = "__bottom_anchor__") {
                            Spacer(Modifier.height(1.dp))
                        }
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
            Text(
                "图片/PDF/DOCX ≤5 MiB，UTF-8 文本 ≤128 KiB；最多 4 个/12 MiB（请求含历史图片）。",
                Modifier.padding(horizontal = 16.dp),
                fontSize = 12.sp,
                color = colors.onSurfaceVariant,
            )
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
                            color = if (!doc.ready) colors.error else colors.onSurfaceVariant,
                        )
                    }
                }
                TextButton(enabled = !state.sending, onClick = { onRemoveAttachment(file.path) }) {
                    Text("移除：${file.name}")
                }
            }
        }
        Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    enabled = !state.loading && !state.recovering && !state.importing,
                    onClick = {
                        if (state.model?.vision == "NO") {
                            nonVisionImageAlert = true
                        } else {
                            imageSession = state.sessionKey
                            images.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                    },
                ) {
                    Icon(Icons.Default.Image, "加载图片")
                }
                IconButton(
                    enabled = !state.loading && !state.recovering && !state.importing,
                    onClick = {
                        fileSession = state.sessionKey
                        files.launch(arrayOf("*/*"))
                    },
                ) {
                    Icon(Icons.Default.AttachFile, "加载文件")
                }
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    if (state.routeModeId != null || model != null) {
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
            val composerShape = if (terminal) CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp) else RoundedCornerShape(22.dp)
            Surface(
                shape = composerShape,
                color = colors.surface.chatFill(),
                border = BorderStroke(
                    1.dp,
                    if (terminal) colors.primary.copy(alpha = 0.56f) else colors.outlineVariant.chatFill(),
                ),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    TextField(
                        value = state.draft,
                        onValueChange = onDraft,
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("给 meme 发消息") },
                        maxLines = 6,
                        enabled = !state.loading && !state.recovering,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                        ),
                    )
                    Spacer(Modifier.width(4.dp))
                    if (state.sending) {
                        Button(
                            onClick = onStop,
                            modifier = Modifier.padding(bottom = 4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.error.chatFill(),
                                contentColor = colors.onError,
                            ),
                        ) { Text("停止") }
                    } else {
                        Button(
                            onClick = {
                                val ids = ChatViewModel.includedHistoryIdsForContext(
                                    state.messages,
                                    state.contextMessages,
                                    reserveForNewUser = true,
                                )
                                val needsConfirmation = state.model?.vision == "UNKNOWN" &&
                                    (state.pending.any { it.attachedImages().isNotEmpty() } || state.attachments.any { it.messageId in ids && it.mime.startsWith("image/") })
                                if (needsConfirmation) pendingVisionAction = PendingVisionAction.Send else onSend()
                            },
                            modifier = Modifier.padding(bottom = 4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.primary.chatFill(),
                                contentColor = colors.onPrimary,
                                disabledContainerColor = colors.onSurface.copy(alpha = .12f).chatFill(),
                            ),
                            enabled = (state.draft.isNotBlank() || state.pending.isNotEmpty()) && !state.loading && !state.recovering && !state.importing,
                        ) { Text("发送") }
                    }
                }
            }
        }
    }

    if (nonVisionImageAlert) {
        AlertDialog(
            onDismissRequest = { nonVisionImageAlert = false },
            title = { Text("当前模型不支持识图") },
            text = {
                Text("当前所选模型「${state.model?.displayName ?: "当前模型"}」不支持识图，无法发送包含图片的消息。请先切换支持看图的模型。")
            },
            confirmButton = {
                TextButton(onClick = {
                    nonVisionImageAlert = false
                    onPickModel()
                }) { Text("切换模型") }
            },
            dismissButton = {
                TextButton(onClick = { nonVisionImageAlert = false }) { Text("知道了") }
            },
        )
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
                        color = colors.onSurfaceVariant,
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
                        val ids = ChatViewModel.includedHistoryIdsForContext(ancestorPrefix + message, state.contextMessages)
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
                onConfigure = { mode, range ->
                    if (mode == PdfMode.IMAGES && state.model?.vision == "NO") {
                        previewPendingPath = null
                        nonVisionImageAlert = true
                    } else {
                        onConfigureDocument(file.path, mode, range)
                    }
                },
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
                        "留空则使用 Prompt 提示词库中已启用的条目。"
                    }
                    Text(
                        hint,
                        fontSize = 12.sp,
                        color = colors.onSurfaceVariant,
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
                        TextButton(onClick = { promptDraft = "" }) { Text("清空（跟随提示词库）") }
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
