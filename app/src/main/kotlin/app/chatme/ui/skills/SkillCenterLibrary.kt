package app.chatme.ui.skills

import app.chatme.runtime.*

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.core.Skill
import app.chatme.skills.SkillEntry
import app.chatme.skills.SkillState

@Composable
internal fun SkillLibrary(
    state: SkillState, enabled: Boolean, search: String, filter: Int, list: LazyListState, safeMode: Boolean,
    onSearch: (String) -> Unit, onFilter: (Int) -> Unit, onActive: (Boolean) -> Unit,
    onToggle: (SkillEntry, Boolean) -> Unit, onDetail: (Skill) -> Unit,
    onCreate: () -> Unit, onImport: () -> Unit, onSample: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val entries = state.allEntries
    val results = remember(entries, search, filter) {
        entries.filter {
            (filter == 0 || it.enabled == (filter == 1)) && it.matchesSearch(search)
        }
    }
    LazyColumn(
        state = list,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.conflicts.isNotEmpty()) item {
            Text("与内置技能重名，已暂停挂载，请编辑自定义技能改名：${state.conflicts.joinToString()}", color = colors.error)
        }
        item {
            Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("聊天中使用技能", style = MaterialTheme.typography.titleMedium)
                        SkillNote(when {
                            safeMode -> "安全模式下暂停使用技能，仍可管理文件。"
                            state.active -> "启用后可在聊天中选择。只有选中的技能才会随消息发给模型。"
                            else -> "已暂停所有技能，仍可管理文件。"
                        })
                    }
                    Switch(
                        state.active, onActive, enabled = enabled,
                        modifier = Modifier.semantics { contentDescription = "技能中心总开关" },
                    )
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onImport, enabled = enabled, modifier = Modifier.weight(1f), contentPadding = PaddingValues(10.dp)) {
                    Icon(Icons.Outlined.FileOpen, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("导入技能")
                }
                OutlinedButton(onClick = onCreate, enabled = enabled, modifier = Modifier.weight(1f), contentPadding = PaddingValues(10.dp)) {
                    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("新建技能")
                }
            }
        }
        if (entries.isNotEmpty() || search.isNotEmpty() || filter != 0) {
            item {
                OutlinedTextField(
                    value = search, onValueChange = { onSearch(it.take(128)) }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("搜索名称或描述") }, singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    trailingIcon = if (search.isEmpty()) null else ({
                        IconButton(onClick = { onSearch("") }) { Icon(Icons.Outlined.Close, "清除搜索") }
                    }),
                )
                val count = entries.count { it.enabled }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("全部 ${entries.size}", "已启用 $count", "已关闭 ${entries.size - count}").forEachIndexed { index, label ->
                        FilterChip(filter == index, onClick = { onFilter(index) }, label = { Text(label) })
                    }
                }
            }
            if (results.isEmpty()) item { SkillNote("没有符合条件的技能。") }
            items(results, key = { it.skill.name }) { entry ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        Modifier.weight(1f).clickable(enabled = enabled, onClickLabel = "查看技能") { onDetail(entry.skill) }
                            .padding(end = 12.dp, top = 6.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(entry.skill.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            entry.skill.description, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        if ((!state.active || safeMode) && entry.enabled) SkillNote("已暂停")
                        else if (entry.source == app.chatme.core.CapabilitySource.FIRST_PARTY) {
                            SkillNote(if (entry.enabled) "内置 · 按需自动挂载" else "内置 · 已关闭")
                        }
                    }
                    SkillSwitch(entry, enabled) { onToggle(entry, it) }
                }
                HorizontalDivider(color = colors.outlineVariant)
            }
        } else if (state.ready) item {
            Text("添加第一份技能", style = MaterialTheme.typography.titleMedium)
            SkillNote("导入单个 UTF-8 编码的 SKILL.md 文件，最大 64 KiB。也可以从下方示例开始。")
        }
        item {
            Text("可选示例库", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium)
            SkillNote("以下为可选设计风格示例，不会默认自动挂载；点击可预览并按需导入。")
            SampleRow(Icons.AutoMirrored.Outlined.Send, "众生行迹", "航空信件、纸张与星轨的编辑排版", enabled) {
                onSample("travels-design")
            }
            HorizontalDivider(color = colors.outlineVariant)
            SampleRow(Icons.Outlined.Science, "莱茵生命", "工业刻度、精密网格与科研终端", enabled) {
                onSample("rhine-design")
            }
        }
    }
}

@Composable
private fun SampleRow(icon: ImageVector, name: String, summary: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClickLabel = "预览示例", onClick = onClick).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer) {
            Icon(icon, null, Modifier.padding(10.dp).size(22.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            SkillNote(summary)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
    }
}

@Composable
private fun SkillSwitch(entry: SkillEntry, enabled: Boolean, onToggle: (Boolean) -> Unit) {
    Switch(
        checked = entry.enabled, onCheckedChange = onToggle, enabled = enabled,
        modifier = Modifier.semantics { contentDescription = "启用 ${entry.skill.name}" },
    )
}

@Composable
internal fun SkillNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SkillDetails(
    entry: SkillEntry, active: Boolean, enabled: Boolean, safeMode: Boolean,
    onToggle: (Boolean) -> Unit, onEdit: (Boolean) -> Unit, onDelete: () -> Unit, onExport: () -> Unit,
    onTest: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(entry.skill.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            SkillSwitch(entry, enabled, onToggle)
        }
        val isBuiltIn = entry.source == app.chatme.core.CapabilitySource.FIRST_PARTY
        SkillNote(when {
            safeMode -> "安全模式下已暂停使用技能。"
            !active -> "技能中心已暂停。打开总开关后可选用已启用的技能。"
            isBuiltIn && entry.enabled -> "内置技能已启用：按关键词/描述自动挂载，放入独立技能指令槽，不修改原提问。"
            isBuiltIn -> "内置技能已关闭。打开右侧开关后恢复自动挂载与手动选择。"
            entry.enabled -> "已启用。选用后放入独立技能指令槽，不修改原提问。"
            else -> "已关闭。打开右侧开关后可在聊天中选择。"
        })
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!isBuiltIn) Button(onClick = { onEdit(false) }, enabled = enabled) { Text("编辑") }
            OutlinedButton(onClick = { onEdit(true) }, enabled = enabled) { Text("复制") }
            OutlinedButton(onClick = onExport, enabled = enabled) { Text("导出") }
            if (!isBuiltIn) TextButton(onClick = onDelete, enabled = enabled) { Text("删除", color = MaterialTheme.colorScheme.error) }
        }
        if (entry.enabled && active && !safeMode) {
            OutlinedButton(onClick = onTest, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                Text("测试技能 · 不保存对话")
            }
        }
        SkillBody(entry.skill)
    }
}

@Composable
internal fun SkillImport(skill: Skill, old: SkillEntry?, enabled: Boolean, confirm: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(skill.name, style = MaterialTheme.typography.titleLarge)
            if (old != null) {
                Text(
                    if (old.skill.source == skill.source) "该技能已导入，文件内容相同。"
                    else "已有同名技能，替换后原内容无法恢复。请核对文件来源及正文。",
                    color = MaterialTheme.colorScheme.error,
                )
            }
            SkillNote("导入后默认关闭。选用后技能正文将发给模型，请确认文件可信。仅支持文本指令，不会运行脚本。")
            SkillBody(skill)
        }
        Button(
            onClick = confirm, enabled = enabled && old?.skill?.source != skill.source,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        ) { Text(if (old == null) "确认导入" else "替换已有技能") }
    }
}

@Composable
internal fun SkillBody(skill: Skill) {
    Text(skill.description, style = MaterialTheme.typography.bodyMedium)
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    var showSource by remember(skill) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (showSource) "SKILL.md" else "技能正文", Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
        )
        TextButton(onClick = { showSource = !showSource }) {
            Text(if (showSource) "只看正文" else "查看原文")
        }
    }
    val estimate = remember(skill) { estimateSkillTokens(skill.body) }
    SkillNote("约 $estimate Token · 实际用量因模型而异")
    SelectionContainer {
        Text(if (showSource) skill.source else skill.body, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
    }
}
