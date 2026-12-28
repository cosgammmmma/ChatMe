package app.chatme.ui.settings

import app.chatme.ui.UiAppHost
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.core.WebSearchBackend
import app.chatme.core.WebSearchConfig
import app.chatme.data.saveWebSearchSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
@NonRestartableComposable
internal fun WebSearchSettingsCard(
    app: UiAppHost,
    scope: CoroutineScope,
    epoch: Long,
    savedWeb: WebSearchConfig?,
    nativeWebDraftState: MutableState<Boolean>,
    autoAllowWebDraftState: MutableState<Boolean>,
    searchBackendDraftState: MutableState<WebSearchBackend>,
    searchEndpointDraftState: MutableState<String>,
    searchSecretDraftState: MutableState<String>,
    searchSecretSavedState: MutableState<Boolean>,
    webNoteState: MutableState<String>,
    busyState: MutableState<Boolean>,
) {
    var nativeWebDraft by nativeWebDraftState
    var autoAllowWebDraft by autoAllowWebDraftState
    var searchBackendDraft by searchBackendDraftState
    var searchEndpointDraft by searchEndpointDraftState
    var searchSecretDraft by searchSecretDraftState
    var searchSecretSaved by searchSecretSavedState
    var webNote by webNoteState
    var busy by busyState

    Text(
        "联网搜索与网页总结",
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
    )
    Text(
        "粘贴或分享公网 HTTPS 链接时默认可直接抓取正文（禁自动重定向、防内网探测）。下方可开关服务商原生联网，并可选配置第三方搜索 API（未配置不影响已知链接抓取）。",
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
    )
    if (savedWeb == null) {
        Text("联网设置损坏，搜索已暂停。请核对后重新保存；如有密钥，请清除或重新填写。", color = MaterialTheme.colorScheme.error)
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("优先透传服务商原生联网", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(
                "Gemini、Claude、OpenRouter 与支持联网的 OpenAI 模型会自动透传原生搜索能力。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = nativeWebDraft, onCheckedChange = { nativeWebDraft = it }, enabled = !busy)
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("联网只读自动放行", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(
                "开启后公网只读网页抓取与搜索免确认；外部变更操作仍永远强制确认。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = autoAllowWebDraft, onCheckedChange = { autoAllowWebDraft = it }, enabled = !busy)
    }
    Text(
        "可选搜索 API 后端",
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = 8.dp, bottom = 6.dp),
    )
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WebSearchBackend.entries.forEach { option ->
            FilterChip(
                selected = searchBackendDraft == option,
                onClick = {
                    searchBackendDraft = option
                    if (option == WebSearchBackend.NONE) searchEndpointDraft = ""
                },
                enabled = !busy,
                label = { Text(option.label) },
            )
        }
    }
    if (searchBackendDraft != WebSearchBackend.NONE) {
        OutlinedTextField(
            value = searchEndpointDraft,
            onValueChange = { searchEndpointDraft = it },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            label = {
                Text(
                    if (searchBackendDraft == WebSearchBackend.SEARXNG) "SearXNG 公网 HTTPS 地址（必填）"
                    else "自定义 HTTPS 接口地址（留空使用默认）",
                )
            },
            placeholder = {
                Text(
                    searchBackendDraft.defaultEndpoint.ifEmpty { "https://your-searxng.example.com/search" },
                )
            },
            singleLine = true,
            enabled = !busy,
        )
        OutlinedTextField(
            value = searchSecretDraft,
            onValueChange = { searchSecretDraft = it },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            label = {
                Text(
                    when {
                        searchSecretSaved -> "搜索 API 密钥（仅原目标可留空，更换目标请重新填写）"
                        searchBackendDraft.requiresSecret -> "${searchBackendDraft.label} API 密钥（必填，加密存储）"
                        else -> "Bearer 密钥（可选，加密存储）"
                    },
                )
            },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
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
                        val parsed = WebSearchConfig.parse(
                            nativeWebSearch = nativeWebDraft,
                            backendId = searchBackendDraft.id,
                            rawEndpoint = searchEndpointDraft,
                            autoAllowReadNetwork = autoAllowWebDraft,
                        )
                        saveWebSearchSettings(
                            db = app.db,
                            keys = app.keys,
                            epoch = epoch,
                            config = parsed,
                            newSecret = searchSecretDraft,
                            clearSecret = false,
                        )
                        searchEndpointDraft = parsed.endpoint
                        if (searchSecretDraft.isNotBlank()) {
                            searchSecretSaved = true
                            searchSecretDraft = ""
                        }
                        webNote = "已保存联网搜索设置"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        webNote = "保存失败：${e.message}"
                    } finally {
                        busy = false
                    }
                }
            },
        ) { Text("保存联网设置") }
        if (searchSecretSaved) {
            TextButton(
                enabled = !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val parsed = WebSearchConfig.parse(
                                nativeWebSearch = nativeWebDraft,
                                backendId = searchBackendDraft.id,
                                rawEndpoint = searchEndpointDraft,
                                autoAllowReadNetwork = autoAllowWebDraft,
                            )
                            saveWebSearchSettings(
                                db = app.db,
                                keys = app.keys,
                                epoch = epoch,
                                config = parsed,
                                newSecret = null,
                                clearSecret = true,
                            )
                            searchSecretSaved = false
                            searchSecretDraft = ""
                            webNote = "已清除搜索 API 密钥"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            webNote = "清除失败：${e.message}"
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text("清除密钥") }
        }
    }
    if (webNote.isNotBlank()) {
        Text(webNote, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    }
}
