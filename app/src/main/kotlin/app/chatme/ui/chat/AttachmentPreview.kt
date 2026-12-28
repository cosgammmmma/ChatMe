package app.chatme.ui.chat

import app.chatme.runtime.*

import app.chatme.documents.*

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private data class Preview(
    val image: ImageBitmap? = null,
    val text: String = "",
    val doc: DocMeta? = null,
    val error: String = "",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AttachmentPreview(
    file: PendingFile,
    editable: Boolean = false,
    busy: Boolean = false,
    onConfigure: ((PdfMode, String) -> Unit)? = null,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember(file.path, file.doc, file.text) { mutableStateOf<Preview?>(null) }
    var saving by remember(file.path) { mutableStateOf(false) }
    var saveNotice by remember(file.path) { mutableStateOf("") }
    var selectedMode by remember(file.path, file.doc?.pdfMode) { mutableStateOf(file.doc?.pdfMode ?: PdfMode.TEXT) }
    var rangeInput by remember(file.path, file.doc?.rangeSpec) {
        mutableStateOf(
            file.doc?.rangeSpec?.ifBlank {
                if (file.doc.totalUnits > 0) "1-${file.doc.totalUnits}" else ""
            }.orEmpty(),
        )
    }
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(file.mime.ifBlank { "application/octet-stream" }),
    ) { destUri ->
        if (destUri == null) return@rememberLauncherForActivityResult
        saving = true
        saveNotice = ""
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    app.chatme.data.readingFiles(listOf(file.path)) {
                        exportAttachmentToUri(context.applicationContext, file.path, destUri)
                    }
                }
                saveNotice = "图片已保存"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                saveNotice = "保存失败：${e.message}"
            } finally {
                saving = false
            }
        }
    }
    LaunchedEffect(file.path, file.doc, file.text) {
        result = withContext(Dispatchers.IO) { app.chatme.data.readingFiles(file.allLocalPaths()) {
            try {
                val checked = if (file.doc != null) file else inspectPicked(file)
                val meta = checked.doc
                when {
                    checked.mime.startsWith("image/") -> Preview(image = decodeSampled(checked.path))
                    meta?.kind == "pdf" -> {
                        val previewImage = when {
                            meta.pdfMode == PdfMode.IMAGES && meta.renderedImages.isNotEmpty() -> decodeSampled(meta.renderedImages.first())
                            checked.text.isNullOrBlank() && meta.totalUnits > 0 ->
                                renderPdfPagePreview(File(checked.path), meta.selectedUnits.firstOrNull() ?: 1).asImageBitmap()
                            else -> null
                        }
                        Preview(image = previewImage, text = checked.text.orEmpty(), doc = meta)
                    }
                    meta?.kind == "docx" -> Preview(text = checked.text.orEmpty(), doc = meta)
                    else -> Preview(text = checkNotNull(checked.text))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Preview(error = "预览失败：${e.message}")
            }
        } }
    }
    val canSaveImage = file.mime.startsWith("image/") && result?.image != null
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(file.name) },
        text = {
            val preview = result
            when {
                preview == null -> Text("正在读取…")
                preview.error.isNotEmpty() -> Text(preview.error)
                preview.doc != null -> {
                    val meta = preview.doc
                    Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                        if (meta.kind == "pdf") {
                            val textInfo = formatRanges(meta.textPages).ifEmpty { "无" }
                            val scanInfo = formatRanges(meta.scannedPages).ifEmpty { "无" }
                            Text(
                                "PDF 共 ${meta.totalUnits} 页｜有文字页：$textInfo｜扫描/无文字页：$scanInfo",
                                fontSize = 13.sp,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        } else {
                            Text(
                                "DOCX 共 ${meta.totalUnits} 段｜当前范围：${meta.rangeSpec.ifEmpty { "未选" }}",
                                fontSize = 13.sp,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }
                        if (meta.blockingReason.isNotEmpty()) {
                            Text(meta.blockingReason, color = Color(0xFFB3261E), fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp))
                        }
                        if (meta.notes.isNotEmpty()) {
                            Text(meta.notes.joinToString("\n"), color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
                        }
                        if (editable && onConfigure != null && meta.totalUnits > 0) {
                            if (meta.kind == "pdf") {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PdfMode.entries.forEach { mode ->
                                        FilterChip(
                                            selected = selectedMode == mode,
                                            onClick = { selectedMode = mode },
                                            label = { Text(mode.label) },
                                            enabled = !busy,
                                        )
                                    }
                                }
                            }
                            OutlinedTextField(
                                value = rangeInput,
                                onValueChange = { rangeInput = it },
                                label = { Text(if (meta.kind == "pdf") "页码范围（如 1-3 或 1,3）" else "段落范围（如 1-50）") },
                                singleLine = true,
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            )
                            Button(
                                onClick = { onConfigure(selectedMode, rangeInput) },
                                enabled = !busy && rangeInput.isNotBlank(),
                                modifier = Modifier.padding(top = 6.dp, bottom = 8.dp),
                            ) {
                                Text(if (busy) "处理中…" else "应用处理")
                            }
                        }
                        if (preview.image != null) {
                            val pageCaption = if (meta.pdfMode == PdfMode.IMAGES && meta.renderedImages.size > 1) {
                                "预览第 ${meta.selectedUnits.firstOrNull() ?: 1} 页（共导出 ${meta.renderedImages.size} 张图片）"
                            } else {
                                "页面预览（第 ${meta.selectedUnits.firstOrNull() ?: 1} 页）"
                            }
                            Text(pageCaption, fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(bottom = 4.dp))
                            Image(preview.image, file.name, Modifier.fillMaxWidth().heightIn(max = 280.dp))
                        }
                        if (preview.text.isNotEmpty()) {
                            SelectionContainer {
                                Text(preview.text, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                }
                preview.image != null -> Column {
                    Image(preview.image, file.name, Modifier.fillMaxWidth().heightIn(max = 400.dp))
                    if (saveNotice.isNotEmpty()) {
                        Text(
                            saveNotice,
                            fontSize = 12.sp,
                            color = if (saveNotice.startsWith("保存失败")) Color(0xFFB3261E) else Color.Gray,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
                else -> SelectionContainer { Text(preview.text, Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) }
            }
        },
        dismissButton = if (canSaveImage) {
            {
                TextButton(
                    enabled = !saving,
                    onClick = { saveLauncher.launch(suggestedExportName(file.name, file.mime)) },
                ) {
                    Text(if (saving) "保存中…" else "保存图片")
                }
            }
        } else {
            null
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}

internal fun suggestedExportName(name: String, mime: String): String {
    val sanitized = name
        .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
        .trim()
        .trimStart('.')
        .ifBlank { "chatme-image" }
    val ext = when (mime.lowercase()) {
        "image/png" -> ".png"
        "image/jpeg", "image/jpg" -> ".jpg"
        "image/webp" -> ".webp"
        "image/gif" -> ".gif"
        else -> ""
    }
    if (ext.isEmpty()) return sanitized
    val lower = sanitized.lowercase()
    val hasMatchingExt = when (ext) {
        ".jpg" -> lower.endsWith(".jpg") || lower.endsWith(".jpeg")
        else -> lower.endsWith(ext)
    }
    if (hasMatchingExt) return sanitized
    val lastDot = sanitized.lastIndexOf('.')
    val stem = if (lastDot > 0 && sanitized.length - lastDot <= 6) {
        sanitized.substring(0, lastDot)
    } else {
        sanitized
    }.ifBlank { "chatme-image" }
    return "$stem$ext"
}

internal fun exportAttachmentToUri(context: Context, sourcePath: String, destUri: Uri): Long {
    val source = File(sourcePath)
    require(source.isFile && source.length() > 0L) { "原图片文件缺失或为空" }
    val out = context.contentResolver.openOutputStream(destUri, "w")
        ?: throw IOException("无法打开系统保存目标")
    return out.use { output ->
        source.inputStream().use { input ->
            val copied = input.copyTo(output)
            output.flush()
            copied
        }
    }
}

internal fun decodeSampled(path: String, maxSide: Int = 1024): ImageBitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
    val bitmap = checkNotNull(BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })) { "无法解码图片" }
    return bitmap.asImageBitmap()
}
