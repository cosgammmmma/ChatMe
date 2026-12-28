package app.chatme.ui

import app.chatme.ui.chat.ChatScreen
import app.chatme.ui.chat.HistoryDrawer
import app.chatme.ui.common.ModelPicker
import app.chatme.ui.settings.ADVANCED_SECTION_TOOLS_SKILLS
import app.chatme.ui.settings.PromptScreen
import app.chatme.ui.settings.QuickSetupCard
import app.chatme.ui.settings.SETTINGS_TAB_ADVANCED
import app.chatme.ui.settings.SETTINGS_TAB_APPEARANCE
import app.chatme.ui.settings.SETTINGS_TAB_PROVIDERS
import app.chatme.ui.settings.SettingsScreen
import app.chatme.ui.settings.SkillRestoreRetry
import app.chatme.ui.skills.SkillCenterScreen
import app.chatme.ui.theme.ChatStyleLayer
import app.chatme.ui.theme.CustomStyleScreen
import app.chatme.ui.theme.LocalRhine
import app.chatme.ui.theme.LocalTerminal
import app.chatme.ui.theme.LocalTravels
import app.chatme.ui.theme.RhineMasthead
import app.chatme.ui.theme.RhineWatermark
import app.chatme.ui.theme.TravelsMasthead
import app.chatme.ui.theme.chatFill
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.automirrored.outlined.Notes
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow

private enum class SettingsPage { HOME, CUSTOM_STYLE, SKILLS }

@Composable
internal fun Root(app: UiAppHost, pendingReplyId: MutableStateFlow<String?> = remember { MutableStateFlow(null) }) {
    val epoch by app.db.admission.restored.collectAsState()
    androidx.compose.runtime.key(epoch) { SessionRoot(app, epoch, pendingReplyId) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionRoot(app: UiAppHost, epoch: Long, pendingReplyId: MutableStateFlow<String?>) {
    val vm: ChatViewModel = viewModel(factory = ChatViewModel.factory(app))
    fun dispatch(action: () -> Unit) = app.db.admission.dispatch(epoch, action)
    val state by vm.state.collectAsState()
    val retryEpoch by vm.backup.retryEpoch.collectAsState(initial = null)
    val run = vm.activeRun.collectAsState().value
    val approval by app.db.admission.approval.collectAsState()
    val unsaved by vm.unsaved.collectAsState()
    if (!app.db.admission.ready) {
        Text(state.notice.ifBlank { "正在恢复本地数据…" })
        return
    }
    val pendingShare by app.pendingShare.collectAsState()
    val context = LocalContext.current
    var skillsFromChat by rememberSaveable { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var prompts by rememberSaveable { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    if (retryEpoch == epoch && settings == null) SkillRestoreRetry(vm.backup, epoch) {
        skillsFromChat = true
        settings = SettingsPage.SKILLS
    }
    var settingsInitialTab by rememberSaveable { mutableIntStateOf(SETTINGS_TAB_APPEARANCE) }
    var settingsAdvancedSection by rememberSaveable { mutableIntStateOf(0) }
    var picking by remember { mutableStateOf(false) }
    var renamingTitle by remember { mutableStateOf(false) }
    var titleDraft by remember { mutableStateOf("") }
    val chatContent = rememberSaveableStateHolder()
    val travels = LocalTravels.current
    val rhine = LocalRhine.current

    val replyId by pendingReplyId.collectAsState()
    LaunchedEffect(replyId, state.recovering, state.loading) {
        val id = replyId ?: return@LaunchedEffect
        if (state.recovering || state.loading || !pendingReplyId.compareAndSet(id, null)) return@LaunchedEffect
        val owner = vm.activeRun.value?.takeIf { it.replyId == id }?.session ?: return@LaunchedEffect
        settings = null
        history = false
        prompts = false
        picking = false
        renamingTitle = false
        if (state.sessionKey != owner) dispatch { vm.open(owner) }
    }

    LaunchedEffect(pendingShare, state.recovering, state.loading) {
        val share = pendingShare ?: return@LaunchedEffect
        if (state.recovering || state.loading) return@LaunchedEffect
        if (!app.pendingShare.compareAndSet(share, null)) return@LaunchedEffect
        settings = null
        history = false
        prompts = false
        picking = false
        dispatch { vm.receiveShare(context.applicationContext, share) }
    }

    val page = settings
    if (page != null) {
        val back = {
            settings = when (page) {
                SettingsPage.HOME -> null
                SettingsPage.CUSTOM_STYLE -> SettingsPage.HOME
                SettingsPage.SKILLS -> if (skillsFromChat) null else SettingsPage.HOME
            }
        }
        BackHandler(onBack = back)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if (rhine) RhineWatermark(Modifier.fillMaxSize(), animate = false)
            when (page) {
                SettingsPage.HOME -> SettingsScreen(
                    app = app,
                    initialTab = settingsInitialTab,
                    initialAdvancedSection = settingsAdvancedSection,
                    restore = vm::restoreBackup,
                    tools = app.capabilities.fields,
                    enabledTools = state.enabledTools,
                    toolToggleEnabled = run == null && !state.sending && !state.loading,
                    onToggleTool = { id -> dispatch { vm.toggleTool(id) } },
                    onSkills = {
                        skillsFromChat = false
                        settingsInitialTab = SETTINGS_TAB_ADVANCED
                        settingsAdvancedSection = ADVANCED_SECTION_TOOLS_SKILLS
                        settings = SettingsPage.SKILLS
                    },
                    onCustomStyle = { settings = SettingsPage.CUSTOM_STYLE },
                    onOpenPrompts = { prompts = true },
                    onClose = back,
                )
                SettingsPage.SKILLS -> SkillCenterScreen(
                    app.skills, vm.hostModels, epoch, onBack = back, safeMode = false,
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
                db = app.db,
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
                bottomBar = {
                    unsaved?.let { row ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { dispatch { vm.open(row.conversationId, row.id) } }) { Text("回复未保存 · 查看") }
                            TextButton(onClick = { dispatch { vm.retrySave(row) } }, enabled = run == null) { Text("重试本地保存") }
                        }
                    }
                    run?.session?.takeIf { it != state.sessionKey }?.let { owner ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { dispatch { vm.open(owner) } }) {
                                Text(if (approval != null) "等待工具授权 · 返回原会话" else "其他会话正在生成 · 返回原会话")
                            }
                            TextButton(onClick = { vm.stop(run) }) { Text("停止") }
                        }
                    }
                },
                topBar = {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = when {
                                travels -> MaterialTheme.colorScheme.background
                                rhine -> MaterialTheme.colorScheme.surfaceContainer
                                else -> MaterialTheme.colorScheme.surface.chatFill()
                            },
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
                                if (rhine) {
                                    RhineMasthead(state.conversationTitle, Modifier.weight(1f, fill = false))
                                } else if (travels) {
                                    TravelsMasthead(state.conversationTitle, Modifier.weight(1f, fill = false))
                                } else {
                                    Text(
                                        state.conversationTitle.ifBlank { "ChatMe" },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                }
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
                            IconButton(onClick = {
                                settingsInitialTab = SETTINGS_TAB_APPEARANCE
                                settingsAdvancedSection = 0
                                settings = SettingsPage.HOME
                            }) { Icon(Icons.Outlined.Settings, "设置") }
                            FilledTonalIconButton(
                                onClick = { dispatch { vm.newChat() } },
                                enabled = !state.loading,
                                shape = if (travels || rhine) MaterialTheme.shapes.extraSmall else IconButtonDefaults.filledShape,
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = if (travels || rhine) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.secondaryContainer.chatFill(),
                                    contentColor = if (travels || rhine) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.onSecondaryContainer,
                                ),
                            ) {
                                Icon(if (travels || rhine) Icons.Default.Add else Icons.AutoMirrored.Filled.Chat, "快速新建对话")
                            }
                        },
                    )
                },
            ) { padding ->
                ChatScreen(
                    pendingExport = vm.pendingExport,
                    state = state,
                    modifier = Modifier.padding(padding).consumeWindowInsets(padding),
                    onSend = { dispatch { vm.send() } },
                    onDraft = { dispatch { vm.editDraft(it) } },
                    onStop = { vm.stop(run) },
                    onSteerInput = { vm.editSteerInput(it) },
                    onSteer = { dispatch { vm.steer() } },
                    onConfirmedSteer = { dispatch { vm.steer(confirmed = true) } },
                    onChooseSkills = { owner, entries, keep -> dispatch { vm.chooseSkills(owner, entries, keep) } },
                    onToolDecision = { call, approved -> dispatch { vm.decideTool(call, approved) } },
                    onPickModel = { picking = true },
                    onAttach = { session, context, uris, image ->
                        dispatch { vm.importFiles(session, context, uris, image) }
                    },
                    onRemoveAttachment = { dispatch { vm.removeAttachment(it) } },
                    onSteerAttach = { session, context, uris, image ->
                        dispatch { vm.importSteerFiles(session, context, uris, image) }
                    },
                    onRemoveSteerAttachment = { dispatch { vm.removeSteerAttachment(it) } },
                    onConfigureDocument = { path, mode, range -> dispatch { vm.configureDocument(path, mode, range) } },
                    onConfirmedSend = { dispatch { vm.send(confirmed = true) } },
                    onEditMessage = { id, text, confirmed -> dispatch { vm.editMessage(id, text, confirmed) } },
                    onRegenerate = { id, confirmed -> dispatch { vm.regenerate(id, confirmed) } },
                    onSwitchBranch = { dispatch { vm.switchBranch(it) } },
                    onDeleteMessage = { dispatch { vm.deleteMessage(it) } },
                    onUpdateSystemPrompt = { dispatch { vm.updateSystemPrompt(it) } },
                    onCycleEffort = { dispatch { vm.cycleEffort() } },
                    onToggleChecklistItem = { artifactId, itemId -> dispatch { vm.toggleChecklistItem(artifactId, itemId) } },
                    onboarding = {
                        QuickSetupCard(
                            app = app,
                            epoch = epoch,
                            onOpenSettings = {
                                settingsInitialTab = SETTINGS_TAB_PROVIDERS
                                settings = SettingsPage.HOME
                            },
                        )
                    },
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
            db = app.db,
            modelName = state.model?.displayName,
            overrideNote = overrideNote,
            onClose = { prompts = false },
        )
    }

    if (history) {
        HistoryDrawer(
            activeConversationId = state.conversationId,
            conversations = state.conversations,
            onSearch = vm::searchHistory,
            onDismiss = { history = false },
            onOpen = { id, targetMessageId ->
                history = false
                dispatch { vm.open(id, targetMessageId) }
            },
            onNew = { name ->
                history = false
                dispatch { vm.newChat(name) }
            },
            onRename = { id, newName -> dispatch { vm.renameConversation(id, newName) } },
            onDelete = { dispatch { vm.deleteChat(it) } },
        )
    }

    if (picking) {
        ModelPicker(
            app = app,
            activeRouteModeId = state.routeModeId,
            activeProviderId = state.providerId,
            activeModelId = state.model?.id,
            onClose = { picking = false },
            onPick = { provider, model -> dispatch { vm.pickModel(provider, model) } },
            onPickRouteMode = { dispatch { vm.pickRouteMode(it) } },
            onManageModels = {
                picking = false
                settingsInitialTab = SETTINGS_TAB_PROVIDERS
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
                        dispatch { vm.renameConversation(state.conversationId, titleDraft) }
                        renamingTitle = false
                    },
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { renamingTitle = false }) { Text("取消") } },
        )
    }
}
