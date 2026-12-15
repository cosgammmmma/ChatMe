package app.chatme.ui

import app.chatme.net.ToolCall
import app.chatme.data.toolLabels

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.MoreHoriz
import app.chatme.core.ExtensionRegistry
import app.chatme.core.ExtensionPoint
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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.key
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.flow.collectLatest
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
import androidx.compose.material.icons.automirrored.outlined.Send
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.data.MessageEntity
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
internal fun ChatScreen(
    hostModels: HostModelService,
    activeRegistry: kotlinx.coroutines.flow.StateFlow<app.chatme.plugins.PluginState>,
    pendingExport: PendingExport,
    extensions: ExtensionRegistry,
    onInsert: (ActionPreview) -> Unit,
    state: ChatState,
    modifier: Modifier = Modifier,
    onSend: () -> Unit,
    onDraft: (String) -> Unit,
    onStop: () -> Unit,
    tools: List<app.chatme.net.ToolDefinition>,
    skillState: app.chatme.skills.SkillState?,
    onChooseSkills: (Any, List<app.chatme.skills.SkillEntry>, Boolean) -> Unit,
    onSkillCenter: () -> Unit,
    onToggleTool: (String) -> Unit,
    onToolDecision: (ToolCall, Boolean) -> Unit,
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
    onCycleEffort: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val terminal = LocalTerminal.current
    val travels = LocalTravels.current
    val rhine = LocalRhine.current
    val welcome = state.messages.isEmpty() && !state.loading
    var blueprint by rememberSaveable { mutableStateOf(false) }
    var imageSession by rememberSaveable { mutableStateOf<String?>(null) }
    var fileSession by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingVisionAction by remember { mutableStateOf<PendingVisionAction?>(null) }
    var nonVisionImageAlert by remember { mutableStateOf(false) }
    var previewPendingPath by remember { mutableStateOf<String?>(null) }
    var previewHistory by remember { mutableStateOf<PendingFile?>(null) }
    var editingMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var editText by remember { mutableStateOf("") }
    var deletingMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var editingPrompt by remember { mutableStateOf(false) }
    var promptDraft by remember { mutableStateOf("") }
    val actions = remember(extensions) { extensions.entries.filter { it.point == ExtensionPoint.MESSAGE } }
    val formats = remember(extensions) { extensions.entries.filter { it.point == ExtensionPoint.EXPORT } }
    var exportingDialog by remember(state.sessionKey, extensions) { mutableStateOf(false) }
    var selectedMessage by remember(state.sessionKey, extensions, state.currentLeafId) { mutableStateOf<String?>(null) }
    var request by remember(state.sessionKey, extensions, state.currentLeafId) { mutableStateOf<ActionRequest?>(null) }

    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris ->
        val source = imageSession ?: return@rememberLauncherForActivityResult
        imageSession = null
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        if (state.model?.vision == "NO") {
            nonVisionImageAlert = true
            return@rememberLauncherForActivityResult
        }
        onAttach(source, context.applicationContext, uris, true)
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val source = fileSession ?: return@rememberLauncherForActivityResult
        fileSession = null
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        if (state.model?.vision == "NO") {
            val (imgUris, otherUris) = uris.partition { isImageUri(context, it) }
            if (imgUris.isNotEmpty()) {
                nonVisionImageAlert = true
                if (otherUris.isNotEmpty()) {
                    onAttach(source, context.applicationContext, otherUris, false)
                }
                return@rememberLauncherForActivityResult
            }
        }
        onAttach(source, context.applicationContext, uris, false)
    }
    var formatting by remember { mutableStateOf(false) }
    val saveDocument = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val owner = pendingExport.owner
        val document = pendingExport.take(state, activeRegistry.value.registry)
        if (result.resultCode != android.app.Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        if (document == null) {
            Toast.makeText(context, "导出已中断，请重新选择格式", Toast.LENGTH_SHORT).show()
        } else {
            scope.launch {
                val message = writeUtf8ToUri(context, uri, document.content) {
                    owner == null || hostModels.valid(owner, activeRegistry.value)
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
    fun save(document: ExportDocument, owner: ActionRequest? = null) {
        pendingExport.begin(document, owner)
        saveDocument.launch(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
            type = document.mime
            putExtra(android.content.Intent.EXTRA_TITLE, document.fileName)
        })
    }

    val attachmentsByMessage = remember(state.attachments) { state.attachments.groupBy { it.messageId } }
    val canMutateHistory = !state.sending && !state.loading && !state.recovering && !state.importing
    val listState = rememberLazyListState()
    var followBottom by remember(state.sessionKey) { mutableStateOf(true) }
    val isAtBottom by remember(listState) { derivedStateOf { !listState.canScrollForward } }
    val dragging by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragging, isAtBottom) {
        if (dragging) followBottom = false else if (isAtBottom) followBottom = true
    }
    LaunchedEffect(state.sending) {
        if (state.sending) followBottom = true
    }
    val anchorPixels = with(LocalDensity.current) { 1.dp.roundToPx() }
    LaunchedEffect(state.sessionKey, state.messages.lastOrNull()?.id, followBottom) {
        if (!followBottom || state.messages.isEmpty()) return@LaunchedEffect
        val last = state.messages.lastIndex
        listState.scrollToItem(last + 1)
        // Only follow layout changes. Scrolling itself changes offsets, not these dimensions.
        snapshotFlow {
            val info = listState.layoutInfo
            info.visibleItemsInfo.lastOrNull { it.index == last }?.size to info.viewportEndOffset
        }.collectLatest {
            val info = listState.layoutInfo
            val item = info.visibleItemsInfo.lastOrNull { it.index == last } ?: return@collectLatest
            val end = item.offset + item.size + info.mainAxisItemSpacing + info.afterContentPadding
            val distance = end + anchorPixels - info.viewportEndOffset
            if (distance > 0) listState.animateScrollBy(distance.toFloat(), tween(110))
        }
    }

    val model = state.model
    val routeMode = state.routeMode
    val routeCase = state.routeCase

    state.toolRequest?.let { call ->
        AlertDialog(
            onDismissRequest = onStop,
            title = { Text("允许本次调用「${call.definition.label}」？") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(call.preview, style = MaterialTheme.typography.titleMedium)
                Text("在本机执行，结果会发回当前模型继续回答，可能产生额外费用。每条回复最多调用 ${app.chatme.net.ToolRegistry.MAX_ROUNDS} 次。")
                TextButton(onClick = onStop) { Text("停止回复") }
            } },
            confirmButton = { TextButton(onClick = { onToolDecision(call, true) }) { Text("允许一次") } },
            dismissButton = { TextButton(onClick = { onToolDecision(call, false) }) { Text("拒绝") } },
        )
    }

    val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val compact = imeOpen && LocalConfiguration.current.screenHeightDp < 500
    Column(modifier.fillMaxSize().imePadding()) {
        if (travels) TravelsRule() else if (rhine) RhineRule()
        if (!compact) Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .weight(1f)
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
                tools.forEach { tool ->
                    TextButton(onClick = { onToggleTool(tool.id) }, enabled = !state.sending && !state.loading,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                        val status = if (tool.id in state.enabledTools) "开" else "关"
                        Text("${tool.label}：$status", style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (state.conversationId != null && state.messages.isNotEmpty()) {
                    TextButton(
                        onClick = { exportingDialog = true },
                        enabled = canMutateHistory && !formatting && !pendingExport.busy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("导出", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            if (travels && welcome) {
                BlueprintSwitch(blueprint, onClick = { blueprint = !blueprint })
            }
        }
        if (state.notice.isNotBlank()) {
            Text(
                state.notice,
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                maxLines = if (imeOpen) 1 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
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
                .then(when {
                    terminal -> Modifier.terminalGrid(colors.outline.copy(alpha = .24f))
                    travels && !welcome -> Modifier.travelPostmark(colors)
                    else -> Modifier
                }),
        ) {
            // The artwork is a sibling of the live list. Keep it mounted for
            // the exit transition without delaying the first message or scrolling.
            if (travels || rhine) {
                if (rhine) RhineWatermark(Modifier.matchParentSize(), animate = welcome)
                androidx.compose.animation.AnimatedVisibility(
                    visible = welcome,
                    enter = fadeIn(tween(320)),
                    exit = fadeOut(tween(520)),
                    modifier = Modifier.matchParentSize(),
                ) {
                    if (travels) TravelsWelcome(blueprint) else RhineGreeting()
                }
            }
            if (terminal && welcome) {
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
                        if (message.toolTrace != "[]") {
                            Text(remember(message.role, message.toolTrace) {
                                try { message.toolLabels() } catch (_: Exception) { "工具记录损坏或版本不受支持" }
                            },
                                color = colors.primary, style = MaterialTheme.typography.bodyMedium)
                        }
                        MessageBubble(
                            message = message,
                            onExpandReasoning = { followBottom = false },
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
                                                val ids = includedHistoryIdsForContext(userPrefix, state.contextMessages)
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
                                    if (actions.isNotEmpty()) {
                                        IconButton(
                                            enabled = canMutateHistory,
                                            onClick = { selectedMessage = message.id },
                                        ) {
                                            Icon(Icons.Default.MoreHoriz, "消息操作", Modifier.size(18.dp))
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
        if (state.pending.isNotEmpty()) PendingStrip(state.pending, compact, canMutateHistory,
            onPreview = { previewPendingPath = it }, onRemove = onRemoveAttachment)
        if (travels) TravelsRule()
        val gutter = if (travels || rhine) 16.dp else 10.dp
        val inline = LocalConfiguration.current.run { screenWidthDp >= 560 && screenHeightDp < 500 }
        if (state.skillSelection != null && !compact) {
            SelectedSkillsBar(state, onChooseSkills)
        }
        val composerPadding = Modifier.padding(start = gutter, end = gutter, bottom = if (travels || rhine) 14.dp else 8.dp)
        val tools = @Composable { bar: Modifier ->
            Row(
                bar.then(if (rhine && !inline) Modifier.rhineTray(colors) else Modifier).padding(horizontal = 4.dp),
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
                if (skillState != null && skillState.ready && skillState.active) {
                    SkillPickerButton(state, skillState, onChooseSkills, onSkillCenter, inline)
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
                                if ((travels || rhine) && state.routeModeId == null && state.activeGearLabel == "default") "默认" else state.activeGearLabel,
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
        }
        val editor = @Composable { field: Modifier ->
            val composerShape = when {
                travels -> MaterialTheme.shapes.extraSmall
                rhine -> RoundedCornerShape(10.dp)
                terminal -> CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
                else -> RoundedCornerShape(22.dp)
            }
            Surface(
                modifier = if (rhine) field.rhineBrackets() else field,
                shape = composerShape,
                color = colors.surface.chatFill(),
                border = BorderStroke(
                    1.dp,
                    when {
                        travels -> colors.outline
                        terminal -> colors.primary.copy(alpha = 0.56f)
                        else -> colors.outlineVariant.chatFill()
                    },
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
                        placeholder = { Text(if (rhine) "输入消息…" else if (travels) "写下消息…" else "给 meme 发消息") },
                        maxLines = when { compact -> 1; inline -> 2; imeOpen -> 3; else -> 6 },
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
                            shape = if (travels) MaterialTheme.shapes.extraSmall else ButtonDefaults.shape,
                            modifier = Modifier.padding(bottom = 4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.error.chatFill(),
                                contentColor = colors.onError,
                            ),
                        ) { Text("停止") }
                    } else {
                        Button(
                            onClick = {
                                val ids = includedHistoryIdsForContext(
                                    state.messages,
                                    state.contextMessages,
                                    reserveForNewUser = true,
                                )
                                val needsConfirmation = state.model?.vision == "UNKNOWN" &&
                                    (state.pending.any { it.attachedImages().isNotEmpty() } || state.attachments.any { it.messageId in ids && it.mime.startsWith("image/") })
                                if (needsConfirmation) pendingVisionAction = PendingVisionAction.Send else onSend()
                            },
                            shape = if (travels) MaterialTheme.shapes.extraSmall else ButtonDefaults.shape,
                            contentPadding = if (travels || rhine) PaddingValues(10.dp) else ButtonDefaults.ContentPadding,
                            modifier = Modifier.padding(bottom = 4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (rhine) colors.onBackground else colors.primary.chatFill(),
                                contentColor = if (rhine) colors.background else colors.onPrimary,
                                disabledContainerColor = colors.onSurface.copy(alpha = .12f).chatFill(),
                            ),
                            enabled = (state.draft.isNotBlank() || state.pending.isNotEmpty()) && !state.loading && !state.recovering && !state.importing,
                        ) {
                            if (travels || rhine) Icon(Icons.AutoMirrored.Outlined.Send, "发送", Modifier.size(20.dp))
                            else Text("发送")
                        }
                    }
                }
            }
        }
        if (inline) {
            Row(composerPadding.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                tools(Modifier.weight(1f))
                editor(Modifier.weight(1f))
            }
        } else {
            Column(composerPadding) {
                tools(Modifier.fillMaxWidth())
                editor(Modifier)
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
                        val ids = includedHistoryIdsForContext(ancestorPrefix + message, state.contextMessages)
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
    selectedMessage?.let { messageId ->
        MessageActionPicker(actions, onChoose = {
            selectedMessage = null
            request = ActionRequest(extensions, it, state, messageId)
        }, dismiss = { selectedMessage = null })
    }
    request?.let { action ->
        if (action.valid(state, extensions)) {
            ActionDialog(action, hostModels, activeRegistry, confirm = { preview ->
                request = null
                if (action.entry.point == ExtensionPoint.MESSAGE) {
                    onInsert(preview)
                } else {
                    try {
                        save(preview.document(), action)
                    } catch (e: Exception) {
                        pendingExport.clear()
                        Toast.makeText(context, "无法选择文件：${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }, dismiss = { request = null })
        } else {
            LaunchedEffect(action) { request = null }
        }
    }
    if (exportingDialog) {
        AlertDialog(
            onDismissRequest = { exportingDialog = false },
            title = { Text("导出当前对话分支") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("仅导出当前活跃分支，不包含 API 密钥或附件原件。")
                    BuiltInFormat.entries.forEach { format ->
                        TextButton(onClick = {
                            exportingDialog = false
                            formatting = true
                            scope.launch {
                                try {
                                    val document = withContext(Dispatchers.Default) {
                                        state.exportSnapshot().format(format)
                                    }
                                    save(document)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    pendingExport.clear()
                                    Toast.makeText(context, "导出失败：${e.message}", Toast.LENGTH_SHORT).show()
                                } finally {
                                    formatting = false
                                }
                            }
                        }) { Text(format.label) }
                    }
                    formats.forEach { format ->
                        TextButton(onClick = {
                            exportingDialog = false
                            request = ActionRequest(extensions, format, state)
                        }) {
                            Column {
                                Text("${format.name} (.${format.extension})")
                                Text(format.id, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { exportingDialog = false }) { Text("取消") } },
        )
    }
}

@Composable
internal fun PendingStrip(files: List<PendingFile>, compact: Boolean, removable: Boolean,
                         onPreview: (String) -> Unit, onRemove: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        files.forEachIndexed { index, file -> key(file.path) {
            val image = file.mime.startsWith("image/")
            val label = if (image) "图片 ${index + 1}" else file.name
            Box {
                val preview = Modifier.padding(top = 6.dp, end = 6.dp).clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant).clickable { onPreview(file.path) }
                if (image) {
                    var thumbnail by remember { mutableStateOf<ImageBitmap?>(null) }
                    LaunchedEffect(file.path) {
                        thumbnail = withContext(Dispatchers.IO) {
                            app.chatme.data.readingFiles(listOf(file.path)) {
                                try { decodeSampled(file.path, 320) } catch (_: IllegalStateException) { null }
                            }
                        }
                    }
                    val size = preview.size(if (compact) 44.dp else 68.dp)
                    val bitmap = thumbnail
                    if (bitmap != null) Image(bitmap, label, size, contentScale = ContentScale.Crop)
                    else Icon(Icons.Default.Image, label, size.padding(10.dp))
                } else {
                    val doc = file.doc
                    val detail = doc?.let { if (it.ready) it.notes.joinToString("；") else it.blockingReason }.orEmpty()
                    Text(listOf(pendingLabel(file), detail).filter { it.isNotEmpty() }.joinToString("\n"),
                        preview.widthIn(max = 230.dp).padding(start = 10.dp, end = 24.dp, top = 8.dp, bottom = 8.dp),
                        color = if (doc?.ready == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp, maxLines = if (compact) 1 else 3, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { onRemove(file.path) }, enabled = removable,
                    modifier = Modifier.align(Alignment.TopEnd).size(28.dp)) {
                    Icon(Icons.Default.Close, "移除$label", Modifier.size(20.dp)
                        .background(Color.Black.copy(alpha = .76f), CircleShape).padding(3.dp), tint = Color.White)
                }
            }
        } }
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
