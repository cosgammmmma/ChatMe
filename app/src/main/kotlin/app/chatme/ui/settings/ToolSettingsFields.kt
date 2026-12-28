package app.chatme.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.capability.ToolSettingField

@Composable
internal fun ToolSettingsFields(fields: List<ToolSettingField>, selected: Set<String>, enabled: Boolean, toggle: (String) -> Unit) {
    fields.forEach { field ->
        val checked = field.id in selected
        Row(
            Modifier.fillMaxWidth().toggleable(checked, enabled, Role.Switch) { toggle(field.id) }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(field.label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(field.description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Switch(checked, onCheckedChange = null, enabled = enabled)
        }
    }
}
