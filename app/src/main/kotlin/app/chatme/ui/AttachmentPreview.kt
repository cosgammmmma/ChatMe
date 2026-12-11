package app.chatme.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class Preview(val image: ImageBitmap? = null, val text: String = "", val error: String = "")

@Composable
internal fun AttachmentPreview(file: PendingFile, onClose: () -> Unit) {
    var result by remember(file.path) { mutableStateOf<Preview?>(null) }
    LaunchedEffect(file.path) {
        result = withContext(Dispatchers.IO) {
            try {
                val checked = inspectPicked(file)
                if (checked.mime.startsWith("image/")) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.path, bounds)
                    var sample = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
                    val bitmap = checkNotNull(BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })) { "无法解码图片" }
                    Preview(image = bitmap.asImageBitmap())
                } else Preview(text = checkNotNull(checked.text))
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { Preview(error = "预览失败：${e.message}") }
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(file.name) },
        text = {
            val preview = result
            when {
                preview == null -> Text("正在读取…")
                preview.error.isNotEmpty() -> Text(preview.error)
                preview.image != null -> Image(preview.image, file.name, Modifier.fillMaxWidth().heightIn(max = 420.dp))
                else -> SelectionContainer { Text(preview.text, Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}
