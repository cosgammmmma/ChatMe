package app.chatme.ui.settings

import app.chatme.ui.UiAppHost
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteCaseInput
import app.chatme.data.RouteModeEntity
import app.chatme.data.RouteModeInput
import app.chatme.data.deleteRouteMode
import app.chatme.data.gearsOf
import app.chatme.data.saveRouteMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun RouteModesTab(
    app: UiAppHost,
    providers: List<ProviderEntity>,
    allModels: List<ModelEntity>,
    routeModes: List<RouteModeEntity>,
    allRouteCases: List<RouteCaseEntity>,
) {
    var selectedModeId by remember { mutableStateOf<String?>(null) }
    val selectedMode = routeModes.firstOrNull { it.id == selectedModeId }
    var modeName by remember { mutableStateOf("") }
    val casesState = remember { mutableStateOf<List<EditableRouteCase>>(emptyList()) }
    var cases by casesState
    var note by remember { mutableStateOf("") }
    val busyState = remember { mutableStateOf(false) }
    var busy by busyState
    var deleting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val epoch = remember(app.db) { app.db.admission.restored.value }

    val usableModels = remember(allModels) { allModels.filter { !it.removed } }

    fun defaultCase(index: Int): EditableRouteCase {
        val defaultNames = listOf("low", "medium", "high", "max")
        val firstProvider = providers.firstOrNull { p -> usableModels.any { it.providerId == p.id } } ?: providers.firstOrNull()
        val firstModel = firstProvider?.let { p -> usableModels.firstOrNull { it.providerId == p.id } }
        return EditableRouteCase(
            id = null,
            caseName = defaultNames.getOrElse(index) { "情况${index + 1}" },
            providerId = firstProvider?.id.orEmpty(),
            modelId = firstModel?.id.orEmpty(),
            effort = gearsOf(firstModel).first(),
        )
    }

    LaunchedEffect(selectedModeId, providers.isNotEmpty(), usableModels.isNotEmpty()) {
        val mode = routeModes.firstOrNull { it.id == selectedModeId }
        if (mode == null) {
            if (cases.isEmpty() && providers.isNotEmpty() && usableModels.isNotEmpty()) {
                cases = listOf(defaultCase(0))
            }
        } else {
            modeName = mode.name
            cases = allRouteCases
                .filter { it.modeId == mode.id }
                .sortedBy { it.position }
                .map { EditableRouteCase(it.id, it.caseName, it.providerId, it.modelId, it.effort) }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text(
            "自定义模式可将多个“情况名”（如 low / medium / high / max）分别映射到不同服务、不同模型与对应档位；在聊天页选中该模式后，点击顶栏档位即可按顺序切换。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = selectedMode == null,
                onClick = {
                    if (!busy) {
                        selectedModeId = null
                        modeName = ""
                        cases = if (providers.isNotEmpty()) listOf(defaultCase(0)) else emptyList()
                        note = ""
                    }
                },
                label = { Text("+ 新建模式") },
            )
            routeModes.forEach { mode ->
                FilterChip(
                    selected = selectedMode?.id == mode.id,
                    onClick = {
                        if (!busy) {
                            selectedModeId = mode.id
                            modeName = mode.name
                            cases = allRouteCases
                                .filter { it.modeId == mode.id }
                                .sortedBy { it.position }
                                .map { EditableRouteCase(it.id, it.caseName, it.providerId, it.modelId, it.effort) }
                            note = ""
                        }
                    },
                    label = { Text(mode.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }

        if (providers.isEmpty() || usableModels.isEmpty()) {
            Text(
                "请先在「服务与模型」添加服务并拉取或手动添加至少一个模型，再配置路由模式。",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
            return
        }

        OutlinedTextField(
            value = modeName,
            onValueChange = { modeName = it },
            label = { Text("模式名称") },
            placeholder = { Text("例如：实验") },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        )

        RouteCasesEditor(
            providers, usableModels, casesState, busyState,
        ) { defaultCase(it) }

        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy && modeName.isNotBlank() && cases.isNotEmpty(),
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val input = RouteModeInput.parse(
                                modeName,
                                cases.map { RouteCaseInput(it.id, it.caseName, it.providerId, it.modelId, it.effort) },
                            )
                            val (savedMode, savedCases) = app.db.admission.write(epoch) { saveRouteMode(app.db, selectedMode?.id, input) }
                            selectedModeId = savedMode.id
                            modeName = savedMode.name
                            cases = savedCases.map { EditableRouteCase(it.id, it.caseName, it.providerId, it.modelId, it.effort) }
                            note = "已保存模式「${savedMode.name}」（共 ${savedCases.size} 个情况）"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            note = "保存失败：${e.message}"
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text(if (busy) "保存中…" else "保存模式") }
            if (selectedMode != null) {
                TextButton(enabled = !busy, onClick = { deleting = true }) { Text("删除模式") }
            }
        }
        if (note.isNotBlank()) {
            Text(note, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        }
    }

    if (deleting && selectedMode != null) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("删除自定义模式？") },
            text = { Text("删除模式「${selectedMode.name}」，历史对话内容会保留，但使用该模式的对话需要重新选择模型或模式。") },
            confirmButton = {
                TextButton(onClick = {
                    val id = selectedMode.id
                    deleting = false
                    busy = true
                    scope.launch {
                        try {
                            app.db.admission.write(epoch) { deleteRouteMode(app.db, id) }
                            selectedModeId = null
                            modeName = ""
                            cases = if (providers.isNotEmpty()) listOf(defaultCase(0)) else emptyList()
                            note = "模式已删除"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            note = "删除失败：${e.message}"
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("取消") } },
        )
    }
}
