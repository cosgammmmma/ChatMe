package app.chatme.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.ChatMeApp
import app.chatme.core.WebSearchBackend
import app.chatme.core.WebSearchConfig
import app.chatme.data.ChatParameters
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteModeEntity
import app.chatme.data.KEY_CONTEXT_MESSAGES
import app.chatme.data.KEY_MAX_TOKENS
import app.chatme.data.KEY_TEMPERATURE
import app.chatme.data.KEY_TOP_P
import app.chatme.data.KEY_WEB_AUTO_ALLOW_READ_NETWORK
import app.chatme.data.KEY_WEB_NATIVE_SEARCH
import app.chatme.data.KEY_WEB_SEARCH_BACKEND
import app.chatme.data.KEY_WEB_SEARCH_ENDPOINT
import app.chatme.data.hasWebSearchSecret
import app.chatme.data.saveChatParameters
import app.chatme.data.saveWebSearchSettings
import app.chatme.data.storedWebConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AdvancedSettingsPane(
    app: ChatMeApp,
    providers: List<ProviderEntity>,
    allModels: List<ModelEntity>,
    routeModes: List<RouteModeEntity>,
    allRouteCases: List<RouteCaseEntity>,
    advancedSection: Int,
    onAdvancedSectionChange: (Int) -> Unit,
    tools: List<app.chatme.capability.ToolSettingField>,
    enabledTools: Set<String>,
    toolToggleEnabled: Boolean,
    onToggleTool: (String) -> Unit,
    onSkills: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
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
                    onClick = { onAdvancedSectionChange(ADVANCED_SECTION_PARAMS_WEB) },
                    label = { Text("参数与联网") },
                )
                FilterChip(
                    selected = advancedSection == ADVANCED_SECTION_ROUTES,
                    onClick = { onAdvancedSectionChange(ADVANCED_SECTION_ROUTES) },
                    label = { Text("路由模式") },
                )
                FilterChip(
                    selected = advancedSection == ADVANCED_SECTION_TOOLS_SKILLS,
                    onClick = { onAdvancedSectionChange(ADVANCED_SECTION_TOOLS_SKILLS) },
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

@Composable
private fun AdvancedParamsAndWebTab(app: ChatMeApp) {
    val savedTemp by app.db.settings().observe(KEY_TEMPERATURE).collectAsState(null)
    val savedTopP by app.db.settings().observe(KEY_TOP_P).collectAsState(null)
    val savedMaxTokens by app.db.settings().observe(KEY_MAX_TOKENS).collectAsState(null)
    val savedContextMsgs by app.db.settings().observe(KEY_CONTEXT_MESSAGES).collectAsState(null)
    val savedNativeWeb by app.db.settings().observe(KEY_WEB_NATIVE_SEARCH).collectAsState(null)
    val savedSearchBackend by app.db.settings().observe(KEY_WEB_SEARCH_BACKEND).collectAsState(null)
    val savedSearchEndpoint by app.db.settings().observe(KEY_WEB_SEARCH_ENDPOINT).collectAsState(null)
    val savedAutoAllowWeb by app.db.settings().observe(KEY_WEB_AUTO_ALLOW_READ_NETWORK).collectAsState(null)

    var tempDraft by remember(savedTemp) { mutableStateOf(savedTemp.orEmpty()) }
    var topPDraft by remember(savedTopP) { mutableStateOf(savedTopP.orEmpty()) }
    var maxTokensDraft by remember(savedMaxTokens) { mutableStateOf(savedMaxTokens.orEmpty()) }
    var contextMsgsDraft by remember(savedContextMsgs) { mutableStateOf(savedContextMsgs.orEmpty()) }
    val savedWeb = remember(savedNativeWeb, savedSearchBackend, savedSearchEndpoint, savedAutoAllowWeb) {
        storedWebConfig(mapOf(KEY_WEB_NATIVE_SEARCH to (savedNativeWeb ?: "true"),
            KEY_WEB_SEARCH_BACKEND to (savedSearchBackend ?: "none"),
            KEY_WEB_SEARCH_ENDPOINT to savedSearchEndpoint.orEmpty(),
            KEY_WEB_AUTO_ALLOW_READ_NETWORK to (savedAutoAllowWeb ?: "false")))
    }
    var nativeWebDraft by remember(savedWeb) { mutableStateOf(savedWeb?.nativeWebSearch == true) }
    var autoAllowWebDraft by remember(savedWeb) { mutableStateOf(savedWeb?.autoAllowReadNetwork == true) }
    var searchBackendDraft by remember(savedSearchBackend) { mutableStateOf(WebSearchBackend.fromId(savedSearchBackend)) }
    var searchEndpointDraft by remember(savedSearchEndpoint) { mutableStateOf(savedSearchEndpoint.orEmpty()) }
    var searchSecretDraft by remember(searchBackendDraft, searchEndpointDraft) { mutableStateOf("") }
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
        if (savedWeb == null) {
            Text("联网设置损坏，搜索已暂停。请核对后重新保存；如有密钥，请清除或重新填写。", color = MaterialTheme.colorScheme.error)
        }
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
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("联网只读自动放行", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(
                    "开启后公网只读网页抓取与搜索免确认；外部变更操作仍永远强制确认。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = autoAllowWebDraft, onCheckedChange = { autoAllowWebDraft = it }, enabled = !busy)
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
                            searchSecretSaved -> "搜索 API 密钥（仅原目标可留空，更换目标请重新填写）"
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
                                autoAllowReadNetwork = autoAllowWebDraft,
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
                                    autoAllowReadNetwork = autoAllowWebDraft,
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
    tools: List<app.chatme.capability.ToolSettingField>,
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
            ToolSettingsFields(tools, enabledTools, toolToggleEnabled, onToggleTool)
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
