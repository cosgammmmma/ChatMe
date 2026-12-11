package app.chatme.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.data.ModelDao
import app.chatme.data.ProviderEntity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelPicker(dao: ModelDao, providers: List<ProviderEntity>, currentId: String?,
    onClose: () -> Unit, onPick: (String, String) -> Unit, onAddModel: () -> Unit, onManageModels: () -> Unit) {
    val profiles by remember(dao) { dao.observeConfigured() }.collectAsState(initial = null)
    var query by rememberSaveable { mutableStateOf("") }
    val names = remember(providers) { providers.associate { it.id to it.name } }
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface) {
        DialogSystemBars()
        Column(Modifier.fillMaxWidth().imePadding().padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("选择模型", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onManageModels) { Text("管理模型") }
            }
            val saved = profiles
            if (saved == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                return@Column
            }
            if (saved.isEmpty()) {
                Text("还没有已配置的模型", Modifier.padding(vertical = 16.dp), color = colors.onSurfaceVariant)
                FilledTonalButton(onClick = onAddModel) { Text("添加模型") }
                return@Column
            }
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 10.dp),
                singleLine = true, placeholder = { Text("搜索已配置模型") },
                leadingIcon = { Icon(Icons.Outlined.Search, null) }, shape = MaterialTheme.shapes.medium)
            val needle = query.trim()
            val matches = saved.filter { it.displayName.contains(needle, true) || names[it.providerId].orEmpty().contains(needle, true) }
            if (matches.isEmpty()) Text("没有匹配的配置", Modifier.padding(vertical = 12.dp), color = colors.onSurfaceVariant)
            LazyColumn(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(matches, key = { it.id }) { model ->
                    val selected = model.id == currentId
                    val provider = names[model.providerId].orEmpty()
                    Surface(shape = MaterialTheme.shapes.medium,
                        color = if (selected) colors.primaryContainer else colors.surfaceContainerLow,
                        border = if (selected) BorderStroke(1.dp, colors.primary) else null) {
                        Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) {
                            if (!selected) onPick(model.providerId, model.id)
                            onClose()
                        }.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            ModelAvatar(model.avatar, provider, 36.dp)
                            Column(Modifier.weight(1f)) {
                                Text(model.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(provider, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            }
                            if (selected) Icon(Icons.Outlined.CheckCircle, null, tint = colors.onPrimaryContainer)
                        }
                    }
                }
            }
        }
    }
}
