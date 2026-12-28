package app.chatme.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.core.ChecklistArtifactItem
import app.chatme.core.ChecklistArtifactPayload
import app.chatme.data.ArtifactEntity

@Composable
internal fun ChecklistArtifactCard(
    artifact: ArtifactEntity,
    onToggleItem: (artifactId: String, itemId: String) -> Unit,
    onCopyMarkdown: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val payload = remember(artifact.version, artifact.payloadJson) {
        runCatching { ChecklistArtifactPayload.parse(artifact.payloadJson) }.getOrNull()
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
    ) {
        if (payload == null) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = artifact.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                )
                Text(
                    text = "清单数据格式异常（v${artifact.version}），无法解析。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                )
            }
            return@Surface
        }

        val requiredItems = remember(payload) {
            payload.items.filter { it.category == ChecklistArtifactItem.CATEGORY_REQUIRED }
        }
        val extraItems = remember(payload) {
            payload.items.filter { it.category != ChecklistArtifactItem.CATEGORY_REQUIRED }
        }

        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CheckCircle,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = payload.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "v${artifact.version} · 已完成 ${payload.doneCount}/${payload.items.size}",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = { onCopyMarkdown(payload.toMarkdown()) },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "复制清单 Markdown",
                        modifier = Modifier.size(16.dp),
                        tint = colors.onSurfaceVariant,
                    )
                }
            }

            if (requiredItems.isNotEmpty()) {
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                ChecklistSection(
                    heading = "通知要求",
                    items = requiredItems,
                    onToggle = { itemId -> onToggleItem(artifact.artifactId, itemId) },
                )
            }
            if (extraItems.isNotEmpty()) {
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                ChecklistSection(
                    heading = "额外建议",
                    items = extraItems,
                    onToggle = { itemId -> onToggleItem(artifact.artifactId, itemId) },
                )
            }
        }
    }
}

@Composable
private fun ChecklistSection(
    heading: String,
    items: List<ChecklistArtifactItem>,
    onToggle: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = heading,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = colors.primary,
        )
        items.forEach { item ->
            ChecklistRow(item = item, onToggle = { onToggle(item.id) })
        }
    }
}

@Composable
private fun ChecklistRow(
    item: ChecklistArtifactItem,
    onToggle: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val meta = remember(item.priority, item.due) {
        buildList {
            item.priority?.takeIf { it.isNotBlank() }?.let { add("优先级：$it") }
            item.due?.takeIf { it.isNotBlank() }?.let { add("截止：$it") }
        }.joinToString(" · ")
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .semantics(mergeDescendants = true) {
                contentDescription = "${if (item.done) "已完成" else "未完成"}：${item.text}"
            }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Checkbox(
            checked = item.done,
            onCheckedChange = { onToggle() },
            modifier = Modifier.size(24.dp),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(top = 2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = item.text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (item.done) colors.onSurfaceVariant else colors.onSurface,
                textDecoration = if (item.done) TextDecoration.LineThrough else TextDecoration.None,
            )
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}
