package app.chatme.ui.settings

import app.chatme.ui.UiAppHost
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.chatme.core.ProviderPresets
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.deleteProvider
import app.chatme.data.resetKeys
import app.chatme.net.PROVIDER_OPENAI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ProvidersAndModelsTab(
    app: UiAppHost,
    providers: List<ProviderEntity>,
    allModels: List<ModelEntity>,
) {
    val selectedIdState = remember { mutableStateOf<String?>(null) }
    var selectedId by selectedIdState
    val selected = providers.firstOrNull { it.id == selectedId }
    val selectedPresetIdState = remember { mutableStateOf<String?>(null) }
    var selectedPresetId by selectedPresetIdState
    val selectedPreset = selectedPresetId?.let(ProviderPresets::byId)
    val nameState = remember { mutableStateOf("") }
    var name by nameState
    val urlState = remember { mutableStateOf("") }
    var url by urlState
    val keyState = remember { mutableStateOf("") }
    var key by keyState
    val kindState = remember { mutableStateOf(PROVIDER_OPENAI) }
    val noteState = remember { mutableStateOf("") }
    var note by noteState
    val presetOpenState = remember { mutableStateOf(false) }
    val busyState = remember { mutableStateOf(false) }
    var busy by busyState
    var deleting by remember { mutableStateOf(false) }
    var resetting by remember { mutableStateOf(false) }
    val modelSearchState = remember { mutableStateOf("") }
    val showHiddenState = remember { mutableStateOf(false) }
    val editingModelState = remember { mutableStateOf<ModelEntity?>(null) }
    val addingModelState = remember { mutableStateOf(false) }
    val deletingModelState = remember { mutableStateOf<ModelEntity?>(null) }
    val scope = rememberCoroutineScope()
    val epoch = remember(app.db) { app.db.admission.restored.value }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        ProviderList(
            providers, selected, selectedPreset, selectedIdState, selectedPresetIdState, nameState,
            urlState, keyState, kindState, noteState, presetOpenState, busyState, modelSearchState,
        )
        ProviderForm(
            app, scope, epoch, selected, selectedPreset, selectedIdState, selectedPresetIdState,
            nameState, urlState, keyState, kindState, noteState, busyState,
        )

        if (selected != null) {
            ProviderModelList(
                app, scope, epoch, allModels, selected, busyState, noteState, modelSearchState,
                showHiddenState, editingModelState, addingModelState, deletingModelState,
            )
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            TextButton(enabled = !busy, onClick = { deleting = true }) { Text("删除此服务（保留历史）") }
        }

        TextButton(enabled = !busy, onClick = { resetting = true }) { Text("密钥不可读？重置密钥存储") }
    }

    ModelDialogs(
        app, scope, epoch, selected, noteState, addingModelState, editingModelState, deletingModelState,
    )

    if (deleting && selected != null) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("删除供应商？") },
            text = { Text("删除配置和密钥，保留聊天及原选择；不会自动改用其他供应商。") },
            confirmButton = {
                TextButton(onClick = {
                    val id = selected.id
                    deleting = false
                    busy = true
                    scope.launch {
                        try {
                            app.db.admission.write(epoch) { deleteProvider(app.db, app.keys, id) }
                            selectedId = null; name = ""; url = ""; key = ""; note = "服务已删除，历史保留"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            note = "删除失败：${e.message}"
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("取消") } },
        )
    }

    if (resetting) {
        AlertDialog(
            onDismissRequest = { resetting = false },
            title = { Text("重置全部 API 密钥？") },
            text = { Text("仅清除本机密钥，所有供应商都需要重新填写。聊天记录和附件不会删除。") },
            confirmButton = {
                TextButton(onClick = {
                    resetting = false
                    busy = true
                    scope.launch {
                        try {
                            app.db.admission.write(epoch) { resetKeys(app.db, app.keys) }
                            key = ""; note = "密钥存储已重置，请逐个重新填写"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            note = "重置失败：${e.message}"
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("重置密钥") }
            },
            dismissButton = { TextButton(onClick = { resetting = false }) { Text("取消") } },
        )
    }
}
