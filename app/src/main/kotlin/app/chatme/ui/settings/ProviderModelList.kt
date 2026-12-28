package app.chatme.ui.settings

import app.chatme.ui.UiAppHost
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.gearsOf
import app.chatme.data.setModelHidden
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
@NonRestartableComposable
internal fun ProviderModelList(
    app: UiAppHost,
    scope: CoroutineScope,
    epoch: Long,
    allModels: List<ModelEntity>,
    selected: ProviderEntity,
    busyState: MutableState<Boolean>,
    noteState: MutableState<String>,
    modelSearchState: MutableState<String>,
    showHiddenState: MutableState<Boolean>,
    editingModelState: MutableState<ModelEntity?>,
    addingModelState: MutableState<Boolean>,
    deletingModelState: MutableState<ModelEntity?>,
) {
    var busy by busyState
    var note by noteState
    var modelSearch by modelSearchState
    var showHidden by showHiddenState
    var editingModel by editingModelState
    var addingModel by addingModelState
    var deletingModel by deletingModelState

    val providerModels = remember(allModels, selected.id) {
        allModels.filter { it.providerId == selected.id }
    }
    val hiddenCount = providerModels.count { it.hidden }
    val visibleCount = providerModels.count { !it.removed && !it.hidden }
    val needle = modelSearch.trim()
    val shownModels = providerModels.filter { m ->
        (showHidden || !m.hidden) &&
            (needle.isEmpty() || m.displayName.contains(needle, true) || m.remoteId.contains(needle, true))
    }
    HorizontalDivider(Modifier.padding(vertical = 14.dp))
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            "模型管理（可用 $visibleCount / 共 ${providerModels.size}）",
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
        )
        TextButton(enabled = !busy, onClick = { addingModel = true }) {
            Icon(Icons.Default.Add, null, Modifier.size(16.dp))
            Spacer(Modifier.width(2.dp))
            Text("手动添加")
        }
    }
    if (providerModels.size > 5) {
        OutlinedTextField(
            value = modelSearch,
            onValueChange = { modelSearch = it },
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            placeholder = { Text("筛选该服务的模型") },
            singleLine = true,
        )
    }
    if (hiddenCount > 0) {
        TextButton(onClick = { showHidden = !showHidden }) {
            Text(if (showHidden) "隐藏已屏蔽模型（$hiddenCount）" else "显示已隐藏模型（$hiddenCount）")
        }
    }
    if (shownModels.isEmpty()) {
        Text(
            "暂无模型，可点击上方「刷新模型」或「手动添加」。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 6.dp),
        )
    }
    shownModels.forEach { model ->
        Surface(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(Modifier.padding(10.dp)) {
                val tags = buildList {
                    if (model.manual) add("手动")
                    if (model.hidden) add("已隐藏")
                    if (model.removed) add("已下架")
                }.joinToString(" · ")
                Text(
                    if (tags.isEmpty()) model.displayName else "${model.displayName} [$tags]",
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${model.remoteId} · ${visionShort(model.vision)} · 档位：${gearsOf(model).joinToString("/")}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled = !busy, onClick = { editingModel = model }) { Text("编辑") }
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                try {
                                    app.db.admission.write(epoch) { setModelHidden(app.db, model.id, !model.hidden) }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    note = "操作失败：${e.message}"
                                }
                            }
                        },
                    ) { Text(if (model.hidden) "取消隐藏" else "隐藏") }
                    if (model.manual || model.removed) {
                        TextButton(enabled = !busy, onClick = { deletingModel = model }) { Text("删除") }
                    }
                }
            }
        }
    }
}

private fun visionShort(vision: String) = when (vision) {
    "YES" -> "可看图"
    "NO" -> "仅文字"
    else -> "看图未确认"
}
