package app.chatme.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.chatme.net.ChatTurn
import app.chatme.skills.SkillEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class SkillTrial(entry: SkillEntry, question: String, val epoch: Long) {
    val selection = SkillSelection(listOf(entry), false)
    val turns = selection.applyTo(listOf(ChatTurn("user", question.trim().also {
        require(it.isNotEmpty() && it.length <= 4096) { "请输入 1–4096 字的测试问题" }
    })))
}

@Composable
internal fun SkillTrialDialog(entry: SkillEntry, models: HostModelService, epoch: Long, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var question by remember { mutableStateOf("") }
    var choices by remember { mutableStateOf<List<ModelChoice>?>(null) }
    var target by remember { mutableStateOf<ModelChoice?>(null) }
    var preview by remember { mutableStateOf<SkillTrial?>(null) }
    var result by remember { mutableStateOf<Pair<String, String>?>(null) }
    var running by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(models) {
        try {
            choices = models.choices()
            target = choices?.singleOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "读取模型列表失败，请重新打开"
        }
    }
    val choice = target
    val prompt = preview
    val answer = result
    fun close() {
        running?.cancel()
        dismiss()
    }
    AlertDialog(
        onDismissRequest = ::close,
        title = { Text(when {
            answer != null -> "测试结果"
            prompt != null -> "确认测试内容"
            else -> "测试技能"
        }) },
        text = {
            key(choice, prompt, answer, error) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                    if (choice == null) {
                        Text(when {
                            choices == null -> "正在读取模型…"
                            choices.isNullOrEmpty() -> "请先在设置中添加服务和模型。"
                            else -> "选择测试模型"
                        })
                        choices.orEmpty().forEach { item ->
                            TextButton(onClick = { target = item }) {
                                Text("${item.provider.name} · ${item.model.displayName}\n${item.model.remoteId}")
                            }
                        }
                    } else {
                        Text("${choice.provider.name} · ${choice.model.displayName}", style = MaterialTheme.typography.titleSmall)
                        SkillNote("${choice.provider.baseUrl}\n${choice.model.remoteId}")
                        when {
                            answer != null -> {
                                SkillNote(answer.second)
                                SelectionContainer { Text(answer.first) }
                            }
                            prompt != null -> {
                                if (running != null) LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text(if (running != null) "测试中…" else "只发送以下内容，可能产生费用。关闭窗口后不保留结果。",
                                    color = MaterialTheme.colorScheme.primary)
                                Text(prompt.turns.joinToString("\n\n") { turn ->
                                    if (turn.role == "system") "【技能指令槽】\n${turn.text}" else "【测试问题】\n${turn.text}"
                                }, style = MaterialTheme.typography.bodyMedium)
                            }
                            else -> {
                                if (choices.orEmpty().size > 1) TextButton(onClick = { target = null }) { Text("更换模型") }
                                SkillNote("${entry.skill.name} · 独立测试，不附加对话、提示词库或工具。")
                                OutlinedTextField(question, { question = it }, Modifier.fillMaxWidth(),
                                    label = { Text("测试问题") }, minLines = 3, maxLines = 6,
                                    isError = question.length > 4096, supportingText = { Text("${question.length} / 4096") })
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                running != null -> TextButton(onClick = { running?.cancel() }) { Text("停止") }
                answer != null -> TextButton(onClick = { result = null; preview = null }) { Text("再试一次") }
                choice != null && prompt == null -> TextButton(
                    enabled = question.isNotBlank() && question.length <= 4096,
                    onClick = { preview = SkillTrial(entry, question, epoch) },
                ) { Text("预览请求") }
                choice != null && prompt != null -> TextButton(onClick = {
                    if (running == null) {
                        error = ""
                        running = scope.launch(start = CoroutineStart.LAZY) {
                            try {
                                result = models.trial(prompt, choice)
                            } catch (e: CancellationException) {
                                error = "测试已停止"
                                throw e
                            } catch (_: Exception) {
                                error = "测试失败，请检查模型、服务及上下文限制。"
                            } finally {
                                running = null
                            }
                        }
                        running?.start()
                    }
                }) { Text("确认调用") }
            }
        },
        dismissButton = {
            if (answer == null && prompt != null && running == null) {
                TextButton(onClick = { preview = null; error = "" }) { Text("返回修改") }
            } else TextButton(onClick = ::close) { Text("关闭") }
        },
    )
}
