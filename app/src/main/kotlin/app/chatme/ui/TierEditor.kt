package app.chatme.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.chatme.data.ModelTier
import java.util.UUID

@Composable
internal fun TierEditor(tiers: List<ModelTier>, defaultId: String?, remoteIds: List<String>, base: String,
    enabled: Boolean, onChange: (List<ModelTier>) -> Unit, onDefault: (String) -> Unit) {
    if (tiers.isEmpty()) return
    val targets = (remoteIds + base.trim()).filter { it.isNotEmpty() }.distinct().map { it to it }
    tiers.forEach { tier ->
        key(tier.id) {
            OutlinedCard {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(tier.name, { value ->
                        onChange(tiers.map { if (it.id == tier.id) it.copy(name = value) else it })
                    }, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true, label = { Text("档位名称") })
                    ChoiceMenu(tier.remoteId.ifEmpty { "选择绑定模型" }, targets, enabled) { target ->
                        onChange(tiers.map { if (it.id == tier.id) it.copy(remoteId = target) else it })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = tier.id == defaultId, onClick = { onDefault(tier.id) }, enabled = enabled)
                        Text("默认档位", Modifier.weight(1f))
                        TextButton(onClick = { onChange(tiers.filterNot { it.id == tier.id }) }, enabled = enabled) { Text("删除") }
                    }
                }
            }
        }
    }
    TextButton(onClick = { onChange(tiers + ModelTier(UUID.randomUUID().toString(), "", "")) }, enabled = enabled) { Text("添加档位") }
}
