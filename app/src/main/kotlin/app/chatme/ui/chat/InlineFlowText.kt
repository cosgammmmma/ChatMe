package app.chatme.ui.chat

import app.chatme.markdown.MdInline
import app.chatme.markdown.safeExternalLinkUrl
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.unit.sp
import kotlin.math.ceil

@Composable
internal fun InlineFlowText(inlines: List<MdInline>, style: TextStyle, cacheable: Boolean) {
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
