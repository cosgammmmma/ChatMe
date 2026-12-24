package app.chatme.ui

import app.chatme.markdown.HighlightSpan
import app.chatme.markdown.MAX_MATH_CHARS
import app.chatme.markdown.MdBlock
import app.chatme.markdown.MdInline
import app.chatme.markdown.highlightCodeSpans
import app.chatme.markdown.parseMarkdown
import app.chatme.markdown.safeExternalLinkUrl
import android.content.Context
import android.util.LruCache
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.conflate
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.ratex.DisplayList
import io.ratex.RaTeXEngine
import io.ratex.RaTeXFontLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil

internal sealed interface MathRenderResult {
    data class Ready(val displayList: DisplayList) : MathRenderResult {
        fun renderer(fontSizePx: Float) = io.ratex.RaTeXRenderer(displayList, fontSizePx, RaTeXFontLoader::getTypeface)
    }
    data class Failed(val reason: String) : MathRenderResult
}

private val markdownCache = LruCache<String, List<MdBlock>>(128)
private val highlightCache = LruCache<String, AnnotatedString>(128)
private val mathCache = LruCache<String, MathRenderResult>(256)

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

internal suspend fun renderLatexCached(
    context: Context,
    latex: String,
    displayMode: Boolean,
    colorArgb: Int,
    cacheable: Boolean = true,
): MathRenderResult {
    val trimmed = latex.trim()
    if (trimmed.isEmpty()) return MathRenderResult.Failed("公式为空")
    if (trimmed.length > MAX_MATH_CHARS) return MathRenderResult.Failed("公式超过长度限制")
    val key = "$displayMode|$colorArgb|$trimmed"
    mathCache.get(key)?.let { return it }
    val result = withContext(Dispatchers.Default) {
        try {
            RaTeXFontLoader.ensureLoaded(context.applicationContext)
            MathRenderResult.Ready(RaTeXEngine.parseBlocking(trimmed, displayMode, colorArgb))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MathRenderResult.Failed(e.message ?: "公式语法错误")
        }
    }
    if (cacheable) mathCache.put(key, result)
    return result
}

@Composable
internal fun ReasoningCard(
    reasoning: String,
    streaming: Boolean,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        modifier = modifier.fillMaxWidth().padding(bottom = 6.dp),
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        expanded = !expanded
                        if (expanded) onExpand()
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = when {
                        expanded -> "思考过程 · 双击正文收起"
                        streaming -> "思考过程（思考中…）"
                        else -> "思考过程（${reasoning.length} 字符）"
                    },
                    color = mutedColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "收起思考过程" else "展开思考过程",
                    tint = mutedColor,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (expanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                SelectionContainer(Modifier.pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { expanded = false })
                }) {
                    Text(
                        text = reasoning,
                        color = mutedColor,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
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
private fun CodeBlockCard(
    language: String,
    code: String,
    onCopy: () -> Unit,
    cacheable: Boolean,
) {
    val darkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val cacheKey = "$darkTheme|$language|$code"
    var highlighted by remember(cacheKey) { mutableStateOf(highlightCache.get(cacheKey)) }
    LaunchedEffect(cacheKey, cacheable) {
        val current = highlighted
        if (current == null) {
            val styled = withContext(Dispatchers.Default) {
                val spans = highlightCodeSpans(code, language, darkTheme)
                buildAnnotatedString {
                    append(code)
                    spans.forEach { span ->
                        addStyle(
                            SpanStyle(
                                color = span.rgb?.let { Color(it or (0xFF shl 24)) } ?: Color.Unspecified,
                                fontWeight = if (span.bold) FontWeight.Bold else null,
                            ),
                            span.start,
                            span.end,
                        )
                    }
                }
            }
            if (cacheable) highlightCache.put(cacheKey, styled)
            highlighted = styled
        } else if (cacheable && highlightCache.get(cacheKey) == null) {
            highlightCache.put(cacheKey, current)
        }
    }
    val bgColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
    val borderColor = MaterialTheme.colorScheme.outlineVariant
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 10.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = language.ifBlank { "代码" },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
            )
            TextButton(onClick = onCopy) {
                Icon(Icons.Default.ContentCopy, null, Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("复制代码", fontSize = 12.sp)
            }
        }
        SelectionContainer {
            Text(
                text = highlighted ?: AnnotatedString(code),
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp),
            )
        }
    }
}

@Composable
private fun BlockMathView(latex: String, cacheable: Boolean) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val textColor = MaterialTheme.colorScheme.onSurface
    val colorArgb = textColor.toArgb()
    val fontSizePx = with(density) { 18.sp.toPx() }
    var state by remember(latex, colorArgb) { mutableStateOf<MathRenderResult?>(null) }

    LaunchedEffect(latex, colorArgb, cacheable) {
        state = renderLatexCached(context, latex, displayMode = true, colorArgb = colorArgb, cacheable = cacheable)
    }

    when (val current = state) {
        is MathRenderResult.Ready -> {
            val renderer = remember(current.displayList, fontSizePx) {
                current.renderer(fontSizePx)
            }
            val widthDp = with(density) { ceil(renderer.widthPx.toDouble()).toFloat().coerceAtLeast(1f).toDp() }
            val heightDp = with(density) { ceil(renderer.totalHeightPx.toDouble()).toFloat().coerceAtLeast(1f).toDp() }
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Canvas(Modifier.size(width = widthDp, height = heightDp)) {
                    drawIntoCanvas { canvas ->
                        renderer.draw(canvas.nativeCanvas)
                    }
                }
            }
        }
        is MathRenderResult.Failed -> {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f))
                    .padding(10.dp),
            ) {
                Text(
                    "公式解析失败，已显示原文",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SelectionContainer {
                    Text(
                        "\$\$$latex\$\$",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        modifier = Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp),
                    )
                }
            }
        }
        null -> {
            Text(
                "\$\$$latex\$\$",
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun InlineFlowText(inlines: List<MdInline>, style: TextStyle, cacheable: Boolean) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val uriHandler = LocalUriHandler.current
    val textColor = MaterialTheme.colorScheme.onSurface
    val colorArgb = textColor.toArgb()
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    val linkColor = MaterialTheme.colorScheme.primary
    val fontSize: TextUnit = if (style.fontSize == TextUnit.Unspecified) 15.sp else style.fontSize
    val fontSizePx = with(density) { fontSize.toPx() }

    val inlineFormulas = remember(inlines) { collectInlineMathFormulas(inlines) }
    var parsedMath by remember(colorArgb) {
        mutableStateOf<Map<String, MathRenderResult>>(emptyMap())
    }
    LaunchedEffect(inlineFormulas, colorArgb, cacheable) {
        val loaded = LinkedHashMap<String, MathRenderResult>(inlineFormulas.size)
        for (latex in inlineFormulas) {
            loaded[latex] = parsedMath[latex] ?: renderLatexCached(context, latex, displayMode = false, colorArgb = colorArgb, cacheable = cacheable)
        }
        parsedMath = loaded
    }

    val inlineContent = remember(inlineFormulas, parsedMath, fontSizePx) {
        val map = LinkedHashMap<String, InlineTextContent>()
        inlineFormulas.forEachIndexed { idx, latex ->
            val ready = parsedMath[latex] as? MathRenderResult.Ready ?: return@forEachIndexed
            val renderer = ready.renderer(fontSizePx)
            val widthSp = with(density) { ceil(renderer.widthPx.toDouble()).toFloat().coerceAtLeast(1f).toSp() }
            val heightSp = with(density) { ceil(renderer.totalHeightPx.toDouble()).toFloat().coerceAtLeast(1f).toSp() }
            val id = "math_$idx"
            map[id] = InlineTextContent(
                placeholder = Placeholder(
                    width = widthSp,
                    height = heightSp,
                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                ),
            ) {
                Canvas(Modifier.size(
                    width = with(density) { ceil(renderer.widthPx.toDouble()).toFloat().coerceAtLeast(1f).toDp() },
                    height = with(density) { ceil(renderer.totalHeightPx.toDouble()).toFloat().coerceAtLeast(1f).toDp() },
                )) {
                    drawIntoCanvas { canvas ->
                        val scale = if (renderer.widthPx > 0f && size.width < renderer.widthPx) {
                            size.width / renderer.widthPx
                        } else {
                            1f
                        }
                        canvas.nativeCanvas.save()
                        if (scale < 1f) canvas.nativeCanvas.scale(scale, scale)
                        renderer.draw(canvas.nativeCanvas)
                        canvas.nativeCanvas.restore()
                    }
                }
            }
        }
        map
    }

    val formulaIds = remember(inlineFormulas) {
        inlineFormulas.mapIndexed { idx, latex -> latex to "math_$idx" }.toMap()
    }
    val openUrl: (String) -> Unit = remember(uriHandler, context) {
        { url ->
            try {
                uriHandler.openUri(url)
            } catch (_: Exception) {
                Toast.makeText(context, "无法打开链接：$url", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val annotated = remember(inlines, parsedMath, codeBg, linkColor, openUrl) {
        buildAnnotatedString {
            appendInlines(inlines, codeBg, linkColor, formulaIds, parsedMath, openUrl)
        }
    }

    SelectionContainer {
        Text(
            text = annotated,
            style = style,
            inlineContent = inlineContent,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun collectInlineMathFormulas(inlines: List<MdInline>): List<String> {
    val found = LinkedHashSet<String>()
    fun walk(list: List<MdInline>) {
        list.forEach { item ->
            when (item) {
                is MdInline.Math -> found.add(item.latex)
                is MdInline.Strong -> walk(item.children)
                is MdInline.Emphasis -> walk(item.children)
                is MdInline.Strikethrough -> walk(item.children)
                is MdInline.Link -> walk(item.text)
                else -> Unit
            }
        }
    }
    walk(inlines)
    return found.toList()
}

private fun AnnotatedString.Builder.appendInlines(
    inlines: List<MdInline>,
    codeBg: Color,
    linkColor: Color,
    formulaIds: Map<String, String>,
    parsedMath: Map<String, MathRenderResult>,
    onOpenUrl: (String) -> Unit,
) {
    for (item in inlines) {
        when (item) {
            is MdInline.Text -> append(item.value)
            is MdInline.Strong -> {
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                appendInlines(item.children, codeBg, linkColor, formulaIds, parsedMath, onOpenUrl)
                pop()
            }
            is MdInline.Emphasis -> {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                appendInlines(item.children, codeBg, linkColor, formulaIds, parsedMath, onOpenUrl)
                pop()
            }
            is MdInline.Strikethrough -> {
                pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                appendInlines(item.children, codeBg, linkColor, formulaIds, parsedMath, onOpenUrl)
                pop()
            }
            is MdInline.Code -> {
                pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg))
                append(item.value)
                pop()
            }
            is MdInline.Link -> {
                val safeUrl = safeExternalLinkUrl(item.destination)
                if (safeUrl != null) {
                    withLink(
                        LinkAnnotation.Url(
                            url = safeUrl,
                            styles = TextLinkStyles(
                                style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
                            ),
                            linkInteractionListener = { onOpenUrl(safeUrl) },
                        ),
                    ) {
                        appendInlines(item.text, codeBg, linkColor, formulaIds, parsedMath, onOpenUrl)
                    }
                } else {
                    appendInlines(item.text, codeBg, linkColor, formulaIds, parsedMath, onOpenUrl)
                }
            }
            is MdInline.Math -> {
                val id = formulaIds[item.latex]
                if (id != null && parsedMath[item.latex] is MathRenderResult.Ready) {
                    appendInlineContent(id, "\$${item.latex}\$")
                } else {
                    pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg.copy(alpha = 0.6f)))
                    append("\$${item.latex}\$")
                    pop()
                }
            }
            MdInline.LineBreak -> append('\n')
        }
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
