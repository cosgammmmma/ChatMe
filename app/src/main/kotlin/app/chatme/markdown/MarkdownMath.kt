package app.chatme.markdown

internal const val MAX_MATH_CHARS = 2_048

internal data class MathExtraction(
    val transformed: String,
    val sentinel: String,
    val blocks: List<String>,
    val inlines: List<String>,
)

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
internal fun extractMathOutsideCode(input: String): MathExtraction {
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

internal fun splitTextByBlockMath(text: String, math: MathExtraction, emit: (String, Int?) -> Unit) {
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

internal fun appendTextWithMath(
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

internal fun restoreMathPlaceholdersAsText(raw: String, math: MathExtraction): String {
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
