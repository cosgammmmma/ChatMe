package app.chatme.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.chatme.ChatMeApp
import app.chatme.data.ProviderEntity
import app.chatme.data.refreshOne
import kotlinx.coroutines.launch
import java.util.UUID

private val vendors = listOf(
    "DeepSeek" to "https://api.deepseek.com",
    "Kimi" to "https://api.moonshot.cn/v1",
    "智谱" to "https://open.bigmodel.cn/api/paas/v4",
    "阿里云百炼" to "https://dashscope.aliyuncs.com/compatible-mode/v1",
    "豆包" to "https://ark.cn-beijing.volces.com/api/v3",
    "MiniMax" to "https://api.minimax.cn/v1",
    "阶跃星辰" to "https://api.stepfun.com/v1",
    "腾讯混元" to "https://api.hunyuan.cloud.tencent.com/v1",
    "OpenAI" to "https://api.openai.com/v1",
    "Gemini" to "https://generativelanguage.googleapis.com/v1beta/openai",
    "xAI" to "https://api.x.ai/v1",
    "Mistral" to "https://api.mistral.ai/v1",
    "第三方供应商" to "",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: ChatMeApp, onClose: () -> Unit) {
    val providers by app.db.providers().observe().collectAsState(emptyList())
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var open by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val thirdParty = name == "第三方供应商"
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        TextButton(onClick = onClose) { Text("返回") }
        providers.forEach { provider ->
            Text("${provider.name}  ${provider.baseUrl}", Modifier.padding(vertical = 8.dp))
        }
        ExposedDropdownMenuBox(open, { open = it }, Modifier.fillMaxWidth().padding(top = 8.dp)) {
            OutlinedTextField(
                name,
                {},
                Modifier.menuAnchor().fillMaxWidth(),
                readOnly = true,
                label = { Text("名称") },
                placeholder = { Text("供应商") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            )
            ExposedDropdownMenu(open, { open = false }) {
                vendors.forEach { (label, preset) ->
                    DropdownMenuItem(
                        text = { Text(label) },
                        onClick = {
                            name = label
                            url = preset
                            open = false
                        },
                    )
                }
            }
        }
        OutlinedTextField(
            url,
            { url = it },
            Modifier.fillMaxWidth(),
            readOnly = !thirdParty,
            label = { Text("接口地址") },
            placeholder = { Text(if (thirdParty) "在最后加上/v1" else "输入网址") },
        )
        OutlinedTextField(
            key,
            { key = it },
            Modifier.fillMaxWidth(),
            label = { Text("API 密钥") },
            placeholder = { Text("请输入") },
        )
        Button(
            onClick = {
                scope.launch {
                    val now = System.currentTimeMillis()
                    val id = UUID.randomUUID().toString()
                    app.db.providers().upsert(ProviderEntity(id, name.trim(), url.trim(), "openai", now, now))
                    app.keys.put(id, key)
                    key = ""
                    val saved = app.db.providers().get(id) ?: error("刚保存的服务找不到")
                    val result = refreshOne(app.db, app.keys, app.api, saved)
                    note = if (result.ok) result.detail else "已保存，但${result.detail}"
                }
            },
            enabled = name.isNotBlank() && url.isNotBlank() && key.isNotBlank(),
            modifier = Modifier.padding(top = 8.dp),
        ) { Text("保存服务") }
        if (note.isNotBlank()) Text(note, Modifier.padding(top = 8.dp))
    }
}
