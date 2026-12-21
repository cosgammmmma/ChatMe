package app.chatme.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.ChatMeApp
import app.chatme.data.ChatDefaults
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteCaseInput
import app.chatme.data.RouteModeEntity
import app.chatme.data.RouteModeInput
import app.chatme.data.chatDefaults
import app.chatme.data.deleteRouteMode
import app.chatme.data.gearsOf
import app.chatme.data.saveChatDefaults
import app.chatme.data.saveRouteMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private data class EditableRouteCase(
    val id: String?,
    val caseName: String,
    val providerId: String,
    val modelId: String,
    val effort: String,
)

@Composable
internal fun RouteModesTab(
    app: ChatMeApp,
    providers: List<ProviderEntity>,
    allModels: List<ModelEntity>,
    routeModes: List<RouteModeEntity>,
    allRouteCases: List<RouteCaseEntity>,
) {
    var selectedModeId by remember { mutableStateOf<String?>(null) }
    val selectedMode = routeModes.firstOrNull { it.id == selectedModeId }
    var modeName by remember { mutableStateOf("") }
    var cases by remember { mutableStateOf<List<EditableRouteCase>>(emptyList()) }
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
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

        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("路由情况（共 ${cases.size} 个）", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            TextButton(
                enabled = !busy,
                onClick = { cases = cases + defaultCase(cases.size) },
            ) {
                Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                Spacer(Modifier.width(2.dp))
                Text("添加情况")
            }
        }

        cases.forEachIndexed { index, item ->
            RouteCaseEditorCard(
                index = index,
                total = cases.size,
                item = item,
                providers = providers,
                usableModels = usableModels,
                enabled = !busy,
                onChange = { updated ->
                    cases = cases.mapIndexed { i, old -> if (i == index) updated else old }
                },
                onMoveUp = {
                    if (index > 0) {
                        val copy = cases.toMutableList()
                        val moved = copy.removeAt(index)
                        copy.add(index - 1, moved)
                        cases = copy
                    }
                },
                onMoveDown = {
                    if (index < cases.lastIndex) {
                        val copy = cases.toMutableList()
                        val moved = copy.removeAt(index)
                        copy.add(index + 1, moved)
                        cases = copy
                    }
                },
                onRemove = {
                    if (cases.size > 1) {
                        cases = cases.filterIndexed { i, _ -> i != index }
                    }
                },
            )
        }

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

@Composable
private fun RouteCaseEditorCard(
    index: Int,
    total: Int,
    item: EditableRouteCase,
    providers: List<ProviderEntity>,
    usableModels: List<ModelEntity>,
    enabled: Boolean,
    onChange: (EditableRouteCase) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
) {
    var providerMenu by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }
    var effortMenu by remember { mutableStateOf(false) }
    val provider = providers.firstOrNull { it.id == item.providerId }
    val providerModels = remember(usableModels, item.providerId) {
        usableModels.filter { it.providerId == item.providerId }
    }
    val model = providerModels.firstOrNull { it.id == item.modelId }
    val gears = gearsOf(model)

    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("情况 ${index + 1}", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                Row {
                    IconButton(onClick = onMoveUp, enabled = enabled && index > 0, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.ArrowUpward, "上移", Modifier.size(16.dp))
                    }
                    IconButton(onClick = onMoveDown, enabled = enabled && index < total - 1, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.ArrowDownward, "下移", Modifier.size(16.dp))
                    }
                    if (total > 1) {
                        IconButton(onClick = onRemove, enabled = enabled, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Delete, "移除情况", Modifier.size(16.dp))
                        }
                    }
                }
            }
            OutlinedTextField(
                value = item.caseName,
                onValueChange = { onChange(item.copy(caseName = it)) },
                label = { Text("情况名（如 low / high / max）") },
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
            Box(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                OutlinedButton(
                    onClick = { providerMenu = true },
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "服务：${provider?.name ?: "请选择供应商"}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                DropdownMenu(providerMenu, { providerMenu = false }) {
                    providers.forEach { p ->
                        DropdownMenuItem(
                            text = { Text(p.name) },
                            onClick = {
                                providerMenu = false
                                val firstM = usableModels.firstOrNull { it.providerId == p.id }
                                onChange(
                                    item.copy(
                                        providerId = p.id,
                                        modelId = firstM?.id.orEmpty(),
                                        effort = gearsOf(firstM).first(),
                                    ),
                                )
                            },
                        )
                    }
                }
            }
            Box(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                OutlinedButton(
                    onClick = { modelMenu = true },
                    enabled = enabled && providerModels.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "模型：${model?.displayName ?: if (providerModels.isEmpty()) "该服务暂无模型" else "请选择模型"}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                DropdownMenu(modelMenu, { modelMenu = false }) {
                    providerModels.forEach { m ->
                        DropdownMenuItem(
                            text = { Text("${m.displayName} (${m.remoteId})") },
                            onClick = {
                                modelMenu = false
                                val targetGears = gearsOf(m)
                                val nextEffort = if (item.effort in targetGears) item.effort else targetGears.first()
                                onChange(item.copy(modelId = m.id, effort = nextEffort))
                            },
                        )
                    }
                }
            }
            Box(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                OutlinedButton(
                    onClick = { effortMenu = true },
                    enabled = enabled && model != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("档位：${item.effort}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DropdownMenu(effortMenu, { effortMenu = false }) {
                    gears.forEach { gear ->
                        DropdownMenuItem(
                            text = { Text(gear) },
                            onClick = {
                                effortMenu = false
                                onChange(item.copy(effort = gear))
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun NewChatDefaults(app: ChatMeApp, providers: List<ProviderEntity>, models: List<ModelEntity>,
                            modes: List<RouteModeEntity>, cases: List<RouteCaseEntity>) {
    val rows by remember(app) { app.db.settings().observeDefaults() }.collectAsState(null)
    val saved = rows?.chatDefaults() ?: return
    var draft by remember(saved) { mutableStateOf(saved) }
    var picker by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val epoch = remember(app.db) { app.db.admission.restored.value }
    val route = cases.firstOrNull { it.id == draft.caseId }
    val mode = modes.firstOrNull { it.id == route?.modeId }
    val model = models.firstOrNull { it.id == (route?.modelId ?: draft.modelId) && !it.hidden && !it.removed }
    val provider = providers.firstOrNull { it.id == model?.providerId }
    val valid = draft.inherit || (model != null && provider != null && (route?.effort ?: draft.effort) in gearsOf(model) &&
        (draft.caseId.isEmpty() || mode != null))
    fun select(next: ChatDefaults) {
        draft = next
        note = ""
        menu = false
    }
    Text("新对话默认模型", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    Text("选「无」时继承上次对话的模型、档位或路由。生成参数使用本页的全局设置。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { picker = true }, modifier = Modifier.weight(1f)) {
            Text(when {
                draft.inherit -> "无 · 继承上次对话"
                mode != null -> "路由 · ${mode.name}"
                model != null -> "${provider?.name.orEmpty()} · ${model.displayName}"
                else -> "默认模型不可用，请重选"
            }, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = { select(ChatDefaults()) }, enabled = !draft.inherit) { Text("无") }
    }
    if (picker) ModelPicker(app, activeRouteModeId = mode?.id, activeProviderId = provider?.id,
        activeModelId = model?.id, onClose = { picker = false },
        onPick = { _, id -> select(ChatDefaults(id, gearsOf(models.firstOrNull { it.id == id }).first())) },
        onPickRouteMode = { id ->
            val first = cases.firstOrNull { it.modeId == id }
            if (first == null) note = "该路由还没有配置情况" else select(ChatDefaults(caseId = first.id))
        })
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (!draft.inherit) Box(Modifier.weight(1f)) {
            OutlinedButton(onClick = { menu = true }) {
                Text(if (route != null) "情况：${route.caseName}" else "档位：${draft.effort}", maxLines = 1)
            }
            DropdownMenu(menu, { menu = false }) {
                if (mode != null) cases.filter { it.modeId == mode.id }.forEach { item ->
                    DropdownMenuItem(text = { Text("${item.caseName} · ${item.effort}") },
                        onClick = { select(ChatDefaults(caseId = item.id)) })
                } else gearsOf(model).forEach { effort ->
                    DropdownMenuItem(text = { Text(effort) }, onClick = { select(draft.copy(effort = effort)) })
                }
            }
        }
        Button(enabled = valid && draft != saved, onClick = {
            scope.launch {
                try {
                    app.db.admission.write(epoch) { saveChatDefaults(app.db, draft) }
                    note = "已保存，下次新建对话时生效"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IllegalStateException) {
                    note = "保存失败：${e.message}"
                } catch (e: android.database.SQLException) {
                    note = "保存失败：${e.message}"
                }
            }
        }) { Text("保存默认配置") }
    }
    if (!valid) Text("模型或档位不可用，请重选", color = MaterialTheme.colorScheme.error)
    else if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
    HorizontalDivider(Modifier.padding(vertical = 16.dp))
}
