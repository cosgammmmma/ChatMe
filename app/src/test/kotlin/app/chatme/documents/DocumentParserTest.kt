package app.chatme.documents

import app.chatme.data.MAX_FILE_BYTES

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentParserTest {
    @Test fun parsesAndFormatsRangesIncludingChinesePunctuation() {
        assertEquals(listOf(1, 3, 4, 5, 7, 8), parseRangeSpec("1, 3-5，7～8", 10, "页"))
        assertEquals("1,3-5,7-8", formatRanges(listOf(8, 3, 4, 1, 5, 7, 3)))
        assertThrows(IllegalArgumentException::class.java) { parseRangeSpec("", 5, "页") }
        assertThrows(IllegalArgumentException::class.java) { parseRangeSpec("0", 5, "页") }
        assertThrows(IllegalArgumentException::class.java) { parseRangeSpec("6", 5, "页") }
        assertThrows(IllegalArgumentException::class.java) { parseRangeSpec("4-2", 5, "页") }
        assertThrows(IllegalArgumentException::class.java) { parseRangeSpec("abc", 5, "页") }
    }

    @Test fun extractsDocxWithTablesImagesExternalLinksAndReportsDroppedLayout() = runBlocking {
        val file = tempDocx(
            documentBody = """
                <w:p><w:r><w:t>第一段：中文摘要</w:t></w:r></w:p>
                <w:tbl>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>项目</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>金额</w:t></w:r></w:p></w:tc>
                  </w:tr>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>服务器</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>128元</w:t></w:r></w:p></w:tc>
                  </w:tr>
                </w:tbl>
            """.trimIndent(),
            extraEntries = mapOf(
                "word/media/image1.png" to byteArrayOf(1, 2, 3, 4),
                "word/_rels/document.xml.rels" to """<?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId9" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="https://127.0.0.1:1/never-fetch" TargetMode="External"/>
                    </Relationships>
                """.trimIndent().toByteArray(StandardCharsets.UTF_8),
            ),
        )
        try {
            val parsed = inspectDocx(file)
            assertEquals(DOCX_MIME, parsed.mime)
            assertTrue(parsed.meta.ready)
            val text = parsed.text!!
            assertTrue(text.contains("第一段：中文摘要"))
            assertTrue(text.contains("服务器"))
            assertTrue(text.contains("128元"))
            val notes = parsed.meta.notes.joinToString("\n")
            assertTrue(notes.contains("表格"))
            assertTrue(notes.contains("嵌入图片"))
            assertTrue(notes.contains("不会下载外部资源"))

            val partial = inspectDocx(file, rangeSpec = "1")
            assertTrue(partial.meta.ready)
            assertEquals("1", partial.meta.rangeSpec)
            assertTrue(partial.text!!.contains("第一段：中文摘要"))
            assertFalse(partial.text!!.contains("128元"))
        } finally {
            assertTrue(file.delete())
        }
    }

    @Test fun oversizedDocxAutoChunksWithinBudgetAndLabelsRemaining() = runBlocking {
        val longChunk = "甲".repeat(50_000)
        val file = tempDocx(
            documentBody = """
                <w:p><w:r><w:t>$longChunk</w:t></w:r></w:p>
                <w:p><w:r><w:t>$longChunk</w:t></w:r></w:p>
                <w:p><w:r><w:t>$longChunk</w:t></w:r></w:p>
            """.trimIndent(),
        )
        try {
            val full = inspectDocx(file)
            assertTrue(full.meta.ready)
            assertNotNull(full.text)
            assertTrue(full.text!!.length <= MAX_DOC_CHARS)
            assertEquals(3, full.meta.totalUnits)
            assertEquals(listOf(1, 2), full.meta.selectedUnits)
            assertEquals("1-2", full.meta.rangeSpec)
            assertTrue(full.text!!.contains("[自动分段说明："))
            assertTrue(full.meta.notes.joinToString("\n").contains("剩余第 3 段"))

            val manualRest = inspectDocx(file, rangeSpec = "3")
            assertTrue(manualRest.meta.ready)
            assertEquals("3", manualRest.meta.rangeSpec)
            assertEquals(listOf(3), manualRest.meta.selectedUnits)
            assertEquals(50_000, manualRest.text!!.length)
        } finally {
            assertTrue(file.delete())
        }
    }

    @Test fun rejectsCorruptEncryptedMacroXxePathTraversalAndZipBombDocx() = runBlocking {
        // 1. Corrupt non-ZIP
        val corrupt = File.createTempFile("chatme-corrupt-", ".docx").apply { writeText("not a docx zip") }
        try {
            val err = assertThrows(IllegalArgumentException::class.java) { runBlocking { inspectDocx(corrupt) } }
            assertTrue(err.message!!.contains("损坏"))
        } finally { assertTrue(corrupt.delete()) }

        // 2. Encrypted OOXML / old .doc (OLE2 magic)
        val encrypted = File.createTempFile("chatme-ole2-", ".docx").apply {
            writeBytes(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte(), 0, 0))
        }
        try {
            val err = assertThrows(IllegalArgumentException::class.java) { runBlocking { inspectDocx(encrypted) } }
            assertTrue(err.message!!.contains("加密"))
        } finally { assertTrue(encrypted.delete()) }

        // 3. Macro document
        val macro = tempDocx(
            documentBody = "<w:p><w:r><w:t>hello</w:t></w:r></w:p>",
            extraEntries = mapOf("word/vbaProject.bin" to byteArrayOf(0, 1, 2)),
        )
        try {
            val err = assertThrows(IllegalArgumentException::class.java) { runBlocking { inspectDocx(macro) } }
            assertTrue(err.message!!.contains("宏"))
        } finally { assertTrue(macro.delete()) }

        // 4. XXE entity declaration
        val xxe = File.createTempFile("chatme-xxe-", ".docx")
        try {
            writeZip(
                xxe,
                mapOf(
                    "[Content_Types].xml" to contentTypesXml.toByteArray(StandardCharsets.UTF_8),
                    "_rels/.rels" to relsXml.toByteArray(StandardCharsets.UTF_8),
                    "word/document.xml" to """<?xml version="1.0"?><!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body></w:document>""".toByteArray(StandardCharsets.UTF_8),
                ),
            )
            val err = assertThrows(IllegalArgumentException::class.java) { runBlocking { inspectDocx(xxe) } }
            assertTrue(err.message!!.contains("实体"))
        } finally { assertTrue(xxe.delete()) }

        // 5. Path traversal
        val traversal = tempDocx(
            documentBody = "<w:p><w:r><w:t>ok</w:t></w:r></w:p>",
            extraEntries = mapOf("../escape.txt" to "bad".toByteArray()),
        )
        try {
            val err = assertThrows(IllegalArgumentException::class.java) { runBlocking { inspectDocx(traversal) } }
            assertTrue(err.message!!.contains("不安全路径"))
        } finally { assertTrue(traversal.delete()) }

        // 6. Entry count limit (> 512)
        val manyEntries = File.createTempFile("chatme-entries-", ".docx")
        try {
            val entries = linkedMapOf<String, ByteArray>(
                "[Content_Types].xml" to contentTypesXml.toByteArray(StandardCharsets.UTF_8),
                "_rels/.rels" to relsXml.toByteArray(StandardCharsets.UTF_8),
                "word/document.xml" to docXml("<w:p><w:r><w:t>ok</w:t></w:r></w:p>").toByteArray(StandardCharsets.UTF_8),
            )
            for (i in 1..MAX_DOCX_ENTRIES) entries["word/extra/$i.txt"] = byteArrayOf(65)
            writeZip(manyEntries, entries)
            val err = assertThrows(IllegalArgumentException::class.java) { runBlocking { inspectDocx(manyEntries) } }
            assertTrue(err.message!!.contains("$MAX_DOCX_ENTRIES"))
        } finally { assertTrue(manyEntries.delete()) }

        // 7. Zip bomb (highly compressible > 20 MiB total across 3 entries of 7.5 MiB each)
        val bomb = File.createTempFile("chatme-bomb-", ".docx")
        try {
            val sevenHalfMb = ByteArray(7_500_000) { 'A'.code.toByte() }
            writeZip(
                bomb,
                mapOf(
                    "[Content_Types].xml" to contentTypesXml.toByteArray(StandardCharsets.UTF_8),
                    "_rels/.rels" to relsXml.toByteArray(StandardCharsets.UTF_8),
                    "word/document.xml" to docXml("<w:p><w:r><w:t>ok</w:t></w:r></w:p>").toByteArray(StandardCharsets.UTF_8),
                    "word/media/a.bin" to sevenHalfMb,
                    "word/media/b.bin" to sevenHalfMb,
                    "word/media/c.bin" to sevenHalfMb,
                ),
            )
            assertTrue(bomb.length() < MAX_FILE_BYTES)
            val err = assertThrows(IllegalArgumentException::class.java) { runBlocking { inspectDocx(bomb) } }
            assertTrue(err.message!!.contains("压缩炸弹"))
        } finally { assertTrue(bomb.delete()) }

        // 8. Image-only DOCX must not be misreported as blank
        val imageOnly = tempDocx(
            documentBody = "<w:p/>",
            extraEntries = mapOf("word/media/pic.png" to byteArrayOf(1, 2, 3)),
        )
        try {
            val parsed = inspectDocx(imageOnly)
            assertFalse(parsed.meta.ready)
            assertTrue(parsed.meta.blockingReason.contains("嵌入图片"))
        } finally { assertTrue(imageOnly.delete()) }
    }

    private fun tempDocx(documentBody: String, extraEntries: Map<String, ByteArray> = emptyMap()): File {
        val file = File.createTempFile("chatme-docx-", ".docx")
        val entries = linkedMapOf(
            "[Content_Types].xml" to contentTypesXml.toByteArray(StandardCharsets.UTF_8),
            "_rels/.rels" to relsXml.toByteArray(StandardCharsets.UTF_8),
            "word/document.xml" to docXml(documentBody).toByteArray(StandardCharsets.UTF_8),
        )
        entries.putAll(extraEntries)
        writeZip(file, entries)
        return file
    }

    private fun writeZip(target: File, entries: Map<String, ByteArray>) {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        target.writeBytes(out.toByteArray())
    }

    private fun docXml(body: String) = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
<w:body>$body</w:body>
</w:document>"""

    private val contentTypesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>"""

    private val relsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""
}
