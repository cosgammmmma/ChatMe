package app.chatme.ui.common

import app.chatme.ui.UiAppHost
import app.chatme.ui.theme.DialogSystemBars
import app.chatme.ui.theme.ModelAvatar
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelPicker(
    app: UiAppHost,
    activeRouteModeId: String? = null,
    activeProviderId: String? = null,
    activeModelId: String? = null,
    onClose: () -> Unit,
    onPick: (String, String) -> Unit,
    onPickRouteMode: (String) -> Unit = {},
    onManageModels: (() -> Unit)? = null,
) {
    val providers by app.db.providers().observe().collectAsState(emptyList())
    val models by app.db.models().observeAll().collectAsState(emptyList())
    val routeModes by app.db.routes().observeModes().collectAsState(emptyList())
    val allRouteCases by app.db.routes().observeAllCases().collectAsState(emptyList())
    var query by rememberSaveable { mutableStateOf("") }
    var openId by rememberSaveable { mutableStateOf(activeProviderId) }
    var initialized by rememberSaveable { mutableStateOf(activeProviderId != null) }
    LaunchedEffect(providers) {
        if (!initialized && providers.isNotEmpty()) {
            openId = providers.firstOrNull()?.id
            initialized = true
        }
    }
    val needle = query.trim()
    val visibleModels = remember(models) { models.filter { !it.removed && !it.hidden } }
    val casesByMode = remember(allRouteCases) {
        allRouteCases.groupBy { it.modeId }.mapValues { it.value.sortedBy { c -> c.position } }
    }
    val modelsById = remember(models) { models.associateBy { it.id } }
    val shownModes = if (needle.isEmpty()) routeModes else routeModes.filter { mode ->
        val cases = casesByMode[mode.id].orEmpty()
        mode.name.contains(needle, true) || cases.any { rc ->
            rc.caseName.contains(needle, true) ||
                modelsById[rc.modelId]?.displayName?.contains(needle, true) == true
        }
    }
    val shownProviders = if (needle.isEmpty()) providers else providers.filter { provider ->
        provider.name.contains(needle, true) || visibleModels.any {
            it.providerId == provider.id &&
                (it.displayName.contains(needle, true) || it.remoteId.contains(needle, true))
        }
    }
    val colors = MaterialTheme.colorScheme

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
    ) {
        DialogSystemBars()
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("选择模型", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (onManageModels != null) {
                    TextButton(onClick = onManageModels) { Text("管理服务与模型") }
                }
            }
            if (providers.isEmpty() && routeModes.isEmpty()) {
                Text(
                    "还没有已配置的服务或模型",
                    Modifier.padding(vertical = 16.dp),
                    color = colors.onSurfaceVariant,
                )
                if (onManageModels != null) {
                    FilledTonalButton(onClick = onManageModels) { Text("添加服务与模型") }
                }
                return@Column
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                singleLine = true,
                placeholder = { Text("搜索模型、供应商或自定义模式") },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                shape = MaterialTheme.shapes.medium,
            )
            if (shownModes.isEmpty() && shownProviders.isEmpty()) {
                Text("没有匹配的配置", Modifier.padding(vertical = 12.dp), color = colors.onSurfaceVariant)
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (shownModes.isNotEmpty()) {
                    item(key = "__route_modes_header__") {
                        Text(
                            "自定义路由模式",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    items(shownModes, key = { "mode:${it.id}" }) { mode ->
                        val cases = casesByMode[mode.id].orEmpty()
                        val selected = mode.id == activeRouteModeId
                        val summary = if (cases.isEmpty()) {
                            "暂无情况"
                        } else {
                            "${cases.size} 个情况：${cases.joinToString(" / ") { it.caseName }}"
                        }
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = if (selected) colors.primaryContainer else colors.surfaceContainerLow,
                            border = if (selected) BorderStroke(1.dp, colors.primary) else null,
                        ) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onPickRouteMode(mode.id)
                                        onClose()
                                    }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.AltRoute,
                                    contentDescription = null,
                                    tint = if (selected) colors.onPrimaryContainer else colors.primary,
                                    modifier = Modifier.size(22.dp),
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        mode.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        summary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (selected) colors.onPrimaryContainer.copy(alpha = 0.8f) else colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (selected) {
                                    Icon(Icons.Outlined.CheckCircle, null, tint = colors.onPrimaryContainer)
                                }
                            }
                        }
                    }
                    item(key = "__route_modes_divider__") {
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    }
                }
                items(shownProviders, key = { it.id }) { provider ->
                    val providerMatches = needle.isNotEmpty() && provider.name.contains(needle, true)
                    ProviderFold(
                        provider = provider,
                        models = visibleModels.filter {
                            it.providerId == provider.id &&
                                (needle.isEmpty() || providerMatches || it.displayName.contains(needle, true) || it.remoteId.contains(needle, true))
                        },
                        activeModelId = if (activeRouteModeId == null) activeModelId else null,
                        expanded = openId == provider.id || needle.isNotEmpty(),
                        onToggle = { openId = if (openId == provider.id) null else provider.id },
                        onPick = { modelId ->
                            onPick(provider.id, modelId)
                            onClose()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ProviderFold(
    provider: ProviderEntity,
    models: List<ModelEntity>,
    activeModelId: String?,
    expanded: Boolean,
    onToggle: () -> Unit,
    onPick: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ModelAvatar(provider.name, 28.dp)
            Text(
                provider.name,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
        }
        if (expanded) {
            if (models.isEmpty()) {
                Text(
                    "没有可见的模型",
                    Modifier.padding(start = 38.dp, bottom = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            models.forEach { model ->
                val selected = model.id == activeModelId
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = if (selected) colors.primaryContainer else colors.surfaceContainerLow,
                    border = if (selected) BorderStroke(1.dp, colors.primary) else null,
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onPick(model.id) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                model.displayName,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (model.remoteId != model.displayName) {
                                Text(
                                    model.remoteId,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (selected) colors.onPrimaryContainer.copy(alpha = 0.8f) else colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (selected) {
                            Icon(Icons.Outlined.CheckCircle, null, tint = colors.onPrimaryContainer)
                        }
                    }
                }
            }
        }
    }
}
