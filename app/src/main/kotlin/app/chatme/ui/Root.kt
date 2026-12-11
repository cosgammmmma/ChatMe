package app.chatme.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.viewmodel.compose.viewModel
import app.chatme.ChatMeApp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Root(app: ChatMeApp) {
    val vm: ChatViewModel = viewModel(factory = ChatViewModel.factory(app))
    val state by vm.state.collectAsState()
    var history by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var renamingTitle by remember { mutableStateOf(false) }
    var titleDraft by remember { mutableStateOf("") }
    BackHandler(enabled = picking || settings) {
        if (picking) picking = false else settings = false
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val drawerWidth = minOf(maxWidth, 360.dp)
        val drawerOffset by animateDpAsState(if (settings) 0.dp else drawerWidth, label = "settings")
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clickable(enabled = !state.loading) {
                                    titleDraft = state.conversationTitle
                                    renamingTitle = true
                                }
                                .padding(vertical = 4.dp),
                        ) {
                            Text(
                                state.conversationTitle.ifBlank { "ChatMe" },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = "编辑对话标题",
                                modifier = Modifier.padding(start = 6.dp).size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { history = true }) { Icon(Icons.Default.Menu, "历史") }
                    },
                    actions = {
                        TextButton(
                            onClick = { vm.cycleEffort() },
                            enabled = !state.loading && (state.routeModeId != null || state.model != null),
                        ) {
                            Text(state.activeGearLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { settings = true }) { Icon(Icons.Default.Add, "添加服务") }
                        FilledTonalIconButton(onClick = { vm.newChat() }, enabled = !state.loading) {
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
                vm::updateSystemPrompt,
                vm::buildConversationExport,
            )
        }
        if (settings || drawerOffset < drawerWidth) {
            if (settings) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .zIndex(1f)
                        .background(Color.Black.copy(alpha = 0.32f))
                        .clickable { settings = false },
                )
            }
            Surface(
                Modifier
                    .align(Alignment.CenterEnd)
                    .zIndex(2f)
                    .offset(x = drawerOffset)
                    .width(drawerWidth)
                    .fillMaxHeight(),
                shadowElevation = 8.dp,
            ) {
                SettingsScreen(app) { settings = false }
            }
        }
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
        Box(Modifier.fillMaxSize().zIndex(3f)) {
            ModelPicker(
                app = app,
                activeRouteModeId = state.routeModeId,
                activeModelId = state.model?.id,
                onClose = { picking = false },
                onPick = vm::pickModel,
                onPickRouteMode = vm::pickRouteMode,
            )
        }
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
