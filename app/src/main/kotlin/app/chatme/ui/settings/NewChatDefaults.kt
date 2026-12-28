package app.chatme.ui.settings

import app.chatme.ui.UiAppHost
import app.chatme.ui.common.ModelPicker
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.data.ChatDefaults
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteModeEntity
import app.chatme.data.chatDefaults
import app.chatme.data.gearsOf
import app.chatme.data.saveChatDefaults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun NewChatDefaults(app: UiAppHost, providers: List<ProviderEntity>, models: List<ModelEntity>,
                            modes: List<RouteModeEntity>, cases: List<RouteCaseEntity>) {
    val rows by remember(app) { app.db.settings().observeDefaults() }.collectAsState(null)
    val saved = rows?.chatDefaults() ?: return
    var draft by remember(saved) { mutableStateOf(saved) }
    var picker by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val epoch = remember(app.db) { app.db.admission.restored.value }
    val route = cases.firstOrNull { it.id == draft.caseId }
    val mode = modes.firstOrNull { it.id == route?.modeId }
    val model = models.firstOrNull { it.id == (route?.modelId ?: draft.modelId) && !it.hidden && !it.removed }
    val provider = providers.firstOrNull { it.id == model?.providerId }
    val valid = draft.inherit || (model != null && provider != null && (route?.effort ?: draft.effort) in gearsOf(model) &&
        (draft.caseId.isEmpty() || mode != null))
    fun select(next: ChatDefaults) {
        draft = next
        note = ""
        menu = false
    }
    Text("新对话默认模型", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    Text("选「无」时继承上次对话的模型、档位或路由。生成参数使用本页的全局设置。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { picker = true }, modifier = Modifier.weight(1f)) {
            Text(when {
                draft.inherit -> "无 · 继承上次对话"
                mode != null -> "路由 · ${mode.name}"
                model != null -> "${provider?.name.orEmpty()} · ${model.displayName}"
                else -> "默认模型不可用，请重选"
            }, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = { select(ChatDefaults()) }, enabled = !draft.inherit) { Text("无") }
    }
    if (picker) ModelPicker(app, activeRouteModeId = mode?.id, activeProviderId = provider?.id,
        activeModelId = model?.id, onClose = { picker = false },
        onPick = { _, id -> select(ChatDefaults(id, gearsOf(models.firstOrNull { it.id == id }).first())) },
        onPickRouteMode = { id ->
            val first = cases.firstOrNull { it.modeId == id }
            if (first == null) note = "该路由还没有配置情况" else select(ChatDefaults(caseId = first.id))
        })
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (!draft.inherit) Box(Modifier.weight(1f)) {
            OutlinedButton(onClick = { menu = true }) {
                Text(if (route != null) "情况：${route.caseName}" else "档位：${draft.effort}", maxLines = 1)
            }
            DropdownMenu(menu, { menu = false }) {
                if (mode != null) cases.filter { it.modeId == mode.id }.forEach { item ->
                    DropdownMenuItem(text = { Text("${item.caseName} · ${item.effort}") },
                        onClick = { select(ChatDefaults(caseId = item.id)) })
                } else gearsOf(model).forEach { effort ->
                    DropdownMenuItem(text = { Text(effort) }, onClick = { select(draft.copy(effort = effort)) })
                }
            }
        }
        Button(enabled = valid && draft != saved, onClick = {
            scope.launch {
                try {
                    app.db.admission.write(epoch) { saveChatDefaults(app.db, draft) }
                    note = "已保存，下次新建对话时生效"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IllegalStateException) {
                    note = "保存失败：${e.message}"
                } catch (e: android.database.SQLException) {
                    note = "保存失败：${e.message}"
                }
            }
        }) { Text("保存默认配置") }
    }
    if (!valid) Text("模型或档位不可用，请重选", color = MaterialTheme.colorScheme.error)
    else if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
    HorizontalDivider(Modifier.padding(vertical = 16.dp))
}
