package app.chatme.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.core.ProviderPreset
import app.chatme.core.ProviderPresets
import app.chatme.data.ProviderEntity
import app.chatme.net.PROVIDER_OPENAI

@OptIn(ExperimentalMaterial3Api::class)
@Composable
@NonRestartableComposable
internal fun ProviderList(
    providers: List<ProviderEntity>,
    selected: ProviderEntity?,
    selectedPreset: ProviderPreset?,
    selectedIdState: MutableState<String?>,
    selectedPresetIdState: MutableState<String?>,
    nameState: MutableState<String>,
    urlState: MutableState<String>,
    keyState: MutableState<String>,
    kindState: MutableState<String>,
    noteState: MutableState<String>,
    presetOpenState: MutableState<Boolean>,
    busyState: MutableState<Boolean>,
    modelSearchState: MutableState<String>,
) {
    var selectedId by selectedIdState
    var selectedPresetId by selectedPresetIdState
    var name by nameState
    var url by urlState
    var key by keyState
    var kind by kindState
    var note by noteState
    var presetOpen by presetOpenState
    var busy by busyState
    var modelSearch by modelSearchState

    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = selected == null,
            onClick = {
                if (!busy) {
                    selectedId = null; selectedPresetId = null; name = ""; url = ""; key = ""; kind = PROVIDER_OPENAI; note = ""; modelSearch = ""
                }
            },
            label = { Text("+ 添加新服务") },
        )
        providers.forEach { provider ->
            FilterChip(
                selected = selected?.id == provider.id,
                onClick = {
                    if (!busy) {
                        selectedId = provider.id
                        selectedPresetId = null
                        name = provider.name
                        url = provider.baseUrl
                        kind = provider.kind
                        key = ""
                        note = ""
                        modelSearch = ""
                    }
                },
                label = { Text(provider.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
    if (selected == null) {
        ExposedDropdownMenuBox(
            expanded = presetOpen,
            onExpandedChange = { if (!busy) presetOpen = it },
            Modifier.fillMaxWidth().padding(top = 8.dp),
        ) {
            OutlinedTextField(
                value = selectedPreset?.label ?: "选择服务商预设（免配置）",
                onValueChange = {},
                readOnly = true,
                enabled = !busy,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(presetOpen) },
                modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
            )
            ExposedDropdownMenu(presetOpen, { presetOpen = false }) {
                ProviderPresets.all.forEach { preset ->
                    DropdownMenuItem(
                        text = { Text(preset.label) },
                        onClick = {
                            selectedPresetId = preset.id
                            name = preset.defaultName
                            url = preset.baseUrl
                            kind = preset.kind
                            note = ""
                            presetOpen = false
                        },
                    )
                }
            }
        }
    }
}
