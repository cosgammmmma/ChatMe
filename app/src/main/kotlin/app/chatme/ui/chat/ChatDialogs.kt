package app.chatme.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.core.CapabilityBudget
import app.chatme.capability.ToolCall

@Composable
internal fun ToolApprovalDialog(
    call: ToolCall,
    onStop: () -> Unit,
    onDecision: (ToolCall, Boolean) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onStop,
        title = { Text("允许本次调用「${call.definition.label}」？") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(call.preview, style = MaterialTheme.typography.titleMedium)
            Text("该工具涉及外部或高风险操作，允许后会在本机执行并将结果发回当前模型继续回答。单次回复软预算 ${CapabilityBudget.DEFAULT_SOFT_STEPS} 步，上限 ${CapabilityBudget.DEFAULT_MAX_STEPS} 步。")
            TextButton(onClick = onStop) { Text("停止回复") }
        } },
        confirmButton = { TextButton(onClick = { onDecision(call, true) }) { Text("允许一次") } },
        dismissButton = { TextButton(onClick = { onDecision(call, false) }) { Text("拒绝") } },
    )
}

@Composable
internal fun NonVisionImageDialog(
    modelName: String?,
    onPickModel: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("当前模型不支持识图") },
        text = {
            Text("当前所选模型「${modelName ?: "当前模型"}」不支持识图，无法发送包含图片的消息。请先切换支持看图的模型。")
        },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onPickModel()
            }) { Text("切换模型") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("知道了") }
        },
    )
}

@Composable
internal fun VisionConfirmDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("确认附件限制") },
        text = { Text("本次请求包含当前或历史图片，但模型看图能力未确认，可能拒绝图片；不会自动切换模型。确认后继续发送？") },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("确认发送") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun EditMessageDialog(
    editText: String,
    hasAttachments: Boolean,
    onEditTextChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑问题并重新生成") },
        text = {
            Column {
                Text(
                    "原问题及其后续回复会保留为独立分支，可随时切回。",
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                OutlinedTextField(
                    value = editText,
                    onValueChange = onEditTextChange,
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 8,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = editText.isNotBlank() || hasAttachments,
                onClick = onConfirm,
            ) { Text("发送新分支") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun DeleteMessageDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除消息") },
        text = { Text("将删除此消息及其后续分支回复，其他分支不受影响。确定删除？") },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("删除") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun SystemPromptDialog(
    globalSystemPrompt: String,
    promptDraft: String,
    onPromptDraftChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("本对话背景提示词") },
        text = {
            Column {
                val hint = if (globalSystemPrompt.isNotBlank()) {
                    "留空则继承全局提示词：${globalSystemPrompt.take(48)}" +
                        if (globalSystemPrompt.length > 48) "…" else ""
                } else {
                    "留空则使用 Prompt 提示词库中已启用的条目。"
                }
                Text(
                    hint,
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                OutlinedTextField(
                    value = promptDraft,
                    onValueChange = onPromptDraftChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("例如：你是一位严谨的技术顾问，回答直接给结论。") },
                    minLines = 3,
                    maxLines = 8,
                )
                if (promptDraft.isNotEmpty()) {
                    TextButton(onClick = { onPromptDraftChange("") }) { Text("清空（跟随提示词库）") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onSave) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun ExportConversationDialog(
    onExport: (BuiltInFormat) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导出当前对话分支") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("仅导出当前活跃分支，不包含 API 密钥或附件原件。")
                BuiltInFormat.entries.forEach { format ->
                    TextButton(onClick = { onExport(format) }) { Text(format.label) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
