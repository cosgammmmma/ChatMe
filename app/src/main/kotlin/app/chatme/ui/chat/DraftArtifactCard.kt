package app.chatme.ui.chat

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.chatme.core.DraftArtifactPayload
import app.chatme.data.ArtifactEntity
import app.chatme.ui.common.ChatCardSurface

@Composable
internal fun DraftArtifactCard(artifact: ArtifactEntity, onCopyMarkdown: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val draft = remember(artifact.payloadJson) { runCatching { DraftArtifactPayload.parse(artifact.payloadJson) }.getOrNull() }
    ChatCardSurface(modifier, MaterialTheme.colorScheme) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(draft?.title ?: artifact.title, style = MaterialTheme.typography.titleSmall)
            if (draft == null) {
                Text("草稿数据格式异常", color = MaterialTheme.colorScheme.error)
            } else {
                Text(draft.body, style = MaterialTheme.typography.bodyMedium)
                Row {
                    TextButton(onClick = { onCopyMarkdown(draft.body) }) { Text("复制") }
                    TextButton(onClick = {
                        context.openArtifact(Intent.createChooser(buildShareTextIntent(draft.title, draft.body), "分享草稿"))
                    }) { Text("分享") }
                }
            }
        }
    }
}
