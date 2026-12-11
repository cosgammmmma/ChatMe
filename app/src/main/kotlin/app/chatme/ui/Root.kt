package app.chatme.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.chatme.ChatMeApp

private enum class SettingsPage { HOME, ADD_MODEL, MODEL_LIST, EDIT_MODEL, CUSTOM_STYLE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Root(app: ChatMeApp) {
    val vm: ChatViewModel = viewModel(factory = ChatViewModel.factory(app))
    val state by vm.state.collectAsState()
    var history by remember { mutableStateOf(false) }
    var prompts by rememberSaveable { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var editModelId by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    val chatContent = rememberSaveableStateHolder()
    val page = settings
    if (page != null) {
        val back = { settings = when (page) {
            SettingsPage.HOME -> null
            SettingsPage.EDIT_MODEL -> SettingsPage.MODEL_LIST
            else -> SettingsPage.HOME
        } }
        BackHandler(onBack = back)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            when (page) {
                SettingsPage.HOME -> PreferencesScreen(app.appearance, onBack = back,
                    canAddModel = !state.loading, onAddModel = { settings = SettingsPage.ADD_MODEL },
                    onManageModels = { settings = SettingsPage.MODEL_LIST }, onCustomStyle = { settings = SettingsPage.CUSTOM_STYLE })
                SettingsPage.CUSTOM_STYLE -> CustomStyleScreen(app.appearance, onBack = back)
                SettingsPage.MODEL_LIST -> SavedModelsScreen(app, onBack = back, onEdit = { id ->
                    editModelId = id
                    settings = SettingsPage.EDIT_MODEL
                })
                SettingsPage.ADD_MODEL, SettingsPage.EDIT_MODEL -> ModelSettingsScreen(app,
                    editModelId = if (page == SettingsPage.EDIT_MODEL) editModelId else null,
                    onClose = back, onSaved = { providerId, modelId ->
                        if (page == SettingsPage.EDIT_MODEL) settings = SettingsPage.MODEL_LIST
                        else {
                            vm.pickModel(providerId, modelId)
                            settings = null
                        }
                    })
            }
        }
        return
    }
    chatContent.SaveableStateProvider("chat") {
        ChatStyleLayer(app.appearance, Modifier.fillMaxSize()) {
            Scaffold(
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onBackground,
                topBar = {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface.chatFill()),
                        title = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (LocalTerminal.current) Icon(Icons.Outlined.Terminal, null, tint = MaterialTheme.colorScheme.primary)
                                Text(state.conversationTitle.ifBlank { "ChatMe" }, maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = { history = true }) { Icon(Icons.Default.Menu, "历史") }
                        },
                        actions = {
                            TextButton(onClick = { prompts = true }) { Text("Prompt") }
                            IconButton(onClick = { settings = SettingsPage.HOME }) { Icon(Icons.Outlined.Settings, "设置") }
                            FilledTonalIconButton(onClick = { vm.newChat() }, enabled = !state.loading,
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer.chatFill(),
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer)) {
                                Icon(Icons.AutoMirrored.Filled.Chat, "快速新建对话")
                            }
                        },
                    )
                },
            ) { padding ->
                ChatScreen(
                    state,
                    Modifier.padding(padding),
                    { vm.send() },
                    vm::editDraft,
                    vm::stop,
                    { picking = true },
                    vm::importFiles,
                    vm::removeAttachment,
                    vm::configureDocument,
                    { vm.send(confirmed = true) },
                    vm::editMessage,
                    vm::regenerate,
                    vm::switchBranch,
                    vm::deleteMessage,
                    vm::pickTier,
                    vm::pickEffort,
                )
            }
        }
    }
    if (prompts) {
        PromptScreen(app.db.prompts(), state.targetModel?.displayName, onClose = { prompts = false })
    }
    if (history) {
        HistoryDrawer(
            conversations = state.conversations,
            activeId = state.sessionKey,
            onSearch = vm::searchHistory,
            onDismiss = { history = false },
            onOpen = { id ->
                history = false
                vm.open(id)
            },
            onNew = { name ->
                history = false
                vm.newChat(name)
            },
            onDelete = vm::deleteChat,
            onRename = vm::renameChat,
        )
    }
    if (picking) {
        ModelPicker(app.db.models(), state.providers, state.model?.id, onClose = { picking = false },
            onPick = vm::pickModel, onAddModel = {
                picking = false
                settings = SettingsPage.ADD_MODEL
            }, onManageModels = {
                picking = false
                settings = SettingsPage.MODEL_LIST
            })
    }
}
