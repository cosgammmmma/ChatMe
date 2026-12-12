package app.chatme.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.chatme.core.ExtensionManifest
import app.chatme.core.ExtensionPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun MessageActionPicker(
    actions: List<ExtensionManifest>,
    onChoose: (ExtensionManifest) -> Unit,
    dismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("消息操作") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                actions.forEach { action ->
                    TextButton(onClick = { onChoose(action) }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(action.name)
                            Text(action.id, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
internal fun ActionDialog(request: ActionRequest, confirm: (ActionPreview) -> Unit, dismiss: () -> Unit) {
    var preview by remember(request) { mutableStateOf<ActionPreview?>(null) }
    val context = LocalContext.current
    LaunchedEffect(request) {
        try {
            preview = withContext(Dispatchers.Default) { request.render() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Toast.makeText(context, "操作失败：${e.message}", Toast.LENGTH_LONG).show()
            dismiss()
        }
    }
    val export = request.entry.point == ExtensionPoint.EXPORT
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(request.entry.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).heightIn(min = 64.dp)) {
                Text(request.entry.id, style = MaterialTheme.typography.labelSmall)
                Text(
                    if (export) "当前分支 · 保存到所选文件" else "选中消息 · 追加到草稿末尾，不会自动发送",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                )
                val content = preview?.content
                Text(content?.take(4096) ?: "正在生成预览…")
                if (content != null && content.length > 4096) {
                    Text("仅预览前 4096 个字符，确认后使用全部 ${content.length} 个字符。")
                }
            }
        },
        confirmButton = {
            TextButton(enabled = preview != null, onClick = { preview?.let(confirm) }) {
                Text(if (export) "选择保存位置" else "追加到草稿")
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}
