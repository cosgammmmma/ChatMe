package app.chatme.ui

import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxThemes
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Document
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser

internal sealed interface MdBlock {
    data class Heading(val level: Int, val inlines: List<MdInline>) : MdBlock
    data class Paragraph(val inlines: List<MdInline>) : MdBlock
    data class CodeBlock(val language: String, val code: String) : MdBlock
    data class MathBlock(val latex: String) : MdBlock
    data class BlockQuote(val blocks: List<MdBlock>) : MdBlock
    data class BulletList(val items: List<List<MdBlock>>) : MdBlock
    data class OrderedList(val start: Int, val items: List<List<MdBlock>>) : MdBlock
    data class Table(val headers: List<List<MdInline>>, val rows: List<List<List<MdInline>>>) : MdBlock
    data object ThematicBreak : MdBlock
}

internal sealed interface MdInline {
    data class Text(val value: String) : MdInline
    data class Strong(val children: List<MdInline>) : MdInline
    data class Emphasis(val children: List<MdInline>) : MdInline
    data class Strikethrough(val children: List<MdInline>) : MdInline
    data class Code(val value: String) : MdInline
    data class Math(val latex: String) : MdInline
    data class Link(val text: List<MdInline>, val destination: String) : MdInline
    data object LineBreak : MdInline
}

internal data class HighlightSpan(
    val start: Int,
    val end: Int,
    val rgb: Int?,
    val bold: Boolean,
)

internal const val MAX_HIGHLIGHT_CHARS = 20_000
internal const val MAX_HIGHLIGHT_LINES = 400
internal const val MAX_MATH_CHARS = 2_048
private const val MAX_NEST_DEPTH = 16

private val commonMarkParser: Parser = Parser.builder()
    .extensions(listOf(TablesExtension.create(), StrikethroughExtension.create()))
    .build()

private data class MathExtraction(
    val transformed: String,
    val sentinel: String,
    val blocks: List<String>,
    val inlines: List<String>,
)

internal fun parseMarkdown(source: String): List<MdBlock> {
    if (source.isEmpty()) return emptyList()
    val normalized = source.replace("\r\n", "\n").replace('\r', '\n')
    val extracted = extractMathOutsideCode(normalized)
    val doc = commonMarkParser.parse(extracted.transformed)
    val result = mutableListOf<MdBlock>()
    collectBlocks(doc, extracted, depth = 0, out = result)
    return result
}

private fun chooseSentinel(text: String): String {
    var candidate = "CHTMEMTH"
    while (text.contains(candidate)) {
        candidate += "X"
    }
    return candidate
}

/**
 * Extracts dollar and backslash-delimited math while leaving fenced code blocks
 * and inline backtick code spans untouched, protecting LaTeX syntax from CommonMark escaping.
 */
private fun extractMathOutsideCode(input: String): MathExtraction {
    val sentinel = chooseSentinel(input)
    val blockMath = mutableListOf<String>()
    val inlineMath = mutableListOf<String>()
    val out = StringBuilder(input.length)
    val n = input.length
    var i = 0
    var atLineStart = true
    var fenceChar = '\u0000'
    var fenceLen = 0

    while (i < n) {
        if (atLineStart) {
            val lineEnd = input.indexOf('\n', i).let { if (it < 0) n else it }
            var indent = 0
            while (i + indent < lineEnd && input[i + indent] == ' ' && indent < 3) indent++
            val pos = i + indent
            if (fenceChar != '\u0000') {
                // Check for closing fence on this line
                var run = 0
                while (pos + run < lineEnd && input[pos + run] == fenceChar) run++
                val onlySpacesAfter = (pos + run until lineEnd).all { input[it] == ' ' || input[it] == '\t' }
                out.append(input, i, lineEnd)
                if (lineEnd < n) out.append('\n')
                if (run >= fenceLen && onlySpacesAfter) {
                    fenceChar = '\u0000'
                    fenceLen = 0
                }
                i = if (lineEnd < n) lineEnd + 1 else n
                atLineStart = true
                continue
            } else if (pos < lineEnd && (input[pos] == '`' || input[pos] == '~')) {
                val ch = input[pos]
                var run = 0
                while (pos + run < lineEnd && input[pos + run] == ch) run++
                val infoHasBacktick = ch == '`' && (pos + run until lineEnd).any { input[it] == '`' }
                if (run >= 3 && !infoHasBacktick) {
                    fenceChar = ch
                    fenceLen = run
                    out.append(input, i, lineEnd)
                    if (lineEnd < n) out.append('\n')
                    i = if (lineEnd < n) lineEnd + 1 else n
                    atLineStart = true
                    continue
                }
            }
        }

        val ch = input[i]
        if (ch == '\n') {
            out.append('\n')
            i++
            atLineStart = true
            continue
        }
        atLineStart = false

        // Skip backslash-escaped characters so `\$` stays literal
        if (ch == '\\' && i + 1 < n) {
            val opener = input[i + 1]
            if (opener == '(' || opener == '[') {
                val block = opener == '['
                val end = findMathEnd(input, i + 2, if (block) "\\]" else "\\)")
                if (end >= 0) {
                    val body = input.substring(i + 2, end).trim()
                    if (body.isNotEmpty()) {
                        val formulas = if (block) blockMath else inlineMath
                        out.append(sentinel).append(if (block) 'B' else 'I').append(formulas.size).append('E')
                        formulas.add(body)
                        i = end + 2
                        continue
                    }
                }
            }
            out.append(ch).append(input[i + 1])
            i += 2
            continue
        }

        // Preserve inline code spans verbatim
        if (ch == '`') {
            var tickLen = 0
            while (i + tickLen < n && input[i + tickLen] == '`') tickLen++
            val close = findClosingBackticks(input, i + tickLen, tickLen)
            if (close >= 0) {
                val end = close + tickLen
                out.append(input, i, end)
                i = end
            } else {
                out.append(input, i, i + tickLen)
                i += tickLen
            }
            continue
        }

        // Block math: $$...$$
        if (ch == '$' && i + 1 < n && input[i + 1] == '$') {
            val close = findMathEnd(input, i + 2, "$$")
            if (close >= 0) {
                val body = input.substring(i + 2, close).trim()
                if (body.isNotEmpty()) {
                    val idx = blockMath.size
                    blockMath.add(body)
                    out.append(sentinel).append('B').append(idx).append('E')
                    i = close + 2
                    continue
                }
            }
            out.append("$$")
            i += 2
            continue
        }

        // Inline math: $...$
        if (ch == '$') {
            val close = findClosingSingleDollar(input, i + 1)
            if (close >= 0) {
                val body = input.substring(i + 1, close)
                val idx = inlineMath.size
                inlineMath.add(body)
                out.append(sentinel).append('I').append(idx).append('E')
                i = close + 1
                continue
            }
        }

        out.append(ch)
        i++
    }

    return MathExtraction(out.toString(), sentinel, blockMath, inlineMath)
}

private fun findClosingBackticks(input: String, start: Int, tickLen: Int): Int {
    var i = start
    val n = input.length
    while (i < n) {
        if (input[i] == '\n' && i + 1 < n && input[i + 1] == '\n') return -1
        if (input[i] == '`') {
            var run = 0
            while (i + run < n && input[i + run] == '`') run++
            if (run == tickLen) return i
            i += run
        } else {
            i++
        }
    }
    return -1
}

private fun findMathEnd(input: String, start: Int, delimiter: String): Int {
    var i = start
    val opener = input.substring(start - 2, start)
    val limit = minOf(input.length - 1, start + MAX_MATH_CHARS)
    while (i < limit) {
        if (input.startsWith(delimiter, i)) return i
        if (delimiter != "$$" && (input[i] == '`' || input.startsWith(opener, i))) return -1
        if (delimiter == "\\)" && input[i] == '\n') return -1
        if (input[i] == '\\' && i + 1 < input.length) {
            i += 2
            continue
        }
        // Do not let an unclosed `$$` swallow a fenced code block
        if (input[i] == '\n' && i + 3 < input.length) {
            val a = input[i + 1]
            if ((a == '`' || a == '~') && input[i + 2] == a && input[i + 3] == a) return -1
        }
        i++
    }
    return -1
}

private fun findClosingSingleDollar(input: String, start: Int): Int {
    val n = input.length
    if (start >= n) return -1
    val first = input[start]
    // Currency/spacing heuristic: disallow leading whitespace or immediate `$`
    if (first == ' ' || first == '\t' || first == '\n' || first == '$') return -1
    var i = start
    while (i < n) {
        val ch = input[i]
        if (ch == '\n') return -1
        if (ch == '\\' && i + 1 < n) {
            i += 2
            continue
        }
        if (ch == '$') {
            val prev = input[i - 1]
            val next = if (i + 1 < n) input[i + 1] else '\u0000'
            // Closing `$` cannot have preceding space, be followed by digit (e.g. $5 and $10), or be `$$`
            if (prev != ' ' && prev != '\t' && !next.isDigit() && next != '$') {
                return i
            }
            return -1
        }
        i++
    }
    return -1
}

private fun collectBlocks(parent: Node, math: MathExtraction, depth: Int, out: MutableList<MdBlock>) {
    var child = parent.firstChild
    while (child != null) {
        when (child) {
            is Heading -> out.add(MdBlock.Heading(child.level, collectInlines(child, math, depth, allowBlockMath = false)))
            is Paragraph -> emitParagraphOrMathBlocks(collectInlines(child, math, depth, allowBlockMath = true), math, out)
            is FencedCodeBlock -> out.add(
                MdBlock.CodeBlock(
                    language = child.info.orEmpty().trim().substringBefore(' '),
                    code = child.literal.orEmpty().removeSuffix("\n"),
                ),
            )
            is IndentedCodeBlock -> out.add(
                MdBlock.CodeBlock(
                    language = "",
                    code = child.literal.orEmpty().removeSuffix("\n"),
                ),
            )
            is HtmlBlock -> {
                // Security: render raw HTML strictly as literal plain text, never execute or interpret.
                val raw = child.literal.orEmpty().trimEnd('\n')
                if (raw.isNotEmpty()) {
                    out.add(MdBlock.Paragraph(listOf(MdInline.Text(restoreMathPlaceholdersAsText(raw, math)))))
                }
            }
            is BlockQuote -> {
                if (depth < MAX_NEST_DEPTH) {
                    val nested = mutableListOf<MdBlock>()
                    collectBlocks(child, math, depth + 1, nested)
                    if (nested.isNotEmpty()) out.add(MdBlock.BlockQuote(nested))
                } else {
                    val flat = collectPlainText(child, math)
                    if (flat.isNotEmpty()) out.add(MdBlock.Paragraph(listOf(MdInline.Text(flat))))
                }
            }
            is BulletList -> {
                val items = collectListItems(child, math, depth)
                if (items.isNotEmpty()) out.add(MdBlock.BulletList(items))
            }
            is OrderedList -> {
                val items = collectListItems(child, math, depth)
                if (items.isNotEmpty()) out.add(MdBlock.OrderedList(child.markerStartNumber ?: 1, items))
            }
            is TableBlock -> parseTable(child, math, depth)?.let { out.add(it) }
            is ThematicBreak -> out.add(MdBlock.ThematicBreak)
            is Document -> collectBlocks(child, math, depth, out)
            else -> {
                val fallback = collectInlines(child, math, depth)
                if (fallback.isNotEmpty()) emitParagraphOrMathBlocks(fallback, math, out)
            }
        }
        child = child.next
    }
}

private fun collectListItems(list: Node, math: MathExtraction, depth: Int): List<List<MdBlock>> {
    val items = mutableListOf<List<MdBlock>>()
    var item = list.firstChild
    while (item != null) {
        if (item is ListItem) {
            val blocks = mutableListOf<MdBlock>()
            if (depth < MAX_NEST_DEPTH) {
                collectBlocks(item, math, depth + 1, blocks)
            } else {
                val flat = collectPlainText(item, math)
                if (flat.isNotEmpty()) blocks.add(MdBlock.Paragraph(listOf(MdInline.Text(flat))))
            }
            items.add(blocks)
        }
        item = item.next
    }
    return items
}

private fun parseTable(table: TableBlock, math: MathExtraction, depth: Int): MdBlock.Table? {
    var headers: List<List<MdInline>> = emptyList()
    val rows = mutableListOf<List<List<MdInline>>>()
    var section = table.firstChild
    while (section != null) {
        when (section) {
            is TableHead -> {
                var row = section.firstChild
                while (row != null) {
                    if (row is TableRow) headers = collectTableRow(row, math, depth)
                    row = row.next
                }
            }
            is TableBody -> {
                var row = section.firstChild
                while (row != null) {
                    if (row is TableRow) rows.add(collectTableRow(row, math, depth))
                    row = row.next
                }
            }
        }
        section = section.next
    }
    if (headers.isEmpty() && rows.isEmpty()) return null
    return MdBlock.Table(headers, rows)
}

private fun collectTableRow(row: TableRow, math: MathExtraction, depth: Int): List<List<MdInline>> {
    val cells = mutableListOf<List<MdInline>>()
    var cell = row.firstChild
    while (cell != null) {
        if (cell is TableCell) {
            cells.add(collectInlines(cell, math, depth, allowBlockMath = false))
        }
        cell = cell.next
    }
    return cells
}

/**
 * Splits a paragraph whenever it contains top-level block-math placeholders so `$$...$$`
 * works both standalone and inline inside paragraphs, quotes, and list items.
 */
private fun emitParagraphOrMathBlocks(inlines: List<MdInline>, math: MathExtraction, out: MutableList<MdBlock>) {
    if (inlines.isEmpty()) return
    val current = mutableListOf<MdInline>()
    fun flushParagraph() {
        val trimmed = trimOuterLineBreaks(current)
        if (trimmed.isNotEmpty()) out.add(MdBlock.Paragraph(trimmed))
        current.clear()
    }
    val blockPrefix = "${math.sentinel}B"
    for (inline in inlines) {
        if (inline is MdInline.Text && inline.value.contains(blockPrefix)) {
            splitTextByBlockMath(inline.value, math) { part, blockIdx ->
                if (part.isNotEmpty()) current.add(MdInline.Text(part))
                if (blockIdx != null) {
                    flushParagraph()
                    out.add(MdBlock.MathBlock(math.blocks[blockIdx]))
                }
            }
        } else {
            current.add(inline)
        }
    }
    flushParagraph()
}

private fun trimOuterLineBreaks(inlines: List<MdInline>): List<MdInline> {
    var start = 0
    var end = inlines.size
    while (start < end && (inlines[start] == MdInline.LineBreak || (inlines[start] as? MdInline.Text)?.value?.isBlank() == true)) start++
    while (end > start && (inlines[end - 1] == MdInline.LineBreak || (inlines[end - 1] as? MdInline.Text)?.value?.isBlank() == true)) end--
    return inlines.subList(start, end).toList()
}

private fun splitTextByBlockMath(text: String, math: MathExtraction, emit: (String, Int?) -> Unit) {
    val prefix = "${math.sentinel}B"
    var cursor = 0
    while (cursor < text.length) {
        val hit = text.indexOf(prefix, cursor)
        if (hit < 0) {
            emit(text.substring(cursor), null)
            return
        }
        val numStart = hit + prefix.length
        val endMark = text.indexOf('E', numStart)
        val idx = if (endMark > numStart) text.substring(numStart, endMark).toIntOrNull() else null
        if (idx != null && idx in math.blocks.indices) {
            emit(text.substring(cursor, hit), idx)
            cursor = endMark + 1
        } else {
            emit(text.substring(cursor, hit + prefix.length), null)
            cursor = hit + prefix.length
        }
    }
}

private fun collectInlines(
    parent: Node,
    math: MathExtraction,
    depth: Int,
    allowBlockMath: Boolean = false,
    inLink: Boolean = false,
): List<MdInline> {
    val out = mutableListOf<MdInline>()
    var child = parent.firstChild
    while (child != null) {
        when (child) {
            is Text -> appendTextWithMath(child.literal.orEmpty(), math, allowBlockMath, autoLink = !inLink, out = out)
            is Code -> out.add(MdInline.Code(child.literal.orEmpty()))
            is StrongEmphasis -> {
                val children = if (depth < MAX_NEST_DEPTH) collectInlines(child, math, depth + 1, allowBlockMath = false, inLink = inLink) else listOf(MdInline.Text(collectPlainText(child, math)))
                if (children.isNotEmpty()) out.add(MdInline.Strong(children))
            }
            is Emphasis -> {
                val children = if (depth < MAX_NEST_DEPTH) collectInlines(child, math, depth + 1, allowBlockMath = false, inLink = inLink) else listOf(MdInline.Text(collectPlainText(child, math)))
                if (children.isNotEmpty()) out.add(MdInline.Emphasis(children))
            }
            is Strikethrough -> {
                val children = if (depth < MAX_NEST_DEPTH) collectInlines(child, math, depth + 1, allowBlockMath = false, inLink = inLink) else listOf(MdInline.Text(collectPlainText(child, math)))
                if (children.isNotEmpty()) out.add(MdInline.Strikethrough(children))
            }
            is Link -> {
                val label = if (depth < MAX_NEST_DEPTH) collectInlines(child, math, depth + 1, allowBlockMath = false, inLink = true) else listOf(MdInline.Text(collectPlainText(child, math)))
                out.add(MdInline.Link(label.ifEmpty { listOf(MdInline.Text(child.destination.orEmpty())) }, child.destination.orEmpty()))
            }
            is Image -> {
                // Security: do not fetch external image URLs from model replies; display alt/title as plain text.
                val alt = collectPlainText(child, math).ifBlank { child.title.orEmpty() }.ifBlank { child.destination.orEmpty() }
                if (alt.isNotEmpty()) out.add(MdInline.Text("[$alt]"))
            }
            is HtmlInline -> {
                // Security: keep raw HTML inline tags as literal text, never execute or parse as HTML.
                val raw = child.literal.orEmpty()
                if (raw.isNotEmpty()) out.add(MdInline.Text(restoreMathPlaceholdersAsText(raw, math)))
            }
            is SoftLineBreak, is HardLineBreak -> out.add(MdInline.LineBreak)
            else -> {
                val nested = collectInlines(child, math, depth + 1, allowBlockMath = false, inLink = inLink)
                out.addAll(nested)
            }
        }
        child = child.next
    }
    return out
}

private val BARE_URL_REGEX = Regex("""https?://[^\s<>"'`\u3000-\u303F\uFF00-\uFFEF]+""")

private fun appendPlainText(text: String, autoLink: Boolean, out: MutableList<MdInline>) {
    if (text.isEmpty()) return
    if (!autoLink || (!text.contains("http://") && !text.contains("https://"))) {
        out.add(MdInline.Text(text))
        return
    }
    var cursor = 0
    for (match in BARE_URL_REGEX.findAll(text)) {
        val raw = match.value
        val trimmed = trimTrailingUrlPunctuation(raw)
        val safe = safeExternalLinkUrl(trimmed)
        if (safe == null) continue
        if (match.range.first > cursor) {
            out.add(MdInline.Text(text.substring(cursor, match.range.first)))
        }
        out.add(MdInline.Link(listOf(MdInline.Text(trimmed)), safe))
        cursor = match.range.first + trimmed.length
    }
    if (cursor < text.length) {
        out.add(MdInline.Text(text.substring(cursor)))
    }
}

private fun trimTrailingUrlPunctuation(raw: String): String {
    var end = raw.length
    while (end > 0) {
        val ch = raw[end - 1]
        val strip = when (ch) {
            '.', ',', ';', ':', '!', '?' -> true
            ')' -> raw.substring(0, end).count { it == ')' } > raw.substring(0, end).count { it == '(' }
            ']' -> raw.substring(0, end).count { it == ']' } > raw.substring(0, end).count { it == '[' }
            else -> false
        }
        if (strip) end-- else break
    }
    return raw.substring(0, end)
}

internal fun safeExternalLinkUrl(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.any { it.code < 32 }) return null
    val colon = trimmed.indexOf(':')
    if (colon <= 0) return null
    val scheme = trimmed.substring(0, colon).lowercase()
    return when (scheme) {
        "http", "https" -> {
            val rest = trimmed.substring(colon + 1)
            if (!rest.startsWith("//")) return null
            val host = rest.removePrefix("//").substringBefore('/').substringBefore('?').substringBefore('#')
            if (host.isBlank() || host.contains('@')) null else trimmed
        }
        "mailto" -> {
            val addr = trimmed.substring(colon + 1).substringBefore('?')
            if (addr.contains('@') && addr.length >= 3) trimmed else null
        }
        else -> null
    }
}

private fun appendTextWithMath(
    text: String,
    math: MathExtraction,
    allowBlockMath: Boolean,
    autoLink: Boolean,
    out: MutableList<MdInline>,
) {
    if (!text.contains(math.sentinel)) {
        appendPlainText(text, autoLink, out)
        return
    }
    var cursor = 0
    while (cursor < text.length) {
        val hit = text.indexOf(math.sentinel, cursor)
        if (hit < 0) {
            if (cursor < text.length) appendPlainText(text.substring(cursor), autoLink, out)
            return
        }
        val kindPos = hit + math.sentinel.length
        val kind = if (kindPos < text.length) text[kindPos] else '\u0000'
        val numStart = kindPos + 1
        val endMark = if (numStart < text.length) text.indexOf('E', numStart) else -1
        val idx = if (endMark > numStart) text.substring(numStart, endMark).toIntOrNull() else null
        if (kind == 'I' && idx != null && idx in math.inlines.indices) {
            if (hit > cursor) appendPlainText(text.substring(cursor, hit), autoLink, out)
            out.add(MdInline.Math(math.inlines[idx]))
            cursor = endMark + 1
        } else if (kind == 'B' && idx != null && idx in math.blocks.indices) {
            if (allowBlockMath) {
                // Preserve top-level block math sentinel for emitParagraphOrMathBlocks
                val tokenEnd = endMark + 1
                if (hit > cursor) appendPlainText(text.substring(cursor, hit), autoLink, out)
                out.add(MdInline.Text(text.substring(hit, tokenEnd)))
                cursor = tokenEnd
            } else {
                if (hit > cursor) appendPlainText(text.substring(cursor, hit), autoLink, out)
                out.add(MdInline.Math(math.blocks[idx]))
                cursor = endMark + 1
            }
        } else {
            val nextPos = hit + math.sentinel.length
            appendPlainText(text.substring(cursor, nextPos), autoLink, out)
            cursor = nextPos
        }
    }
}

private fun restoreMathPlaceholdersAsText(raw: String, math: MathExtraction): String {
    if (!raw.contains(math.sentinel)) return raw
    var result = raw
    math.blocks.forEachIndexed { idx, body ->
        result = result.replace("${math.sentinel}B${idx}E", "$$${body}$$")
    }
    math.inlines.forEachIndexed { idx, body ->
        result = result.replace("${math.sentinel}I${idx}E", "$${body}$")
    }
    return result
}

private fun collectPlainText(node: Node, math: MathExtraction): String = buildString {
    fun walk(cur: Node) {
        when (cur) {
            is Text -> append(restoreMathPlaceholdersAsText(cur.literal.orEmpty(), math))
            is Code -> append(cur.literal.orEmpty())
            is HtmlInline -> append(restoreMathPlaceholdersAsText(cur.literal.orEmpty(), math))
            is HtmlBlock -> append(restoreMathPlaceholdersAsText(cur.literal.orEmpty(), math))
            is SoftLineBreak, is HardLineBreak -> append('\n')
        }
        var c = cur.firstChild
        while (c != null) {
            walk(c)
            c = c.next
        }
    }
    walk(node)
}

internal fun resolveSyntaxLanguage(tag: String): SyntaxLanguage = when (tag.trim().lowercase()) {
    "kt", "kotlin", "kts" -> SyntaxLanguage.KOTLIN
    "java" -> SyntaxLanguage.JAVA
    "py", "python", "python3" -> SyntaxLanguage.PYTHON
    "js", "javascript", "jsx", "mjs", "cjs" -> SyntaxLanguage.JAVASCRIPT
    "ts", "typescript", "tsx" -> SyntaxLanguage.TYPESCRIPT
    "c", "h" -> SyntaxLanguage.C
    "cpp", "c++", "cxx", "cc", "hpp" -> SyntaxLanguage.CPP
    "cs", "csharp", "c#" -> SyntaxLanguage.CSHARP
    "rs", "rust" -> SyntaxLanguage.RUST
    "go", "golang" -> SyntaxLanguage.GO
    "sh", "bash", "zsh", "shell" -> SyntaxLanguage.SHELL
    "swift" -> SyntaxLanguage.SWIFT
    "dart" -> SyntaxLanguage.DART
    "rb", "ruby" -> SyntaxLanguage.RUBY
    "php" -> SyntaxLanguage.PHP
    "pl", "perl" -> SyntaxLanguage.PERL
    "coffee", "coffeescript" -> SyntaxLanguage.COFFEESCRIPT
    else -> SyntaxLanguage.DEFAULT
}

internal fun highlightCodeSpans(code: String, language: String, darkTheme: Boolean): List<HighlightSpan> {
    if (code.isEmpty() || code.length > MAX_HIGHLIGHT_CHARS) return emptyList()
    // shortcut: skip syntax highlighting above 20k chars or 400 lines to keep long code smooth, upgrade to viewport-only tokenizer if huge files need color
    if (code.count { it == '\n' } > MAX_HIGHLIGHT_LINES) return emptyList()
    val highlights = Highlights.Builder()
        .code(code)
        .language(resolveSyntaxLanguage(language))
        .theme(SyntaxThemes.atom(darkTheme))
        .build()
        .getHighlights()
    val len = code.length
    return highlights.mapNotNull { item ->
        val start = item.location.start
        val end = item.location.end
        if (start < 0 || end > len || start >= end) return@mapNotNull null
        when (item) {
            is ColorHighlight -> HighlightSpan(start, end, item.rgb, bold = false)
            is BoldHighlight -> HighlightSpan(start, end, rgb = null, bold = true)
            else -> null
        }
    }
}

internal fun extractSearchSnippet(text: String, query: String, radius: Int = 28): String {
    val clean = text.replace(Regex("\\s+"), " ").trim()
    val needle = query.trim()
    if (clean.isEmpty() || needle.isEmpty()) return clean.take(radius * 2)
    val hit = clean.indexOf(needle, ignoreCase = true)
    if (hit < 0) return clean.take(radius * 2)
    val start = (hit - radius).coerceAtLeast(0)
    val end = (hit + needle.length + radius).coerceAtMost(clean.length)
    return buildString {
        if (start > 0) append('…')
        append(clean, start, end)
        if (end < clean.length) append('…')
    }
}
