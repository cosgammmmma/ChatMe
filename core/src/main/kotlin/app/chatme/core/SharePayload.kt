package app.chatme.core

const val MAX_SHARED_FILES = 4
const val MAX_SHARED_TEXT_CHARS = 128 * 1024

enum class ShareMode {
    SINGLE,
    MULTIPLE,
}

enum class SharedFileKind {
    IMAGE,
    PDF,
    DOCX,
    TEXT,
    UNKNOWN,
    UNSUPPORTED,
}

data class NormalizedShare(
    val text: String,
    val uris: List<String>,
    val declaredMime: String?,
    val warnings: List<String> = emptyList(),
)

private const val PDF_MIME_TYPE = "application/pdf"
private const val DOCX_MIME_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

fun classifySharedMime(rawMime: String?): SharedFileKind {
    val mime = rawMime?.trim()?.lowercase()?.substringBefore(';').orEmpty()
    if (mime.isEmpty() || mime == "*/*" || mime == "application/octet-stream") return SharedFileKind.UNKNOWN
    return when {
        mime.startsWith("image/") -> SharedFileKind.IMAGE
        mime == PDF_MIME_TYPE -> SharedFileKind.PDF
        mime == DOCX_MIME_TYPE -> SharedFileKind.DOCX
        mime.startsWith("text/") || mime in setOf(
            "application/json",
            "application/xml",
            "application/javascript",
            "application/x-yaml",
        ) -> SharedFileKind.TEXT
        mime.startsWith("video/") ||
            mime.startsWith("audio/") ||
            mime.endsWith("package-archive") ||
            mime in setOf(
                "application/msword",
                "application/vnd.ms-word.document.macroenabled.12",
                "application/x-rar-compressed",
                "application/x-7z-compressed",
            ) -> SharedFileKind.UNSUPPORTED
        else -> SharedFileKind.UNKNOWN
    }
}

/** Only content:// URIs are accepted from external share intents; reject file:// and network schemes. */
fun isAllowedShareUriScheme(rawUri: String): Boolean {
    val trimmed = rawUri.trim()
    val colon = trimmed.indexOf(':')
    if (colon <= 0) return false
    return trimmed.substring(0, colon).equals("content", ignoreCase = true)
}

fun normalizeSharePayload(
    mode: ShareMode,
    declaredMime: String?,
    subject: String?,
    text: String?,
    rawUris: List<String>,
    maxFiles: Int = MAX_SHARED_FILES,
    maxTextChars: Int = MAX_SHARED_TEXT_CHARS,
): NormalizedShare {
    val cleanSubject = subject?.trim().orEmpty()
    val cleanText = text?.trim().orEmpty()
    val combinedText = when {
        cleanSubject.isEmpty() -> cleanText
        cleanText.isEmpty() -> cleanSubject
        cleanText.startsWith(cleanSubject) -> cleanText
        else -> "$cleanSubject\n$cleanText"
    }
    require(combinedText.length <= maxTextChars) { "分享文本超过 $maxTextChars 字符上限，请分段粘贴" }

    val distinctUris = rawUris.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    val validUris = mutableListOf<String>()
    val rejectedUris = mutableListOf<String>()
    for (uri in distinctUris) {
        if (isAllowedShareUriScheme(uri)) validUris += uri else rejectedUris += uri
    }

    val warnings = mutableListOf<String>()
    if (rejectedUris.isNotEmpty()) {
        warnings += "已忽略 ${rejectedUris.size} 个非 content:// 分享路径"
    }

    val effectiveMax = if (mode == ShareMode.SINGLE) minOf(1, maxFiles) else maxFiles
    val mime = declaredMime?.trim()?.lowercase()?.substringBefore(';')?.ifEmpty { null }
    if (validUris.isNotEmpty()) {
        require(classifySharedMime(mime) != SharedFileKind.UNSUPPORTED) {
            "不支持分享此类型文件（$mime）；仅支持图片、文本、PDF 与 DOCX"
        }
        require(validUris.size <= effectiveMax) {
            if (mode == ShareMode.SINGLE) "单文件分享仅支持 1 个附件" else "单次分享最多支持 $maxFiles 个附件，请分批分享"
        }
    }

    if (combinedText.isEmpty() && validUris.isEmpty()) {
        if (rejectedUris.isNotEmpty()) {
            throw IllegalArgumentException("仅支持通过系统 content:// 权限分享文件，已拒绝不安全路径")
        }
        throw IllegalArgumentException("未收到可导入的分享文本或附件")
    }

    return NormalizedShare(
        text = combinedText,
        uris = validUris,
        declaredMime = mime,
        warnings = warnings,
    )
}

fun mergeSharedDraft(existingDraft: String, sharedText: String): String {
    val incoming = sharedText.trim()
    if (incoming.isEmpty()) return existingDraft
    if (existingDraft.isBlank()) return incoming
    return "${existingDraft.trimEnd()}\n\n$incoming"
}
