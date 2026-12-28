package app.chatme.ui.settings

import app.chatme.ui.UiAppHost
import app.chatme.ui.theme.chatFill
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.chatme.core.ProviderPresets
import app.chatme.data.refreshOne
import app.chatme.data.saveProvider
import app.chatme.net.PROVIDER_ANTHROPIC
import app.chatme.net.PROVIDER_GEMINI
import app.chatme.net.PROVIDER_OPENAI
import app.chatme.net.isLocalHttpUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Minimal first-launch onboarding card:
 * Pick preset (or custom OpenAI-compatible Base URL) -> Paste API Key -> Auto-fetch & select default model -> Chat immediately.
 */
@Composable
internal fun QuickSetupCard(
    app: UiAppHost,
    epoch: Long,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val defaultPreset = remember { ProviderPresets.all.first() }
    var presetId by rememberSaveable { mutableStateOf(defaultPreset.id) }
    val preset = remember(presetId) { ProviderPresets.byId(presetId) ?: defaultPreset }
    var name by rememberSaveable { mutableStateOf(defaultPreset.defaultName) }
    var baseUrl by rememberSaveable { mutableStateOf(defaultPreset.baseUrl) }
    var kind by rememberSaveable { mutableStateOf(defaultPreset.kind) }
    var apiKey by remember { mutableStateOf("") }
    var showEndpoint by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val localHttp = isLocalHttpUrl(baseUrl)
    val needsEndpoint = preset.isCustom || showEndpoint || localHttp

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 520.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        shape = RoundedCornerShape(18.dp),
        color = colors.surface.chatFill(),
        border = BorderStroke(1.dp, colors.outlineVariant),
        tonalElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "快速开始使用恰米",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "选择服务商并粘贴 API Key，自动拉取模型并选定默认主力模型，即可直接对话。",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )

            Text(
                text = "1. 选择服务商",
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurface,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ProviderPresets.all.forEach { item ->
                    FilterChip(
                        selected = presetId == item.id,
                        enabled = !busy,
                        onClick = {
                            presetId = item.id
                            name = item.defaultName
                            baseUrl = item.baseUrl
                            kind = item.kind
                            showEndpoint = item.isCustom
                            statusText = ""
                            isError = false
                        },
                        label = { Text(item.label) },
                    )
                }
            }

            if (needsEndpoint) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    singleLine = true,
                    label = { Text("服务名称") },
                    placeholder = { Text("例如 DeepSeek / 自定义中转") },
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    singleLine = true,
                    label = { Text("接口地址（Base URL）") },
                    placeholder = { Text("例如 https://api.example.com/v1（兼容 OpenAI 协议）") },
                )
                if (preset.isCustom) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            PROVIDER_OPENAI to "OpenAI 兼容",
                            PROVIDER_ANTHROPIC to "Anthropic",
                            PROVIDER_GEMINI to "Gemini",
                        ).forEach { (value, label) ->
                            FilterChip(
                                selected = kind == value,
                                enabled = !busy,
                                onClick = { kind = value },
                                label = { Text(label) },
                            )
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "接口：${baseUrl.ifBlank { "未填写" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { showEndpoint = true },
                        enabled = !busy,
                    ) {
                        Text("自定义地址")
                    }
                }
            }

            Text(
                text = if (localHttp) "2. 确认连接（本地模型通常无需密钥）" else "2. 粘贴 API Key",
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurface,
            )
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                singleLine = true,
                label = { Text("API Key") },
                placeholder = { Text(if (localHttp) "本机/局域网 HTTP 可留空" else "粘贴你的 API Key") },
                visualTransformation = PasswordVisualTransformation(),
            )
            Text(
                text = "密钥仅保存在本机安全存储中，不会进入备份、日志或提示词。",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )

            if (statusText.isNotBlank()) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isError) colors.error else colors.primary,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    modifier = Modifier.weight(1f),
                    enabled = !busy && name.isNotBlank() && baseUrl.isNotBlank() && (apiKey.isNotBlank() || localHttp),
                    onClick = {
                        busy = true
                        isError = false
                        statusText = "正在保存服务并自动拉取模型…"
                        scope.launch {
                            try {
                                check(epoch == app.db.admission.ticket()) { "数据已恢复，请重试" }
                                val saved = app.db.admission.write(epoch) {
                                    saveProvider(app.db, app.keys, null, name, baseUrl, apiKey, kind)
                                }
                                apiKey = ""
                                val result = refreshOne(app.db, app.keys, app.api, saved, epoch, autoSelectDefault = true)
                                if (result.ok) {
                                    isError = false
                                    statusText = "已就绪：${result.detail}"
                                } else {
                                    isError = true
                                    statusText = "服务已保存，但拉取模型失败：${result.detail}。可检查 Key/网络，或前往服务设置手动添加模型。"
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                isError = true
                                statusText = "配置未完成：${e.message}"
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text(if (busy) "正在连接…" else "连接并开始聊天")
                }
                OutlinedButton(
                    enabled = !busy,
                    onClick = onOpenSettings,
                ) {
                    Text("服务设置")
                }
            }
        }
    }
}
