package app.chatme.ui

import android.content.ContentResolver
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.core.ExtensionManifest
import app.chatme.core.ExtensionPoint
import app.chatme.core.PluginApiV1
import app.chatme.plugins.PluginManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.CharacterCodingException

private data class PluginImport(val raw: String, val next: ExtensionManifest, val previous: ExtensionManifest?)

private suspend fun readPlugin(resolver: ContentResolver, uri: Uri): String = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "请选择本地文档中的 JSON 文件" }
    val bytes = ByteArray(PluginApiV1.MAX_BYTES + 1)
    var size = 0
    resolver.openInputStream(uri)?.use { input ->
        while (size < bytes.size) {
            val count = input.read(bytes, size, bytes.size - size)
            if (count < 0) break
            require(count > 0) { "读取插件文件失败" }
            size += count
        }
    } ?: error("无法打开插件文件")
    require(size in 1..PluginApiV1.MAX_BYTES) { "插件文件不能为空，最大为 64 KiB" }
    try {
        bytes.decodeToString(endIndex = size, throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        error("插件文件需要使用 UTF-8 编码")
    }
}

@Composable
internal fun PluginScreen(manager: PluginManager, skills: app.chatme.skills.SkillManager, onSkills: () -> Unit) {
    val library by skills.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by manager.state.collectAsState()
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var updateId by rememberSaveable { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<PluginImport?>(null) }
    var guide by remember { mutableStateOf(false) }
    var uninstall by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val enabled = state.ready && !busy
    val selected = state.plugins.firstOrNull { it.manifest.id == detailId }

    fun runAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.message?.take(500) ?: "请检查文件与存储空间后重试"
            } finally {
                busy = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = updateId
        updateId = null
        if (uri != null) runAction {
            val raw = readPlugin(context.contentResolver, uri)
            val next = withContext(Dispatchers.Default) { PluginApiV1.parse(raw) }
            require(target == null || target == next.id) { "更新文件的插件 ID 必须为 $target" }
            val old = manager.state.value.plugins.firstOrNull { it.manifest.id == next.id }
            require(target == null || old != null) { "原插件已卸载，请重新导入" }
            if (old != null) {
                require(!old.builtIn) { "内置插件不能通过文件更新" }
                PluginApiV1.requireUpdate(old.manifest, next)
            }
            preview = PluginImport(raw, next, old?.manifest)
        }
    }

    fun choose(target: String? = null) {
        updateId = target
        try {
            picker.launch(arrayOf("*/*"))
        } catch (_: Exception) {
            updateId = null
            problem = "无法启动系统文件选择器"
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("插件管理", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                Button(enabled = enabled, onClick = { choose() }) {
                    Icon(Icons.Default.Add, null)
                    Text("导入插件")
                }
            }
            PluginHint("从本地导入 JSON 模板。点击插件可查看作者、模板与数据使用范围。")
        }
        item {
            SkillCenterLink(library, state.safeMode, onSkills)
        }
        if (busy || (!state.ready && state.warning.isBlank())) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (state.warning.isNotBlank()) item { Text(state.warning, color = MaterialTheme.colorScheme.error) }
        if (!state.ready && state.warning.isNotBlank()) item {
            Button(enabled = !busy, onClick = { runAction { manager.start() } }) { Text("重试加载插件") }
        }
        item {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = if (state.safeMode) MaterialTheme.colorScheme.tertiaryContainer
                    else MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("安全模式", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (state.safeMode) "外部模板与 Skill 已暂停，退出后按开关状态恢复。" else "暂停外部模板与 Skill，保留各自的开关状态。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = state.safeMode, enabled = enabled,
                        onCheckedChange = { value -> runAction { manager.setSafeMode(value) } },
                        modifier = Modifier.semantics { contentDescription = "安全模式" },
                    )
                }
            }
        }
        item { Text("已安装 · ${state.plugins.size}", style = MaterialTheme.typography.titleMedium) }
        items(state.plugins, key = { it.manifest.id }) { plugin ->
            val m = plugin.manifest
            val origin = when {
                plugin.builtIn -> "内置"
                state.safeMode && plugin.enabled -> "外部 · 已暂停"
                else -> "外部"
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).clickable(enabled = enabled) { detailId = m.id }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(m.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        PluginHint("$origin · ${m.kind()} · v${m.version}")
                        Text(m.id, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "插件详情")
                }
                Switch(
                    checked = plugin.enabled, enabled = enabled,
                    onCheckedChange = { value -> runAction { manager.setEnabled(m.id, value) } },
                    modifier = Modifier.semantics { contentDescription = "启用 ${m.name} · ${m.id}" },
                )
            }
            HorizontalDivider()
        }
        item {
            Column {
                TextButton(
                    enabled = enabled && state.plugins.any { !it.builtIn && it.enabled },
                    onClick = { runAction { manager.disableExternal() } },
                ) { Text("禁用外部模板") }
                TextButton(
                    enabled = enabled && state.plugins.any { it.enabled },
                    onClick = { runAction { manager.disableAll() } },
                ) { Text("禁用全部模板") }
                TextButton(onClick = { guide = true }) { Text("插件开发说明") }
            }
        }
    }

    val incoming = preview
    val errorMessage = problem
    when {
        errorMessage != null -> PluginDialog("操作失败", { problem = null }) { Text(errorMessage) }
        guide -> PluginDialog("插件开发说明", { guide = false }) {
            Text("将下方示例保存为 UTF-8 编码的 .json 文件，大小不超过 64 KiB。修改 ID 和模板后，点击「导入插件」验证。")
            PluginCode(PLUGIN_EXAMPLE)
            TextButton(onClick = {
                copyToClipboard(context, "ChatMe Plugin API v1", PLUGIN_EXAMPLE)
                Toast.makeText(context, "已复制示例", Toast.LENGTH_SHORT).show()
            }) { Text("复制示例") }
            Text("消息操作使用 {{role}} 和 {{text}}。分支导出还可用 {{title}}、{{index}} 和 {{count}}。更新请保留 ID 并提高三段版本号。")
            PluginHint("完整规范见项目中的 docs/plugin-api-v1.md，示例文件在 examples/ 目录。")
        }
        incoming != null -> {
            val old = incoming.previous
            PluginDialog(
                title = if (old == null) "安装插件" else "更新插件",
                dismiss = { if (!busy) preview = null },
                buttons = {
                    Button(enabled = enabled, onClick = {
                        runAction {
                            val now = manager.state.value.plugins.firstOrNull { it.manifest.id == incoming.next.id }
                            require(now?.manifest == old) { "插件已发生变化，请重新导入" }
                            manager.install(incoming.raw, old?.id)
                            preview = null
                            detailId = null
                            Toast.makeText(context, if (old == null) "插件已安装" else "插件已更新", Toast.LENGTH_SHORT).show()
                        }
                    }) { Text(if (old == null) "安装并启用" else "确认更新") }
                },
            ) {
                if (old != null) {
                    Text("${old.name} · v${old.version} → v${incoming.next.version}")
                    PluginHint("更新后保留启用状态。原作者为 ${old.author}，原范围为${old.dataUse()}。")
                }
                if (state.safeMode) Text("安全模式生效中，外部插件暂不运行。")
                Text("请核对文件来源，作者信息由文件自行声明。", color = MaterialTheme.colorScheme.primary)
                ManifestDetails(incoming.next)
            }
        }
        selected != null && uninstall -> PluginDialog(
            "卸载插件", { if (!busy) uninstall = false },
            buttons = {
                TextButton(enabled = enabled, onClick = {
                    runAction {
                        manager.uninstall(selected.manifest.id)
                        uninstall = false
                        detailId = null
                    }
                }) { Text("确认卸载", color = MaterialTheme.colorScheme.error) }
            },
        ) { Text("将删除「${selected.manifest.name}」及其开关状态，聊天记录和草稿会保留。") }
        selected != null -> PluginDialog(
            if (selected.builtIn) "内置插件详情" else "外部插件详情",
            { if (!busy) detailId = null },
        ) {
            val m = selected.manifest
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("启用插件", Modifier.weight(1f))
                Switch(
                    checked = selected.enabled, enabled = enabled,
                    onCheckedChange = { value -> runAction { manager.setEnabled(m.id, value) } },
                    modifier = Modifier.semantics { contentDescription = "启用插件" },
                )
            }
            if (!selected.builtIn) {
                if (state.safeMode) PluginHint("安全模式生效中，退出后按开关状态恢复。")
                Row {
                    TextButton(enabled = enabled, onClick = { choose(m.id) }) { Text("更新插件") }
                    TextButton(enabled = enabled, onClick = { uninstall = true }) {
                        Text("卸载插件", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            ManifestDetails(m)
        }
    }
}

private fun ExtensionManifest.kind() = if (point == ExtensionPoint.MESSAGE) "消息操作" else "分支导出 (.$extension)"

private fun ExtensionManifest.dataUse() = when (point) {
    ExtensionPoint.MESSAGE -> "选中消息的角色和正文"
    ExtensionPoint.EXPORT -> "当前分支的标题、可见消息的角色和正文"
}

@Composable
private fun ManifestDetails(m: ExtensionManifest) {
    Text(m.name, style = MaterialTheme.typography.titleMedium)
    PluginHint("${m.id}\nv${m.version} · API v${m.apiVersion}\n作者  ${m.author}")
    Text(m.description)
    HorizontalDivider()
    Text("数据使用范围", style = MaterialTheme.typography.titleSmall)
    Text(m.dataUse())
    PluginHint("${m.kind()} · ${m.point.id} / ${m.scope}")
    Text("文本模板", style = MaterialTheme.typography.titleSmall)
    if (m.header.isNotEmpty()) {
        PluginHint("页眉")
        PluginCode(m.header)
        PluginHint("正文")
    }
    PluginCode(m.template)
    if (m.point == ExtensionPoint.EXPORT) {
        PluginHint("分隔符")
        PluginCode(m.separator.replace("\\", "\\\\").replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t").ifEmpty { "（空）" })
    }
    if (m.footer.isNotEmpty()) {
        PluginHint("页脚")
        PluginCode(m.footer)
    }
}

@Composable
private fun PluginDialog(
    title: String,
    dismiss: () -> Unit,
    buttons: (@Composable () -> Unit)? = null,
    body: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                body()
            }
        },
        confirmButton = {
            if (buttons != null) buttons() else TextButton(onClick = dismiss) { Text("关闭") }
        },
        dismissButton = {
            if (buttons != null) TextButton(onClick = dismiss) { Text("取消") }
        },
    )
}

@Composable
private fun PluginHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PluginCode(text: String) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    }
}

private const val PLUGIN_EXAMPLE = """{
  "id": "org.example.note",
  "name": "摘录",
  "version": "1.0.0",
  "author": "Example",
  "description": "摘录一条消息",
  "apiVersion": 1,
  "point": "message.actions",
  "scope": "selectedMessage",
  "template": "摘录（{{role}}）\n{{text}}"
}"""
