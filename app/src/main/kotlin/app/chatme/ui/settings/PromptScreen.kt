package app.chatme.ui.settings

import app.chatme.ui.theme.DialogSystemBars
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.chatme.data.DEFAULT_SYSTEM_TEXT
import app.chatme.data.MODEL_NAME_TOKEN
import app.chatme.data.PromptEntity
import app.chatme.data.SYSTEM_PROMPT_ID
import app.chatme.data.compilePrompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class PromptPage(val title: String) {
    LIST("Prompt"), NEW("新建提示词"), EDIT("编辑提示词"), PREVIEW("编译预览")
}

@Composable
internal fun PromptScreen(
    db: app.chatme.data.AppDb,
    modelName: String?,
    overrideNote: String = "",
    onClose: () -> Unit,
) {
    val dao = db.prompts()
    val epoch = remember(db) { db.admission.restored.value }
    val prompts by remember(dao) { dao.observe() }.collectAsState(initial = null)
    var page by rememberSaveable { mutableStateOf(PromptPage.LIST) }
    var editingId by rememberSaveable { mutableLongStateOf(0L) }
    var name by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    fun edit(prompt: PromptEntity?) {
        editingId = prompt?.id ?: 0
        name = prompt?.name.orEmpty()
        body = prompt?.body.orEmpty()
        error = ""
        page = if (prompt == null) PromptPage.NEW else PromptPage.EDIT
    }

    fun write(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                db.admission.write(epoch, action)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "保存失败，请重试"
            } finally {
                busy = false
            }
        }
    }

    fun back() {
        if (busy) return
        error = ""
        if (page == PromptPage.LIST) onClose() else page = PromptPage.LIST
    }

    Dialog(
        onDismissRequest = ::back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        DialogSystemBars()
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = ::back, enabled = !busy) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                    Text(page.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    when (page) {
                        PromptPage.LIST -> {
                            TextButton(onClick = { page = PromptPage.PREVIEW }, enabled = !busy && prompts != null) {
                                Text("编译预览")
                            }
                            TextButton(onClick = { edit(null) }, enabled = !busy && prompts != null) {
                                Icon(Icons.Default.Add, null)
                                Text("新建")
                            }
                        }
                        PromptPage.NEW, PromptPage.EDIT -> TextButton(
                            enabled = !busy && name.isNotBlank() && body.isNotBlank(),
                            onClick = {
                                write {
                                    if (page == PromptPage.NEW) {
                                        dao.insert(PromptEntity(name = name.trim(), body = body.trim()))
                                    } else {
                                        dao.edit(editingId, name.trim(), body.trim())
                                    }
                                    page = PromptPage.LIST
                                }
                            },
                        ) { Text("保存") }
                        PromptPage.PREVIEW -> {}
                    }
                }
                if (error.isNotEmpty()) {
                    Text(error, Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.error)
                }
                if (overrideNote.isNotEmpty() && (page == PromptPage.LIST || page == PromptPage.PREVIEW)) {
                    Text(
                        overrideNote,
                        Modifier.padding(bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                when (page) {
                    PromptPage.LIST -> {
                        val rows = prompts
                        if (rows == null) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        } else {
                            LazyColumn(Modifier.weight(1f)) {
                                items(rows, key = { it.id }) { prompt ->
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Row(
                                            Modifier
                                                .weight(1f)
                                                .clickable(enabled = !busy, onClickLabel = "编辑${prompt.name}") { edit(prompt) }
                                                .padding(vertical = 14.dp, horizontal = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    prompt.name,
                                                    style = MaterialTheme.typography.titleMedium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    prompt.body,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Icon(
                                                Icons.Outlined.Edit,
                                                null,
                                                Modifier.padding(horizontal = 6.dp).size(18.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Switch(
                                            checked = prompt.enabled,
                                            enabled = !busy,
                                            modifier = Modifier.semantics { contentDescription = "启用${prompt.name}" },
                                            onCheckedChange = { enabled -> write { dao.setEnabled(prompt.id, enabled) } },
                                        )
                                    }
                                    HorizontalDivider()
                                }
                            }
                        }
                    }
                    PromptPage.NEW, PromptPage.EDIT -> Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        OutlinedTextField(
                            name,
                            { name = it },
                            Modifier.fillMaxWidth(),
                            label = { Text("名称") },
                            singleLine = true,
                            enabled = !busy,
                        )
                        OutlinedTextField(
                            body,
                            { body = it },
                            Modifier.fillMaxWidth(),
                            label = { Text("提示词正文") },
                            minLines = 5,
                            maxLines = 12,
                            enabled = !busy,
                            supportingText = { Text("$MODEL_NAME_TOKEN 会替换成本次实际调用的模型名称。") },
                        )
                        if (page == PromptPage.EDIT) {
                            if (editingId == SYSTEM_PROMPT_ID) {
                                TextButton(
                                    onClick = { body = DEFAULT_SYSTEM_TEXT },
                                    enabled = !busy && body != DEFAULT_SYSTEM_TEXT,
                                ) { Text("恢复默认正文") }
                            } else {
                                TextButton(onClick = { deleting = true }, enabled = !busy) {
                                    Text("删除提示词", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                    PromptPage.PREVIEW -> {
                        val rows = prompts
                        if (rows == null) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        } else {
                            Column(
                                Modifier.verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                val compiled = compilePrompts(rows, modelName)
                                if (compiled.isEmpty()) {
                                    Text("全部提示词已停用。下一条消息将不附带系统提示词。")
                                } else {
                                    Text(
                                        modelName?.let { "当前模型 · $it" } ?: "选择模型后会替换 $MODEL_NAME_TOKEN。",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                    SelectionContainer { Text(compiled, style = MaterialTheme.typography.bodyLarge) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("删除这条提示词？") },
            text = { Text(name) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = false
                    write {
                        dao.delete(editingId)
                        page = PromptPage.LIST
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("取消") } },
        )
    }
}
