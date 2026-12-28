package app.chatme.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Typeface
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

private const val MIB = 1024L * 1024
private val fontExtensions = setOf("ttf", "otf", "ttc", "otc")

private suspend fun InputStream.copyLimited(file: File, limit: Long) = file.outputStream().use { output ->
    val buffer = ByteArray(32 * 1024)
    var total = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = read(buffer)
        if (count < 0) break
        total += count
        require(total <= limit) { "文件过大（上限 ${limit / MIB} MiB）" }
        output.write(buffer, 0, count)
    }
}

private fun Context.styleFile(prefix: String): File {
    val directory = File(filesDir, "appearance")
    check(directory.isDirectory || directory.mkdirs()) { "无法保存外观文件" }
    return File.createTempFile(prefix, ".asset", directory)
}

private suspend fun <T> Context.withImport(uri: Uri, block: suspend (File) -> T): T = withContext(Dispatchers.IO) {
    val temp = File.createTempFile("style-import-", ".tmp", cacheDir)
    try {
        val input = contentResolver.openInputStream(uri) ?: error("无法打开选中的文件")
        input.use { it.copyLimited(temp, 128 * MIB) }
        block(temp)
    } finally {
        temp.delete()
    }
}

internal suspend fun importWallpaper(context: Context, uri: Uri, appearance: Appearance) {
    context.withImport(uri) { source ->
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "无法读取这张图片" }
        val options = BitmapFactory.Options().apply { inSampleSize = 1 }
        while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize > 2400) {
            options.inSampleSize *= 2
        }
        val bitmap = BitmapFactory.decodeFile(source.path, options) ?: error("无法解码壁纸")
        val transform = Matrix()
        val orientation = runCatching {
            ExifInterface(source.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
        }.getOrDefault(1)
        when (orientation) {
            2 -> transform.setScale(-1f, 1f)
            3 -> transform.setRotate(180f)
            4 -> transform.setScale(1f, -1f)
            5, 7 -> {
                transform.setRotate(if (orientation == 5) 90f else -90f)
                transform.postScale(-1f, 1f)
            }
            6 -> transform.setRotate(90f)
            8 -> transform.setRotate(-90f)
        }
        val image = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
        val output = context.styleFile("wallpaper-")
        try {
            output.outputStream().use {
                val format = if (image.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                check(image.compress(format, 90, it)) { "壁纸保存失败" }
            }
            withContext(Dispatchers.Main.immediate) { appearance.setWallpaperFile(output) }
        } finally {
            if (appearance.wallpaper != output) output.delete()
            if (image !== bitmap) image.recycle()
            bitmap.recycle()
        }
    }
}

internal suspend fun importChatFont(
    context: Context,
    uri: Uri,
    appearance: Appearance,
    choose: suspend (List<String>) -> String?,
) {
    context.withImport(uri) { source ->
        val header = source.inputStream().use { it.read() shl 8 or it.read() }
        val output = context.styleFile("font-")
        try {
            val label = if (header == 0x504b) {
                ZipFile(source).use { zip ->
                    require(zip.size() <= 4096) { "字体包内文件过多" }
                    val entries = zip.entries().asSequence().filter {
                        !it.isDirectory && !it.name.startsWith("__MACOSX/") &&
                            it.name.substringAfterLast('.', "").lowercase() in fontExtensions
                    }.map { it.name }.distinct().sorted().toList()
                    require(entries.isNotEmpty()) { "压缩包中没有 TTF、OTF 或 TTC 字体" }
                    val name = entries.singleOrNull()
                        ?: withContext(Dispatchers.Main.immediate) { choose(entries) }
                        ?: return@withImport
                    val entry = zip.getEntry(name) ?: error("字体不存在")
                    zip.getInputStream(entry).use { it.copyLimited(output, 64 * MIB) }
                    name.substringAfterLast('/')
                }
            } else {
                source.inputStream().use { it.copyLimited(output, 64 * MIB) }
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "导入的字体"
            }
            val signature = output.inputStream().use { DataInputStream(it).readInt() }
            require(signature in setOf(0x00010000, 0x4f54544f, 0x74746366, 0x74727565)) { "文件不是受支持的字体" }
            require(Typeface.Builder(output).build() != null) { "无法使用这个字体，请选择 TTF、OTF 或 TTC 文件" }
            withContext(Dispatchers.Main.immediate) { appearance.setFontFile(output, label) }
        } finally {
            if (appearance.font != output) output.delete()
        }
    }
}
