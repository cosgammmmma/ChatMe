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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.ChatMeApp
import app.chatme.data.KEY_GLOBAL_SYSTEM_PROMPT
import app.chatme.data.MAX_SYSTEM_PROMPT_CHARS
import app.chatme.data.ManualModelInput
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.ProviderInput
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteCaseInput
import app.chatme.data.RouteModeEntity
import app.chatme.data.RouteModeInput
import app.chatme.data.deleteManualModel
import app.chatme.data.deleteProvider
import app.chatme.data.deleteRouteMode
import app.chatme.data.gearsOf
import app.chatme.data.refreshOne
import app.chatme.data.resetKeys
import app.chatme.data.saveGlobalSystemPrompt
import app.chatme.data.saveManualModel
import app.chatme.data.saveProvider
import app.chatme.data.saveRouteMode
import app.chatme.data.setModelHidden
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val vendors = listOf(
    "DeepSeek" to "https://api.deepseek.com",
    "Kimi" to "https://api.moonshot.cn/v1",
    "智谱" to "https://open.bigmodel.cn/api/paas/v4",
    "阿里云百炼" to "https://dashscope.aliyuncs.com/compatible-mode/v1",
    "豆包" to "https://ark.cn-beijing.volces.com/api/v3",
    "MiniMax" to "https://api.minimax.cn/v1",
    "阶跃星辰" to "https://api.stepfun.com/v1",
    "腾讯混元" to "https://api.hunyuan.cloud.tencent.com/v1",
    "OpenAI" to "https://api.openai.com/v1",
    "Gemini" to "https://generativelanguage.googleapis.com/v1beta/openai",
    "xAI" to "https://api.x.ai/v1",
    "Mistral" to "https://api.mistral.ai/v1",
    "第三方供应商" to "",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: ChatMeApp, onClose: () -> Unit) {
    val providers by app.db.providers().observe().collectAsState(emptyList())
    val allModels by app.db.models().observeAll().collectAsState(emptyList())
    val routeModes by app.db.routes().observeModes().collectAsState(emptyList())
    val allRouteCases by app.db.routes().observeAllCases().collectAsState(emptyList())
    val savedGlobalPrompt by app.db.settings().observe(KEY_GLOBAL_SYSTEM_PROMPT).collectAsState(null)
    var tab by remember { mutableIntStateOf(0) }

    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onClose) { Text("返回") }
            Text("设置", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.padding(start = 4.dp))
        }
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("服务与模型", maxLines = 1) })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("路由模式", maxLines = 1) })
            Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("背景提示词", maxLines = 1) })
        }
        when (tab) {
            0 -> ProvidersAndModelsTab(app, providers, allModels)
            1 -> RouteModesTab(app, providers, allModels, routeModes, allRouteCases)
            else -> GlobalPromptTab(app, savedGlobalPrompt.orEmpty())
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProvidersAndModelsTab(
    app: ChatMeApp,
    providers: List<ProviderEntity>,
    allModels: List<ModelEntity>,
) {
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selected = providers.firstOrNull { it.id == selectedId }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var presetOpen by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var resetting by remember { mutableStateOf(false) }
    var modelSearch by remember { mutableStateOf("") }
    var showHidden by remember { mutableStateOf(false) }
    var editingModel by remember { mutableStateOf<ModelEntity?>(null) }
    var addingModel by remember { mutableStateOf(false) }
    var deletingModel by remember { mutableStateOf<ModelEntity?>(null) }
    val scope = rememberCoroutineScope()

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = selected == null,
                onClick = {
                    if (!busy) {
                        selectedId = null; name = ""; url = ""; key = ""; note = ""; modelSearch = ""
                    }
                },
                label = { Text("+ 添加新服务") },
            )
            providers.forEach { provider ->
                FilterChip(
                    selected = selected?.id == provider.id,
                    onClick = {
                        if (!busy) {
                            selectedId = provider.id
                            name = provider.name
                            url = provider.baseUrl
                            key = ""
                            note = ""
                            modelSearch = ""
                        }
                    },
                    label = { Text(provider.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
        if (selected == null) {
            ExposedDropdownMenuBox(
                expanded = presetOpen,
                onExpandedChange = { if (!busy) presetOpen = it },
                Modifier.fillMaxWidth().padding(top = 8.dp),
            ) {
                OutlinedTextField(
                    value = "快速填入预设（可选）",
                    onValueChange = {},
                    readOnly = true,
                    enabled = !busy,
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(presetOpen) },
                    modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
                )
                ExposedDropdownMenu(presetOpen, { presetOpen = false }) {
                    vendors.forEach { (label, preset) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = {
                                name = if (label == "第三方供应商") "" else label
                                url = preset
                                presetOpen = false
                            },
                        )
                    }
                }
            }
        }
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            label = { Text("服务名称") },
            placeholder = { Text("例如 DeepSeek / 第三方中转") },
            singleLine = true,
            enabled = !busy,
        )
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            enabled = !busy,
            singleLine = true,
            label = { Text("接口地址") },
            placeholder = { Text("https://api.example.com/v1") },
        )
        OutlinedTextField(
            value = key,
            onValueChange = { key = it },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            label = { Text("API 密钥") },
            placeholder = { Text(if (selected != null) "留空表示保留原密钥" else "请输入") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            enabled = !busy,
        )
        if (selected != null) {
            Text(
                "密钥留空表示保留原密钥；修改接口地址前请确认接收方。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val secret = if (key.isBlank() && selected != null) {
                                withContext(Dispatchers.IO) { app.keys.get(selected.id) } ?: error("原密钥不可用，请重新填写")
                            } else key
                            val input = ProviderInput.parse(name, url, secret)
                            val saved = saveProvider(app.db, app.keys, selected?.id, input)
                            selectedId = saved.id
                            name = saved.name
                            url = saved.baseUrl
                            key = ""
                            val result = refreshOne(app.db, app.keys, app.api, saved)
                            note = if (result.ok) result.detail else "已保存，但拉取模型失败：${result.detail}（可下方手动添加模型）"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            note = "保存未完成：${e.message}。密钥不可读时可重置密钥存储，聊天记录不受影响。"
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy && name.isNotBlank() && url.isNotBlank() && (key.isNotBlank() || selected != null),
            ) { Text(if (busy) "处理中…" else "保存服务") }
            if (selected != null) {
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            try {
                                val result = refreshOne(app.db, app.keys, app.api, selected)
                                note = result.detail
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                note = "刷新失败：${e.message}"
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text("刷新模型") }
            }
        }
        if (note.isNotBlank()) {
            Text(note, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        }

        if (selected != null) {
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
                                            setModelHidden(app.db, model.id, !model.hidden)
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
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            TextButton(enabled = !busy, onClick = { deleting = true }) { Text("删除此服务（保留历史）") }
        }

        TextButton(enabled = !busy, onClick = { resetting = true }) { Text("密钥不可读？重置密钥存储") }
    }

    if (addingModel && selected != null) {
        ModelEditDialog(
            title = "手动添加模型",
            initial = null,
            onDismiss = { addingModel = false },
            onSave = { remoteId, displayName, vision, efforts ->
                scope.launch {
                    try {
                        val input = ManualModelInput.parse(remoteId, displayName, vision, efforts)
                        val saved = saveManualModel(app.db, selected.id, null, input)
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
                        val saved = saveManualModel(app.db, target.providerId, target.id, input)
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
                            deleteManualModel(app.db, id)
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

    if (deleting && selected != null) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("删除供应商？") },
            text = { Text("删除配置和密钥，保留聊天及原选择；不会自动改用其他供应商。") },
            confirmButton = {
                TextButton(onClick = {
                    val id = selected.id
                    deleting = false
                    busy = true
                    scope.launch {
                        try {
                            deleteProvider(app.db, app.keys, id)
                            selectedId = null; name = ""; url = ""; key = ""; note = "服务已删除，历史保留"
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

    if (resetting) {
        AlertDialog(
            onDismissRequest = { resetting = false },
            title = { Text("重置全部 API 密钥？") },
            text = { Text("仅清除本机密钥，所有供应商都需要重新填写。聊天记录和附件不会删除。") },
            confirmButton = {
                TextButton(onClick = {
                    resetting = false
                    busy = true
                    scope.launch {
                        try {
                            resetKeys(app.keys)
                            key = ""; note = "密钥存储已重置，请逐个重新填写"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            note = "重置失败：${e.message}"
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("重置密钥") }
            },
            dismissButton = { TextButton(onClick = { resetting = false }) { Text("取消") } },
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

private data class EditableRouteCase(
    val id: String?,
    val caseName: String,
    val providerId: String,
    val modelId: String,
    val effort: String,
)

@Composable
private fun RouteModesTab(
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
                            val (savedMode, savedCases) = saveRouteMode(app.db, selectedMode?.id, input)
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
                            deleteRouteMode(app.db, id)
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
private fun GlobalPromptTab(app: ChatMeApp, savedPrompt: String) {
    var draft by remember(savedPrompt) { mutableStateOf(savedPrompt) }
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text(
            "全局背景提示词（System Prompt）",
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
        )
        Text(
            "优先级：本对话单独提示词 > 全局背景提示词 > 内置默认提示词。留空则使用内置默认提示词。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
        )
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("例如：请始终用中文简明作答，先给结论再展开细节。") },
            minLines = 5,
            maxLines = 12,
            enabled = !busy,
        )
        Text(
            "${draft.trim().length} / $MAX_SYSTEM_PROMPT_CHARS 字符",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val saved = saveGlobalSystemPrompt(app.db, draft)
                            draft = saved
                            note = if (saved.isEmpty()) "已恢复默认背景提示词" else "已保存全局背景提示词"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            note = "保存失败：${e.message}"
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text("保存全局提示词") }
            if (draft.isNotBlank() || savedPrompt.isNotBlank()) {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            try {
                                saveGlobalSystemPrompt(app.db, "")
                                draft = ""
                                note = "已清空并恢复默认背景提示词"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                note = "重置失败：${e.message}"
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text("恢复默认") }
            }
        }
        if (note.isNotBlank()) {
            Text(note, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

private fun visionShort(vision: String) = when (vision) {
    "YES" -> "可看图"
    "NO" -> "仅文字"
    else -> "看图未确认"
}
