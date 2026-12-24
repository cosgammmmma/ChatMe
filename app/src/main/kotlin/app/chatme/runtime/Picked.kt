package app.chatme.runtime

import app.chatme.core.Cap
import app.chatme.documents.*

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.ensureActive
import app.chatme.data.MAX_FILE_BYTES
import app.chatme.data.copyLimited
import app.chatme.data.deletePickedFile
import app.chatme.data.newPickedFile
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.coroutines.coroutineContext

data class PendingFile(
    val name: String,
    val mime: String,
    val path: String,
    val bytes: Long = 0,
    val text: String? = null,
    val doc: DocMeta? = null,
)

internal const val MAX_TOTAL_BYTES = 12L * 1024 * 1024
internal const val MAX_FILES = 4

/** The display name is metadata, never a storage path. */
internal suspend fun copyPicked(
    context: Context,
    uri: Uri,
    image: Boolean,
    fallbackMime: String? = null,
    modelVision: Cap = Cap.UNKNOWN,
    ocr: suspend (Bitmap) -> String = ::recognizeTextOnDevice,
    pickedDir: File = File(context.filesDir, "picked"),
): PendingFile {
    ensurePdfBoxInit(context)
    val resolver = context.contentResolver
    val name = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (e: SecurityException) {
        throw IOException("没有读取该文件的权限，请重新选择或分享", e)
    } ?: "未命名"
    require(name.length <= 240 && name.none { it.code < 32 }) { "文件名称无效或过长" }
    val resolvedMime = resolver.getType(uri)?.trim()?.lowercase()?.ifEmpty { null }
    val declared = when {
        image -> "image/unknown"
        resolvedMime != null && resolvedMime != "application/octet-stream" && resolvedMime != "*/*" -> resolvedMime
        !fallbackMime.isNullOrBlank() -> fallbackMime.trim().lowercase()
        else -> resolvedMime ?: "application/octet-stream"
    }
    val dir = pickedDir
    val file = newPickedFile(dir)
    var kept = false
    var result: PendingFile? = null
    try {
        withTimeout(30_000) {
            val stream = try {
                resolver.openInputStream(uri)
            } catch (e: SecurityException) {
                throw IOException("没有读取该文件的权限，请重新选择或分享", e)
            } catch (e: FileNotFoundException) {
                throw IOException("文件已不存在或无法读取", e)
            } ?: throw IOException("读不到这个文件")
            stream.use { copyLimited(it, file) }
        }
        val inspected = inspectPicked(
            fileInfo = PendingFile(name, declared, file.absolutePath),
            pickedDir = dir,
            modelVision = modelVision,
            ocr = ocr,
        )
        result = inspected
        coroutineContext.ensureActive()
        kept = true
        return inspected
    } finally {
        if (!kept) {
            val cleanup = result?.allLocalPaths() ?: listOf(file.path)
            cleanup.forEach { deletePickedFile(dir, it) }
        }
    }
}

private fun hasSupportedImageHeader(file: File): Boolean {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    return options.outMimeType in setOf("image/png", "image/jpeg", "image/webp", "image/gif")
}

internal fun inspectImage(fileInfo: PendingFile): PendingFile {
    val file = File(fileInfo.path)
    require(file.length() in 1..MAX_FILE_BYTES) { "附件缺失、为空或超过 5 MiB" }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    require(options.outMimeType in setOf("image/png", "image/jpeg", "image/webp", "image/gif")) { "图片格式不支持或文件损坏" }
    require(options.outWidth > 0 && options.outHeight > 0 && options.outWidth.toLong() * options.outHeight <= 40_000_000) { "图片尺寸无效或超过 4000 万像素" }
    return fileInfo.copy(mime = options.outMimeType, bytes = file.length(), text = null, doc = null)
}

internal suspend fun inspectPicked(
    fileInfo: PendingFile,
    pickedDir: File? = null,
    modelVision: Cap = Cap.UNKNOWN,
    ocr: suspend (Bitmap) -> String = ::recognizeTextOnDevice,
): PendingFile {
    val file = File(fileInfo.path)
    require(file.length() in 1..MAX_FILE_BYTES) { "附件缺失、为空或超过 5 MiB" }
    val ext = fileInfo.name.substringAfterLast('.', "").lowercase()
    val noExt = '.' !in fileInfo.name
    val genericMime = fileInfo.mime in setOf("", "application/octet-stream", "*/*")
    return when {
        fileInfo.mime.startsWith("image/") -> inspectImage(fileInfo)
        ext == "docm" -> throw IllegalArgumentException("不支持含宏的 .docm 文档")
        ext == "doc" -> throw IllegalArgumentException("不支持旧版 .doc 格式，请转为 .docx 后重新选择")
        ext == "pdf" || fileInfo.mime == PDF_MIME || ((noExt || genericMime) && hasPdfHeader(file)) -> {
            val parsed = inspectPdf(file, pickedDir = pickedDir, modelVision = modelVision, ocr = ocr)
            fileInfo.copy(mime = parsed.mime, bytes = file.length(), text = parsed.text, doc = parsed.meta)
        }
        ext == "docx" || fileInfo.mime == DOCX_MIME -> {
            val parsed = inspectDocx(file)
            fileInfo.copy(mime = parsed.mime, bytes = file.length(), text = parsed.text, doc = parsed.meta)
        }
        genericMime && hasSupportedImageHeader(file) -> inspectImage(fileInfo)
        else -> fileInfo.copy(
            mime = "text/plain",
            bytes = file.length(),
            text = readAttachmentText(fileInfo.name, file, allowByMime = noExt && fileInfo.mime.startsWith("text/")),
            doc = null,
        )
    }
}

internal fun validateFiles(files: List<PendingFile>) {
    require(files.size <= MAX_FILES) { "每次最多 4 个附件" }
    require(files.distinctBy { it.path }.size == files.size) { "附件引用重复" }
    val sizes = files.map { File(it.path).length() }
    require(sizes.all { it in 1..MAX_FILE_BYTES }) { "附件缺失、为空或超过 5 MiB" }
    require(sizes.sum() <= MAX_TOTAL_BYTES) { "附件总量不能超过 12 MiB" }
}
