package app.chatme.ui.settings

import app.chatme.ui.UiAppHost
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.data.ManualModelInput
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.deleteManualModel
import app.chatme.data.saveManualModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
@NonRestartableComposable
internal fun ModelDialogs(
    app: UiAppHost,
    scope: CoroutineScope,
    epoch: Long,
    selected: ProviderEntity?,
    noteState: MutableState<String>,
    addingModelState: MutableState<Boolean>,
    editingModelState: MutableState<ModelEntity?>,
    deletingModelState: MutableState<ModelEntity?>,
) {
    var note by noteState
    var addingModel by addingModelState
    var editingModel by editingModelState
    var deletingModel by deletingModelState

    if (addingModel && selected != null) {
        ModelEditDialog(
            title = "手动添加模型",
            initial = null,
            onDismiss = { addingModel = false },
            onSave = { remoteId, displayName, vision, efforts ->
                scope.launch {
                    try {
                        val input = ManualModelInput.parse(remoteId, displayName, vision, efforts)
                        val saved = app.db.admission.write(epoch) { saveManualModel(app.db, selected.id, null, input) }
                        addingModel = false
                        note = "已手动添加模型：${saved.displayName}"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        note = "添加模型失败：${e.message}"
                    }
                }
            },
        )
    }

    editingModel?.let { target ->
        ModelEditDialog(
            title = "编辑模型",
            initial = target,
            onDismiss = { editingModel = null },
            onSave = { remoteId, displayName, vision, efforts ->
                scope.launch {
                    try {
                        val input = ManualModelInput.parse(remoteId, displayName, vision, efforts)
                        val saved = app.db.admission.write(epoch) { saveManualModel(app.db, target.providerId, target.id, input) }
                        editingModel = null
                        note = "已更新模型：${saved.displayName}"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        note = "更新模型失败：${e.message}"
                    }
                }
            },
        )
    }

    deletingModel?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingModel = null },
            title = { Text("删除模型？") },
            text = { Text("将删除模型「${target.displayName}」，历史聊天内容保留。") },
            confirmButton = {
                TextButton(onClick = {
                    val id = target.id
                    deletingModel = null
                    scope.launch {
                        try {
                            app.db.admission.write(epoch) { deleteManualModel(app.db, id) }
                            note = "已删除模型：${target.displayName}"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            note = "删除模型失败：${e.message}"
                        }
                    }
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deletingModel = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun ModelEditDialog(
    title: String,
    initial: ModelEntity?,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String) -> Unit,
) {
    var remoteId by remember(initial) { mutableStateOf(initial?.remoteId.orEmpty()) }
    var displayName by remember(initial) { mutableStateOf(initial?.displayName.orEmpty()) }
    var vision by remember(initial) { mutableStateOf(initial?.vision ?: "UNKNOWN") }
    var efforts by remember(initial) { mutableStateOf(initial?.efforts.orEmpty()) }
    val remoteEditable = initial == null || initial.manual

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = remoteId,
                    onValueChange = { remoteId = it },
                    label = { Text("模型 ID（接口参数）") },
                    placeholder = { Text("例如 gpt-4o / deepseek-flash") },
                    singleLine = true,
                    readOnly = !remoteEditable,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("显示名称（留空则同模型 ID）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                Text("看图能力", fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("YES" to "可看图", "NO" to "仅文字", "UNKNOWN" to "未确认").forEach { (code, label) ->
                        FilterChip(
                            selected = vision == code,
                            onClick = { vision = code },
                            label = { Text(label) },
                        )
                    }
                }
                OutlinedTextField(
                    value = efforts,
                    onValueChange = { efforts = it },
                    label = { Text("推理档位（逗号分隔）") },
                    placeholder = { Text("例如 low,medium,high,max；留空为 default") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = remoteId.isNotBlank(),
                onClick = { onSave(remoteId, displayName, vision, efforts) },
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
