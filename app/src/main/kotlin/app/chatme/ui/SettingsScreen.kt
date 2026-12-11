package app.chatme.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.chatme.ChatMeApp
import app.chatme.core.ListedModel
import app.chatme.data.*
import kotlinx.coroutines.CancellationException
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
    "Grok（xAI）" to "https://api.x.ai/v1",
    "Claude（Anthropic）" to "https://api.anthropic.com/v1",
    "Mistral" to "https://api.mistral.ai/v1",
    "第三方供应商" to "",
)

@Composable
internal fun ChoiceMenu(label: String, options: List<Pair<String, String>>, enabled: Boolean = true,
    modifier: Modifier = Modifier, onChoose: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(onClick = { open = true }, enabled = enabled && options.isNotEmpty()) {
            Text(label, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 360.dp)) {
            options.forEach { (id, text) ->
                DropdownMenuItem(text = { Text(text) }, onClick = { open = false; onChoose(id) })
            }
        }
    }
}

@Composable
internal fun ModelSettingsScreen(app: ChatMeApp, editModelId: String?, onClose: () -> Unit, onSaved: (String, String) -> Unit) {
    val providers by remember(app) { app.db.providers().observe() }.collectAsState(initial = null)
    val models by remember(app) { app.db.models().observeAll() }.collectAsState(initial = null)
    var source by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    BackHandler(enabled = busy) { }
    val editing = models?.find { it.id == editModelId }
    val existing = providers?.find { it.id == (editing?.providerId ?: source) }
    val preset = vendors.find { it.first == source }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (editModelId == null) "添加模型" else "编辑模型", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = onClose, enabled = !busy) { Text(if (editModelId == null) "返回设置" else "返回列表") }
        }
        if (providers == null || models == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        if (editModelId == null) {
            Text("供应商", style = MaterialTheme.typography.labelLarge)
            val savedChoices = providers.orEmpty().map { service ->
                val names = models.orEmpty().filter { it.isProfile && it.providerId == service.id }.joinToString("、") { it.displayName }
                service.id to listOf("已保存", service.name, names.ifEmpty { service.baseUrl }).joinToString(" · ")
            }
            ChoiceMenu(savedChoices.find { it.first == source }?.second ?: preset?.first ?: "选择供应商", savedChoices +
                vendors.map { it.first to it.first }, !busy) { source = it }
        } else if (editing == null || existing == null) {
            Text("此模型或供应商已不存在，请返回列表。")
            return@Column
        }
        if (existing != null || preset != null) key(source, editModelId) {
            ModelForm(app, existing, preset, editing, models.orEmpty().filter { it.providerId == existing?.id && !it.isProfile },
                busy, { busy = it }, onSaved, { if (editModelId == null) source = "" else onClose() })
        }
    }
}

@Composable
private fun ModelForm(app: ChatMeApp, provider: ProviderEntity?, preset: Pair<String, String>?, profile: ModelEntity?,
    catalog: List<ModelEntity>, busy: Boolean, setBusy: (Boolean) -> Unit, onSaved: (String, String) -> Unit,
    onDeleted: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var providerName by remember { mutableStateOf(provider?.name ?: preset?.first.orEmpty()) }
    var url by remember { mutableStateOf(provider?.baseUrl ?: preset?.second.orEmpty()) }
    var secret by remember { mutableStateOf("") }
    var remoteId by remember { mutableStateOf(profile?.remoteId.orEmpty()) }
    var alias by remember { mutableStateOf(profile?.displayName) }
    var avatar by remember { mutableStateOf(profile?.avatar.orEmpty()) }
    var fetched by remember(url, secret, provider?.revision) { mutableStateOf<List<ListedModel>?>(null) }
    val cached = if (url.trimEnd('/') == provider?.baseUrl && secret.isEmpty()) catalog.filterNot { it.removed } else emptyList()
    val choices = fetched?.map { it.id to it.displayName } ?: cached.map { it.remoteId to it.displayName }
    val defaultName = choices.find { it.first == remoteId }?.second ?: remoteId.ifBlank { providerName }
    var advanced by remember { mutableStateOf(false) }
    var tiers by remember { mutableStateOf(profile?.tiers.orEmpty()) }
    var visionModelId by remember { mutableStateOf(profile?.visionModelId) }
    var defaultTier by remember { mutableStateOf(profile?.defaultTierId) }
    var notice by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    fun work(block: suspend () -> Unit) {
        if (busy) return
        setBusy(true); notice = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = e.message ?: "操作失败，请重试" }
            finally { setBusy(false) }
        }
    }
    suspend fun input(): ProviderInput {
        val token = secret.ifBlank {
            require(provider != null && url.trim().trimEnd('/') == provider.baseUrl) { "请为此接口填写 API 密钥" }
            val (current, savedKey) = providerCredentials(app.db, provider.id, app.keys::get)
            require(current == provider) { "连接已更改，请重新打开模型设置" }
            savedKey
        }
        return ProviderInput.parse(providerName, url, token)
    }
    val picture = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) work { avatar = readAvatar(context, uri) }
    }
    if (preset?.first == "第三方供应商" || provider != null) {
        OutlinedTextField(providerName, { providerName = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
            label = { Text("供应商名称") })
    }
    OutlinedTextField(alias ?: defaultName, { alias = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
        label = { Text("模型名称") }, placeholder = { Text(defaultName) })
    OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
        label = { Text("接口地址") }, placeholder = { Text("https://example.com/v1") },
        supportingText = { Text("接口地址和密钥仅用于此模型配置") })
    OutlinedTextField(secret, { secret = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
        label = { Text("API 密钥") }, visualTransformation = PasswordVisualTransformation(),
        placeholder = { Text(if (profile != null) "留空保留此模型的密钥" else if (provider != null) "留空复制所选连接的密钥" else "输入密钥") })
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ModelAvatar(avatar, providerName, 38.dp)
        TextButton(onClick = { picture.launch("image/*") }, enabled = !busy) { Text("更换头像") }
        if (avatar.isNotEmpty()) TextButton(onClick = { avatar = "" }, enabled = !busy) { Text("恢复默认") }
    }
    OutlinedButton(onClick = { work {
        val config = input()
        val result = app.api.listModels(config.url, config.key)
        fetched = result
        if (remoteId.isEmpty() && result.size == 1) remoteId = result.single().id
        notice = if (result.isEmpty()) "接口返回空列表，可在高级设置填写模型 ID" else "已获取 ${result.size} 个模型"
    } }, enabled = !busy && url.isNotBlank() && (secret.isNotBlank() || provider?.baseUrl == url.trim().trimEnd('/'))) { Text("获取模型") }
    if (choices.isNotEmpty()) ChoiceMenu(remoteId.ifEmpty { "选择实际模型" },
        choices.map { (id, name) -> id to if (id == name) id else "$name · $id" }, !busy) { remoteId = it }
    TextButton(onClick = { advanced = !advanced }, enabled = !busy) { Text(if (advanced) "收起高级设置" else "高级设置") }
    if (advanced) {
        OutlinedTextField(remoteId, { remoteId = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
            label = { Text("实际模型 ID") })
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("系统强度（模型路由）", Modifier.weight(1f))
            Switch(checked = tiers.isNotEmpty(), enabled = !busy, onCheckedChange = { enable ->
                tiers = if (enable) listOf("低","中","高").map { ModelTier(UUID.randomUUID().toString(), it, "") } else emptyList()
                defaultTier = tiers.firstOrNull()?.id
            })
        }
        TierEditor(tiers, defaultTier, choices.map { it.first }, remoteId, !busy,
            { updated -> tiers = updated; if (updated.none { it.id == defaultTier }) defaultTier = updated.firstOrNull()?.id },
            { defaultTier = it })
        HorizontalDivider()
        Text("识图模型", style = MaterialTheme.typography.titleSmall)
        Text("本轮或历史消息含图片时，使用所选模型回答整轮问题。", style = MaterialTheme.typography.bodySmall)
        val visionOptions = fetched?.map { it.id to it.vision.name } ?: cached.map { it.remoteId to it.vision }
        val options = listOf("" to "跟随当前模型") + visionOptions.filter { it.second != "NO" }.map { (id, capability) ->
            id to if (capability == "YES") id else "$id（识图能力待确认）"
        }
        val selected = visionModelId.orEmpty()
        ChoiceMenu(options.find { it.first == selected }?.second ?: "$selected（当前列表不可用）", options, !busy) {
            visionModelId = it.ifEmpty { null }
        }
        if (options.size == 1) Text("点「获取模型」刷新此供应商的可选模型。", style = MaterialTheme.typography.bodySmall)
    }
    if (notice.isNotEmpty()) Text(notice)
    Button(enabled = !busy && remoteId.isNotBlank() && url.isNotBlank(), onClick = { work {
        val config = input()
        val target = remoteId.trim()
        val name = alias.orEmpty().trim().ifEmpty { defaultName.trim() }
        require(name.isNotBlank() && target.none { it.isISOControl() }) { "请填写有效的模型名称和 ID" }
        val routes = tiers.map { it.copy(name = it.name.trim()) }
        require(routes.all { it.name.isNotEmpty() && it.remoteId.isNotBlank() }) { "请为每个档位填写名称并选择模型" }
        require(routes.map { it.name }.distinct().size == routes.size) { "档位名称不能重复" }
        val modelId = profile?.id ?: UUID.randomUUID().toString()
        val saved = saveConfiguredModel(app.db, app.keys, provider, profile?.id, config, fetched) { connectionId ->
            ModelEntity(modelId, connectionId, target, name,
                "UNKNOWN", "unknown", null, null, removed = false, updatedAt = System.currentTimeMillis(),
                avatar = avatar, tiers = routes, defaultTierId = defaultTier, visionModelId = visionModelId)
        }
        onSaved(saved.id, modelId)
    } }) { Text(if (busy) "处理中…" else if (profile != null) "保存修改" else "保存并使用") }
    if (provider != null && profile == null) TextButton(onClick = { confirmation = "删除供应商" }, enabled = !busy) { Text("删除此供应商") }
    TextButton(onClick = { confirmation = "重置全部密钥" }, enabled = !busy) { Text("密钥不可读？重置密钥") }
    if (confirmation.isNotEmpty()) AlertDialog(onDismissRequest = { confirmation = "" },
        title = { Text(confirmation) },
        text = { Text(if (confirmation == "删除供应商") "删除此服务及模型配置，保留聊天历史。" else "所有供应商都需要重新填写密钥，聊天记录会保留。") },
        confirmButton = { TextButton(onClick = {
            val remove = confirmation == "删除供应商"; confirmation = ""
            work { if (remove && provider != null) { deleteProvider(app.db, app.keys, provider.id); onDeleted() }
                else { resetKeys(app.keys); notice = "密钥已重置" } }
        }) { Text("确认") } }, dismissButton = { TextButton(onClick = { confirmation = "" }) { Text("取消") } })
}
