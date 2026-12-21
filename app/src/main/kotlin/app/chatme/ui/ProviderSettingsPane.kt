package app.chatme.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import app.chatme.core.ProviderPresets
import app.chatme.data.ManualModelInput
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.deleteManualModel
import app.chatme.data.deleteProvider
import app.chatme.data.gearsOf
import app.chatme.data.refreshOne
import app.chatme.data.resetKeys
import app.chatme.data.saveManualModel
import app.chatme.data.saveProvider
import app.chatme.data.setModelHidden
import app.chatme.net.PROVIDER_ANTHROPIC
import app.chatme.net.PROVIDER_GEMINI
import app.chatme.net.PROVIDER_OPENAI
import app.chatme.net.isLocalHttpUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val protocolOptions = listOf(
    PROVIDER_OPENAI to "OpenAI 兼容",
    PROVIDER_ANTHROPIC to "Anthropic",
    PROVIDER_GEMINI to "Gemini",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProvidersAndModelsTab(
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

private fun visionShort(vision: String) = when (vision) {
    "YES" -> "可看图"
    "NO" -> "仅文字"
    else -> "看图未确认"
}
