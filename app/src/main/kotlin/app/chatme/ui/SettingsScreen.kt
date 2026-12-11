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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MenuAnchorType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import app.chatme.ChatMeApp
import app.chatme.data.ProviderEntity
import app.chatme.data.refreshOne
import app.chatme.data.ProviderInput
import app.chatme.data.saveProvider
import app.chatme.data.deleteProvider
import app.chatme.data.resetKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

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
    var manage by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<ProviderEntity?>(null) }
    var busy by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var resetting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val thirdParty = name == "第三方供应商"
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        TextButton(onClick = onClose) { Text("返回") }
        Box {
            TextButton(enabled = !busy, onClick = { manage = true }) { Text(selected?.name?.let { "管理：$it" } ?: "添加新服务 / 管理已有服务") }
            DropdownMenu(manage, { manage = false }) {
                DropdownMenuItem(text = { Text("添加新服务") }, onClick = {
                    selected = null; name = ""; url = ""; key = ""; manage = false
                })
                providers.forEach { provider ->
                    DropdownMenuItem(text = { Text(provider.name) }, onClick = {
                        selected = provider; name = provider.name; url = provider.baseUrl; key = ""; manage = false
                    })
                }
            }
        }
        ExposedDropdownMenuBox(open, { open = it }, Modifier.fillMaxWidth().padding(top = 8.dp)) {
            OutlinedTextField(
                name,
                {},
                Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = !busy && selected == null).fillMaxWidth(),
                readOnly = true,
                enabled = !busy && selected == null,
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
            readOnly = !thirdParty && selected == null,
            enabled = !busy,
            label = { Text("接口地址") },
            placeholder = { Text(if (thirdParty) "在最后加上/v1" else "输入网址") },
        )
        OutlinedTextField(
            key,
            { key = it },
            Modifier.fillMaxWidth(),
            label = { Text("API 密钥") },
            placeholder = { Text("请输入") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            enabled = !busy,
        )
        if (selected != null) Text("密钥留空表示保留原密钥；修改接口地址前请确认接收方。")
        Button(
            onClick = {
                busy = true
                scope.launch {
                    try {
                        val secret = if (key.isBlank() && selected != null) {
                            withContext(Dispatchers.IO) { app.keys.get(selected!!.id) } ?: error("原密钥不可用，请重新填写")
                        } else key
                        val input = ProviderInput.parse(name, url, secret)
                        val saved = saveProvider(app.db, app.keys, selected?.id, input)
                        selected = saved
                        key = ""
                        val result = refreshOne(app.db, app.keys, app.api, saved)
                        note = if (result.ok) result.detail else "已保存，但${result.detail}"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        note = "保存未完成：${e.message}。密钥不可读时可重置密钥存储，聊天记录不受影响。"
                    } finally { busy = false }
                }
            },
            enabled = !busy && name.isNotBlank() && url.isNotBlank() && (key.isNotBlank() || selected != null),
            modifier = Modifier.padding(top = 8.dp),
        ) { Text(if (busy) "处理中…" else "保存服务") }
        if (selected != null) TextButton(enabled = !busy, onClick = { deleting = true }) { Text("删除此服务（保留历史）") }
        TextButton(enabled = !busy, onClick = { resetting = true }) { Text("密钥不可读？重置密钥存储") }
        if (note.isNotBlank()) Text(note, Modifier.padding(top = 8.dp))
    }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false }, title = { Text("删除供应商？") },
        text = { Text("删除配置和密钥，保留聊天及原选择；不会自动改用其他供应商。") },
        confirmButton = { TextButton(onClick = {
            val id = checkNotNull(selected).id
            deleting = false; busy = true
            scope.launch {
                try {
                    deleteProvider(app.db, app.keys, id)
                    selected = null; name = ""; url = ""; key = ""; note = "服务已删除，历史保留"
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) { note = "删除失败：${e.message}"
                } finally { busy = false }
            }
        }) { Text("删除") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("取消") } },
    )
    if (resetting) AlertDialog(
        onDismissRequest = { resetting = false }, title = { Text("重置全部 API 密钥？") },
        text = { Text("仅清除本机密钥，所有供应商都需要重新填写。聊天记录和附件不会删除。") },
        confirmButton = { TextButton(onClick = {
            resetting = false; busy = true
            scope.launch {
                try {
                    resetKeys(app.keys)
                    key = ""; note = "密钥存储已重置，请逐个重新填写"
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) { note = "重置失败：${e.message}"
                } finally { busy = false }
            }
        }) { Text("重置密钥") } },
        dismissButton = { TextButton(onClick = { resetting = false }) { Text("取消") } },
    )
}
