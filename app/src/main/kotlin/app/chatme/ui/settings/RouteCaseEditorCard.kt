package app.chatme.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.gearsOf

internal data class EditableRouteCase(
    val id: String?,
    val caseName: String,
    val providerId: String,
    val modelId: String,
    val effort: String,
)

@Composable
internal fun RouteCaseEditorCard(
    index: Int,
    total: Int,
    item: EditableRouteCase,
    providers: List<ProviderEntity>,
    usableModels: List<ModelEntity>,
    enabled: Boolean,
    onChange: (EditableRouteCase) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
) {
    var providerMenu by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }
    var effortMenu by remember { mutableStateOf(false) }
    val provider = providers.firstOrNull { it.id == item.providerId }
    val providerModels = remember(usableModels, item.providerId) {
        usableModels.filter { it.providerId == item.providerId }
    }
    val model = providerModels.firstOrNull { it.id == item.modelId }
    val gears = gearsOf(model)

    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("情况 ${index + 1}", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                Row {
                    IconButton(onClick = onMoveUp, enabled = enabled && index > 0, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.ArrowUpward, "上移", Modifier.size(16.dp))
                    }
                    IconButton(onClick = onMoveDown, enabled = enabled && index < total - 1, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.ArrowDownward, "下移", Modifier.size(16.dp))
                    }
                    if (total > 1) {
                        IconButton(onClick = onRemove, enabled = enabled, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Delete, "移除情况", Modifier.size(16.dp))
                        }
                    }
                }
            }
            OutlinedTextField(
                value = item.caseName,
                onValueChange = { onChange(item.copy(caseName = it)) },
                label = { Text("情况名（如 low / high / max）") },
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
            Box(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                OutlinedButton(
                    onClick = { providerMenu = true },
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "服务：${provider?.name ?: "请选择供应商"}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                DropdownMenu(providerMenu, { providerMenu = false }) {
                    providers.forEach { p ->
                        DropdownMenuItem(
                            text = { Text(p.name) },
                            onClick = {
                                providerMenu = false
                                val firstM = usableModels.firstOrNull { it.providerId == p.id }
                                onChange(
                                    item.copy(
                                        providerId = p.id,
                                        modelId = firstM?.id.orEmpty(),
                                        effort = gearsOf(firstM).first(),
                                    ),
                                )
                            },
                        )
                    }
                }
            }
            Box(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                OutlinedButton(
                    onClick = { modelMenu = true },
                    enabled = enabled && providerModels.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "模型：${model?.displayName ?: if (providerModels.isEmpty()) "该服务暂无模型" else "请选择模型"}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                DropdownMenu(modelMenu, { modelMenu = false }) {
                    providerModels.forEach { m ->
                        DropdownMenuItem(
                            text = { Text("${m.displayName} (${m.remoteId})") },
                            onClick = {
                                modelMenu = false
                                val targetGears = gearsOf(m)
                                val nextEffort = if (item.effort in targetGears) item.effort else targetGears.first()
                                onChange(item.copy(modelId = m.id, effort = nextEffort))
                            },
                        )
                    }
                }
            }
            Box(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                OutlinedButton(
                    onClick = { effortMenu = true },
                    enabled = enabled && model != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("档位：${item.effort}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DropdownMenu(effortMenu, { effortMenu = false }) {
                    gears.forEach { gear ->
                        DropdownMenuItem(
                            text = { Text(gear) },
                            onClick = {
                                effortMenu = false
                                onChange(item.copy(effort = gear))
                            },
                        )
                    }
                }
            }
        }
    }
}
