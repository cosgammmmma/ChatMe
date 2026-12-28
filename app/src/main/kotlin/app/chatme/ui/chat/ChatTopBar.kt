package app.chatme.ui.chat

import app.chatme.ui.theme.BlueprintSwitch
import app.chatme.ui.theme.RhineRule
import app.chatme.ui.theme.TravelsRule
import app.chatme.runtime.*

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun ChatTopBar(
    state: ChatState,
    welcome: Boolean,
    compact: Boolean,
    imeOpen: Boolean,
    travels: Boolean,
    rhine: Boolean,
    blueprint: Boolean,
    onToggleBlueprint: () -> Unit,
    canMutateHistory: Boolean,
    formatting: Boolean,
    pendingExportBusy: Boolean,
    onEditPrompt: () -> Unit,
    onExport: () -> Unit,
) {
    if (travels) TravelsRule() else if (rhine) RhineRule()
    val colors = MaterialTheme.colorScheme
    val model = state.model
    val routeCase = state.routeCase
    var moreMenuOpen by remember { mutableStateOf(false) }
    val showCompactTopRow = !compact && (state.routeModeId != null || state.systemPrompt.isNotBlank() ||
        (state.conversationId != null && state.messages.isNotEmpty()) || (travels && welcome))
    if (showCompactTopRow) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.routeModeId != null) {
                    val targetSummary = if (routeCase != null && model != null) {
                        "${routeCase.caseName} → ${model.displayName}"
                    } else {
                        "路由模式 · 未就绪"
                    }
                    Text(
                        targetSummary,
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (state.systemPrompt.isNotBlank()) {
                    Text(
                        "已设专属提示词",
                        color = colors.primary,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            if (travels && welcome) {
                BlueprintSwitch(blueprint, onClick = onToggleBlueprint)
            }
            Box {
                IconButton(
                    onClick = { moreMenuOpen = true },
                    enabled = !state.loading,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Icons.Default.MoreHoriz, contentDescription = "更多对话选项", modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = moreMenuOpen, onDismissRequest = { moreMenuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(if (state.systemPrompt.isNotBlank()) "本对话提示词*" else "本对话提示词") },
                        onClick = {
                            moreMenuOpen = false
                            onEditPrompt()
                        },
                    )
                    if (state.conversationId != null && state.messages.isNotEmpty()) {
                        DropdownMenuItem(
                            text = { Text("导出当前对话") },
                            enabled = canMutateHistory && !formatting && !pendingExportBusy,
                            onClick = {
                                moreMenuOpen = false
                                onExport()
                            },
                        )
                    }
                }
            }
        }
    }
    if (state.notice.isNotBlank()) {
        Text(
            state.notice,
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            maxLines = if (imeOpen) 1 else Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis,
            color = colors.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (state.importing) {
        Text("正在读取附件…", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
    }
}
