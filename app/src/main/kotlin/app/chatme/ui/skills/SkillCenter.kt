package app.chatme.ui.skills

import app.chatme.ui.theme.LocalRhine
import app.chatme.ui.theme.LocalTravels
import app.chatme.ui.theme.RhineRule
import app.chatme.ui.theme.TravelsRule
import app.chatme.runtime.*

import android.content.ContentResolver
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.core.Skill
import app.chatme.core.SkillFormat
import app.chatme.skills.SkillEntry
import app.chatme.skills.SkillManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream

private fun InputStream.readSkill(): Skill {
    // Providers may omit, or incorrectly report, the length of a document.
    val bytes = ByteArray(SkillFormat.MAX_BYTES + 1)
    var size = 0
    while (size < bytes.size) {
        val n = read(bytes, size, bytes.size - size)
        if (n < 0) break
        require(n > 0) { "无法读取技能文件" }
        size += n
    }
    require(size in 1..SkillFormat.MAX_BYTES) { "文件为空或超过 64 KiB" }
    return SkillFormat.decode(bytes.copyOf(size))
}

private fun Uri.checkDocument() {
    require(scheme == ContentResolver.SCHEME_CONTENT) { "请使用系统文件选择器选择文档" }
}

private enum class CenterPage(val title: String) {
    LIBRARY("Skill 技能中心"), DETAIL("技能详情"), IMPORT("预览导入"),
    NEW("新建技能"), EDIT("编辑文件"), COPY("复制技能")
}

@Composable
internal fun SkillCenterScreen(
    manager: SkillManager, models: HostModelService, epoch: Long, onBack: () -> Unit, safeMode: Boolean,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by manager.state.collectAsState()
    var page by rememberSaveable { mutableStateOf(CenterPage.LIBRARY) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    var incoming by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    // Only retain the original one-file snapshot for an ongoing edit or replacement.
    var original by rememberSaveable { mutableStateOf<String?>(null) }
    var wasEnabled by rememberSaveable { mutableStateOf(false) }
    val previous = remember(original, wasEnabled) {
        original?.let { SkillEntry(SkillFormat.parse(it), wasEnabled) }
    }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf<SkillEntry?>(null) }
    var deleting by remember { mutableStateOf<SkillEntry?>(null) }
    val available = state.ready && !busy
    val detail = state.allEntries.firstOrNull { it.skill.name == selected }

    fun launchAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.message?.take(400) ?: "请检查文件和存储空间后重试。"
            } finally {
                busy = false
            }
        }
    }

    fun leavePage() {
        if (busy) return
        when (page) {
            CenterPage.LIBRARY -> onBack()
            CenterPage.EDIT, CenterPage.COPY -> page = CenterPage.DETAIL
            else -> page = CenterPage.LIBRARY
        }
        incoming = null
        original = null
    }

    fun preview(skill: Skill) {
        val old = manager.state.value.entries.firstOrNull { it.skill.name == skill.name }
        incoming = skill.source
        original = old?.skill?.source
        wasEnabled = old?.enabled ?: false
        page = CenterPage.IMPORT
    }

    fun save(skill: Skill) = launchAction {
        manager.save(skill, if (page == CenterPage.COPY) null else previous)
        incoming = null
        original = null
        selected = skill.name
        search = ""
        filter = 0
        page = CenterPage.DETAIL
        Toast.makeText(context, "已保存，请按需启用技能", Toast.LENGTH_SHORT).show()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) launchAction {
            preview(withContext(Dispatchers.IO) {
                uri.checkDocument()
                context.contentResolver.openInputStream(uri)?.use { it.readSkill() } ?: error("无法打开文档")
            })
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val source = exporting
        exporting = null
        if (uri != null) launchAction {
            requireNotNull(source) { "导出内容已失效，请重新选择" }
            withContext(Dispatchers.IO) {
                uri.checkDocument()
                context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(source.toByteArray()) }
                    ?: error("无法写入文档")
            }
            Toast.makeText(context, "技能文件已导出", Toast.LENGTH_SHORT).show()
        }
    }

    BackHandler { leavePage() }
    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
            if (page == CenterPage.NEW || page == CenterPage.EDIT || page == CenterPage.COPY) {
                SkillEditor(
                    title = page.title, original = previous?.skill, copying = page == CenterPage.COPY,
                    enabled = available, busy = busy, onBack = ::leavePage, onSave = ::save,
                )
            } else {
                SkillTopBar(page.title, !busy, ::leavePage)
                if (busy || (!state.ready && state.error == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            state.error?.let { error ->
                Text(error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { launchAction { manager.start() } }, enabled = !busy) { Text("重试加载技能") }
            }
            when (page) {
                CenterPage.LIBRARY -> SkillLibrary(
                    state, available, search, filter, list, safeMode,
                    onSearch = { search = it }, onFilter = { filter = it },
                    onActive = { launchAction { manager.setActive(it) } },
                    onToggle = { entry, value -> launchAction { manager.setEnabled(entry, value) } },
                    onDetail = { selected = it.name; page = CenterPage.DETAIL },
                    onCreate = { page = CenterPage.NEW },
                    onImport = {
                        try {
                            picker.launch(arrayOf("*/*"))
                        } catch (_: Exception) {
                            problem = "无法启动系统文件选择器"
                        }
                    },
                    onSample = { id ->
                        launchAction {
                            preview(withContext(Dispatchers.IO) {
                                context.assets.open("skills/$id/SKILL.md").use { it.readSkill() }
                            })
                        }
                    },
                )
                CenterPage.IMPORT -> {
                    val skill = remember(incoming) { SkillFormat.parse(requireNotNull(incoming)) }
                    SkillImport(skill, previous, available) { save(skill) }
                }
                CenterPage.DETAIL -> if (detail != null) {
                    SkillDetails(
                        detail, state.active, available, safeMode,
                        onToggle = { value -> launchAction { manager.setEnabled(detail, value) } },
                        onEdit = { copy ->
                            original = detail.skill.source
                            wasEnabled = detail.enabled
                            page = if (copy) CenterPage.COPY else CenterPage.EDIT
                        },
                        onDelete = { deleting = detail },
                        onTest = { testing = detail },
                        onExport = {
                            exporting = detail.skill.source
                            try {
                                exporter.launch("SKILL.md")
                            } catch (_: Exception) {
                                exporting = null
                                problem = "无法启动系统文件选择器"
                            }
                        },
                    )
                } else if (state.ready) {
                    Text("技能已被移除，请返回列表。", Modifier.padding(16.dp))
                }
                else -> Unit
            }
        }
    }

    testing?.let { entry ->
        if (entry === detail && state.active && entry.enabled && !safeMode) {
            SkillTrialDialog(entry, models, epoch) { testing = null }
        } else {
            androidx.compose.runtime.LaunchedEffect(entry) { testing = null }
        }
    }
    problem?.let { message ->
        AlertDialog(
            onDismissRequest = { problem = null },
            title = { Text("操作未完成") },
            text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { problem = null }) { Text("知道了") } },
        )
    }
    deleting?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除技能？") },
            text = { Text("将从本机移除「${entry.skill.name}」。已导出的文件不会受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    launchAction {
                        manager.delete(entry)
                        selected = null
                        page = CenterPage.LIBRARY
                    }
                }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
internal fun SkillTopBar(
    title: String, enabled: Boolean, back: () -> Unit, actions: @Composable () -> Unit = {},
) {
    Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back, enabled = enabled) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
        }
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
    when {
        LocalRhine.current -> RhineRule()
        LocalTravels.current -> TravelsRule()
        else -> androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
