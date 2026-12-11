package app.chatme.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.chatme.ChatMeApp
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity

@Composable
fun ModelPicker(app: ChatMeApp, onClose: () -> Unit, onPick: (String, String) -> Unit) {
    val providers by app.db.providers().observe().collectAsState(emptyList())
    var models by remember { mutableStateOf<List<ModelEntity>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var openId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(providers.map { it.id }) {
        models = providers.flatMap { app.db.models().forProvider(it.id) }
    }
    val needle = query.trim()
    val shown = if (needle.isEmpty()) providers else providers.filter { provider ->
        models.any { it.providerId == provider.id && !it.removed && it.displayName.contains(needle, true) }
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
                .width(320.dp)
                .fillMaxHeight(),
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                OutlinedTextField(
                    query,
                    { query = it },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("搜索模型") },
                    shape = RoundedCornerShape(12.dp),
                )
                if (providers.isEmpty()) {
                    Text("还没有服务。先点右上角添加。", Modifier.padding(top = 16.dp))
                }
                LazyColumn(Modifier.padding(top = 8.dp)) {
                    items(shown, key = { it.id }) { provider ->
                        ProviderFold(
                            provider,
                            models.filter { it.providerId == provider.id && !it.removed && (needle.isEmpty() || it.displayName.contains(needle, true)) },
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
            if (models.isEmpty()) Text("没有匹配的模型", Modifier.padding(start = 12.dp, bottom = 8.dp))
            models.forEach { model ->
                Text(
                    model.displayName,
                    Modifier
                        .fillMaxWidth()
                        .clickable { onPick(model.id) }
                        .padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
                )
            }
        }
    }
}
