package app.chatme.ui.chat

import app.chatme.runtime.*

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.documents.PdfMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.NonRestartableComposable

@Composable
@NonRestartableComposable
internal fun PendingAttachmentStrip(
    state: ChatState,
    steerMode: Boolean,
    compact: Boolean,
    canMutateHistory: Boolean,
    onPreview: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onRemoveSteerAttachment: (String) -> Unit,
) {
    if (steerMode && state.steerPending.isNotEmpty()) {
        PendingStrip(
            files = state.steerPending,
            compact = compact,
            removable = !state.loading && !state.recovering && !state.importing,
            onPreview = onPreview,
            onRemove = onRemoveSteerAttachment,
        )
    } else if (state.pending.isNotEmpty()) {
        PendingStrip(
            files = state.pending,
            compact = compact,
            removable = canMutateHistory,
            onPreview = onPreview,
            onRemove = onRemoveAttachment,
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
