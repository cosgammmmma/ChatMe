package app.chatme.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.ChatMeApp
import app.chatme.data.ModelEntity

@Composable
internal fun SavedModelsScreen(app: ChatMeApp, onBack: () -> Unit, onEdit: (String) -> Unit) {
    val providers by remember(app) { app.db.providers().observe() }.collectAsState(initial = null)
    val models by remember(app) { app.db.models().observeAll() }.collectAsState(initial = null)
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回设置") }
            Text("已配置模型", style = MaterialTheme.typography.titleLarge)
        }
        val services = providers
        val rows = models
        if (services == null || rows == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        if (services.isEmpty()) {
            Text("还没有已配置的模型，可在设置中点「添加模型」。", Modifier.padding(vertical = 16.dp))
        }
        val byProvider = remember(rows) { rows.groupBy { it.providerId } }
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
            services.forEach { provider ->
                val (profiles, catalog) = byProvider[provider.id].orEmpty().filterNot { it.removed }.partition { it.isProfile }
                item(key = "provider:${provider.id}") {
                    Text(provider.name, Modifier.padding(top = 20.dp, bottom = 6.dp),
                        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    if (profiles.isEmpty() && catalog.isEmpty()) Text("尚未添加模型", Modifier.padding(vertical = 8.dp))
                }
                items(profiles, key = { it.id }) { ModelSettingsRow(it, provider.name, onEdit) }
                if (catalog.isNotEmpty() && profiles.isNotEmpty()) {
                    item(key = "catalog:${provider.id}") {
                        TextButton(onClick = { expanded = if (expanded == provider.id) null else provider.id }) {
                            Text(if (expanded == provider.id) "收起接口模型" else "查看接口模型（${catalog.size}）")
                        }
                    }
                }
                if (profiles.isEmpty() || expanded == provider.id) {
                    items(catalog, key = { it.id }) { ModelSettingsRow(it, provider.name, onEdit) }
                }
            }
        }
    }
}

@Composable
private fun ModelSettingsRow(model: ModelEntity, provider: String, onEdit: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "编辑模型") { onEdit(model.id) }
        .padding(horizontal = 4.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ModelAvatar(model.avatar, provider, 32.dp)
        Column(Modifier.weight(1f)) {
            Text(model.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (model.displayName != model.remoteId) Text(model.remoteId, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Outlined.Edit, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider()
}
