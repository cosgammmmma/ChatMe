package app.chatme.runtime

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun writeUtf8ToUri(context: Context, uri: Uri, content: String, valid: () -> Boolean = { true }): String =
    withContext(Dispatchers.IO) {
        try {
            check(valid()) { "导出来源已失效" }
            val out = context.contentResolver.openOutputStream(uri, "wt")
                ?: context.contentResolver.openOutputStream(uri)
                ?: error("无法写入目标文件")
            out.use { it.write(content.toByteArray(Charsets.UTF_8)) }
            "导出成功"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "写入失败：${e.message}"
        }
    }
