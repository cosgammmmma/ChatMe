package app.chatme.core

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One file inside a zip the user asked for. Bytes stay as given; nothing is uploaded. */
data class ZipItem(val name: String, val bytes: ByteArray)

/**
 * Builds a stored zip. Each path segment is cleaned and `..` is dropped, so a
 * model cannot aim an entry outside the archive the user is about to save.
 */
fun zipOf(items: List<ZipItem>): ByteArray {
    require(items.isNotEmpty()) { "没有可打包的文件" }
    val used = HashSet<String>()
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        items.forEachIndexed { index, item ->
            var name = safeZipPath(item.name, "file-${index + 1}")
            var n = 2
            while (!used.add(name)) {
                val dot = name.lastIndexOf('.')
                val slash = name.lastIndexOf('/')
                name = if (dot > slash) "${name.substring(0, dot)}-$n${name.substring(dot)}" else "$name-$n"
                n++
            }
            zip.putNextEntry(ZipEntry(name))
            zip.write(item.bytes)
            zip.closeEntry()
        }
    }
    return out.toByteArray()
}

fun safeFileName(raw: String, fallback: String): String {
    val leaf = raw.replace('\\', '/').substringAfterLast('/').trim().ifEmpty { fallback }
    return cleanSegment(leaf).ifEmpty { fallback }.take(120)
}

fun safeZipPath(raw: String, fallback: String): String {
    val parts = raw.replace('\\', '/').split('/').map { cleanSegment(it) }.filter { it.isNotEmpty() && it != "." }
    return parts.joinToString("/").ifEmpty { fallback }.take(180)
}

private fun cleanSegment(raw: String): String =
    raw.map { ch -> if (ch.code < 32 || ch in """<>:"|?*""") '_' else ch }
        .joinToString("")
        .trim('.', ' ')

data class DocBlock(val text: String, val heading: Boolean = false)

/**
 * Minimal .docx: one document.xml, no theme, no styles beyond heading/body.
 * Enough for Chinese text, headings, lists and plain paragraphs. Not a template engine.
 */
fun docxOf(blocks: List<DocBlock>): ByteArray {
    require(blocks.any { it.text.isNotBlank() }) { "文档没有内容" }
    val body = buildString {
        blocks.forEach { block ->
            val style = if (block.heading) "<w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr>" else ""
            append("<w:p>$style<w:r><w:t xml:space=\"preserve\">")
            append(xmlEscape(block.text))
            append("</w:t></w:r></w:p>")
        }
    }
    val document = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
<w:body>$body<w:sectPr><w:pgSz w:w="11906" w:h="16838"/></w:sectPr></w:body>
</w:document>"""
    val contentTypes = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>"""
    val rels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""
    return zipOf(
        listOf(
            ZipItem("[Content_Types].xml", contentTypes.toByteArray(StandardCharsets.UTF_8)),
            ZipItem("_rels/.rels", rels.toByteArray(StandardCharsets.UTF_8)),
            ZipItem("word/document.xml", document.toByteArray(StandardCharsets.UTF_8)),
        ),
    )
}

private fun xmlEscape(text: String): String = buildString(text.length) {
    text.forEach { ch ->
        when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            else -> if (ch.code >= 32 || ch == '\t' || ch == '\n') append(ch)
        }
    }
}
