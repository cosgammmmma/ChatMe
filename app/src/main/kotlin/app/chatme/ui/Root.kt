package app.chatme.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.chatme.ChatMeApp

private enum class SettingsPage { HOME, CUSTOM_STYLE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Root(app: ChatMeApp) {
    val vm: ChatViewModel = viewModel(factory = ChatViewModel.factory(app))
    val state by vm.state.collectAsState()
    val extensions by app.extensions.active.collectAsState()
    var history by remember { mutableStateOf(false) }
    var prompts by rememberSaveable { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var settingsInitialTab by rememberSaveable { mutableIntStateOf(0) }
    var picking by remember { mutableStateOf(false) }
    var renamingTitle by remember { mutableStateOf(false) }
    var titleDraft by remember { mutableStateOf("") }
    val chatContent = rememberSaveableStateHolder()

    val page = settings
    if (page != null) {
        val back = {
            settings = when (page) {
                SettingsPage.HOME -> null
                SettingsPage.CUSTOM_STYLE -> SettingsPage.HOME
            }
        }
        BackHandler(onBack = back)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            when (page) {
                SettingsPage.HOME -> SettingsScreen(
                    app = app,
                    initialTab = settingsInitialTab,
                    restore = vm::restoreBackup,
                    onCustomStyle = { settings = SettingsPage.CUSTOM_STYLE },
                    onOpenPrompts = { prompts = true },
                    onClose = back,
                )
                SettingsPage.CUSTOM_STYLE -> CustomStyleScreen(app.appearance, onBack = back)
            }
        }
        if (prompts) {
            val overrideNote = when {
                state.systemPrompt.isNotBlank() -> "当前对话已设置专属提示词，优先级高于提示词库。"
                state.globalSystemPrompt.isNotBlank() -> "参数设置中已填写兼容全局提示词，清空后将使用提示词库。"
                else -> ""
            }
            PromptScreen(
                dao = app.db.prompts(),
                modelName = state.model?.displayName,
                overrideNote = overrideNote,
                onClose = { prompts = false },
            )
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
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface.chatFill(),
                        ),
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .clickable(enabled = !state.loading) {
                                        titleDraft = state.conversationTitle
                                        renamingTitle = true
                                    }
                                    .padding(vertical = 4.dp),
                            ) {
                                if (LocalTerminal.current) {
                                    Icon(Icons.Outlined.Terminal, null, tint = MaterialTheme.colorScheme.primary)
                                }
                                Text(
                                    state.conversationTitle.ifBlank { "ChatMe" },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Icon(
                                    Icons.Default.Edit,
                                    contentDescription = "编辑对话标题",
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = { history = true }) { Icon(Icons.Default.Menu, "历史") }
                        },
                        actions = {
                            TextButton(onClick = { prompts = true }) { Text("Prompt") }
                            IconButton(onClick = {
                                settingsInitialTab = 0
                                settings = SettingsPage.HOME
                            }) { Icon(Icons.Outlined.Settings, "设置") }
                            FilledTonalIconButton(
                                onClick = { vm.newChat() },
                                enabled = !state.loading,
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer.chatFill(),
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                ),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Chat, "快速新建对话")
                            }
                        },
                    )
                },
            ) { padding ->
                ChatScreen(
                    extensions = extensions,
                    onInsert = { vm.insertPreview(it, app.extensions.active.value) },
                    state = state,
                    modifier = Modifier.padding(padding),
                    onSend = { vm.send() },
                    onDraft = vm::editDraft,
                    onStop = vm::stop,
                    onPickModel = { picking = true },
                    onAttach = vm::importFiles,
                    onRemoveAttachment = vm::removeAttachment,
                    onConfigureDocument = vm::configureDocument,
                    onConfirmedSend = { vm.send(confirmed = true) },
                    onEditMessage = vm::editMessage,
                    onRegenerate = vm::regenerate,
                    onSwitchBranch = vm::switchBranch,
                    onDeleteMessage = vm::deleteMessage,
                    onUpdateSystemPrompt = vm::updateSystemPrompt,
                    onCycleEffort = vm::cycleEffort,
                )
            }
        }
    }

    if (prompts) {
        val overrideNote = when {
            state.systemPrompt.isNotBlank() -> "当前对话已设置专属提示词，优先级高于提示词库。"
            state.globalSystemPrompt.isNotBlank() -> "参数设置中已填写兼容全局提示词，清空后将使用提示词库。"
            else -> ""
        }
        PromptScreen(
            dao = app.db.prompts(),
            modelName = state.model?.displayName,
            overrideNote = overrideNote,
            onClose = { prompts = false },
        )
    }

    if (history) {
        HistoryDrawer(
            conversations = state.conversations,
            onSearch = vm::searchHistory,
            onDismiss = { history = false },
            onOpen = { id, targetMessageId ->
                history = false
                vm.open(id, targetMessageId)
            },
            onNew = { name ->
                history = false
                vm.newChat(name)
            },
            onRename = { id, newName -> vm.renameConversation(id, newName) },
            onDelete = vm::deleteChat,
        )
    }

    if (picking) {
        ModelPicker(
            app = app,
            activeRouteModeId = state.routeModeId,
            activeProviderId = state.providerId,
            activeModelId = state.model?.id,
            onClose = { picking = false },
            onPick = vm::pickModel,
            onPickRouteMode = vm::pickRouteMode,
            onManageModels = {
                picking = false
                settingsInitialTab = 1
                settings = SettingsPage.HOME
            },
        )
    }

    if (renamingTitle) {
        AlertDialog(
            onDismissRequest = { renamingTitle = false },
            title = { Text("编辑对话标题") },
            text = {
                OutlinedTextField(
                    value = titleDraft,
                    onValueChange = { titleDraft = it },
                    label = { Text("对话标题") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = titleDraft.isNotBlank(),
                    onClick = {
                        vm.renameConversation(state.conversationId, titleDraft)
                        renamingTitle = false
                    },
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { renamingTitle = false }) { Text("取消") } },
        )
    }
}
