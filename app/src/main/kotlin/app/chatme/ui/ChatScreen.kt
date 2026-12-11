package app.chatme.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ChatScreen(
    state: ChatState,
    modifier: Modifier = Modifier,
    onSend: () -> Unit,
    onDraft: (String) -> Unit,
    onStop: () -> Unit,
    onPickModel: () -> Unit,
    onAttach: (String, PendingFile) -> Unit,
    onAttachError: (String, String) -> Unit,
) {
    val context = LocalContext.current
    var imageSession by remember { mutableStateOf(state.sessionKey) }
    var fileSession by remember { mutableStateOf(state.sessionKey) }
    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        uris.forEach { uri ->
            try {
                onAttach(imageSession, copyPicked(context, uri, image = true))
            } catch (e: Exception) {
                onAttachError(imageSession, e.message ?: "图片没读到")
            }
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { uri ->
            try {
                onAttach(fileSession, copyPicked(context, uri, image = false))
            } catch (e: Exception) {
                onAttachError(fileSession, e.message ?: "文件没读到")
            }
        }
    }
    Column(modifier.fillMaxSize().imePadding()) {
        val model = state.model
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            if (state.providerName.isNotBlank()) {
                Text(state.providerName, color = Color.Gray, fontSize = 12.sp)
            }
            Row {
                TextButton(onClick = onPickModel, enabled = !state.loading) {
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
            Text(state.pending.joinToString("、") { it.name }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        Row(Modifier.padding(horizontal = 4.dp)) {
            IconButton(enabled = !state.loading, onClick = {
                imageSession = state.sessionKey
                images.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }) {
                Icon(Icons.Default.Image, "加载图片")
            }
            IconButton(enabled = !state.loading, onClick = {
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
            )
            if (state.sending) {
                Button(onClick = onStop, Modifier.padding(start = 8.dp)) { Text("停止") }
            } else {
                Button(
                    onClick = onSend,
                    Modifier.padding(start = 8.dp),
                    enabled = state.draft.isNotBlank() && !state.loading,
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
