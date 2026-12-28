package app.chatme.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.chatme.data.ARTIFACT_TYPE_CHECKLIST
import app.chatme.data.ArtifactEntity

@Composable
internal fun ResultCard(
    artifact: ArtifactEntity,
    onToggleChecklistItem: (artifactId: String, itemId: String) -> Unit,
    onCopyMarkdown: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (artifact.type) {
        ARTIFACT_TYPE_CHECKLIST -> ChecklistArtifactCard(
            artifact = artifact,
            onToggleItem = onToggleChecklistItem,
            onCopyMarkdown = onCopyMarkdown,
            modifier = modifier,
        )
        else -> UnsupportedArtifactCard(artifact = artifact, modifier = modifier)
    }
}

@Composable
private fun UnsupportedArtifactCard(
    artifact: ArtifactEntity,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "${artifact.title} (v${artifact.version})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
            Text(
                text = "暂不支持的产物类型：${artifact.type}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}
