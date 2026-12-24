package app.chatme.runtime

import app.chatme.documents.*

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.CharacterCodingException
import java.io.IOException
import java.security.MessageDigest
import app.chatme.net.ChatImage
import app.chatme.net.ChatTurn

internal const val MAX_TEXT_BYTES = 128 * 1024
internal const val MAX_REQUEST_CHARS = 256 * 1024
internal const val MAX_REQUEST_TURNS = 200

private val textExtensions = setOf(
    "txt", "md", "csv", "tsv", "json", "xml", "yaml", "yml", "toml", "ini", "log",
    "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "html", "css", "sql", "sh",
    "rs", "go", "c", "h", "cpp", "hpp", "swift", "vue", "dart", "rb", "bat", "ps1", "gradle",
)

/** Only strict UTF-8 (optional BOM); never guess an encoding or replace broken bytes. */
internal fun readAttachmentText(name: String, file: File, allowByMime: Boolean = false): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    require(ext in textExtensions || allowByMime) { "不支持此文件类型：$name；仅支持图片、UTF-8 文本/代码、PDF 与 DOCX" }
    require(file.length() in 1..MAX_TEXT_BYTES.toLong()) { "文本附件为空或超过 128 KiB" }
    val bytes = file.inputStream().use { input ->
        val buffer = ByteArray(MAX_TEXT_BYTES + 1)
        var total = 0
        while (total < buffer.size) {
            val n = input.read(buffer, total, buffer.size - total)
            if (n == -1) break
            total += n
        }
        buffer.copyOf(total)
    }
    require(bytes.size <= MAX_TEXT_BYTES) { "文本附件超过 128 KiB" }
    val text = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    } catch (e: CharacterCodingException) {
        throw IOException("文本不是有效 UTF-8，请转换编码后重新选择", e)
    }
    require(text.isNotBlank()) { "文本附件没有可读正文" }
    require(text.none { (it.code < 32 && it !in "\n\r\t") || it.code == 127 }) { "附件含二进制控制字符，不作为文本读取" }
    return text
}

internal fun fileDigest(path: String): List<Byte> {
    val digest = MessageDigest.getInstance("SHA-256")
    File(path).inputStream().use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n == -1) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().toList()
}

internal fun PendingFile.attachedImages(): List<ChatImage> = when {
    mime.startsWith("image/") -> listOf(ChatImage(path, mime))
    doc?.pdfMode == PdfMode.IMAGES -> doc.renderedImages.map { ChatImage(it, "image/png") }
    else -> emptyList()
}

internal fun PendingFile.allLocalPaths(): List<String> = listOf(path) + doc?.renderedImages.orEmpty()

internal fun PendingFile.requestText(): String {
    val meta = doc
    if (meta != null) {
        if (meta.kind == "pdf" && meta.pdfMode == PdfMode.IMAGES) {
            return "\nPDF 图片附件：$name（第 ${meta.rangeSpec} 页 / 共 ${meta.totalUnits} 页）"
        }
        val body = text ?: return ""
        val label = when {
            meta.kind == "docx" -> "DOCX 正文开始（第 ${meta.rangeSpec} 段 / 共 ${meta.totalUnits} 段）"
            meta.pdfMode == PdfMode.OCR -> "PDF 本地 OCR 文字开始（第 ${meta.rangeSpec} 页 / 共 ${meta.totalUnits} 页）"
            else -> "PDF 提取文字开始（第 ${meta.rangeSpec} 页 / 共 ${meta.totalUnits} 页）"
        }
        return "\n\n[附件：$name；$label]\n$body\n[附件正文结束]"
    }
    return text?.let { "\n\n[附件：$name；UTF-8 正文开始]\n$it\n[附件正文结束]" }.orEmpty()
}

internal fun validateRequest(turns: List<ChatTurn>, pickedDir: File) {
    require(turns.size <= MAX_REQUEST_TURNS) { "历史超过 200 条消息，请新建对话；未截断历史" }
    require(turns.sumOf { it.text.length.toLong() } <= MAX_REQUEST_CHARS) { "请求正文超过 256 Ki 字符，请缩小文档页码/段落范围、减少附件或新建对话；未截断历史" }
    val images = turns.flatMap { it.images }
    require(images.size <= MAX_FILES) { "含历史图片共超过 4 张，请新建对话；未忽略旧图" }
    validateFiles(images.map { PendingFile("历史图片", it.mime, it.path) })
    images.forEach {
        require(File(it.path).canonicalFile.parentFile == pickedDir.canonicalFile) { "图片路径不在私有附件目录" }
        inspectImage(PendingFile("历史图片", it.mime, it.path))
    }
}
