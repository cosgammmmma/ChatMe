package app.chatme.ui.settings

import app.chatme.ui.UiAppHost
import app.chatme.ui.theme.LocalRhine
import app.chatme.ui.theme.LocalTravels
import app.chatme.ui.theme.RhineLabel
import app.chatme.ui.theme.RhineRule
import app.chatme.ui.theme.TravelsImprint
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.chatme.data.BackupSummary
import app.chatme.data.ConflictChoice
import app.chatme.data.KEY_GLOBAL_SYSTEM_PROMPT
import app.chatme.data.RestorePreview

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
    app: UiAppHost,
    restore: suspend (RestorePreview, ConflictChoice?) -> BackupSummary,
    initialTab: Int = SETTINGS_TAB_APPEARANCE,
    initialAdvancedSection: Int = ADVANCED_SECTION_PARAMS_WEB,
    tools: List<app.chatme.capability.ToolSettingField> = emptyList(),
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
            else -> AdvancedSettingsPane(
                app = app,
                providers = providers,
                allModels = allModels,
                routeModes = routeModes,
                allRouteCases = allRouteCases,
                advancedSection = advancedSection,
                onAdvancedSectionChange = { advancedSection = it },
                tools = tools,
                enabledTools = enabledTools,
                toolToggleEnabled = toolToggleEnabled,
                onToggleTool = onToggleTool,
                onSkills = onSkills,
            )
        }
    }
}
