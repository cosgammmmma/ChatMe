package app.chatme.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.util.UUID

data class PendingFile(val name: String, val mime: String, val path: String)

/** Copies a content uri into app storage. The picker grant dies when the screen does. */
fun copyPicked(context: Context, uri: Uri, image: Boolean): PendingFile {
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    } ?: uri.lastPathSegment ?: "未命名"
    val mime = resolver.getType(uri) ?: if (image) "image/jpeg" else "application/octet-stream"
    val dir = File(context.filesDir, "picked").apply { mkdirs() }
    val file = File(dir, "${UUID.randomUUID()}-${name.replace(File.separatorChar, '_')}")
    resolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } }
        ?: error("读不到这个文件")
    return PendingFile(name, mime, file.absolutePath)
}
