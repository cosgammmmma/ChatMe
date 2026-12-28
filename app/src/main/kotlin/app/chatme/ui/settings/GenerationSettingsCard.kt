package app.chatme.ui.settings

import app.chatme.ui.UiAppHost
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.data.ChatParameters
import app.chatme.data.saveChatParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
@NonRestartableComposable
internal fun GenerationSettingsCard(
    app: UiAppHost,
    scope: CoroutineScope,
    epoch: Long,
    tempDraftState: MutableState<String>,
    topPDraftState: MutableState<String>,
    maxTokensDraftState: MutableState<String>,
    contextMsgsDraftState: MutableState<String>,
    paramNoteState: MutableState<String>,
    busyState: MutableState<Boolean>,
) {
    var tempDraft by tempDraftState
    var topPDraft by topPDraftState
    var maxTokensDraft by maxTokensDraftState
    var contextMsgsDraft by contextMsgsDraftState
    var paramNote by paramNoteState
    var busy by busyState

    Text(
        "高级生成参数与上下文窗口",
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
    )
    Text(
        "留空表示沿用服务端默认行为；上下文消息上限可限制每次请求附带的最近历史消息条数。",
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = tempDraft,
            onValueChange = { tempDraft = it },
            modifier = Modifier.weight(1f),
            label = { Text("Temperature") },
            placeholder = { Text("0.0—2.0") },
            singleLine = true,
            enabled = !busy,
        )
        OutlinedTextField(
            value = topPDraft,
            onValueChange = { topPDraft = it },
            modifier = Modifier.weight(1f),
            label = { Text("Top-P") },
            placeholder = { Text("0.0—1.0") },
            singleLine = true,
            enabled = !busy,
        )
    }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = maxTokensDraft,
            onValueChange = { maxTokensDraft = it },
            modifier = Modifier.weight(1f),
            label = { Text("最大输出 Token") },
            placeholder = { Text("如 4096") },
            singleLine = true,
            enabled = !busy,
        )
        OutlinedTextField(
            value = contextMsgsDraft,
            onValueChange = { contextMsgsDraft = it },
            modifier = Modifier.weight(1f),
            label = { Text("上下文消息上限") },
            placeholder = { Text("1—200") },
            singleLine = true,
            enabled = !busy,
        )
    }
    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            enabled = !busy,
            onClick = {
                busy = true
                scope.launch {
                    try {
                        val parsed = ChatParameters.parse(tempDraft, topPDraft, maxTokensDraft, contextMsgsDraft)
                        app.db.admission.write(epoch) { saveChatParameters(app.db, parsed) }
                        tempDraft = parsed.temperature?.toString().orEmpty()
                        topPDraft = parsed.topP?.toString().orEmpty()
                        maxTokensDraft = parsed.maxTokens?.toString().orEmpty()
                        contextMsgsDraft = parsed.contextMessages?.toString().orEmpty()
                        paramNote = "已保存高级参数"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        paramNote = "参数无效：${e.message}"
                    } finally {
                        busy = false
                    }
                }
            },
        ) { Text("保存参数") }
        TextButton(
            enabled = !busy,
            onClick = {
                busy = true
                scope.launch {
                    try {
                        app.db.admission.write(epoch) { saveChatParameters(app.db, ChatParameters()) }
                        tempDraft = ""; topPDraft = ""; maxTokensDraft = ""; contextMsgsDraft = ""
                        paramNote = "已恢复默认参数"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        paramNote = "重置失败：${e.message}"
                    } finally {
                        busy = false
                    }
                }
            },
        ) { Text("恢复默认") }
    }
    if (paramNote.isNotBlank()) {
        Text(paramNote, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    }
}
