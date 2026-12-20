package app.chatme.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.SettingsBrightness
import androidx.compose.material.icons.outlined.Terminal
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
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.Switch
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.ChatMeApp
import app.chatme.data.ChatParameters
import app.chatme.data.ChatDefaults
import app.chatme.data.chatDefaults
import app.chatme.data.saveChatDefaults
import app.chatme.data.KEY_CONTEXT_MESSAGES
import app.chatme.data.KEY_GLOBAL_SYSTEM_PROMPT
import app.chatme.data.KEY_MAX_TOKENS
import app.chatme.data.KEY_TEMPERATURE
import app.chatme.data.KEY_TOP_P
import app.chatme.data.MAX_BACKUP_CHARS
import app.chatme.data.MAX_SYSTEM_PROMPT_CHARS
import app.chatme.data.ManualModelInput
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteCaseInput
import app.chatme.data.RouteModeEntity
import app.chatme.data.RouteModeInput
import app.chatme.data.deleteManualModel
import app.chatme.data.deleteProvider
import app.chatme.data.deleteRouteMode
import app.chatme.data.BackupSkill
import app.chatme.data.exportKeylessBackup
import app.chatme.data.gearsOf
import app.chatme.data.BackupSummary
import app.chatme.data.RestorePreview
import app.chatme.data.ConflictChoice
import app.chatme.data.previewRestore
import app.chatme.data.KEY_WEB_NATIVE_SEARCH
import app.chatme.data.KEY_WEB_SEARCH_BACKEND
import app.chatme.data.KEY_WEB_SEARCH_ENDPOINT
import app.chatme.data.hasWebSearchSecret
import app.chatme.data.refreshOne
import app.chatme.data.resetKeys
import app.chatme.data.saveChatParameters
import app.chatme.data.saveGlobalSystemPrompt
import app.chatme.data.saveManualModel
import app.chatme.data.saveProvider
import app.chatme.data.saveRouteMode
import app.chatme.data.saveWebSearchSettings
import app.chatme.data.serializeKeylessBackup
import app.chatme.data.setModelHidden
import app.chatme.core.ProviderPresets
import app.chatme.core.WebSearchBackend
import app.chatme.core.WebSearchConfig
import app.chatme.net.PROVIDER_ANTHROPIC
import app.chatme.net.PROVIDER_GEMINI
import app.chatme.net.PROVIDER_OPENAI
import app.chatme.net.isLocalHttpUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

private val protocolOptions = listOf(
    PROVIDER_OPENAI to "OpenAI 兼容",
    PROVIDER_ANTHROPIC to "Anthropic",
    PROVIDER_GEMINI to "Gemini",
)

internal const val SETTINGS_TAB_APPEARANCE = 0
internal const val SETTINGS_TAB_PROVIDERS = 1
internal const val SETTINGS_TAB_DATA = 2
internal const val SETTINGS_TAB_ADVANCED = 3

internal const val ADVANCED_SECTION_PARAMS_WEB = 0
internal const val ADVANCED_SECTION_ROUTES = 1
internal const val ADVANCED_SECTION_TOOLS_SKILLS = 2

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(
    app: ChatMeApp,
    restore: suspend (RestorePreview, ConflictChoice?) -> BackupSummary,
    initialTab: Int = SETTINGS_TAB_APPEARANCE,
    initialAdvancedSection: Int = ADVANCED_SECTION_PARAMS_WEB,
    tools: List<app.chatme.net.ToolDefinition> = emptyList(),
    enabledTools: Set<String> = emptySet(),
    toolToggleEnabled: Boolean = true,
    onToggleTool: (String) -> Unit = {},
    onSkills: () -> Unit = {},
    onCustomStyle: () -> Unit = {},
    onOpenPrompts: () -> Unit = {},
    onClose: () -> Unit,
) {
    val providers by app.db.providers().observe().collectAsState(emptyList())
    val allModels by app.db.models().observeAll().collectAsState(emptyList())
    val routeModes by app.db.routes().observeModes().collectAsState(emptyList())
    val allRouteCases by app.db.routes().observeAllCases().collectAsState(emptyList())
    val savedGlobalPrompt by app.db.settings().observe(KEY_GLOBAL_SYSTEM_PROMPT).collectAsState(null)
    var tab by rememberSaveable(initialTab) { mutableIntStateOf(initialTab.coerceIn(SETTINGS_TAB_APPEARANCE, SETTINGS_TAB_ADVANCED)) }
    var advancedSection by rememberSaveable(initialAdvancedSection) {
        mutableIntStateOf(initialAdvancedSection.coerceIn(ADVANCED_SECTION_PARAMS_WEB, ADVANCED_SECTION_TOOLS_SKILLS))
    }

    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回聊天")
            }
            Text("设置", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 4.dp))
            if (LocalTravels.current) {
                Spacer(Modifier.weight(1f))
                TravelsImprint("SETTINGS", Modifier.padding(end = 12.dp))
            } else if (LocalRhine.current) {
                Spacer(Modifier.weight(1f))
                RhineLabel("RHINE LAB  /  SYS", Modifier.padding(end = 12.dp))
            }
        }
        if (LocalRhine.current) RhineRule()
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == SETTINGS_TAB_APPEARANCE, onClick = { tab = SETTINGS_TAB_APPEARANCE }, text = { Text("外观", maxLines = 1) })
            Tab(selected = tab == SETTINGS_TAB_PROVIDERS, onClick = { tab = SETTINGS_TAB_PROVIDERS }, text = { Text("服务", maxLines = 1) })
            Tab(selected = tab == SETTINGS_TAB_DATA, onClick = { tab = SETTINGS_TAB_DATA }, text = { Text("数据", maxLines = 1) })
            Tab(selected = tab == SETTINGS_TAB_ADVANCED, onClick = { tab = SETTINGS_TAB_ADVANCED }, text = { Text("高级", maxLines = 1) })
        }
        when (tab) {
            SETTINGS_TAB_APPEARANCE -> AppearanceTab(app.appearance, onCustomStyle = onCustomStyle, onOpenPrompts = onOpenPrompts)
            SETTINGS_TAB_PROVIDERS -> ProvidersAndModelsTab(app, providers, allModels)
            SETTINGS_TAB_DATA -> DataAndBackupTab(app, savedGlobalPrompt.orEmpty(), restore) {
                NewChatDefaults(app, providers, allModels, routeModes, allRouteCases)
            }
            else -> Column(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("高级 / 极客设置", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text(
                        "包含采样参数、联网搜索 API、多模型路由、内置工具开关与手动 SKILL.md 管理。日常使用保持默认即可。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = advancedSection == ADVANCED_SECTION_PARAMS_WEB,
                            onClick = { advancedSection = ADVANCED_SECTION_PARAMS_WEB },
                            label = { Text("参数与联网") },
                        )
                        FilterChip(
                            selected = advancedSection == ADVANCED_SECTION_ROUTES,
                            onClick = { advancedSection = ADVANCED_SECTION_ROUTES },
                            label = { Text("路由模式") },
                        )
                        FilterChip(
                            selected = advancedSection == ADVANCED_SECTION_TOOLS_SKILLS,
                            onClick = { advancedSection = ADVANCED_SECTION_TOOLS_SKILLS },
                            label = { Text("工具与技能") },
                        )
                    }
                }
                HorizontalDivider()
                when (advancedSection) {
                    ADVANCED_SECTION_PARAMS_WEB -> AdvancedParamsAndWebTab(app)
                    ADVANCED_SECTION_ROUTES -> RouteModesTab(app, providers, allModels, routeModes, allRouteCases)
                    else -> AdvancedToolsAndSkillsTab(
                        tools = tools,
                        enabledTools = enabledTools,
                        toolToggleEnabled = toolToggleEnabled,
                        onToggleTool = onToggleTool,
                        onSkills = onSkills,
                    )
                }
            }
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
    var selectedPresetId by remember { mutableStateOf<String?>(null) }
    val selectedPreset = selectedPresetId?.let(ProviderPresets::byId)
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(PROVIDER_OPENAI) }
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
    val epoch = remember(app.db) { app.db.admission.restored.value }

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
                        selectedId = null; selectedPresetId = null; name = ""; url = ""; key = ""; kind = PROVIDER_OPENAI; note = ""; modelSearch = ""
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
                            selectedPresetId = null
                            name = provider.name
                            url = provider.baseUrl
                            kind = provider.kind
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
                    value = selectedPreset?.label ?: "选择服务商预设（免配置）",
                    onValueChange = {},
                    readOnly = true,
                    enabled = !busy,
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(presetOpen) },
                    modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
                )
                ExposedDropdownMenu(presetOpen, { presetOpen = false }) {
                    ProviderPresets.all.forEach { preset ->
                        DropdownMenuItem(
                            text = { Text(preset.label) },
                            onClick = {
                                selectedPresetId = preset.id
                                name = preset.defaultName
                                url = preset.baseUrl
                                kind = preset.kind
                                note = ""
                                presetOpen = false
                            },
                        )
                    }
                }
            }
        }
        Text(
            "接口协议",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            protocolOptions.forEach { (value, label) ->
                FilterChip(
                    selected = kind == value,
                    onClick = { if (!busy) kind = value },
                    label = { Text(label) },
                )
            }
        }
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            label = { Text("服务名称") },
            placeholder = { Text("例如 DeepSeek / Ollama / Claude") },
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
            placeholder = {
                Text(
                    if (selectedPreset?.isCustom == true) "例如 https://your-proxy.example.com/v1（OpenAI 兼容）"
                    else "公网 HTTPS 或本机/局域网 HTTP",
                )
            },
        )
        val localHttp = isLocalHttpUrl(url)
        OutlinedTextField(
            value = key,
            onValueChange = { key = it },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            label = { Text("API 密钥") },
            placeholder = {
                Text(
                    when {
                        localHttp -> "本地 HTTP 可留空"
                        selected != null -> "留空表示保留原密钥"
                        else -> "请输入"
                    },
                )
            },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            enabled = !busy,
        )
        if (selected != null || localHttp) {
            Text(
                if (localHttp) "本机/局域网 HTTP 仅用于本地推理服务（如 Ollama / LM Studio），公网仍强制 HTTPS。"
                else "密钥留空表示保留原密钥；修改接口地址前请确认接收方。",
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
                            check(epoch == app.db.admission.ticket()) { "数据已恢复，请重新操作" }
                            val saved = app.db.admission.write(epoch) {
                                saveProvider(app.db, app.keys, selected?.id, name, url, key, kind)
                            }
                            selectedId = saved.id
                            selectedPresetId = null
                            name = saved.name
                            url = saved.baseUrl
                            kind = saved.kind
                            key = ""
                            note = "已保存，正在自动拉取模型…"
                            val result = refreshOne(app.db, app.keys, app.api, saved, epoch, autoSelectDefault = true)
                            note = if (result.ok) {
                                result.detail
                            } else {
                                "已保存，但自动拉取模型失败：${result.detail}（已有默认模型不受影响，可稍后刷新或手动添加）"
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            note = "保存未完成：${e.message}。密钥不可读时可重置密钥存储，聊天记录不受影响。"
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy && name.isNotBlank() && url.isNotBlank() && (key.isNotBlank() || selected != null || localHttp),
            ) { Text(if (busy) "处理中…" else "保存服务") }
            if (selected != null) {
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            try {
                                val result = refreshOne(app.db, app.keys, app.api, selected, epoch, autoSelectDefault = true)
                                note = if (result.ok) result.detail else "刷新失败：${result.detail}"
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
                            app.db.admission.write(epoch) { deleteProvider(app.db, app.keys, id) }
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
                            app.db.admission.write(epoch) { resetKeys(app.db, app.keys) }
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

internal class BackupPicker : ViewModel() {
    var json by mutableStateOf<String?>(null)
    var sizeKiB by mutableIntStateOf(0)
    var choosingFile by mutableStateOf(false)
}

@Composable
private fun NewChatDefaults(app: ChatMeApp, providers: List<ProviderEntity>, models: List<ModelEntity>,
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

private suspend fun currentBackupSkills(app: ChatMeApp): List<BackupSkill> {
    app.skills.start()
    val state = app.skills.state.value
    if (!state.ready) return emptyList()
    return state.entries.map { BackupSkill(name = it.skill.name, enabled = it.enabled, source = it.skill.source) }
}

@Composable
private fun DataAndBackupTab(
    app: ChatMeApp,
    savedPrompt: String,
    restore: suspend (RestorePreview, ConflictChoice?) -> BackupSummary,
    defaults: @Composable () -> Unit,
) {
    val context = LocalContext.current
    var draft by remember(savedPrompt) { mutableStateOf(savedPrompt) }
    var note by remember { mutableStateOf("") }
    var backupNote by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val epoch = remember(app.db) { app.db.admission.restored.value }

    val backup: BackupPicker = viewModel()
    var selecting by remember { mutableStateOf(false) }
    fun prepareBackup(ids: Set<String>?) {
        busy = true
        backupNote = "正在计算备份大小…"
        scope.launch {
            try {
                val (json, size) = withContext(Dispatchers.Default) {
                    val skills = currentBackupSkills(app)
                    val text = serializeKeylessBackup(exportKeylessBackup(app.db, conversationIds = ids, userSkills = skills))
                    text to (text.encodeToByteArray().size + 1023) / 1024
                }
                backup.sizeKiB = size
                backup.json = json
                selecting = false
                backupNote = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                backupNote = "准备备份失败：${e.message}"
            } finally {
                busy = false
            }
        }
    }
    val saveBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val json = backup.json
        backup.json = null
        backup.choosingFile = false
        if (uri != null && json == null) backupNote = "备份已中断，请重新选择对话"
        if (uri != null && json != null) {
            busy = true
            scope.launch {
                try {
                    backupNote = writeUtf8ToUri(context, uri, json).let {
                        if (it == "导出成功") "无密钥备份已保存（含自定义技能，不含任何 API 密钥）" else it
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    backupNote = "导出备份失败：${e.message}"
                } finally {
                    busy = false
                }
            }
        }
    }

    if (backup.json != null && !backup.choosingFile) {
        AlertDialog(
            onDismissRequest = { backup.json = null },
            title = { Text("保存备份") },
            text = { Text("本次备份约 ${backup.sizeKiB} KiB，单文件上限 20 MiB。包含自定义 SKILL.md，不含任何 API 密钥或搜索密钥。") },
            dismissButton = { TextButton(onClick = { backup.json = null }) { Text("取消") } },
            confirmButton = { TextButton(onClick = {
                try {
                    backup.choosingFile = true
                    saveBackupLauncher.launch("chatme-backup-${System.currentTimeMillis()}.json")
                } catch (e: android.content.ActivityNotFoundException) {
                    backup.json = null
                    backup.choosingFile = false
                    backupNote = "无法打开系统文件选择器：${e.message}"
                }
            }) { Text("选择位置") } },
        )
    }
    if (selecting) {
        val chats by remember(app.db) { app.db.chat().observeConversations() }.collectAsState(emptyList())
        var ids by remember { mutableStateOf(emptySet<String>()) }
        AlertDialog(
            onDismissRequest = { if (!busy) selecting = false },
            title = { Text("选择对话（${ids.size}）") },
            text = {
                Column {
                    Text("包含所选对话的全部分支，以及全局设置、服务、模型、路由、提示词与自定义技能（不含任何密钥）。")
                    if (backupNote.isNotBlank()) Text(backupNote)
                    LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        items(chats, key = { it.id }) { chat ->
                            val selected = chat.id in ids
                            Row(Modifier.fillMaxWidth().toggleable(selected, enabled = !busy, role = Role.Checkbox) {
                                ids = if (it) ids + chat.id else ids - chat.id
                            }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(selected, onCheckedChange = null)
                                Text(chat.title.ifBlank { "未命名对话" }, Modifier.padding(start = 8.dp), maxLines = 2)
                            }
                        }
                    }
                }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { selecting = false }) { Text("取消") } },
            confirmButton = { TextButton(enabled = ids.isNotEmpty() && !busy, onClick = { prepareBackup(ids) }) { Text("计算大小") } },
        )
    }
    var preview by remember { mutableStateOf<RestorePreview?>(null) }
    preview?.let { plan ->
        fun apply(choice: ConflictChoice?) {
            preview = null
            busy = true
            scope.launch {
                try {
                    val summary = restore(plan, choice)
                    val skillPart = if (summary.userSkills > 0) "、${summary.userSkills} 项自定义技能" else ""
                    backupNote = "恢复成功：${summary.providers} 个服务、${summary.models} 个模型、${summary.conversations} 个对话、${summary.messages} 条消息、${summary.routeModes} 个路由模式$skillPart。请核对服务与搜索 API 密钥。"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    backupNote = "恢复失败：${e.message}"
                } finally { busy = false }
            }
        }
        AlertDialog(onDismissRequest = { preview = null }, title = { Text("恢复备份 · ${plan.differences.size} 项冲突") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("选择将应用于全部冲突消息、提示词和自定义技能。其他数据按备份合并，本机草稿保留。")
                plan.differences.forEach { Text(it, Modifier.padding(vertical = 8.dp)) }
            } },
            confirmButton = {
                if (plan.differences.isNotEmpty()) TextButton(onClick = { apply(ConflictChoice.LOCAL) }) { Text("保留本机") }
                TextButton(onClick = { apply(ConflictChoice.BACKUP) }) { Text("采用备份") }
            }, dismissButton = { TextButton(onClick = { preview = null }) { Text("取消整批") } })
    }
    val restoreBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val raw = readUtf8FromUri(context, uri, MAX_BACKUP_CHARS)
                    val localSkills = currentBackupSkills(app)
                    preview = previewRestore(app.db, raw, localSkills).also { check(it.epoch == epoch) { "数据已恢复，请重新导入" } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    backupNote = "恢复失败：${e.message}"
                } finally {
                    busy = false
                }
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        defaults()
        Text(
            "全局背景提示词（System Prompt）",
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
        )
        Text(
            "优先级：本对话单独提示词 > 全局背景提示词 > Prompt 提示词库。留空则使用 Prompt 提示词库中已启用的条目。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
        )
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("例如：请始终用中文简明作答，先给结论再展开细节。") },
            minLines = 4,
            maxLines = 10,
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
                            val saved = app.db.admission.write(epoch) { saveGlobalSystemPrompt(app.db, draft) }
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
                                app.db.admission.write(epoch) { saveGlobalSystemPrompt(app.db, "") }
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

        HorizontalDivider(Modifier.padding(vertical = 16.dp))

        Text(
            "无密钥备份与恢复",
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
        )
        Text(
            "备份包含服务地址/协议、模型、路由模式、提示词库、参数设置、用户自定义技能（SKILL.md）与全部对话记录（含历史分支），严禁包含任何 API 密钥、搜索 API 密钥、草稿或附件原件。恢复时保留本机草稿和附件。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
        )
        Text("单文件上限 20 MiB，超出时请按对话分批备份。", fontSize = 12.sp)
        TextButton(enabled = !busy, onClick = { backupNote = ""; selecting = true }) { Text("选择对话备份") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = { prepareBackup(null) }) { Text("导出全部备份") }
            OutlinedButton(
                enabled = !busy,
                onClick = { restoreBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
            ) { Text("从备份恢复") }
        }
        if (backupNote.isNotBlank()) {
            Text(backupNote, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun AdvancedParamsAndWebTab(app: ChatMeApp) {
    val savedTemp by app.db.settings().observe(KEY_TEMPERATURE).collectAsState(null)
    val savedTopP by app.db.settings().observe(KEY_TOP_P).collectAsState(null)
    val savedMaxTokens by app.db.settings().observe(KEY_MAX_TOKENS).collectAsState(null)
    val savedContextMsgs by app.db.settings().observe(KEY_CONTEXT_MESSAGES).collectAsState(null)
    val savedNativeWeb by app.db.settings().observe(KEY_WEB_NATIVE_SEARCH).collectAsState(null)
    val savedSearchBackend by app.db.settings().observe(KEY_WEB_SEARCH_BACKEND).collectAsState(null)
    val savedSearchEndpoint by app.db.settings().observe(KEY_WEB_SEARCH_ENDPOINT).collectAsState(null)

    var tempDraft by remember(savedTemp) { mutableStateOf(savedTemp.orEmpty()) }
    var topPDraft by remember(savedTopP) { mutableStateOf(savedTopP.orEmpty()) }
    var maxTokensDraft by remember(savedMaxTokens) { mutableStateOf(savedMaxTokens.orEmpty()) }
    var contextMsgsDraft by remember(savedContextMsgs) { mutableStateOf(savedContextMsgs.orEmpty()) }
    var nativeWebDraft by remember(savedNativeWeb) { mutableStateOf(savedNativeWeb != "false") }
    var searchBackendDraft by remember(savedSearchBackend) { mutableStateOf(WebSearchBackend.fromId(savedSearchBackend)) }
    var searchEndpointDraft by remember(savedSearchEndpoint) { mutableStateOf(savedSearchEndpoint.orEmpty()) }
    var searchSecretDraft by remember { mutableStateOf("") }
    var searchSecretSaved by remember { mutableStateOf(false) }
    LaunchedEffect(app.keys) {
        searchSecretSaved = withContext(Dispatchers.IO) { runCatching { hasWebSearchSecret(app.keys) }.getOrDefault(false) }
    }

    var paramNote by remember { mutableStateOf("") }
    var webNote by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val epoch = remember(app.db) { app.db.admission.restored.value }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text(
            "高级生成参数与上下文窗口",
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
        )
        Text(
            "留空表示沿用服务端默认行为；上下文消息上限可限制每次请求附带的最近历史消息条数。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = tempDraft,
                onValueChange = { tempDraft = it },
                modifier = Modifier.weight(1f),
                label = { Text("Temperature") },
                placeholder = { Text("0.0—2.0") },
                singleLine = true,
                enabled = !busy,
            )
            OutlinedTextField(
                value = topPDraft,
                onValueChange = { topPDraft = it },
                modifier = Modifier.weight(1f),
                label = { Text("Top-P") },
                placeholder = { Text("0.0—1.0") },
                singleLine = true,
                enabled = !busy,
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = maxTokensDraft,
                onValueChange = { maxTokensDraft = it },
                modifier = Modifier.weight(1f),
                label = { Text("最大输出 Token") },
                placeholder = { Text("如 4096") },
                singleLine = true,
                enabled = !busy,
            )
            OutlinedTextField(
                value = contextMsgsDraft,
                onValueChange = { contextMsgsDraft = it },
                modifier = Modifier.weight(1f),
                label = { Text("上下文消息上限") },
                placeholder = { Text("1—200") },
                singleLine = true,
                enabled = !busy,
            )
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val parsed = ChatParameters.parse(tempDraft, topPDraft, maxTokensDraft, contextMsgsDraft)
                            app.db.admission.write(epoch) { saveChatParameters(app.db, parsed) }
                            tempDraft = parsed.temperature?.toString().orEmpty()
                            topPDraft = parsed.topP?.toString().orEmpty()
                            maxTokensDraft = parsed.maxTokens?.toString().orEmpty()
                            contextMsgsDraft = parsed.contextMessages?.toString().orEmpty()
                            paramNote = "已保存高级参数"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            paramNote = "参数无效：${e.message}"
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text("保存参数") }
            TextButton(
                enabled = !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            app.db.admission.write(epoch) { saveChatParameters(app.db, ChatParameters()) }
                            tempDraft = ""; topPDraft = ""; maxTokensDraft = ""; contextMsgsDraft = ""
                            paramNote = "已恢复默认参数"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            paramNote = "重置失败：${e.message}"
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text("恢复默认") }
        }
        if (paramNote.isNotBlank()) {
            Text(paramNote, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        }

        HorizontalDivider(Modifier.padding(vertical = 16.dp))

        Text(
            "联网搜索与网页总结",
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
        )
        Text(
            "粘贴或分享公网 HTTPS 链接时默认可直接抓取正文（禁自动重定向、防内网探测）。下方可开关服务商原生联网，并可选配置第三方搜索 API（未配置不影响已知链接抓取）。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("优先透传服务商原生联网", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(
                    "Gemini、Claude、OpenRouter 与支持联网的 OpenAI 模型会自动透传原生搜索能力。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = nativeWebDraft, onCheckedChange = { nativeWebDraft = it }, enabled = !busy)
        }
        Text(
            "可选搜索 API 后端",
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(top = 8.dp, bottom = 6.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WebSearchBackend.entries.forEach { option ->
                FilterChip(
                    selected = searchBackendDraft == option,
                    onClick = {
                        searchBackendDraft = option
                        if (option == WebSearchBackend.NONE) searchEndpointDraft = ""
                    },
                    enabled = !busy,
                    label = { Text(option.label) },
                )
            }
        }
        if (searchBackendDraft != WebSearchBackend.NONE) {
            OutlinedTextField(
                value = searchEndpointDraft,
                onValueChange = { searchEndpointDraft = it },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                label = {
                    Text(
                        if (searchBackendDraft == WebSearchBackend.SEARXNG) "SearXNG 公网 HTTPS 地址（必填）"
                        else "自定义 HTTPS 接口地址（留空使用默认）",
                    )
                },
                placeholder = {
                    Text(
                        searchBackendDraft.defaultEndpoint.ifEmpty { "https://your-searxng.example.com/search" },
                    )
                },
                singleLine = true,
                enabled = !busy,
            )
            OutlinedTextField(
                value = searchSecretDraft,
                onValueChange = { searchSecretDraft = it },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                label = {
                    Text(
                        when {
                            searchSecretSaved -> "搜索 API 密钥（已保存，留空保留原密钥）"
                            searchBackendDraft.requiresSecret -> "${searchBackendDraft.label} API 密钥（必填，加密存储）"
                            else -> "Bearer 密钥（可选，加密存储）"
                        },
                    )
                },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                enabled = !busy,
            )
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val parsed = WebSearchConfig.parse(
                                nativeWebSearch = nativeWebDraft,
                                backendId = searchBackendDraft.id,
                                rawEndpoint = searchEndpointDraft,
                            )
                            saveWebSearchSettings(
                                db = app.db,
                                keys = app.keys,
                                epoch = epoch,
                                config = parsed,
                                newSecret = searchSecretDraft,
                                clearSecret = false,
                            )
                            searchEndpointDraft = parsed.endpoint
                            if (searchSecretDraft.isNotBlank()) {
                                searchSecretSaved = true
                                searchSecretDraft = ""
                            }
                            webNote = "已保存联网搜索设置"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            webNote = "保存失败：${e.message}"
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text("保存联网设置") }
            if (searchSecretSaved) {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            try {
                                val parsed = WebSearchConfig.parse(
                                    nativeWebSearch = nativeWebDraft,
                                    backendId = searchBackendDraft.id,
                                    rawEndpoint = searchEndpointDraft,
                                )
                                saveWebSearchSettings(
                                    db = app.db,
                                    keys = app.keys,
                                    epoch = epoch,
                                    config = parsed,
                                    newSecret = null,
                                    clearSecret = true,
                                )
                                searchSecretSaved = false
                                searchSecretDraft = ""
                                webNote = "已清除搜索 API 密钥"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                webNote = "清除失败：${e.message}"
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text("清除密钥") }
            }
        }
        if (webNote.isNotBlank()) {
            Text(webNote, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun AdvancedToolsAndSkillsTab(
    tools: List<app.chatme.net.ToolDefinition>,
    enabledTools: Set<String>,
    toolToggleEnabled: Boolean,
    onToggleTool: (String) -> Unit,
    onSkills: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("内置工具开关", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        Text(
            "纯本地只读工具与公网 HTTPS 网页抓取默认自动协作；需要排查或限制模型调用时可在此单独关闭。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (tools.isEmpty()) {
            Text("当前未加载内置工具列表。", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            tools.forEach { tool ->
                val enabled = tool.id in enabledTools
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(tool.label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(
                            tool.description,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = { onToggleTool(tool.id) },
                        enabled = toolToggleEnabled,
                    )
                }
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        Text("技能中心（SKILL.md 与示例库）", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        Text(
            "内置场景技能默认按需自动挂载，无需在聊天页手动勾选。如需编写自定义 SKILL.md、启停内置技能或浏览示例库，请进入技能中心。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onSkills) { Text("打开技能中心") }
    }
}

private suspend fun readUtf8FromUri(context: android.content.Context, uri: Uri, maxBytes: Int): String =
    withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openInputStream(uri) ?: error("无法读取所选文件")
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                require(total <= maxBytes) { "备份文件超过 20 MiB 上限" }
                out.write(buf, 0, n)
            }
            out.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }
    }

private fun visionShort(vision: String) = when (vision) {
    "YES" -> "可看图"
    "NO" -> "仅文字"
    else -> "看图未确认"
}

@Composable
private fun AppearanceTab(
    appearance: Appearance,
    onCustomStyle: () -> Unit,
    onOpenPrompts: () -> Unit,
) {
    val dark = appearance.mode.isDark(isSystemInDarkTheme())
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        AppearanceSectionTitle(Icons.Outlined.Palette, "界面风格")
        BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup().padding(top = 12.dp)) {
            val cardWidth = 70.dp * LocalDensity.current.fontScale + 48.dp
            val columns = when {
                maxWidth >= cardWidth * 5 + 40.dp -> 5
                maxWidth >= cardWidth * 2 + 10.dp -> 2
                else -> 1
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                UiStyle.entries.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { style ->
                            StyleCard(style, dark, appearance.style == style, Modifier.weight(1f)) {
                                appearance.selectStyle(style)
                            }
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        if (appearance.style == UiStyle.CUSTOM) {
            AppearanceLink("编辑自定义风格", Icons.Outlined.Palette, onCustomStyle)
        }
        Spacer(Modifier.height(24.dp))
        AppearanceSectionTitle(Icons.Outlined.Contrast, "显示模式")
        Surface(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            shape = MaterialTheme.shapes.medium,
            color = colors.surfaceContainer,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Row(Modifier.selectableGroup().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                DisplayMode.entries.forEach { mode ->
                    val selected = appearance.mode == mode
                    val icon = when (mode) {
                        DisplayMode.SYSTEM -> Icons.Outlined.SettingsBrightness
                        DisplayMode.LIGHT -> Icons.Outlined.LightMode
                        DisplayMode.DARK -> Icons.Outlined.DarkMode
                    }
                    val fill = if (selected) colors.primaryContainer else Color.Transparent
                    val ink = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(MaterialTheme.shapes.small)
                            .background(fill)
                            .selectable(selected, role = Role.RadioButton) { appearance.selectMode(mode) }
                            .heightIn(min = 58.dp)
                            .padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(icon, null, Modifier.size(19.dp), tint = ink)
                        Text(mode.label, style = MaterialTheme.typography.labelMedium, color = ink)
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        AppearanceSectionTitle(Icons.AutoMirrored.Outlined.Notes, "提示词库")
        AppearanceLink("管理 Prompt 提示词库", Icons.AutoMirrored.Outlined.Notes, onOpenPrompts)
    }
}

@Composable
private fun AppearanceSectionTitle(icon: ImageVector, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun AppearanceLink(label: String, icon: ImageVector, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        shape = MaterialTheme.shapes.medium,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(icon, null, tint = colors.primary)
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun StyleCard(
    style: UiStyle,
    dark: Boolean,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val sample = palette(style, dark)
    val terminal = style == UiStyle.TERMINAL
    val shape = when (style) {
        UiStyle.TERMINAL -> CutCornerShape(8.dp)
        UiStyle.TRAVELS -> RoundedCornerShape(3.dp)
        UiStyle.RHINE -> RoundedCornerShape(5.dp)
        else -> RoundedCornerShape(14.dp)
    }
    val bubble = if (terminal) CutCornerShape(3.dp) else RoundedCornerShape(6.dp)
    Surface(
        modifier.clip(shape).selectable(selected, role = Role.RadioButton, onClick = onClick),
        shape = shape,
        color = colors.surface,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) colors.primary else colors.outlineVariant),
    ) {
        Column(Modifier.padding(10.dp)) {
            if (style == UiStyle.TRAVELS) {
                TravelsPlate(sample, blueprint = false, modifier = Modifier.fillMaxWidth().height(75.dp).background(sample.background), miniature = true)
            } else if (style == UiStyle.RHINE) {
                Box(Modifier.fillMaxWidth().height(75.dp).background(sample.background)) {
                    RhineWatermark(Modifier.matchParentSize(), animate = false, miniature = true, colors = sample)
                    RhineRule(Modifier.align(Alignment.BottomCenter))
                }
            } else Column(
                Modifier.fillMaxWidth().clip(bubble).background(sample.background).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (terminal) Icons.Outlined.Terminal else Icons.Outlined.ChatBubbleOutline,
                        null,
                        Modifier.size(15.dp),
                        tint = sample.primary,
                    )
                    Spacer(Modifier.weight(1f))
                    for (swatch in listOf(sample.primary, sample.secondary, sample.tertiary)) {
                        Box(Modifier.padding(start = 3.dp).size(6.dp).background(swatch, CircleShape))
                    }
                }
                HorizontalDivider(color = sample.outlineVariant)
                Box(Modifier.align(Alignment.End).fillMaxWidth(.52f).height(13.dp).background(sample.primaryContainer, bubble))
                Box(Modifier.fillMaxWidth(.74f).height(3.dp).background(sample.onSurfaceVariant.copy(alpha = .65f), bubble))
                Box(Modifier.fillMaxWidth(.46f).height(3.dp).background(sample.onSurfaceVariant.copy(alpha = .4f), bubble))
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(style.label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                RadioButton(selected = selected, onClick = null, modifier = Modifier.size(18.dp))
            }
        }
    }
}
