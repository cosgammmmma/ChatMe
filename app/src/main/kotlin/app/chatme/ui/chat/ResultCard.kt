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
import app.chatme.data.ARTIFACT_TYPE_DRAFT
import app.chatme.data.ARTIFACT_TYPE_CALENDAR_EVENT
import app.chatme.data.ArtifactEntity

private typealias ArtifactCard = @Composable (ArtifactEntity, (String, String) -> Unit, (String) -> Unit, Modifier) -> Unit

private val checklistCard: ArtifactCard = { artifact, toggle, copy, modifier ->
    ChecklistArtifactCard(artifact, toggle, copy, modifier)
}
private val draftCard: ArtifactCard = { artifact, _, copy, modifier ->
    DraftArtifactCard(artifact, copy, modifier)
}
private val calendarCard: ArtifactCard = { artifact, _, _, modifier ->
    CalendarEventArtifactCard(artifact, modifier)
}
private val artifactCards = mapOf(
    ARTIFACT_TYPE_CHECKLIST to checklistCard,
    ARTIFACT_TYPE_DRAFT to draftCard,
    ARTIFACT_TYPE_CALENDAR_EVENT to calendarCard,
)

@Composable
internal fun ResultCard(
    artifact: ArtifactEntity,
    onToggleChecklistItem: (artifactId: String, itemId: String) -> Unit,
    onCopyMarkdown: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val card = artifactCards[artifact.type]
    if (card == null) {
        UnsupportedArtifactCard(artifact = artifact, modifier = modifier)
    } else {
        card(artifact, onToggleChecklistItem, onCopyMarkdown, modifier)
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
