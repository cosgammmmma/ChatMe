package app.chatme.ui.chat

import app.chatme.ui.theme.RhineGreeting
import app.chatme.ui.theme.RhineWatermark
import app.chatme.ui.theme.TerminalWelcome
import app.chatme.ui.theme.TravelsWelcome
import app.chatme.runtime.*

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.data.MessageEntity
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun ChatMessageList(
    state: ChatState,
    welcome: Boolean,
    blueprint: Boolean,
    travels: Boolean,
    rhine: Boolean,
    terminal: Boolean,
    canMutateHistory: Boolean,
    onboarding: (@Composable () -> Unit)?,
    onPreview: (PendingFile) -> Unit,
    onRequestEdit: (MessageEntity) -> Unit,
    onRequestRegenerate: (MessageEntity) -> Unit,
    onRequestDelete: (MessageEntity) -> Unit,
    onSwitchBranch: (String) -> Unit,
    modifier: Modifier = Modifier,
    onToggleChecklistItem: (String, String) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val attachmentsByMessage = remember(state.attachments) { state.attachments.groupBy { it.messageId } }
    val messageIds = remember(state.messages) { state.messages.mapTo(hashSetOf()) { it.id } }
    val artifactsByReply = remember(state.artifacts, messageIds) {
        state.artifacts
            .filter { it.sourceReplyId != null && it.sourceReplyId in messageIds }
            .groupBy { it.sourceReplyId!! }
    }
    val unanchoredArtifacts = remember(state.artifacts, messageIds) {
        state.artifacts.filter { it.sourceReplyId == null || it.sourceReplyId !in messageIds }
    }
    val listState = rememberLazyListState()
    var followBottom by remember(state.sessionKey) { mutableStateOf(true) }
    val isAtBottom by remember(listState) { derivedStateOf { !listState.canScrollForward } }
    val dragging by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragging, isAtBottom) {
        if (dragging) followBottom = false else if (isAtBottom) followBottom = true
    }
    LaunchedEffect(state.sending) {
        if (state.sending) followBottom = true
    }
    val anchorPixels = with(LocalDensity.current) { 1.dp.roundToPx() }
    LaunchedEffect(state.sessionKey, state.messages.lastOrNull()?.id, unanchoredArtifacts.size, followBottom) {
        if (!followBottom || state.messages.isEmpty()) return@LaunchedEffect
        val last = state.messages.lastIndex
        listState.scrollToItem(state.messages.size + unanchoredArtifacts.size)
        // Only follow layout changes. Scrolling itself changes offsets, not these dimensions.
        snapshotFlow {
            val info = listState.layoutInfo
            info.visibleItemsInfo.lastOrNull { it.index == last }?.size to info.viewportEndOffset
        }.collectLatest {
            val info = listState.layoutInfo
            val item = info.visibleItemsInfo.lastOrNull { it.index == last } ?: return@collectLatest
            val end = item.offset + item.size + info.mainAxisItemSpacing + info.afterContentPadding
            val distance = end + anchorPixels - info.viewportEndOffset
            if (distance > 0) listState.animateScrollBy(distance.toFloat(), tween(110))
        }
    }

    Box(modifier) {
        // The artwork is a sibling of the live list. Keep it mounted for
        // the exit transition without delaying the first message or scrolling.
        val showOnboarding = welcome && !state.recovering && onboarding != null && state.providers.isEmpty()
        if (travels || rhine) {
            if (rhine) RhineWatermark(Modifier.matchParentSize(), animate = welcome && !showOnboarding)
            AnimatedVisibility(
                visible = welcome && !showOnboarding,
                enter = fadeIn(tween(320)),
                exit = fadeOut(tween(520)),
                modifier = Modifier.matchParentSize(),
            ) {
                if (travels) TravelsWelcome(blueprint) else RhineGreeting()
            }
        }
        if (showOnboarding) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                onboarding?.invoke()
            }
        } else if (terminal && welcome) {
            TerminalWelcome(
                hasProviders = state.providers.isNotEmpty(),
                hasModel = state.model != null || state.routeModeId != null,
                modifier = Modifier.align(Alignment.Center),
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(state.messages, key = { it.id }) { message ->
                    val branch = state.branches[message.id]
                    val activeLoopStatus = if (
                        state.sending &&
                        state.activeRunSession == state.sessionKey &&
                        message.role == "assistant" &&
                        message.status == "streaming"
                    ) state.loopStatus else null
                    if (activeLoopStatus != null) {
                        LiveLoopStatusBar(
                            status = activeLoopStatus,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                    StepTraceCard(
                        message = message,
                        onToggleExpand = { followBottom = false },
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                    MessageBubble(
                        message = message,
                        loopStatus = activeLoopStatus,
                        onExpandReasoning = { followBottom = false },
                        attachments = attachmentsByMessage[message.id].orEmpty(),
                        onPreview = { file ->
                            onPreview(PendingFile(file.name, file.mime, file.localPath))
                        },
                        onCopyCode = { code ->
                            copyToClipboard(context, "code", code)
                            Toast.makeText(context, "已复制代码", Toast.LENGTH_SHORT).show()
                        },
                        branchControls = {
                            if (branch != null) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = { branch.prevId?.let(onSwitchBranch) },
                                        enabled = branch.canPrev && canMutateHistory,
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(Icons.Default.ChevronLeft, "上一分支", Modifier.size(18.dp))
                                    }
                                    Text(
                                        text = "${branch.currentIndex + 1}/${branch.count}",
                                        fontSize = 12.sp,
                                        color = colors.onSurfaceVariant,
                                    )
                                    IconButton(
                                        onClick = { branch.nextId?.let(onSwitchBranch) },
                                        enabled = branch.canNext && canMutateHistory,
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(Icons.Default.ChevronRight, "下一分支", Modifier.size(18.dp))
                                    }
                                }
                            }
                        },
                        actions = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (message.text.isNotEmpty()) {
                                    IconButton(
                                        onClick = {
                                            copyToClipboard(context, if (message.role == "user") "message" else "reply", message.text)
                                            Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                                        },
                                    ) {
                                        Icon(Icons.Default.ContentCopy, "复制", Modifier.size(18.dp))
                                    }
                                }
                                if (message.role == "user") {
                                    IconButton(
                                        enabled = canMutateHistory,
                                        onClick = { onRequestEdit(message) },
                                    ) {
                                        Icon(Icons.Default.Edit, "编辑", Modifier.size(18.dp))
                                    }
                                } else {
                                    val retryLabel = if (message.status == "failed" || message.status == "interrupted") "重试" else "重新生成"
                                    IconButton(
                                        enabled = canMutateHistory,
                                        onClick = { onRequestRegenerate(message) },
                                    ) {
                                        Icon(Icons.Default.Refresh, retryLabel, Modifier.size(18.dp))
                                    }
                                }
                                IconButton(
                                    enabled = canMutateHistory,
                                    onClick = { onRequestDelete(message) },
                                ) {
                                    Icon(Icons.Default.DeleteOutline, "删除", Modifier.size(18.dp))
                                }
                            }
                        },
                    )
                    artifactsByReply[message.id]?.forEach { artifact ->
                        ResultCard(
                            artifact = artifact,
                            onToggleChecklistItem = onToggleChecklistItem,
                            onCopyMarkdown = { md ->
                                copyToClipboard(context, "checklist", md)
                                Toast.makeText(context, "已复制清单", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
                items(unanchoredArtifacts, key = { "artifact:${it.artifactId}" }) { artifact ->
                    ResultCard(
                        artifact = artifact,
                        onToggleChecklistItem = onToggleChecklistItem,
                        onCopyMarkdown = { md ->
                            copyToClipboard(context, "checklist", md)
                            Toast.makeText(context, "已复制清单", Toast.LENGTH_SHORT).show()
                        },
                    )
                }
                if (state.messages.isNotEmpty()) {
                    item(key = "__bottom_anchor__") {
                        Spacer(Modifier.height(1.dp))
                    }
                }
            }
        }
        if (state.messages.isNotEmpty() && !followBottom && !isAtBottom) {
            SmallFloatingActionButton(
                onClick = { followBottom = true },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
            ) {
                Icon(Icons.Default.KeyboardArrowDown, "回到底部")
            }
        }
    }
}

internal fun copyToClipboard(context: Context, label: String, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    manager.setPrimaryClip(ClipData.newPlainText(label, text))
}
