package app.chatme.ui.chat

import app.chatme.ui.theme.DialogSystemBars
import app.chatme.ui.theme.LocalRhine
import app.chatme.ui.theme.LocalTravels
import app.chatme.ui.theme.RhineHeading
import app.chatme.ui.theme.RhineOrange
import app.chatme.ui.theme.RhineRule
import app.chatme.runtime.*

import app.chatme.markdown.extractSearchSnippet
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.data.ConversationEntity
import app.chatme.data.ConversationSearchHit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

private const val SEARCH_DEBOUNCE_MS = 250L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryDrawer(
    conversations: List<ConversationEntity>,
    onSearch: (String) -> Flow<List<ConversationSearchHit>>,
    onDismiss: () -> Unit,
    onOpen: (String, String?) -> Unit,
    onNew: (String) -> Unit,
    onRename: (String, String) -> Unit = { _, _ -> },
    onDelete: (String) -> Unit,
    activeConversationId: String? = null,
) {
    val travels = LocalTravels.current
    val rhine = LocalRhine.current
    var pending by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<ConversationSearchHit?>(null) }
    var renameText by remember { mutableStateOf("") }
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var debouncedQuery by remember { mutableStateOf("") }
    LaunchedEffect(query) {
        if (query.isBlank()) {
            debouncedQuery = ""
        } else {
            delay(SEARCH_DEBOUNCE_MS)
            debouncedQuery = query
        }
    }
    val initialHits = remember(conversations) {
        conversations.map { ConversationSearchHit(it.id, it.title, it.updatedAt, null) }
    }
    var hits by remember { mutableStateOf(initialHits) }
    var settledQuery by remember { mutableStateOf("") }
    LaunchedEffect(conversations, debouncedQuery) {
        if (debouncedQuery.isBlank()) {
            hits = initialHits
            settledQuery = ""
        }
    }
    LaunchedEffect(debouncedQuery) {
        if (debouncedQuery.isNotBlank()) {
            onSearch(debouncedQuery).collect { result ->
                hits = result
                settledQuery = debouncedQuery
            }
        }
    }
    val byId = remember(conversations) { conversations.associateBy { it.id } }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        DialogSystemBars()
        val newConversation = { name = ""; naming = true }
        val search: @Composable () -> Unit = {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索标题或全部分支消息") },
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
            if (debouncedQuery.isNotBlank() && settledQuery == debouncedQuery && hits.isEmpty()) {
                Text(
                    "未找到匹配对话",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
        if (!rhine) {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (travels) {
                    CorrespondenceMark(Modifier.size(30.dp))
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text("对话档案", style = MaterialTheme.typography.titleMedium, letterSpacing = 1.sp)
                        Text(
                            "ARCHIVE  /  ${conversations.size.toString().padStart(2, '0')}",
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.sp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Button(
                    onClick = newConversation,
                    shape = if (travels) MaterialTheme.shapes.small else ButtonDefaults.shape,
                ) {
                    Icon(Icons.Default.Add, null)
                    Text("新建对话")
                }
            }
            search()
        }
        LazyColumn {
            if (rhine) {
                // Let the larger masthead scroll away so searches remain reachable above the keyboard.
                item { RhineHistoryHeader(newConversation) }
                item { search() }
            }
            items(hits, key = { it.id }) { row ->
                val active = (travels || rhine) && row.id == activeConversationId
                val highlight = when {
                    !active -> Modifier
                    rhine -> Modifier.background(MaterialTheme.colorScheme.surface).rhineStripe()
                    else -> Modifier.background(MaterialTheme.colorScheme.primaryContainer)
                }
                Row(highlight.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        Modifier
                            .weight(1f)
                            .then(if (active) Modifier.semantics { selected = true } else Modifier)
                            .clickable {
                                val targetMsg = row.matchedMessageId.takeIf { debouncedQuery.isNotBlank() && !row.matchedActive }
                                onOpen(row.id, targetMsg)
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        val displayTitle = row.title.ifBlank {
                            firstSentenceTitle(byId[row.id]?.draftText.orEmpty()).ifBlank { "未命名草稿" }
                        }
                        Text(
                            displayTitle,
                            color = when {
                                active && rhine -> MaterialTheme.colorScheme.onSurface
                                active -> MaterialTheme.colorScheme.onPrimaryContainer
                                else -> Color.Unspecified
                            },
                            fontWeight = if (active && rhine) FontWeight.SemiBold else null,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (debouncedQuery.isNotBlank() && !row.matchedText.isNullOrBlank()) {
                            val prefix = if (!row.matchedActive) "[历史分支] " else ""
                            Text(
                                prefix + extractSearchSnippet(row.matchedText, debouncedQuery),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                    IconButton(onClick = {
                        renaming = row
                        renameText = row.title
                    }) { Icon(Icons.Default.Edit, "重命名") }
                    IconButton(onClick = { pending = row.id }) { Icon(Icons.Default.Delete, "删除") }
                }
                if (travels) {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = .5.dp)
                }
            }
        }
    }
    if (naming) {
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text("新建对话") },
            text = {
                OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    label = { Text("对话名称") }, singleLine = true,
                )
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = { onNew(name.trim()); naming = false }) { Text("创建") }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text("取消") } },
        )
    }
    renaming?.let { target ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("重命名对话") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("对话标题") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = renameText.isNotBlank(),
                    onClick = {
                        onRename(target.id, renameText.trim())
                        renaming = null
                    },
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("取消") } },
        )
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

@Composable
private fun RhineHistoryHeader(onNew: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 6.dp)) {
        Text(
            "RHINE LAB / PERSONAL WORKSPACE",
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall,
            letterSpacing = .8.sp,
        )
        RhineHeading(Modifier.padding(vertical = 6.dp))
        RhineRule(Modifier.fillMaxWidth())
        Surface(
            onClick = onNew,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).semantics { role = Role.Button },
            color = colors.surface,
            shape = RectangleShape,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "New chat",
                        fontSize = 22.sp,
                        lineHeight = 26.sp,
                        letterSpacing = (-.7).sp,
                        fontWeight = FontWeight.Black,
                        fontFamily = FontFamily.SansSerif,
                    )
                    Text("新建对话", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                Icon(Icons.Default.Add, null, Modifier.size(30.dp), tint = RhineOrange)
            }
        }
        RhineRule(Modifier.fillMaxWidth())
    }
}
