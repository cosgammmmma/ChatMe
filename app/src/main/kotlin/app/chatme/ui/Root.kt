package app.chatme.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.viewmodel.compose.viewModel
import app.chatme.ChatMeApp
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Root(app: ChatMeApp) {
    val vm: ChatViewModel = viewModel(factory = ChatViewModel.factory(app))
    val state by vm.state.collectAsState()
    var history by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val drawerOffset by animateDpAsState(if (settings) 0.dp else 360.dp, label = "settings")
    Box(Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(state.conversationTitle.ifBlank { "ChatMe" }) },
                    navigationIcon = {
                        IconButton(onClick = { history = true }) { Icon(Icons.Default.Menu, "历史") }
                    },
                    actions = {
                        TextButton(onClick = { vm.cycleEffort() }) { Text(state.effort) }
                        IconButton(onClick = { settings = true }) { Icon(Icons.Default.Add, "添加服务") }
                    },
                )
            },
        ) { padding ->
            ChatScreen(state, Modifier.padding(padding), vm::send, vm::stop, { picking = true }, vm::attach)
        }
        if (settings || drawerOffset < 360.dp) {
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
                    .width(360.dp)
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
            onDismiss = { history = false },
            onOpen = { id ->
                history = false
                scope.launch { vm.open(id) }
            },
            onNew = {
                history = false
                vm.newChat()
            },
            onDelete = vm::deleteChat,
        )
    }
    if (picking) {
        ModelPicker(app, onClose = { picking = false }) { providerId, modelId ->
            val provider = state.providers.firstOrNull { it.id == providerId } ?: return@ModelPicker
            scope.launch {
                val model = app.db.models().get(modelId) ?: return@launch
                vm.pickModel(provider, model)
            }
        }
    }
}
