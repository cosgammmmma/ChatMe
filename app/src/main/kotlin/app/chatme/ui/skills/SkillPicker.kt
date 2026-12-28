package app.chatme.ui.skills

import app.chatme.runtime.*

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.skills.SkillEntry
import app.chatme.skills.SkillState

@Composable
internal fun SkillCenterLink(library: SkillState, safe: Boolean, onOpen: () -> Unit) {
    val caption = when {
        library.error != null -> "读取失败，点此重试"
        !library.ready -> "正在加载…"
        safe -> "安全模式下暂停使用"
        !library.active -> "已关闭 · 仍可管理技能"
        library.allEntries.isEmpty() -> "导入 SKILL.md 或编写自己的技能"
        else -> "已启用 ${library.allEntries.count { it.enabled }} / ${library.allEntries.size} · 内置按需自动挂载"
    }
    Surface(onClick = onOpen, color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer, shape = MaterialTheme.shapes.large) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.AutoAwesome, null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Skill 技能中心", style = MaterialTheme.typography.titleMedium)
                Text(caption, style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
        }
    }
}

@Composable
internal fun SelectedSkillsBar(
    state: ChatState, choose: (Any, List<SkillEntry>, Boolean) -> Unit,
) {
    val current = state.skillSelection ?: return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (current.keep) "本对话" else "仅一次", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary)
        current.entries.forEach { item ->
            InputChip(selected = true, enabled = !state.sending && !state.loading,
                onClick = { choose(state.sessionInstance, current.entries - item, current.keep) },
                label = { Text(item.skill.name, Modifier.widthIn(max = 200.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = { Icon(Icons.Outlined.Close, "移除 ${item.skill.name}", Modifier.size(16.dp)) })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SkillPickerButton(
    state: ChatState, library: SkillState, choose: (Any, List<SkillEntry>, Boolean) -> Unit,
    onManage: () -> Unit, inline: Boolean,
) {
    val current = state.skillSelection
    val owner = state.sessionInstance
    var open by remember(owner) { mutableStateOf(false) }
    val canChange = !state.sending && !state.loading && !state.recovering
    val narrow = inline || LocalConfiguration.current.screenWidthDp < 360
    if (narrow) {
        IconButton(enabled = canChange, onClick = { open = true }) {
            Icon(Icons.Outlined.AutoAwesome, "选择 Skill",
                tint = if (current != null) MaterialTheme.colorScheme.primary else LocalContentColor.current)
        }
    } else {
        TextButton(enabled = canChange, onClick = { open = true },
            contentPadding = PaddingValues(horizontal = 4.dp)) {
            Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(17.dp))
            Spacer(Modifier.width(4.dp))
            Text("Skill", style = MaterialTheme.typography.labelLarge)
        }
    }
    if (open) {
        ModalBottomSheet(onDismissRequest = { open = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            SkillChooser(library, current, canChange, manage = { open = false; onManage() }) { selection, keep ->
                choose(owner, selection, keep)
                open = false
            }
        }
    }
}

@Composable
private fun SkillChooser(
    library: SkillState, current: SkillSelection?, canChange: Boolean,
    manage: () -> Unit, apply: (List<SkillEntry>, Boolean) -> Unit,
) {
    val options = remember(library) { library.usableEntries.filter { it.enabled } }
    var chosen by remember(library, current) { mutableStateOf(current?.entries.orEmpty().filter { it in options }) }
    var keep by remember(current) { mutableStateOf(current?.keep == true) }
    var preview by remember(library) { mutableStateOf<SkillEntry?>(null) }
    var query by remember { mutableStateOf("") }
    val filtered = remember(options, query) { options.filter { it.matchesSearch(query) } }
    val selection = remember(chosen, keep) { SkillSelection(chosen, keep) }
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("选择技能", Modifier.weight(1f), style = typography.titleLarge)
            TextButton(onClick = manage) { Text("技能中心") }
        }
        if (options.isEmpty()) {
            Text("还没有启用的技能。可以从示例开始，也可以导入 SKILL.md 或自己编写。",
                Modifier.padding(vertical = 16.dp), style = typography.bodyMedium, color = colors.onSurfaceVariant)
            Button(onClick = manage, modifier = Modifier.fillMaxWidth()) { Text("前往技能中心") }
            return@Column
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            item {
                Text("选中的技能将放入独立指令槽随请求发给模型，不修改原提问内容。",
                    style = typography.bodySmall, color = colors.onSurfaceVariant)
                if (options.size > 5) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(top = 10.dp),
                    singleLine = true, placeholder = { Text("搜索名称或描述") })
            }
            if (filtered.isEmpty()) item { Text("没有找到匹配的技能", Modifier.padding(vertical = 16.dp)) }
            items(filtered, key = { it.skill.name }) { entry ->
                val selected = entry in chosen
                Row(Modifier.fillMaxWidth().toggleable(value = selected, role = Role.Checkbox, onValueChange = {
                    chosen = if (selected) chosen - entry else chosen + entry
                }).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(selected, onCheckedChange = null)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(entry.skill.name, style = typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(entry.skill.description, style = typography.bodySmall, maxLines = 2,
                            overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
                    }
                    IconButton(onClick = { preview = entry }) {
                        Icon(Icons.Outlined.Visibility, "预览 ${entry.skill.name}", Modifier.size(20.dp))
                    }
                }
                HorizontalDivider(color = colors.outlineVariant)
            }
            item {
                Row(Modifier.fillMaxWidth().toggleable(keep, role = Role.Switch, onValueChange = { keep = it })
                    .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("在本对话持续使用", style = typography.titleSmall)
                        Text(if (keep) "切换或重开对话后清除" else "仅用于下一次请求",
                            style = typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    Switch(checked = keep, onCheckedChange = null)
                }
            }
        }
        val valid = chosen.isEmpty() || selection.withinLimit
        Text(if (valid) "已选 ${chosen.size} / ${SkillSelection.MAX_COUNT} · 正文约 ${selection.estimatedTokens} Token"
            else SkillSelection.LIMIT_MESSAGE,
            Modifier.padding(vertical = 8.dp), style = typography.labelMedium,
            color = if (valid) colors.onSurfaceVariant else colors.error)
        Button(onClick = { apply(chosen, keep) }, enabled = canChange && valid, modifier = Modifier.fillMaxWidth()) {
            Text(if (chosen.isEmpty() && current != null) "清除选择" else "确定")
        }
    }
    preview?.let { entry ->
        AlertDialog(onDismissRequest = { preview = null },
            title = { Text(entry.skill.name) },
            text = { Text(entry.skill.body, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { preview = null }) { Text("返回选择") } })
    }
}
