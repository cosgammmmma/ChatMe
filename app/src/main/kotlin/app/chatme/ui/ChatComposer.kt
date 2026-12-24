package app.chatme.ui

import app.chatme.runtime.*

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.data.gearsOf
import app.chatme.documents.PdfMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
internal fun ChatComposer(
    state: ChatState,
    compact: Boolean,
    imeOpen: Boolean,
    travels: Boolean,
    rhine: Boolean,
    canMutateHistory: Boolean,
    onDraft: (String) -> Unit,
    onSteerInput: (String) -> Unit = {},
    onSteer: () -> Unit = {},
    onSend: () -> Unit,
    onStop: () -> Unit,
    onPickModel: () -> Unit,
    onCycleEffort: () -> Unit,
    onChooseSkills: (Any, List<app.chatme.skills.SkillEntry>, Boolean) -> Unit,
    onAttach: (String, Context, List<Uri>, Boolean) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSteerAttach: (String, Context, List<Uri>, Boolean) -> Unit = { _, _, _, _ -> },
    onRemoveSteerAttachment: (String) -> Unit = {},
    onConfigureDocument: (String, PdfMode, String) -> Unit,
    onShowNonVisionAlert: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val terminal = LocalTerminal.current
    val model = state.model
    val routeMode = state.routeMode
    val steerMode = state.sending && state.activeRunSession == state.sessionKey
    val otherSessionBusy = state.sending && state.activeRunSession != null && state.activeRunSession != state.sessionKey
    var imageSession by rememberSaveable { mutableStateOf<String?>(null) }
    var fileSession by rememberSaveable { mutableStateOf<String?>(null) }
    var imageForSteer by rememberSaveable { mutableStateOf(false) }
    var fileForSteer by rememberSaveable { mutableStateOf(false) }
    var previewPendingPath by remember { mutableStateOf<String?>(null) }

    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris ->
        val source = imageSession ?: return@rememberLauncherForActivityResult
        val asSteer = imageForSteer
        imageSession = null
        imageForSteer = false
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        if (state.model?.vision == "NO") {
            onShowNonVisionAlert()
            return@rememberLauncherForActivityResult
        }
        if (asSteer && state.sending && state.activeRunSession == source) {
            onSteerAttach(source, context.applicationContext, uris, true)
        } else {
            onAttach(source, context.applicationContext, uris, true)
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val source = fileSession ?: return@rememberLauncherForActivityResult
        val asSteer = fileForSteer
        fileSession = null
        fileForSteer = false
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val targetAttach = if (asSteer && state.sending && state.activeRunSession == source) onSteerAttach else onAttach
        if (state.model?.vision == "NO") {
            val (imgUris, otherUris) = uris.partition { isImageUri(context, it) }
            if (imgUris.isNotEmpty()) {
                onShowNonVisionAlert()
                if (otherUris.isNotEmpty()) {
                    targetAttach(source, context.applicationContext, otherUris, false)
                }
                return@rememberLauncherForActivityResult
            }
        }
        targetAttach(source, context.applicationContext, uris, false)
    }

    if (steerMode && state.steerPending.isNotEmpty()) {
        PendingStrip(
            files = state.steerPending,
            compact = compact,
            removable = !state.loading && !state.recovering && !state.importing,
            onPreview = { previewPendingPath = it },
            onRemove = onRemoveSteerAttachment,
        )
    } else if (state.pending.isNotEmpty()) {
        PendingStrip(
            files = state.pending,
            compact = compact,
            removable = canMutateHistory,
            onPreview = { previewPendingPath = it },
            onRemove = onRemoveAttachment,
        )
    }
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
                        onShowNonVisionAlert()
                    } else {
                        imageSession = state.sessionKey
                        imageForSteer = steerMode
                        images.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }
                },
            ) {
                Icon(Icons.Default.Image, if (steerMode) "追加图片" else "加载图片")
            }
            IconButton(
                enabled = !state.loading && !state.recovering && !state.importing,
                onClick = {
                    fileSession = state.sessionKey
                    fileForSteer = steerMode
                    files.launch(arrayOf("*/*"))
                },
            ) {
                Icon(Icons.Default.AttachFile, if (steerMode) "追加文件" else "加载文件")
            }
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                val showGear = state.routeModeId != null || (model != null && gearsOf(model).size > 1)
                if (showGear) {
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
    }
    val editor = @Composable { field: Modifier ->
        val composerShape = when {
            travels -> MaterialTheme.shapes.extraSmall
            rhine -> RoundedCornerShape(10.dp)
            terminal -> CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
            else -> RoundedCornerShape(22.dp)
        }
        val buttonShape = if (travels) MaterialTheme.shapes.extraSmall else ButtonDefaults.shape
        Surface(
            modifier = if (rhine) field.rhineBrackets() else field,
            shape = composerShape,
            color = colors.surface.chatFill(),
            border = BorderStroke(
                1.dp,
                when {
                    steerMode -> colors.primary.copy(alpha = 0.72f)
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
                val placeholderText = when {
                    steerMode && (compact || inline) -> "补充要求或附件…"
                    steerMode -> "补充要求或附件（当前步完成后生效）…"
                    otherSessionBusy -> "其他会话生成中，可先编辑草稿…"
                    rhine -> "输入消息…"
                    travels -> "写下消息…"
                    else -> "给 meme 发消息"
                }
                TextField(
                    value = if (steerMode) state.steerInput else state.draft,
                    onValueChange = if (steerMode) onSteerInput else onDraft,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(placeholderText, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                when {
                    steerMode -> {
                        Button(
                            onClick = onSteer,
                            shape = buttonShape,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            modifier = Modifier.padding(bottom = 4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (rhine) colors.onBackground else colors.primary.chatFill(),
                                contentColor = if (rhine) colors.background else colors.onPrimary,
                                disabledContainerColor = colors.onSurface.copy(alpha = .12f).chatFill(),
                            ),
                            enabled = (state.steerInput.isNotBlank() || state.steerPending.isNotEmpty()) && !state.loading && !state.recovering && !state.importing,
                        ) { Text("追加", maxLines = 1) }
                        Spacer(Modifier.width(4.dp))
                        Button(
                            onClick = onStop,
                            shape = buttonShape,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            modifier = Modifier.padding(bottom = 4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.error.chatFill(),
                                contentColor = colors.onError,
                            ),
                        ) { Text("停止", maxLines = 1) }
                    }
                    state.sending -> {
                        Button(
                            onClick = onStop,
                            shape = buttonShape,
                            modifier = Modifier.padding(bottom = 4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.error.chatFill(),
                                contentColor = colors.onError,
                            ),
                        ) { Text("停止", maxLines = 1) }
                    }
                    else -> {
                        Button(
                            onClick = onSend,
                            shape = buttonShape,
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
    }
    val modeHint = when {
        steerMode -> "生成中 · 可追加补充要求或图片/文档（当前步完成后吸收）"
        otherSessionBusy -> "其他会话正在生成回复，当前会话暂不可发送"
        else -> null
    }
    if (inline) {
        Row(composerPadding.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            tools(Modifier.weight(1f))
            editor(Modifier.weight(1f))
        }
    } else {
        Column(composerPadding) {
            if (modeHint != null && !compact) {
                Text(
                    modeHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (steerMode) colors.primary else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 2.dp),
                )
            }
            tools(Modifier.fillMaxWidth())
            editor(Modifier)
        }
    }

    previewPendingPath?.let { path ->
        val file = (state.pending + state.steerPending).firstOrNull { it.path == path }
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
                        onShowNonVisionAlert()
                    } else {
                        onConfigureDocument(file.path, mode, range)
                    }
                },
                onClose = { previewPendingPath = null },
            )
        }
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
