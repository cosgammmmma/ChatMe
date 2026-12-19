package app.chatme.documents

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import app.chatme.data.MAX_FILE_BYTES
import app.chatme.data.deletePickedFile
import app.chatme.data.newPickedFile
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal const val PDF_MIME = "application/pdf"
internal const val DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
internal const val MAX_DOC_CHARS = 128 * 1024
internal const val MAX_PDF_PAGES = 100
internal const val MAX_OCR_PAGES = 8
internal const val MAX_PDF_IMAGE_PAGES = 4
internal const val MAX_DOCX_ENTRIES = 512
internal const val MAX_DOCX_ENTRY_BYTES = 8L * 1024 * 1024
internal const val MAX_DOCX_UNCOMPRESSED_BYTES = 20L * 1024 * 1024
internal const val DOC_PARSE_TIMEOUT_MS = 30_000L
private const val PDF_RENDER_MAX_EDGE = 1600

private val ole2Magic = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
private val tableTag = Regex("<w:tbl(?:\\s|>|/)")
private val formulaTag = Regex("<m:oMath(?:\\s|>|/)")
private val externalTarget = Regex("""TargetMode\s*=\s*["']External["']""", RegexOption.IGNORE_CASE)
private val unsafeXmlDecl = Regex("<!(?:DOCTYPE|ENTITY)\\b", RegexOption.IGNORE_CASE)

enum class PdfMode(val label: String) {
    TEXT("提取文字"),
    OCR("本地 OCR"),
    IMAGES("图片发模型"),
}

data class DocMeta(
    val kind: String,
    val totalUnits: Int,
    val textPages: List<Int> = emptyList(),
    val scannedPages: List<Int> = emptyList(),
    val rangeSpec: String = "",
    val selectedUnits: List<Int> = emptyList(),
    val pdfMode: PdfMode = PdfMode.TEXT,
    val notes: List<String> = emptyList(),
    val renderedImages: List<String> = emptyList(),
    val ready: Boolean = true,
    val blockingReason: String = "",
    val digests: List<String> = emptyList(),
)

internal data class ParsedDocument(
    val mime: String,
    val text: String?,
    val meta: DocMeta,
)

internal fun ensurePdfBoxInit(context: Context) {
    if (!PDFBoxResourceLoader.isReady()) PDFBoxResourceLoader.init(context.applicationContext)
}

internal fun parseRangeSpec(spec: String, total: Int, unit: String): List<Int> {
    require(total > 0) { "文档没有可选$unit" }
    val normalized = spec.trim()
        .replace('，', ',')
        .replace('、', ',')
        .replace('－', '-')
        .replace('—', '-')
        .replace('~', '-')
        .replace('～', '-')
    require(normalized.isNotEmpty()) { "请输入${unit}范围，例如 1-3 或 1,3" }
    val selected = sortedSetOf<Int>()
    normalized.split(',').forEach { rawPart ->
        val part = rawPart.trim()
        require(part.isNotEmpty()) { "${unit}范围格式无效：$spec" }
        val bounds = part.split('-')
        when (bounds.size) {
            1 -> {
                val n = bounds[0].trim().toIntOrNull() ?: throw IllegalArgumentException("无效${unit}码：$part")
                require(n in 1..total) { "${unit}码超出范围（1-$total）：$n" }
                selected.add(n)
            }
            2 -> {
                val start = bounds[0].trim().toIntOrNull() ?: throw IllegalArgumentException("无效${unit}范围：$part")
                val end = bounds[1].trim().toIntOrNull() ?: throw IllegalArgumentException("无效${unit}范围：$part")
                require(start in 1..total && end in 1..total && start <= end) {
                    "${unit}范围无效（应为 1-$total 且起止递增）：$part"
                }
                for (n in start..end) selected.add(n)
            }
            else -> throw IllegalArgumentException("${unit}范围格式无效：$part")
        }
    }
    return selected.toList()
}

internal fun formatRanges(items: List<Int>): String {
    if (items.isEmpty()) return ""
    val sorted = items.distinct().sorted()
    val parts = mutableListOf<String>()
    var start = sorted.first()
    var prev = start
    for (i in 1 until sorted.size) {
        val current = sorted[i]
        if (current == prev + 1) {
            prev = current
        } else {
            parts.add(if (start == prev) "$start" else "$start-$prev")
            start = current
            prev = current
        }
    }
    parts.add(if (start == prev) "$start" else "$start-$prev")
    return parts.joinToString(",")
}

internal fun hasPdfHeader(file: File): Boolean {
    val head = readHead(file, 1024)
    return head.toString(Charsets.ISO_8859_1).contains("%PDF-")
}

internal fun hasZipHeader(file: File): Boolean {
    val head = readHead(file, 4)
    return head.size >= 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() && head[2] == 0x03.toByte() && head[3] == 0x04.toByte()
}

internal fun hasOle2Header(file: File): Boolean {
    val head = readHead(file, 8)
    return head.size >= 8 && head.copyOf(8).contentEquals(ole2Magic)
}

private fun readHead(file: File, limit: Int): ByteArray {
    if (!file.isFile) return ByteArray(0)
    return file.inputStream().use { input ->
        val buf = ByteArray(limit)
        var total = 0
        while (total < limit) {
            val n = input.read(buf, total, limit - total)
            if (n == -1) break
            total += n
        }
        buf.copyOf(total)
    }
}

private data class DocxScan(
    val documentXml: ByteArray,
    val imageCount: Int,
    val tableCount: Int,
    val formulaCount: Int,
    val externalLinkCount: Int,
    val hasNotesOrComments: Boolean,
)

private fun decodeXmlForSafetyScan(bytes: ByteArray): String = when {
    bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> String(bytes, Charsets.UTF_16BE)
    bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> String(bytes, Charsets.UTF_16LE)
    else -> String(bytes, Charsets.UTF_8)
}

private suspend fun scanDocxZip(file: File): DocxScan {
    if (hasOle2Header(file)) throw IllegalArgumentException("文档已加密或为旧版 .doc 格式，不支持读取")
    require(hasZipHeader(file)) { "DOCX 文件损坏或格式不正确" }
    var entries = 0
    var totalUncompressed = 0L
    var documentXml: ByteArray? = null
    var imageCount = 0
    var tableCount = 0
    var formulaCount = 0
    var externalLinkCount = 0
    var hasNotesOrComments = false
    val buffer = ByteArray(8192)
    try {
        ZipInputStream(file.inputStream().buffered()).use { zip ->
            while (true) {
                coroutineContext.ensureActive()
                val entry = zip.nextEntry ?: break
                entries++
                require(entries <= MAX_DOCX_ENTRIES) { "DOCX 解压条目超过 $MAX_DOCX_ENTRIES 个，已拒绝读取" }
                val rawName = entry.name
                require(
                    rawName.isNotEmpty() &&
                        !rawName.startsWith("/") &&
                        !rawName.startsWith("\\") &&
                        !rawName.contains('\u0000') &&
                        !rawName.contains(':') &&
                        rawName.replace('\\', '/').split('/').none { it == ".." },
                ) { "DOCX 包含不安全路径，已拒绝读取" }
                val lower = rawName.replace('\\', '/').lowercase()
                require(lower != "word/vbaproject.bin" && !lower.startsWith("word/vba/") && !lower.endsWith(".vba")) {
                    "不支持含宏的 Word 文档，已拒绝读取"
                }
                if (!entry.isDirectory && lower.startsWith("word/media/")) imageCount++
                if (lower in setOf("word/comments.xml", "word/footnotes.xml", "word/endnotes.xml")) hasNotesOrComments = true
                val captureXml = !entry.isDirectory && (lower.endsWith(".xml") || lower.endsWith(".rels"))
                val out = if (captureXml) ByteArrayOutputStream() else null
                var entryBytes = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val count = zip.read(buffer)
                    if (count == -1) break
                    entryBytes += count
                    totalUncompressed += count
                    require(entryBytes <= MAX_DOCX_ENTRY_BYTES) { "DOCX 单文件展开超过 8 MiB，疑似异常压缩包，已拒绝读取" }
                    require(totalUncompressed <= MAX_DOCX_UNCOMPRESSED_BYTES) { "DOCX 展开总量超过 20 MiB，疑似压缩炸弹，已拒绝读取" }
                    out?.write(buffer, 0, count)
                }
                zip.closeEntry()
                if (out != null) {
                    val xmlBytes = out.toByteArray()
                    val xml = decodeXmlForSafetyScan(xmlBytes)
                    require(!unsafeXmlDecl.containsMatchIn(xml)) { "DOCX 含不安全 XML 实体声明，已拒绝读取" }
                    if (lower == "word/document.xml") {
                        documentXml = xmlBytes
                        tableCount += tableTag.findAll(xml).count()
                        formulaCount += formulaTag.findAll(xml).count()
                    }
                    if (lower.endsWith(".rels")) {
                        externalLinkCount += externalTarget.findAll(xml).count()
                    }
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalArgumentException) {
        throw e
    } catch (e: Exception) {
        throw IOException("DOCX 文件损坏或压缩结构异常", e)
    }
    val docBytes = documentXml ?: throw IllegalArgumentException("DOCX 缺少正文结构（word/document.xml），文件可能损坏")
    return DocxScan(docBytes, imageCount, tableCount, formulaCount, externalLinkCount, hasNotesOrComments)
}

private fun extractDocxParagraphs(xmlBytes: ByteArray): List<String> {
    val paragraphs = mutableListOf<String>()
    val skippedTags = setOf("del", "instrText", "delInstrText", "Fallback")
    val rowStack = ArrayDeque<MutableList<String>>()
    val cellStack = ArrayDeque<StringBuilder>()
    val paraStack = ArrayDeque<StringBuilder>()
    var skipDepth = 0
    var textDepth = 0
    val factory = SAXParserFactory.newInstance().apply {
        isNamespaceAware = true
        isValidating = false
    }
    factory.newSAXParser().parse(
        InputSource(ByteArrayInputStream(xmlBytes)),
        object : DefaultHandler() {
            override fun resolveEntity(publicId: String?, systemId: String?): InputSource {
                throw SAXException("DOCX 不允许加载外部实体")
            }

            override fun notationDecl(name: String?, publicId: String?, systemId: String?) {
                throw SAXException("DOCX 不允许 DTD 声明")
            }

            override fun unparsedEntityDecl(name: String?, publicId: String?, systemId: String?, notationName: String?) {
                throw SAXException("DOCX 不允许实体声明")
            }

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                val tag = (localName ?: "").ifEmpty { (qName ?: "").substringAfter(':') }
                if (tag in skippedTags) {
                    skipDepth++
                    return
                }
                if (skipDepth > 0) return
                when (tag) {
                    "tr" -> rowStack.addLast(mutableListOf())
                    "tc" -> cellStack.addLast(StringBuilder())
                    "p" -> paraStack.addLast(StringBuilder())
                    "t" -> textDepth++
                    "tab" -> paraStack.lastOrNull()?.append('\t')
                    "br", "cr" -> paraStack.lastOrNull()?.append('\n')
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (skipDepth == 0 && textDepth > 0) {
                    paraStack.lastOrNull()?.append(ch, start, length)
                }
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val tag = (localName ?: "").ifEmpty { (qName ?: "").substringAfter(':') }
                if (tag in skippedTags) {
                    if (skipDepth > 0) skipDepth--
                    return
                }
                if (skipDepth > 0) return
                when (tag) {
                    "t" -> if (textDepth > 0) textDepth--
                    "p" -> {
                        val text = paraStack.removeLastOrNull()?.toString()?.trim().orEmpty()
                        if (text.isNotEmpty()) {
                            val cell = cellStack.lastOrNull()
                            if (cell != null) {
                                if (cell.isNotEmpty()) cell.append(' ')
                                cell.append(text)
                            } else {
                                paragraphs.add(text)
                            }
                        }
                    }
                    "tc" -> {
                        val cellText = cellStack.removeLastOrNull()?.toString()?.trim().orEmpty()
                        rowStack.lastOrNull()?.add(cellText)
                    }
                    "tr" -> {
                        val row = rowStack.removeLastOrNull().orEmpty()
                        if (row.any { it.isNotEmpty() }) {
                            val line = row.joinToString(" | ")
                            val parentCell = cellStack.lastOrNull()
                            if (parentCell != null) {
                                if (parentCell.isNotEmpty()) parentCell.append("; ")
                                parentCell.append(line)
                            } else {
                                paragraphs.add(line)
                            }
                        }
                    }
                }
            }
        },
    )
    return paragraphs
}

internal suspend fun inspectDocx(
    file: File, rangeSpec: String? = null, afterScan: suspend () -> Unit = {},
): ParsedDocument = withTimeout(DOC_PARSE_TIMEOUT_MS) {
    require(file.length() in 1..MAX_FILE_BYTES) { "DOCX 缺失、为空或超过 5 MiB" }
    val scan = scanDocxZip(file)
    afterScan()
    val paragraphs = try {
        extractDocxParagraphs(scan.documentXml)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw IOException("DOCX 正文解析失败：${e.message}", e)
    }
    coroutineContext.ensureActive()
    val notes = buildList {
        if (scan.tableCount > 0) add("含 ${scan.tableCount} 个表格（已提取单元格文字，不保留表格网格与合并布局）")
        if (scan.imageCount > 0) add("含 ${scan.imageCount} 张嵌入图片（仅提取文字，未提取嵌入图片）")
        if (scan.formulaCount > 0) add("含 ${scan.formulaCount} 处公式对象（复杂公式排版未保留）")
        if (scan.externalLinkCount > 0) add("含 ${scan.externalLinkCount} 处外部链接/资源引用（不会下载外部资源）")
        if (scan.hasNotesOrComments) add("含批注或脚注（仅提取正文，批注/脚注排版未完整保留）")
        if (isEmpty()) add("已提取 DOCX 正文文字，字体、页眉页脚与版式未保留")
    }
    if (paragraphs.isEmpty()) {
        if (scan.imageCount > 0) {
            return@withTimeout ParsedDocument(
                DOCX_MIME,
                null,
                DocMeta(
                    kind = "docx",
                    totalUnits = 0,
                    notes = notes,
                    ready = false,
                    blockingReason = "DOCX 未提取到正文文字，但含 ${scan.imageCount} 张嵌入图片；当前 DOCX 模式仅提取文字",
                ),
            )
        }
        throw IllegalArgumentException("DOCX 未包含可读正文")
    }
    val selected = if (rangeSpec == null) (1..paragraphs.size).toList() else parseRangeSpec(rangeSpec, paragraphs.size, "段")
    val selectedSpec = formatRanges(selected)
    val combined = selected.joinToString("\n") { paragraphs[it - 1] }
    if (combined.length > MAX_DOC_CHARS) {
        val hint = if (selected.size == 1) "所选单段正文超过上限（$MAX_DOC_CHARS 字符），请拆分文档后重选"
        else "DOCX 已选第 $selectedSpec 段共 ${combined.length} 字符（共 ${paragraphs.size} 段），超过单文档上限（$MAX_DOC_CHARS 字符），请点此附件缩小段落范围"
        return@withTimeout ParsedDocument(
            DOCX_MIME,
            null,
            DocMeta(
                kind = "docx",
                totalUnits = paragraphs.size,
                rangeSpec = selectedSpec,
                selectedUnits = selected,
                notes = notes,
                ready = false,
                blockingReason = hint,
            ),
        )
    }
    ParsedDocument(
        DOCX_MIME,
        combined,
        DocMeta(
            kind = "docx",
            totalUnits = paragraphs.size,
            rangeSpec = selectedSpec,
            selectedUnits = selected,
            notes = notes,
            ready = true,
        ),
    )
}

private data class PdfScan(
    val totalPages: Int,
    val pageTexts: Map<Int, String>,
    val textPages: List<Int>,
    val scannedPages: List<Int>,
    val imagePages: List<Int>,
)

private suspend fun scanPdf(file: File): PdfScan {
    require(file.length() in 1..MAX_FILE_BYTES) { "PDF 缺失、为空或超过 5 MiB" }
    require(hasPdfHeader(file)) { "PDF 文件损坏或格式不正确" }
    val document = try {
        PDDocument.load(file)
    } catch (e: CancellationException) {
        throw e
    } catch (e: InvalidPasswordException) {
        throw IOException("PDF 已加密，请先解密后再选择", e)
    } catch (e: Exception) {
        throw IOException("PDF 文件损坏或无法解析", e)
    }
    document.use { doc ->
        if (doc.isEncrypted && !doc.currentAccessPermission.canExtractContent()) {
            throw IOException("PDF 受权限保护，禁止提取文字")
        }
        val total = doc.numberOfPages
        require(total in 1..MAX_PDF_PAGES) { "PDF 页数为空或超过 $MAX_PDF_PAGES 页，请拆分后再选择" }
        val stripper = PDFTextStripper()
        val pageTexts = LinkedHashMap<Int, String>()
        val textPages = mutableListOf<Int>()
        val scannedPages = mutableListOf<Int>()
        val imagePages = mutableListOf<Int>()
        for (pageNumber in 1..total) {
            coroutineContext.ensureActive()
            stripper.startPage = pageNumber
            stripper.endPage = pageNumber
            val text = try {
                stripper.getText(doc).trim()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw IOException("PDF 第 $pageNumber 页文字读取失败", e)
            }
            val page = doc.getPage(pageNumber - 1)
            val hasImage = pageHasImage(page)
            if (hasImage) imagePages.add(pageNumber)
            if (text.isNotEmpty()) {
                textPages.add(pageNumber)
                pageTexts[pageNumber] = text
            } else if (hasImage || page.hasContents()) {
                scannedPages.add(pageNumber)
            }
        }
        return PdfScan(total, pageTexts, textPages, scannedPages, imagePages)
    }
}

private fun pageHasImage(page: PDPage): Boolean {
    val resources = page.resources ?: return false
    return try {
        resources.xObjectNames.any { name -> resources.isImageXObject(name) }
    } catch (_: IOException) {
        page.hasContents()
    }
}

internal suspend fun inspectPdf(
    file: File,
    pageSpec: String? = null,
    mode: PdfMode = PdfMode.TEXT,
    pickedDir: File? = null,
    ocr: suspend (Bitmap) -> String = ::recognizeTextOnDevice,
): ParsedDocument = withTimeout(DOC_PARSE_TIMEOUT_MS) {
    val scan = scanPdf(file)
    if (scan.textPages.isEmpty() && scan.scannedPages.isEmpty()) {
        throw IllegalArgumentException("PDF 未检测到可读文字或图像内容")
    }
    if (pageSpec == null && scan.textPages.isEmpty()) {
        val suggested = scan.scannedPages.take(MAX_OCR_PAGES)
        val range = formatRanges(suggested)
        return@withTimeout ParsedDocument(
            PDF_MIME,
            null,
            DocMeta(
                kind = "pdf",
                totalUnits = scan.totalPages,
                textPages = emptyList(),
                scannedPages = scan.scannedPages,
                rangeSpec = range,
                selectedUnits = suggested,
                pdfMode = PdfMode.OCR,
                notes = listOf("第 ${formatRanges(scan.scannedPages)} 页无文字层，不是空白文档；请点此附件选择「本地 OCR」或「图片发模型」"),
                ready = false,
                blockingReason = "检测到扫描/无文字层 PDF（共 ${scan.totalPages} 页），请点此附件选择「本地 OCR」或「图片发模型」及页码范围",
            ),
        )
    }
    val selected = if (pageSpec == null) (1..scan.totalPages).toList() else parseRangeSpec(pageSpec, scan.totalPages, "页")
    val selectedSpec = formatRanges(selected)
    when (mode) {
        PdfMode.TEXT -> {
            val selectedTextPages = selected.filter { it in scan.textPages }
            val selectedScanned = selected.filter { it in scan.scannedPages }
            if (selectedTextPages.isEmpty()) {
                val reason = if (selectedScanned.isNotEmpty()) {
                    "所选第 $selectedSpec 页均无文字层（非空白文档），请切换「本地 OCR」或「图片发模型」"
                } else {
                    "所选第 $selectedSpec 页没有可读文字"
                }
                return@withTimeout ParsedDocument(
                    PDF_MIME,
                    null,
                    DocMeta(
                        kind = "pdf",
                        totalUnits = scan.totalPages,
                        textPages = scan.textPages,
                        scannedPages = scan.scannedPages,
                        rangeSpec = selectedSpec,
                        selectedUnits = selected,
                        pdfMode = PdfMode.TEXT,
                        notes = listOf(reason),
                        ready = false,
                        blockingReason = reason,
                    ),
                )
            }
            val combined = selected.joinToString("\n\n") { page ->
                val text = scan.pageTexts[page]
                when {
                    text != null -> "[第 $page 页]\n$text"
                    page in scan.scannedPages -> "[第 $page 页：无文字层，文字模式未读取内容]"
                    else -> "[第 $page 页：无可读文字]"
                }
            }
            val notes = buildList {
                if (selectedScanned.isNotEmpty()) {
                    add("第 ${formatRanges(selectedScanned)} 页无文字层，文字模式未读取；可点此附件切换「本地 OCR」或「图片发模型」")
                }
                val embedded = selected.filter { it in scan.imagePages && it in scan.textPages }
                if (embedded.isNotEmpty()) {
                    add("第 ${formatRanges(embedded)} 页含嵌入图片，文字模式不发送图片")
                }
                add("已提取第 ${formatRanges(selectedTextPages)} 页文字；PDF 分栏、公式与复杂版式未保留")
            }
            if (combined.length > MAX_DOC_CHARS) {
                return@withTimeout ParsedDocument(
                    PDF_MIME,
                    null,
                    DocMeta(
                        kind = "pdf",
                        totalUnits = scan.totalPages,
                        textPages = scan.textPages,
                        scannedPages = scan.scannedPages,
                        rangeSpec = selectedSpec,
                        selectedUnits = selected,
                        pdfMode = PdfMode.TEXT,
                        notes = notes,
                        ready = false,
                        blockingReason = "已选第 $selectedSpec 页共 ${combined.length} 字符，超过单文档上限（$MAX_DOC_CHARS 字符），请点此附件缩小页码范围",
                    ),
                )
            }
            ParsedDocument(
                PDF_MIME,
                combined,
                DocMeta(
                    kind = "pdf",
                    totalUnits = scan.totalPages,
                    textPages = scan.textPages,
                    scannedPages = scan.scannedPages,
                    rangeSpec = selectedSpec,
                    selectedUnits = selected,
                    pdfMode = PdfMode.TEXT,
                    notes = notes,
                    ready = true,
                ),
            )
        }
        PdfMode.OCR -> {
            require(selected.size <= MAX_OCR_PAGES) { "本地 OCR 每次最多处理 $MAX_OCR_PAGES 页，请缩小页码范围" }
            val parts = mutableListOf<String>()
            val emptyPages = mutableListOf<Int>()
            withPdfRenderer(file) { renderer ->
                selected.forEach { pageNumber ->
                    coroutineContext.ensureActive()
                    val bitmap = renderPageBitmap(renderer, pageNumber, PDF_RENDER_MAX_EDGE)
                    val recognized = try {
                        ocr(bitmap).trim()
                    } finally {
                        bitmap.recycle()
                    }
                    if (recognized.isEmpty()) {
                        emptyPages.add(pageNumber)
                        parts.add("[第 $pageNumber 页（本地 OCR）：未识别到可读文字]")
                    } else {
                        parts.add("[第 $pageNumber 页（本地 OCR）]\n$recognized")
                    }
                }
            }
            if (emptyPages.size == selected.size) {
                val reason = "所选第 $selectedSpec 页本地 OCR 未识别到可读文字，可改用「图片发模型」"
                return@withTimeout ParsedDocument(
                    PDF_MIME,
                    null,
                    DocMeta(
                        kind = "pdf",
                        totalUnits = scan.totalPages,
                        textPages = scan.textPages,
                        scannedPages = scan.scannedPages,
                        rangeSpec = selectedSpec,
                        selectedUnits = selected,
                        pdfMode = PdfMode.OCR,
                        notes = listOf(reason),
                        ready = false,
                        blockingReason = reason,
                    ),
                )
            }
            val combined = parts.joinToString("\n\n")
            val notes = buildList {
                add("已完成第 $selectedSpec 页离线本地 OCR（中英文）；表格/公式排版与图片内容未保留")
                if (emptyPages.isNotEmpty()) add("第 ${formatRanges(emptyPages)} 页本地 OCR 未识别到文字，可改用「图片发模型」")
            }
            if (combined.length > MAX_DOC_CHARS) {
                return@withTimeout ParsedDocument(
                    PDF_MIME,
                    null,
                    DocMeta(
                        kind = "pdf",
                        totalUnits = scan.totalPages,
                        textPages = scan.textPages,
                        scannedPages = scan.scannedPages,
                        rangeSpec = selectedSpec,
                        selectedUnits = selected,
                        pdfMode = PdfMode.OCR,
                        notes = notes,
                        ready = false,
                        blockingReason = "OCR 第 $selectedSpec 页共 ${combined.length} 字符，超过单文档上限（$MAX_DOC_CHARS 字符），请缩小页码范围",
                    ),
                )
            }
            ParsedDocument(
                PDF_MIME,
                combined,
                DocMeta(
                    kind = "pdf",
                    totalUnits = scan.totalPages,
                    textPages = scan.textPages,
                    scannedPages = scan.scannedPages,
                    rangeSpec = selectedSpec,
                    selectedUnits = selected,
                    pdfMode = PdfMode.OCR,
                    notes = notes,
                    ready = true,
                ),
            )
        }
        PdfMode.IMAGES -> {
            require(selected.size <= MAX_PDF_IMAGE_PAGES) { "图片发模型每次最多 $MAX_PDF_IMAGE_PAGES 页，请缩小页码范围" }
            val dir = requireNotNull(pickedDir) { "缺少私有附件目录，无法导出页面图片" }
            check(dir.isDirectory || dir.mkdirs()) { "无法创建附件目录" }
            val created = mutableListOf<String>()
            try {
                withPdfRenderer(file) { renderer ->
                    selected.forEach { pageNumber ->
                        coroutineContext.ensureActive()
                        val bitmap = renderPageBitmap(renderer, pageNumber, PDF_RENDER_MAX_EDGE)
                        try {
                            val outFile = newPickedFile(dir)
                            created.add(outFile.absolutePath)
                            outFile.outputStream().use { output ->
                                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "渲染第 $pageNumber 页图片失败" }
                            }
                            require(outFile.length() in 1..MAX_FILE_BYTES) { "第 $pageNumber 页渲染图片超过 5 MiB，请改用本地 OCR" }
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            } catch (e: Exception) {
                created.forEach { runCatching { deletePickedFile(dir, it) } }
                throw e
            }
            ParsedDocument(
                PDF_MIME,
                null,
                DocMeta(
                    kind = "pdf",
                    totalUnits = scan.totalPages,
                    textPages = scan.textPages,
                    scannedPages = scan.scannedPages,
                    rangeSpec = selectedSpec,
                    selectedUnits = selected,
                    pdfMode = PdfMode.IMAGES,
                    notes = listOf("已将第 $selectedSpec 页转为 ${created.size} 张图片；发送受模型看图能力与 4 张/12 MiB 上限约束，不会自动切模型"),
                    renderedImages = created,
                    ready = true,
                ),
            )
        }
    }
}

private inline fun <T> withPdfRenderer(file: File, block: (PdfRenderer) -> T): T {
    val pfd = try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    } catch (e: Exception) {
        throw IOException("无法打开 PDF 文件", e)
    }
    return pfd.use { descriptor ->
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (e: SecurityException) {
            throw IOException("PDF 已加密，无法渲染页面", e)
        } catch (e: Exception) {
            throw IOException("PDF 渲染初始化失败，文件可能损坏", e)
        }
        renderer.use(block)
    }
}

private fun renderPageBitmap(renderer: PdfRenderer, pageNumber: Int, maxEdge: Int): Bitmap {
    require(pageNumber in 1..renderer.pageCount) { "PDF 页码超出范围：$pageNumber" }
    return renderer.openPage(pageNumber - 1).use { page ->
        val w = maxOf(1, page.width)
        val h = maxOf(1, page.height)
        val scale = minOf(2f, maxEdge.toFloat() / maxOf(w, h).toFloat()).coerceAtLeast(0.5f)
        val targetW = maxOf(1, (w * scale).toInt())
        val targetH = maxOf(1, (h * scale).toInt())
        val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        bitmap
    }
}

internal fun renderPdfPagePreview(file: File, pageNumber: Int, maxEdge: Int = 1024): Bitmap =
    withPdfRenderer(file) { renderer -> renderPageBitmap(renderer, pageNumber, maxEdge) }

internal suspend fun recognizeTextOnDevice(bitmap: Bitmap): String {
    val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    return try {
        suspendCancellableCoroutine { continuation ->
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { result ->
                    if (continuation.isActive) continuation.resume(result.text)
                }
                .addOnFailureListener { error ->
                    if (continuation.isActive) continuation.resumeWithException(IOException("本地 OCR 识别失败：${error.message}", error))
                }
        }
    } finally {
        recognizer.close()
    }
}
