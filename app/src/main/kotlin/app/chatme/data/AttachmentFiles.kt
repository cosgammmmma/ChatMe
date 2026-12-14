package app.chatme.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.coroutineContext

internal const val MAX_FILE_BYTES = 5L * 1024 * 1024

private val readers = mutableMapOf<String, Int>()

// Skipped candidates are reconsidered by the startup orphan scan, never deleted on a stale check.
internal suspend fun <T> readingFiles(paths: List<String>, read: suspend () -> T): T {
    val keys = paths.map { File(it).canonicalPath }
    synchronized(readers) { keys.forEach { readers[it] = (readers[it] ?: 0) + 1 } }
    try {
        return read()
    } finally {
        synchronized(readers) {
            keys.forEach {
                val remaining = readers.getValue(it) - 1
                if (remaining == 0) readers.remove(it) else readers[it] = remaining
            }
        }
    }
}

/** The creator owns the new file until a draft or message takes ownership. */
internal fun newPickedFile(dir: File): File {
    check(dir.isDirectory || dir.mkdirs()) { "无法创建附件目录" }
    return File.createTempFile("picked-", null, dir)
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

/** Only for uncommitted files or after the last reference has been checked. */
internal fun deletePickedFile(dir: File, path: String) {
    val file = File(path)
    require(file.canonicalFile.parentFile == dir.canonicalFile && !file.isDirectory) { "附件路径不在私有附件目录" }
    if (file.exists() && !file.delete()) throw IOException("无法删除本地附件")
}

internal suspend fun cleanupUnusedFiles(
    db: AppDb,
    pickedDir: File,
    candidatePaths: Iterable<String>,
    extraRetained: Set<String> = emptySet(),
) {
    val distinct = candidatePaths.distinct()
    if (distinct.isEmpty()) return
    withContext(Dispatchers.IO) {
        val retained = (db.chat().attachmentPaths() + db.admission.pendingPaths() + extraRetained).mapTo(hashSetOf()) { File(it).canonicalPath }
        for (path in distinct) {
            val key = File(path).canonicalPath
            synchronized(readers) {
                if (key !in retained && key !in readers) deletePickedFile(pickedDir, path)
            }
        }
    }
}
