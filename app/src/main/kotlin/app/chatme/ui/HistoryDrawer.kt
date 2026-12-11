package app.chatme.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.data.ConversationSearchHit
import kotlinx.coroutines.flow.Flow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Clear
import app.chatme.data.ConversationEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryDrawer(
    conversations: List<ConversationEntity>,
    activeId: String,
    onSearch: (String) -> Flow<List<ConversationSearchHit>>,
    onDismiss: () -> Unit,
    onOpen: (String) -> Unit,
    onNew: (String) -> Unit,
    onDelete: (String) -> Unit,
    onRename: suspend (String, String) -> Unit,
) {
    var menuId by remember { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    val initialHits = remember(conversations) {
        conversations.map { ConversationSearchHit(it.id, it.title, it.updatedAt, null) }
    }
    val hits by remember(query) { onSearch(query) }.collectAsState(
        initial = if (query.isBlank()) initialHits else emptyList(),
    )
    val byId = remember(conversations) { conversations.associateBy { it.id } }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("对话历史", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { name = ""; error = null; creating = true }) {
                Icon(Icons.Default.Add, null)
                Text("新建对话")
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("搜索标题或消息内容") },
            singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, "搜索历史") },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) { Icon(Icons.Default.Clear, "清除搜索") }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        )
        if (query.isNotBlank() && hits.isEmpty()) {
            Text(
                "未找到匹配对话",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        if (query.isBlank() && conversations.isEmpty()) {
            Text("还没有对话", Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 20.dp)) {
            items(hits, key = { it.id }) { row ->
                val title = row.title.ifBlank { firstSentenceTitle(byId[row.id]?.draftText.orEmpty()).ifBlank { "未命名草稿" } }
                val active = row.id == activeId
                Surface(shape = MaterialTheme.shapes.medium,
                    color = if (active) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).heightIn(min = 48.dp)
                            .semantics { selected = active }.clickable { onOpen(row.id) }
                            .wrapContentHeight().padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (query.isNotBlank() && !row.matchedText.isNullOrBlank()) {
                                Text(extractSearchSnippet(row.matchedText, query), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Box {
                            IconButton(onClick = { menuId = row.id }) {
                                Icon(Icons.Default.MoreVert, "更多操作，$title")
                            }
                            DropdownMenu(menuId == row.id, { menuId = null }) {
                                DropdownMenuItem(text = { Text("重命名") }, onClick = {
                                    menuId = null
                                    name = row.title.ifBlank { firstSentenceTitle(byId[row.id]?.draftText.orEmpty()) }
                                    error = null
                                    renameId = row.id
                                })
                                DropdownMenuItem(text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                                    onClick = { menuId = null; deleteId = row.id })
                            }
                        }
                    }
                }
            }
        }
    }
    if (creating || renameId != null) {
        val dismiss = { if (!saving) { creating = false; renameId = null } }
        AlertDialog(onDismissRequest = dismiss,
            title = { Text(if (creating) "新建对话" else "重命名对话") },
            text = {
                OutlinedTextField(name, { name = it; error = null }, Modifier.fillMaxWidth(), singleLine = true,
                    enabled = !saving, label = { Text(if (creating) "标题（选填）" else "对话标题") },
                    isError = error != null,
                    supportingText = if (creating || error != null) {
                        { Text(error ?: "留空时使用首条消息的第一句话") }
                    } else null)
            },
            confirmButton = {
                TextButton(enabled = !saving && (creating || name.isNotBlank()), onClick = {
                    val id = renameId
                    if (id == null) {
                        creating = false
                        onNew(name.trim())
                    } else {
                        saving = true
                        scope.launch {
                            try {
                                onRename(id, name.trim())
                                renameId = null
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { error = e.message ?: "保存失败，请重试" }
                            finally { saving = false }
                        }
                    }
                }) { Text(if (creating) "创建" else "保存") }
            }, dismissButton = { TextButton(onClick = dismiss, enabled = !saving) { Text("取消") } })
    }
    deleteId?.let { id ->
        AlertDialog(onDismissRequest = { deleteId = null },
            title = { Text("删除对话？") }, text = { Text("此对话的消息和附件将被删除，无法撤销。") },
            confirmButton = { TextButton(onClick = { deleteId = null; onDelete(id) }) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            } }, dismissButton = { TextButton(onClick = { deleteId = null }) { Text("取消") } })
    }
}
