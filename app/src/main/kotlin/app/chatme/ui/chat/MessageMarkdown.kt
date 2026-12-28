package app.chatme.ui.chat

import app.chatme.markdown.MdBlock
import app.chatme.markdown.parseMarkdown
import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.conflate
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val markdownCache = LruCache<String, List<MdBlock>>(128)

internal fun parseMarkdownCached(text: String, cacheable: Boolean): List<MdBlock> {
    markdownCache.get(text)?.let { return it }
    val parsed = parseMarkdown(text)
    if (cacheable) markdownCache.put(text, parsed)
    return parsed
}

internal fun markdownCacheSizeForTest(): Int = markdownCache.size()
internal fun clearMarkdownCachesForTest() {
    markdownCache.evictAll()
    highlightCache.evictAll()
    mathCache.evictAll()
}

@Composable
internal fun MessageMarkdown(
    text: String,
    onCopyCode: (String) -> Unit,
    modifier: Modifier = Modifier,
    streaming: Boolean = false,
) {
    if (text.isEmpty()) return
    val cacheable = !streaming
    var blocks by remember { mutableStateOf(markdownCache.get(text)) }
    val latest by rememberUpdatedState(text)
    LaunchedEffect(cacheable) {
        snapshotFlow { latest }.conflate().collect { source ->
            blocks = withContext(Dispatchers.Default) { parseMarkdownCached(source, cacheable) }
        }
    }
    val current = blocks
    if (current == null) {
        SelectionContainer {
            Text(text, modifier = modifier.fillMaxWidth())
        }
        return
    }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        current.forEach { block ->
            MdBlockView(block = block, onCopyCode = onCopyCode, cacheable = cacheable)
        }
    }
}

@Composable
private fun MdBlockView(block: MdBlock, onCopyCode: (String) -> Unit, cacheable: Boolean) {
    val bodyStyle = MaterialTheme.typography.bodyLarge
    when (block) {
        is MdBlock.Heading -> {
            val size = when (block.level) {
                1 -> 22.sp
                2 -> 19.sp
                3 -> 17.sp
                else -> 15.sp
            }
            InlineFlowText(
                inlines = block.inlines,
                style = bodyStyle.copy(fontSize = size, fontWeight = FontWeight.Bold, lineHeight = (size.value + 6f).sp),
                cacheable = cacheable,
            )
        }
        is MdBlock.Paragraph -> InlineFlowText(inlines = block.inlines, style = bodyStyle, cacheable = cacheable)
        is MdBlock.CodeBlock -> CodeBlockCard(language = block.language, code = block.code, onCopy = { onCopyCode(block.code) }, cacheable = cacheable)
        is MdBlock.MathBlock -> BlockMathView(latex = block.latex, cacheable = cacheable)
        is MdBlock.BlockQuote -> {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f), RoundedCornerShape(4.dp))
                    .padding(start = 8.dp, top = 6.dp, end = 8.dp, bottom = 6.dp),
            ) {
                Box(
                    Modifier
                        .width(3.dp)
                        .height(20.dp)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    block.blocks.forEach { child -> MdBlockView(child, onCopyCode, cacheable) }
                }
            }
        }
        is MdBlock.BulletList -> {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                block.items.forEach { itemBlocks ->
                    Row(Modifier.fillMaxWidth().padding(start = 4.dp)) {
                        Text("• ", style = bodyStyle)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            itemBlocks.forEach { child -> MdBlockView(child, onCopyCode, cacheable) }
                        }
                    }
                }
            }
        }
        is MdBlock.OrderedList -> {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                block.items.forEachIndexed { idx, itemBlocks ->
                    Row(Modifier.fillMaxWidth().padding(start = 4.dp)) {
                        Text("${block.start + idx}. ", style = bodyStyle)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            itemBlocks.forEach { child -> MdBlockView(child, onCopyCode, cacheable) }
                        }
                    }
                }
            }
        }
        is MdBlock.Table -> TableView(block, cacheable)
        MdBlock.ThematicBreak -> HorizontalDivider(Modifier.padding(vertical = 4.dp))
    }
}

@Composable
private fun TableView(table: MdBlock.Table, cacheable: Boolean) {
    val borderColor = MaterialTheme.colorScheme.outlineVariant
    val headerBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
    val colCount = maxOf(table.headers.size, table.rows.maxOfOrNull { it.size } ?: 0)
    if (colCount == 0) return
    Column(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .border(1.dp, borderColor, RoundedCornerShape(6.dp)),
    ) {
        if (table.headers.isNotEmpty()) {
            Row(Modifier.background(headerBg)) {
                for (c in 0 until colCount) {
                    Box(Modifier.width(120.dp).border(0.5.dp, borderColor).padding(8.dp)) {
                        InlineFlowText(
                            inlines = table.headers.getOrElse(c) { emptyList() },
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            cacheable = cacheable,
                        )
                    }
                }
            }
        }
        table.rows.forEach { row ->
            Row {
                for (c in 0 until colCount) {
                    Box(Modifier.width(120.dp).border(0.5.dp, borderColor).padding(8.dp)) {
                        InlineFlowText(
                            inlines = row.getOrElse(c) { emptyList() },
                            style = MaterialTheme.typography.bodyMedium,
                            cacheable = cacheable,
                        )
                    }
                }
            }
        }
    }
}
