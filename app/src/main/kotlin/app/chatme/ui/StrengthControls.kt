package app.chatme.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.data.ModelEntity
import app.chatme.data.activeTier

@Composable
internal fun SystemRouteButton(model: ModelEntity, tierId: String?, enabled: Boolean, modifier: Modifier, onChoose: (String) -> Unit) {
    var open by remember(model.id) { mutableStateOf(false) }
    val active = model.activeTier(tierId)
    val colors = MaterialTheme.colorScheme
    Box(modifier) {
        TextButton(onClick = { open = true }, enabled = enabled, contentPadding = PaddingValues(horizontal = 6.dp)) {
            Column {
                Text("系统强度", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(active?.name ?: "重新选择", Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Outlined.ExpandMore, null, Modifier.size(16.dp))
                }
            }
        }
        DropdownMenu(open && enabled, { open = false }, Modifier.widthIn(min = 196.dp, max = 300.dp).heightIn(max = 320.dp)) {
            model.tiers.forEach { tier ->
                DropdownMenuItem(text = {
                    Column {
                        Text(tier.name, style = MaterialTheme.typography.titleSmall)
                        Text(tier.remoteId, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }, trailingIcon = { if (tier.id == active?.id) Icon(Icons.Outlined.Check, "已选", tint = colors.primary) },
                    onClick = { open = false; onChoose(tier.id) })
            }
        }
    }
}

private fun effortLabel(effort: String) = when (effort) {
    "default" -> "默认强度"
    "none" -> "关闭思考"
    "minimal" -> "极低"
    "low" -> "低"
    "medium" -> "中"
    "high" -> "高"
    "xhigh" -> "极高"
    "max" -> "最高"
    else -> effort
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReasoningEffortButton(state: ChatState, modifier: Modifier, onChoose: (String) -> Unit) {
    val target = state.targetModel
    var open by remember(state.sessionKey, state.model?.id, target?.id) { mutableStateOf(false) }
    val choices = state.availableEfforts
    val colors = MaterialTheme.colorScheme
    val enabled = target != null && !state.loading
    val current = when {
        target == null -> "模型不可用"
        state.displayedEffort in choices -> effortLabel(state.displayedEffort)
        else -> "重新选择"
    }
    TextButton(onClick = { open = true }, modifier = modifier, enabled = enabled,
        contentPadding = PaddingValues(horizontal = 6.dp), colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant)) {
        Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("思考强度", style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.width(6.dp))
        Surface(Modifier.weight(1f, fill = false), shape = MaterialTheme.shapes.small, color = colors.secondaryContainer.chatFill()) {
            Text(current, Modifier.padding(horizontal = 7.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium,
                color = colors.onSecondaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Outlined.ExpandMore, null, Modifier.size(16.dp))
    }
    if (open && enabled) {
        ModalBottomSheet(onDismissRequest = { open = false }, containerColor = colors.surface,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            DialogSystemBars()
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
                Text("思考强度", style = MaterialTheme.typography.titleLarge)
                Text(listOf(state.providerName, target.remoteId, visionLabel(target.vision)).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                    Modifier.padding(top = 4.dp, bottom = 16.dp), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                LazyVerticalGrid(GridCells.Adaptive(136.dp), Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(choices, key = { it }, span = { GridItemSpan(if (it == "default") maxLineSpan else 1) }) { effort ->
                        val selected = state.displayedEffort == effort
                        Surface(shape = MaterialTheme.shapes.medium,
                            color = if (selected) colors.primaryContainer else colors.surfaceContainerLow,
                            border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant)) {
                            Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) {
                                open = false
                                onChoose(effort)
                            }.heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(effortLabel(effort), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                RadioButton(selected, onClick = null)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun visionLabel(vision: String) = when (vision) {
    "YES" -> "可看图"
    "NO" -> "仅文字"
    else -> "看图未确认"
}
