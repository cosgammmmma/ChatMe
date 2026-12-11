package app.chatme.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlin.coroutines.coroutineContext

data class PendingFile(val name: String, val mime: String, val path: String, val bytes: Long = 0, val text: String? = null)

internal const val MAX_FILE_BYTES = 5L * 1024 * 1024
internal const val MAX_TOTAL_BYTES = 12L * 1024 * 1024
internal const val MAX_FILES = 4

/** The display name is metadata, never a storage path. */
internal suspend fun copyPicked(context: Context, uri: Uri, image: Boolean): PendingFile {
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    } ?: "未命名"
    require(name.length <= 240 && name.none { it.code < 32 }) { "文件名称无效或过长" }
    val declared = resolver.getType(uri) ?: "application/octet-stream"
    val dir = File(context.filesDir, "picked")
    check(dir.isDirectory || dir.mkdirs()) { "无法创建附件目录" }
    val file = File(dir, UUID.randomUUID().toString())
    var kept = false
    try {
        withTimeout(30_000) {
            resolver.openInputStream(uri)?.use { copyLimited(it, file) } ?: error("读不到这个文件")
        }
        val result = inspectPicked(PendingFile(name, if (image) "image/unknown" else declared, file.absolutePath))
        coroutineContext.ensureActive()
        kept = true
        return result
    } finally {
        if (!kept) deletePickedFile(dir, file.path)
    }
}

internal fun inspectPicked(fileInfo: PendingFile): PendingFile {
    val file = File(fileInfo.path)
    require(file.length() in 1..MAX_FILE_BYTES) { "附件缺失、为空或超过 5 MiB" }
    return if (fileInfo.mime.startsWith("image/")) {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, options)
            require(options.outMimeType in setOf("image/png", "image/jpeg", "image/webp", "image/gif")) { "图片格式不支持或文件损坏" }
            require(options.outWidth > 0 && options.outHeight > 0 && options.outWidth.toLong() * options.outHeight <= 40_000_000) { "图片尺寸无效或超过 4000 万像素" }
            fileInfo.copy(mime = options.outMimeType, bytes = file.length())
    } else fileInfo.copy(mime = "text/plain", bytes = file.length(), text = readAttachmentText(fileInfo.name, file))
}

internal suspend fun copyLimited(input: InputStream, file: File) {
    file.outputStream().use { output ->
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            coroutineContext.ensureActive()
            val count = runInterruptible { input.read(buffer) }
            if (count == -1) break
            total += count
            require(total <= MAX_FILE_BYTES) { "单个附件不能超过 5 MiB" }
            output.write(buffer, 0, count)
        }
        require(total > 0) { "附件为空" }
    }
}

internal fun validateFiles(files: List<PendingFile>) {
    require(files.size <= MAX_FILES) { "每次最多 4 个附件" }
    require(files.distinctBy { it.path }.size == files.size) { "附件引用重复" }
    val sizes = files.map { File(it.path).length() }
    require(sizes.all { it in 1..MAX_FILE_BYTES }) { "附件缺失、为空或超过 5 MiB" }
    require(sizes.sum() <= MAX_TOTAL_BYTES) { "附件总量不能超过 12 MiB" }
}

internal fun deletePickedFile(dir: File, path: String) {
    val file = File(path)
    require(file.canonicalFile.parentFile == dir.canonicalFile) { "附件路径不在私有附件目录" }
    if (file.exists() && !file.delete()) throw IOException("无法删除本地附件")
}
