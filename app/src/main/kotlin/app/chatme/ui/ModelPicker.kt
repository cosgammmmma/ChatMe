package app.chatme.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.chatme.ChatMeApp
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity

@Composable
fun ModelPicker(
    app: ChatMeApp,
    activeRouteModeId: String? = null,
    activeModelId: String? = null,
    onClose: () -> Unit,
    onPick: (String, String) -> Unit,
    onPickRouteMode: (String) -> Unit = {},
) {
    val providers by app.db.providers().observe().collectAsState(emptyList())
    val models by app.db.models().observeAll().collectAsState(emptyList())
    val routeModes by app.db.routes().observeModes().collectAsState(emptyList())
    val allRouteCases by app.db.routes().observeAllCases().collectAsState(emptyList())
    var query by remember { mutableStateOf("") }
    var openId by remember { mutableStateOf<String?>(null) }
    val needle = query.trim()
    val visibleModels = remember(models) { models.filter { !it.removed && !it.hidden } }
    val casesByMode = remember(allRouteCases) { allRouteCases.groupBy { it.modeId }.mapValues { it.value.sortedBy { c -> c.position } } }
    val modelsById = remember(models) { models.associateBy { it.id } }
    val shownModes = if (needle.isEmpty()) routeModes else routeModes.filter { mode ->
        val cases = casesByMode[mode.id].orEmpty()
        mode.name.contains(needle, true) || cases.any { rc ->
            rc.caseName.contains(needle, true) ||
                modelsById[rc.modelId]?.displayName?.contains(needle, true) == true
        }
    }
    val shownProviders = if (needle.isEmpty()) providers else providers.filter { provider ->
        visibleModels.any {
            it.providerId == provider.id &&
                (it.displayName.contains(needle, true) || it.remoteId.contains(needle, true))
        }
    }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        androidx.compose.foundation.layout.Box(
            Modifier
                .fillMaxSize()
                .zIndex(1f)
                .background(Color.Black.copy(alpha = 0.32f))
                .clickable { onClose() },
        )
        Surface(
            Modifier
                .align(Alignment.CenterStart)
                .zIndex(2f)
                .fillMaxWidth(0.88f)
                .widthIn(max = 320.dp)
                .fillMaxHeight(),
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(12.dp)) {
                OutlinedTextField(
                    query,
                    { query = it },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("搜索模型或自定义模式") },
                    shape = RoundedCornerShape(12.dp),
                )
                if (providers.isEmpty() && routeModes.isEmpty()) {
                    Text("还没有服务。先点右上角添加。", Modifier.padding(top = 16.dp))
                }
                LazyColumn(Modifier.padding(top = 8.dp)) {
                    if (shownModes.isNotEmpty()) {
                        item(key = "__route_modes_header__") {
                            Text(
                                "自定义模式",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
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
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onPickRouteMode(mode.id)
                                        onClose()
                                    }
                                    .padding(vertical = 8.dp, horizontal = 4.dp),
                            ) {
                                Text(
                                    text = if (selected) "✓ ${mode.name}" else mode.name,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = summary,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        item(key = "__route_modes_divider__") {
                            HorizontalDivider(Modifier.padding(vertical = 6.dp))
                        }
                    }
                    items(shownProviders, key = { it.id }) { provider ->
                        ProviderFold(
                            provider = provider,
                            models = visibleModels.filter {
                                it.providerId == provider.id &&
                                    (needle.isEmpty() || it.displayName.contains(needle, true) || it.remoteId.contains(needle, true))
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
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(provider.name, Modifier.weight(1f))
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
        }
        if (expanded) {
            if (models.isEmpty()) Text("没有可见的模型", Modifier.padding(start = 12.dp, bottom = 8.dp))
            models.forEach { model ->
                val selected = model.id == activeModelId
                Text(
                    if (selected) "✓ ${model.displayName}" else model.displayName,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(model.id) }
                        .padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
                )
            }
        }
    }
}
