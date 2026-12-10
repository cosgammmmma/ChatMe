package app.chatme.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.chatme.ChatMeApp
import app.chatme.data.ModelEntity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPicker(app: ChatMeApp, onClose: () -> Unit, onPick: (String, String) -> Unit) {
    val providers by app.db.providers().observe().collectAsState(emptyList())
    var models by remember { mutableStateOf<List<ModelEntity>>(emptyList()) }
    LaunchedEffect(providers.map { it.id }) {
        models = providers.flatMap { app.db.models().forProvider(it.id) }
    }
    val names = providers.associate { it.id to it.name }
    ModalBottomSheet(onDismissRequest = onClose) {
        LazyColumn {
            if (providers.isEmpty()) {
                item { Text("还没有服务。先到设置里添加。", Modifier.padding(16.dp)) }
            }
            items(models.filter { !it.removed }, key = { it.id }) { model ->
                Text(
                    "${names[model.providerId].orEmpty()} · ${model.displayName}  ${visionLabel(model.vision)}",
                    Modifier.fillMaxWidth().clickable {
                        onPick(model.providerId, model.id)
                        onClose()
                    }.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
    }
}

private fun visionLabel(vision: String) = when (vision) {
    "YES" -> "可看图"
    "NO" -> "仅文字"
    else -> "看图未确认"
}
