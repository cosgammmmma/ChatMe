package app.chatme.ui.skills

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.chatme.core.Skill
import app.chatme.core.SkillFormat

@Composable
internal fun SkillEditor(
    title: String, original: Skill?, copying: Boolean, enabled: Boolean, busy: Boolean,
    onBack: () -> Unit, onSave: (Skill) -> Unit,
) {
    val initial = remember(original, copying) {
        if (copying && original != null) SkillFormat.copySource(original) else original?.source.orEmpty()
    }
    var source by rememberSaveable { mutableStateOf(initial) }
    var name by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var discard by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<Skill?>(null) }
    val editingFile = original != null
    val dirty = source != initial || name.isNotEmpty() || description.isNotEmpty()

    fun back() {
        if (busy) return
        when {
            preview != null -> preview = null
            dirty -> discard = true
            else -> onBack()
        }
    }

    fun validate(): Skill? = try {
        if (editingFile) SkillFormat.parse(source) else SkillFormat.create(name, description, source)
    } catch (e: IllegalArgumentException) {
        error = e.message ?: "请检查技能文件格式。"
        null
    }

    BackHandler { back() }
    Column(Modifier.fillMaxWidth()) {
        SkillTopBar(if (preview == null) title else "预览技能", !busy, ::back) {
            if (preview == null) {
                TextButton(enabled = !busy, onClick = { preview = validate() }) { Text("预览") }
            }
            TextButton(
                enabled = enabled && (copying || dirty),
                onClick = { validate()?.let(onSave) },
            ) { Text("保存") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val file = preview
        if (file != null) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(file.name, style = MaterialTheme.typography.titleLarge)
                SkillBody(file)
            }
        } else {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!editingFile) {
                    OutlinedTextField(
                        name, { name = it.take(128) }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                        label = { Text("技能名称") }, placeholder = { Text("academic-reader") },
                        supportingText = { Text("使用 1–64 个小写英文字母或数字，词间可加短横线。") },
                    )
                    OutlinedTextField(
                        description, { description = it.take(2048) }, Modifier.fillMaxWidth(), enabled = !busy,
                        label = { Text("用途与触发场景") }, placeholder = { Text("例如，阅读论文时提取研究方法和结论。") },
                        minLines = 2, maxLines = 5, supportingText = { Text("${description.length} / 1024") },
                    )
                } else {
                    SkillNote(if (copying) "为副本填写新的 name，原文件将保留。" else "保留文件开头的 name 和 description 字段。修改 name 可以重命名技能。")
                }
                OutlinedTextField(
                    source,
                    { value ->
                        if (value.length <= SkillFormat.MAX_BYTES) source = value
                        else error = "文档过长，请分段粘贴。单个文件最大为 64 KiB。"
                    },
                    Modifier.fillMaxWidth(), enabled = !busy,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    label = { Text(if (editingFile) "SKILL.md" else "技能正文 · Markdown") },
                    placeholder = { Text("写下执行步骤、输出格式和注意事项…") },
                    minLines = if (editingFile) 14 else 7, maxLines = 24,
                )
                SkillNote("保存后技能默认关闭。启用并在聊天中选用后，正文将发送给当前模型。请勿填写密钥等敏感信息。")
            }
        }
    }
    if (discard) {
        AlertDialog(
            onDismissRequest = { discard = false },
            title = { Text("放弃未保存的更改？") },
            text = { Text("离开编辑页后，这次更改将丢失。") },
            confirmButton = { TextButton(onClick = onBack) { Text("放弃更改", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { discard = false }) { Text("继续编辑") } },
        )
    }
    error?.let {
        AlertDialog(
            onDismissRequest = { error = null },
            title = { Text("请检查技能内容") },
            text = { Text(it) },
            confirmButton = { TextButton(onClick = { error = null }) { Text("继续编辑") } },
        )
    }
}
