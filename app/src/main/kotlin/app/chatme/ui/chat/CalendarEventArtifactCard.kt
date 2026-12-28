package app.chatme.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.chatme.core.CalendarEventArtifactPayload
import app.chatme.data.ArtifactEntity
import app.chatme.ui.common.ChatCardSurface

@Composable
internal fun CalendarEventArtifactCard(artifact: ArtifactEntity, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val event = remember(artifact.payloadJson) {
        runCatching { CalendarEventArtifactPayload.parse(artifact.payloadJson) }.getOrNull()
    }
    ChatCardSurface(modifier, MaterialTheme.colorScheme) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(event?.title ?: artifact.title, style = MaterialTheme.typography.titleSmall)
            if (event == null) {
                Text("日历事件数据格式异常", color = MaterialTheme.colorScheme.error)
            } else {
                Text(event.timeRange(), style = MaterialTheme.typography.bodyMedium)
                event.location?.takeIf { it.isNotBlank() }?.let { Text("地点：$it") }
                event.description?.takeIf { it.isNotBlank() }?.let { Text(it) }
                TextButton(onClick = { context.openArtifact(buildCalendarInsertIntent(event)) }) { Text("加入日历") }
            }
        }
    }
}
