package app.chatme.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.chatme.data.ConversationEntity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryDrawer(
    conversations: List<ConversationEntity>,
    onDismiss: () -> Unit,
    onOpen: (String) -> Unit,
    onNew: () -> Unit,
    onDelete: (String) -> Unit,
) {
    var pending by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Button(onClick = onNew, Modifier.padding(16.dp)) {
            Icon(Icons.Default.Add, null)
            Text("新对话")
        }
        LazyColumn {
            items(conversations, key = { it.id }) { row ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        row.title.ifBlank { "未命名" },
                        Modifier.weight(1f).clickable { onOpen(row.id) }.padding(16.dp),
                    )
                    IconButton(onClick = { pending = row.id }) { Icon(Icons.Default.Delete, "删除") }
                }
            }
        }
    }
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { pending = null },
            text = { Text("是否删除对话？不可撤销。") },
            confirmButton = {
                Button(
                    onClick = {
                        onDelete(pending!!)
                        pending = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text("取消", color = Color.Gray) }
            },
        )
    }
}
