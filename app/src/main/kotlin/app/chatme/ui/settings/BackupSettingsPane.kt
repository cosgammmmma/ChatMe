package app.chatme.ui.settings

import app.chatme.ui.UiAppHost
import app.chatme.runtime.*

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import app.chatme.data.BackupSkill
import app.chatme.data.BackupSummary
import app.chatme.data.ConflictChoice
import app.chatme.data.MAX_BACKUP_CHARS
import app.chatme.data.MAX_SYSTEM_PROMPT_CHARS
import app.chatme.data.RestorePreview
import app.chatme.data.exportKeylessBackup
import app.chatme.data.previewRestore
import app.chatme.data.saveGlobalSystemPrompt
import app.chatme.data.serializeKeylessBackup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

internal class BackupPicker : ViewModel() {
    var json by mutableStateOf<String?>(null)
    var sizeKiB by mutableIntStateOf(0)
    var choosingFile by mutableStateOf(false)
}

private suspend fun currentBackupSkills(app: UiAppHost): List<BackupSkill> {
    app.skills.start()
    val state = app.skills.state.value
    if (!state.ready) return emptyList()
    return state.entries.map { BackupSkill(name = it.skill.name, enabled = it.enabled, source = it.skill.source) }
}

@Composable
internal fun SkillRestoreRetry(backup: BackupController, epoch: Long, manage: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!busy) backup.dismissRetry(epoch) },
        title = { Text("对话与设置已恢复") },
        text = { Text("自定义技能未合并。请检查存储空间和技能数量。重试只合并技能，沿用原冲突选择。$error") },
        dismissButton = {
            TextButton(enabled = !busy, onClick = manage) { Text("管理技能") }
            TextButton(enabled = !busy, onClick = { backup.dismissRetry(epoch) }) { Text("关闭") }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        backup.retrySkills(epoch)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = "\n重试失败：${e.message}"
                    } finally { busy = false }
                }
            }) { Text("重试合并技能") }
        },
    )
}

@Composable
internal fun DataAndBackupTab(
    app: UiAppHost,
    savedPrompt: String,
    restore: suspend (RestorePreview, ConflictChoice?) -> BackupSummary,
    defaults: @Composable () -> Unit,
) {
    val context = LocalContext.current
    var draft by remember(savedPrompt) { mutableStateOf(savedPrompt) }
    var note by remember { mutableStateOf("") }
    var backupNote by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val epoch = remember(app.db) { app.db.admission.restored.value }

    val backup: BackupPicker = viewModel()
    var selecting by remember { mutableStateOf(false) }
    fun prepareBackup(ids: Set<String>?) {
        busy = true
        backupNote = "正在计算备份大小…"
        scope.launch {
            try {
                val (json, size) = withContext(Dispatchers.Default) {
                    val skills = currentBackupSkills(app)
                    val text = serializeKeylessBackup(exportKeylessBackup(app.db, conversationIds = ids, userSkills = skills))
                    text to (text.encodeToByteArray().size + 1023) / 1024
                }
                backup.sizeKiB = size
                backup.json = json
                selecting = false
                backupNote = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                backupNote = "准备备份失败：${e.message}"
            } finally {
                busy = false
            }
        }
    }
    val saveBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val json = backup.json
        backup.json = null
        backup.choosingFile = false
        if (uri != null && json == null) backupNote = "备份已中断，请重新选择对话"
        if (uri != null && json != null) {
            busy = true
            scope.launch {
                try {
                    backupNote = writeUtf8ToUri(context, uri, json).let {
                        if (it == "导出成功") "无密钥备份已保存（含自定义技能，不含任何 API 密钥）" else it
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    backupNote = "导出备份失败：${e.message}"
                } finally {
                    busy = false
                }
            }
        }
    }

    if (backup.json != null && !backup.choosingFile) {
        AlertDialog(
            onDismissRequest = { backup.json = null },
            title = { Text("保存备份") },
            text = { Text("本次备份约 ${backup.sizeKiB} KiB，单文件上限 20 MiB。包含自定义 SKILL.md，不含任何 API 密钥或搜索密钥。") },
            dismissButton = { TextButton(onClick = { backup.json = null }) { Text("取消") } },
            confirmButton = { TextButton(onClick = {
                try {
                    backup.choosingFile = true
                    saveBackupLauncher.launch("chatme-backup-${System.currentTimeMillis()}.json")
                } catch (e: android.content.ActivityNotFoundException) {
                    backup.json = null
                    backup.choosingFile = false
                    backupNote = "无法打开系统文件选择器：${e.message}"
                }
            }) { Text("选择位置") } },
        )
    }
    if (selecting) {
        val chats by remember(app.db) { app.db.chat().observeConversations() }.collectAsState(emptyList())
        var ids by remember { mutableStateOf(emptySet<String>()) }
        AlertDialog(
            onDismissRequest = { if (!busy) selecting = false },
            title = { Text("选择对话（${ids.size}）") },
            text = {
                Column {
                    Text("包含所选对话的全部分支，以及全局设置、服务、模型、路由、提示词与自定义技能（不含任何密钥）。")
                    if (backupNote.isNotBlank()) Text(backupNote)
                    LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        items(chats, key = { it.id }) { chat ->
                            val selected = chat.id in ids
                            Row(Modifier.fillMaxWidth().toggleable(selected, enabled = !busy, role = Role.Checkbox) {
                                ids = if (it) ids + chat.id else ids - chat.id
                            }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(selected, onCheckedChange = null)
                                Text(chat.title.ifBlank { "未命名对话" }, Modifier.padding(start = 8.dp), maxLines = 2)
                            }
                        }
                    }
                }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { selecting = false }) { Text("取消") } },
            confirmButton = { TextButton(enabled = ids.isNotEmpty() && !busy, onClick = { prepareBackup(ids) }) { Text("计算大小") } },
        )
    }
    var preview by remember { mutableStateOf<RestorePreview?>(null) }
    preview?.let { plan ->
        fun apply(choice: ConflictChoice?) {
            preview = null
            busy = true
            scope.launch {
                try {
                    val summary = restore(plan, choice)
                    if (summary.skillMergeFailed) {
                        backupNote = "对话与设置已恢复，自定义技能未合并。"
                        return@launch
                    }
                    val skillPart = if (summary.userSkills > 0) "、${summary.userSkills} 项自定义技能" else ""
                    backupNote = "恢复成功：${summary.providers} 个服务、${summary.models} 个模型、${summary.conversations} 个对话、${summary.messages} 条消息、${summary.routeModes} 个路由模式$skillPart。请核对服务与搜索 API 密钥。"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    backupNote = "恢复失败：${e.message}"
                } finally { busy = false }
            }
        }
        AlertDialog(onDismissRequest = { preview = null }, title = { Text("恢复备份 · ${plan.differences.size} 项冲突") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("选择将应用于全部冲突消息、提示词和自定义技能。其他数据按备份合并，本机草稿保留。")
                plan.differences.forEach { Text(it, Modifier.padding(vertical = 8.dp)) }
            } },
            confirmButton = {
                if (plan.differences.isNotEmpty()) TextButton(onClick = { apply(ConflictChoice.LOCAL) }) { Text("保留本机") }
                TextButton(onClick = { apply(ConflictChoice.BACKUP) }) { Text("采用备份") }
            }, dismissButton = { TextButton(onClick = { preview = null }) { Text("取消整批") } })
    }
    val restoreBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val raw = readUtf8FromUri(context, uri, MAX_BACKUP_CHARS)
                    val localSkills = currentBackupSkills(app)
                    preview = previewRestore(app.db, raw, localSkills).also { check(it.epoch == epoch) { "数据已恢复，请重新导入" } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    backupNote = "恢复失败：${e.message}"
                } finally {
                    busy = false
                }
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        defaults()
        Text(
            "全局背景提示词（System Prompt）",
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
        )
        Text(
            "优先级：本对话单独提示词 > 全局背景提示词 > Prompt 提示词库。留空则使用 Prompt 提示词库中已启用的条目。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
        )
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("例如：请始终用中文简明作答，先给结论再展开细节。") },
            minLines = 4,
            maxLines = 10,
            enabled = !busy,
        )
        Text(
            "${draft.trim().length} / $MAX_SYSTEM_PROMPT_CHARS 字符",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val saved = app.db.admission.write(epoch) { saveGlobalSystemPrompt(app.db, draft) }
                            draft = saved
                            note = if (saved.isEmpty()) "已恢复默认背景提示词" else "已保存全局背景提示词"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            note = "保存失败：${e.message}"
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text("保存全局提示词") }
            if (draft.isNotBlank() || savedPrompt.isNotBlank()) {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            try {
                                app.db.admission.write(epoch) { saveGlobalSystemPrompt(app.db, "") }
                                draft = ""
                                note = "已清空并恢复默认背景提示词"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                note = "重置失败：${e.message}"
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text("恢复默认") }
            }
        }
        if (note.isNotBlank()) {
            Text(note, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        }

        HorizontalDivider(Modifier.padding(vertical = 16.dp))

        Text(
            "无密钥备份与恢复",
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
        )
        Text(
            "备份包含服务地址/协议、模型、路由模式、提示词库、参数设置、用户自定义技能（SKILL.md）与全部对话记录（含历史分支），严禁包含任何 API 密钥、搜索 API 密钥、草稿或附件原件。恢复时保留本机草稿和附件。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
        )
        Text("单文件上限 20 MiB，超出时请按对话分批备份。", fontSize = 12.sp)
        TextButton(enabled = !busy, onClick = { backupNote = ""; selecting = true }) { Text("选择对话备份") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = { prepareBackup(null) }) { Text("导出全部备份") }
            OutlinedButton(
                enabled = !busy,
                onClick = { restoreBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
            ) { Text("从备份恢复") }
        }
        if (backupNote.isNotBlank()) {
            Text(backupNote, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

private suspend fun readUtf8FromUri(context: android.content.Context, uri: Uri, maxBytes: Int): String =
    withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openInputStream(uri) ?: error("无法读取所选文件")
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                require(total <= maxBytes) { "备份文件超过 20 MiB 上限" }
                out.write(buf, 0, n)
            }
            out.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }
    }
