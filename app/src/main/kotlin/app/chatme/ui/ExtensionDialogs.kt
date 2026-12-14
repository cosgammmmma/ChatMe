package app.chatme.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.chatme.core.ExtensionManifest
import app.chatme.core.ExtensionPoint
import app.chatme.core.ExtensionRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun MessageActionPicker(
    actions: List<ExtensionManifest>,
    onChoose: (ExtensionManifest) -> Unit,
    dismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("消息操作") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                actions.forEach { action ->
                    TextButton(onClick = { onChoose(action) }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(action.name)
                            Text(action.id, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
internal fun ActionDialog(
    request: ActionRequest, service: HostModelService, active: StateFlow<app.chatme.plugins.PluginState>,
    confirm: (ActionPreview) -> Unit, dismiss: () -> Unit,
) {
    var preview by remember(request) { mutableStateOf<ActionPreview?>(null) }
    var useModel by remember(request) { mutableStateOf(false) }
    val context = LocalContext.current
    LaunchedEffect(request) {
        try {
            preview = withContext(Dispatchers.Default) { request.render() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Toast.makeText(context, "操作失败：${e.message}", Toast.LENGTH_LONG).show()
            dismiss()
        }
    }
    val export = request.entry.point == ExtensionPoint.EXPORT
    val rendered = preview
    if (useModel && rendered != null) {
        key(request) { ModelDialog(rendered, service, active, confirm, dismiss) }
        return
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(request.entry.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).heightIn(min = 64.dp)) {
                Text(request.entry.id, style = MaterialTheme.typography.labelSmall)
                if (!export) TextButton(enabled = rendered != null, onClick = { useModel = true }) {
                    Text("用 AI 处理")
                }
                Text(
                    if (export) "当前分支 · 保存到所选文件" else "选中消息 · 追加到草稿末尾，不会自动发送",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                )
                val content = preview?.content
                Text(content?.take(4096) ?: "正在生成预览…")
                if (content != null && content.length > 4096) {
                    Text("仅预览前 4096 个字符，确认后使用全部 ${content.length} 个字符。")
                }
            }
        },
        confirmButton = {
            TextButton(enabled = preview != null, onClick = { preview?.let(confirm) }) {
                Text(if (export) "选择保存位置" else "追加到草稿")
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
private fun ModelDialog(
    preview: ActionPreview, service: HostModelService, active: StateFlow<app.chatme.plugins.PluginState>,
    confirm: (ActionPreview) -> Unit, dismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var choices by remember { mutableStateOf<List<ModelChoice>?>(null) }
    var selected by remember { mutableStateOf<ModelChoice?>(null) }
    var running by remember { mutableStateOf<Job?>(null) }
    var result by remember { mutableStateOf<ModelResult?>(null) }
    var notice by remember { mutableStateOf("") }
    var previous by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(preview) {
        try {
            val targets = service.choices()
            previous = service.lastUsage()
            choices = targets
            selected = targets.find { it.model.id == preview.request.source.model?.id }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            notice = "无法读取模型列表，请关闭后重试"
        }
    }
    val target = selected
    val output = result
    val busy = running != null
    val tooLong = remember(preview) { preview.content.encodeToByteArray().size > 16 * 1024 }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (output == null) "用 AI 处理" else "处理结果") },
        text = {
            key(target, output, notice) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (notice.isNotEmpty()) Text(notice, color = MaterialTheme.colorScheme.error)
                    if (output != null) {
                        Text(output.usage, style = MaterialTheme.typography.labelMedium)
                        Text(output.preview.content)
                    } else if (tooLong) {
                        Text("请求超过 16 KiB，请缩短消息后重试。")
                    } else if (target == null) {
                        Text(when {
                            choices == null -> "正在读取模型…"
                            choices.isNullOrEmpty() -> "请先在设置中添加服务与模型"
                            else -> "选择本次使用的模型"
                        })
                        choices.orEmpty().forEach { choice ->
                            TextButton(onClick = { selected = choice; notice = "" }) {
                                Text("${choice.provider.name} · ${choice.model.displayName}\n${choice.model.remoteId}")
                            }
                        }
                    } else {
                        Text("${target.provider.name} · ${target.model.displayName}")
                        Text("${target.provider.baseUrl}\n${target.model.remoteId}", style = MaterialTheme.typography.bodySmall)
                        if (!busy) TextButton(onClick = { selected = null; notice = "" }) { Text("更换模型") }
                        previous?.let { Text("上次：$it", style = MaterialTheme.typography.bodySmall) }
                        Text(if (busy) "正在请求模型…" else "仅发送下方文字，可能产生费用。结果不会自动写入对话。",
                            color = MaterialTheme.colorScheme.primary)
                        Text(preview.content)
                    }
                }
            }
        },
        confirmButton = {
            when {
                busy -> TextButton(onClick = { running?.cancel() }) { Text("停止") }
                output != null -> TextButton(onClick = { confirm(output.preview) }) { Text("追加到草稿") }
                target != null && !tooLong -> TextButton(onClick = {
                    if (running == null) {
                        notice = ""
                        running = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                            try {
                                result = service.invoke(preview, target, active)
                            } catch (e: CancellationException) {
                                notice = "已停止，未写入草稿"
                                throw e
                            } catch (_: Exception) {
                                notice = "调用失败，请检查服务、模型和上下文限制后重试"
                            } finally {
                                running = null
                            }
                        }
                        running?.start()
                    }
                }) { Text(if (notice.isEmpty()) "确认调用" else "确认重试") }
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("关闭") } },
    )
}
