package app.chatme.ui.settings

import app.chatme.ui.UiAppHost
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.core.ProviderPreset
import app.chatme.data.ProviderEntity
import app.chatme.data.refreshOne
import app.chatme.data.saveProvider
import app.chatme.net.PROVIDER_ANTHROPIC
import app.chatme.net.PROVIDER_GEMINI
import app.chatme.net.PROVIDER_OPENAI
import app.chatme.net.isLocalHttpUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private val protocolOptions = listOf(
    PROVIDER_OPENAI to "OpenAI 兼容",
    PROVIDER_ANTHROPIC to "Anthropic",
    PROVIDER_GEMINI to "Gemini",
)

@Composable
@NonRestartableComposable
internal fun ProviderForm(
    app: UiAppHost,
    scope: CoroutineScope,
    epoch: Long,
    selected: ProviderEntity?,
    selectedPreset: ProviderPreset?,
    selectedIdState: MutableState<String?>,
    selectedPresetIdState: MutableState<String?>,
    nameState: MutableState<String>,
    urlState: MutableState<String>,
    keyState: MutableState<String>,
    kindState: MutableState<String>,
    noteState: MutableState<String>,
    busyState: MutableState<Boolean>,
) {
    var selectedId by selectedIdState
    var selectedPresetId by selectedPresetIdState
    var name by nameState
    var url by urlState
    var key by keyState
    var kind by kindState
    var note by noteState
    var busy by busyState

    Text(
        "接口协议",
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        protocolOptions.forEach { (value, label) ->
            FilterChip(
                selected = kind == value,
                onClick = { if (!busy) kind = value },
                label = { Text(label) },
            )
        }
    }
    OutlinedTextField(
        value = name,
        onValueChange = { name = it },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        label = { Text("服务名称") },
        placeholder = { Text("例如 DeepSeek / Ollama / Claude") },
        singleLine = true,
        enabled = !busy,
    )
    OutlinedTextField(
        value = url,
        onValueChange = { url = it },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        enabled = !busy,
        singleLine = true,
        label = { Text("接口地址") },
        placeholder = {
            Text(
                if (selectedPreset?.isCustom == true) "例如 https://your-proxy.example.com/v1（OpenAI 兼容）"
                else "公网 HTTPS 或本机/局域网 HTTP",
            )
        },
    )
    val localHttp = isLocalHttpUrl(url)
    OutlinedTextField(
        value = key,
        onValueChange = { key = it },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        label = { Text("API 密钥") },
        placeholder = {
            Text(
                when {
                    localHttp -> "本地 HTTP 可留空"
                    selected != null -> "留空表示保留原密钥"
                    else -> "请输入"
                },
            )
        },
        visualTransformation = PasswordVisualTransformation(),
        singleLine = true,
        enabled = !busy,
    )
    if (selected != null || localHttp) {
        Text(
            if (localHttp) "本机/局域网 HTTP 仅用于本地推理服务（如 Ollama / LM Studio），公网仍强制 HTTPS。"
            else "密钥留空表示保留原密钥；修改接口地址前请确认接收方。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = {
                busy = true
                scope.launch {
                    try {
                        check(epoch == app.db.admission.ticket()) { "数据已恢复，请重新操作" }
                        val saved = app.db.admission.write(epoch) {
                            saveProvider(app.db, app.keys, selected?.id, name, url, key, kind)
                        }
                        selectedId = saved.id
                        selectedPresetId = null
                        name = saved.name
                        url = saved.baseUrl
                        kind = saved.kind
                        key = ""
                        note = "已保存，正在自动拉取模型…"
                        val result = refreshOne(app.db, app.keys, app.api, saved, epoch, autoSelectDefault = true)
                        note = if (result.ok) {
                            result.detail
                        } else {
                            "已保存，但自动拉取模型失败：${result.detail}（已有默认模型不受影响，可稍后刷新或手动添加）"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        note = "保存未完成：${e.message}。密钥不可读时可重置密钥存储，聊天记录不受影响。"
                    } finally {
                        busy = false
                    }
                }
            },
            enabled = !busy && name.isNotBlank() && url.isNotBlank() && (key.isNotBlank() || selected != null || localHttp),
        ) { Text(if (busy) "处理中…" else "保存服务") }
        if (selected != null) {
            OutlinedButton(
                enabled = !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val result = refreshOne(app.db, app.keys, app.api, selected, epoch, autoSelectDefault = true)
                            note = if (result.ok) result.detail else "刷新失败：${result.detail}"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            note = "刷新失败：${e.message}"
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text("刷新模型") }
        }
    }
    if (note.isNotBlank()) {
        Text(note, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    }
}
