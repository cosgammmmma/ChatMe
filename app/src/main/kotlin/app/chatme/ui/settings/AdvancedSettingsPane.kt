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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.core.WebSearchBackend
import app.chatme.data.KEY_CONTEXT_MESSAGES
import app.chatme.data.KEY_MAX_TOKENS
import app.chatme.data.KEY_TEMPERATURE
import app.chatme.data.KEY_TOP_P
import app.chatme.data.KEY_WEB_AUTO_ALLOW_READ_NETWORK
import app.chatme.data.KEY_WEB_NATIVE_SEARCH
import app.chatme.data.KEY_WEB_SEARCH_BACKEND
import app.chatme.data.KEY_WEB_SEARCH_ENDPOINT
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteModeEntity
import app.chatme.data.hasWebSearchSecret
import app.chatme.data.storedWebConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AdvancedSettingsPane(
    app: UiAppHost,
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
private fun AdvancedParamsAndWebTab(app: UiAppHost) {
    val savedTemp by app.db.settings().observe(KEY_TEMPERATURE).collectAsState(null)
    val savedTopP by app.db.settings().observe(KEY_TOP_P).collectAsState(null)
    val savedMaxTokens by app.db.settings().observe(KEY_MAX_TOKENS).collectAsState(null)
    val savedContextMsgs by app.db.settings().observe(KEY_CONTEXT_MESSAGES).collectAsState(null)
    val savedNativeWeb by app.db.settings().observe(KEY_WEB_NATIVE_SEARCH).collectAsState(null)
    val savedSearchBackend by app.db.settings().observe(KEY_WEB_SEARCH_BACKEND).collectAsState(null)
    val savedSearchEndpoint by app.db.settings().observe(KEY_WEB_SEARCH_ENDPOINT).collectAsState(null)
    val savedAutoAllowWeb by app.db.settings().observe(KEY_WEB_AUTO_ALLOW_READ_NETWORK).collectAsState(null)

    val tempDraftState = remember(savedTemp) { mutableStateOf(savedTemp.orEmpty()) }
    val topPDraftState = remember(savedTopP) { mutableStateOf(savedTopP.orEmpty()) }
    val maxTokensDraftState = remember(savedMaxTokens) { mutableStateOf(savedMaxTokens.orEmpty()) }
    val contextMsgsDraftState = remember(savedContextMsgs) { mutableStateOf(savedContextMsgs.orEmpty()) }
    val savedWeb = remember(savedNativeWeb, savedSearchBackend, savedSearchEndpoint, savedAutoAllowWeb) {
        storedWebConfig(mapOf(KEY_WEB_NATIVE_SEARCH to (savedNativeWeb ?: "true"),
            KEY_WEB_SEARCH_BACKEND to (savedSearchBackend ?: "none"),
            KEY_WEB_SEARCH_ENDPOINT to savedSearchEndpoint.orEmpty(),
            KEY_WEB_AUTO_ALLOW_READ_NETWORK to (savedAutoAllowWeb ?: "false")))
    }
    val nativeWebDraftState = remember(savedWeb) { mutableStateOf(savedWeb?.nativeWebSearch == true) }
    val autoAllowWebDraftState = remember(savedWeb) { mutableStateOf(savedWeb?.autoAllowReadNetwork == true) }
    val searchBackendDraftState = remember(savedSearchBackend) { mutableStateOf(WebSearchBackend.fromId(savedSearchBackend)) }
    var searchBackendDraft by searchBackendDraftState
    val searchEndpointDraftState = remember(savedSearchEndpoint) { mutableStateOf(savedSearchEndpoint.orEmpty()) }
    var searchEndpointDraft by searchEndpointDraftState
    val searchSecretDraftState = remember(searchBackendDraft, searchEndpointDraft) { mutableStateOf("") }
    val searchSecretSavedState = remember { mutableStateOf(false) }
    var searchSecretSaved by searchSecretSavedState
    LaunchedEffect(app.keys) {
        searchSecretSaved = withContext(Dispatchers.IO) { runCatching { hasWebSearchSecret(app.keys) }.getOrDefault(false) }
    }

    val paramNoteState = remember { mutableStateOf("") }
    val webNoteState = remember { mutableStateOf("") }
    val busyState = remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val epoch = remember(app.db) { app.db.admission.restored.value }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        GenerationSettingsCard(
            app, scope, epoch, tempDraftState, topPDraftState, maxTokensDraftState,
            contextMsgsDraftState, paramNoteState, busyState,
        )

        HorizontalDivider(Modifier.padding(vertical = 16.dp))

        WebSearchSettingsCard(
            app, scope, epoch, savedWeb, nativeWebDraftState, autoAllowWebDraftState,
            searchBackendDraftState, searchEndpointDraftState, searchSecretDraftState,
            searchSecretSavedState, webNoteState, busyState,
        )
    }
}
