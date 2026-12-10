package app.chatme.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
fun ChatScreen(
    state: ChatState,
    modifier: Modifier = Modifier,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onPickModel: () -> Unit,
    onAttach: (String) -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val images = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        uris.forEach { uri -> onAttach(context.contentResolver.queryName(uri)) }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { uri -> onAttach(context.contentResolver.queryName(uri)) }
    }
    Column(modifier.fillMaxSize().imePadding()) {
        val model = state.model
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            TextButton(onClick = onPickModel) {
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
        if (state.notice.isNotBlank()) {
            Text(state.notice, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        LazyColumn(
            Modifier
                .weight(1f)
                .padding(horizontal = 16.dp),
        ) {
            items(state.messages, key = { it.id }) { message ->
                Text(
                    "${if (message.role == "user") "我" else "meme"}：${message.text}",
                    Modifier.padding(vertical = 8.dp).fillMaxWidth(),
                )
            }
        }
        if (state.pending.isNotEmpty()) {
            Text(state.pending.joinToString("、"), Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        Row(Modifier.padding(horizontal = 4.dp)) {
            IconButton(onClick = { images.launch("image/*") }) { Icon(Icons.Default.Image, "加载图片") }
            IconButton(onClick = { files.launch(arrayOf("*/*")) }) { Icon(Icons.Default.AttachFile, "加载文件") }
        }
        Row(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("给 meme 发消息") },
                maxLines = 6,
            )
            if (state.sending) {
                Button(onClick = onStop, Modifier.padding(start = 8.dp)) { Text("停止") }
            } else {
                Button(
                    onClick = {
                        onSend(draft)
                        draft = ""
                    },
                    Modifier.padding(start = 8.dp),
                    enabled = draft.isNotBlank(),
                ) { Text("发送") }
            }
        }
    }
}

private fun visionLabel(vision: String) = when (vision) {
    "YES" -> "可看图"
    "NO" -> "仅文字"
    else -> "看图未确认"
}

private fun android.content.ContentResolver.queryName(uri: android.net.Uri): String {
    val cursor = query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
    cursor?.use {
        if (it.moveToFirst()) return it.getString(0)
    }
    return uri.lastPathSegment ?: "未命名"
}
