package app.chatme.data

import androidx.room.withTransaction
import java.io.File

/** Recover interrupted streams and retain files owned by saved messages or drafts. */
internal suspend fun recoverStorage(db: AppDb, dir: File) {
    db.withTransaction {
        val chat = db.chat()
        for (row in chat.streamingMessages()) {
            chat.interruptMessage(row.id, row.normalizeInterruptedTrace("进程重启或中断，未自动重发"))
        }
        chat.interruptUnfinished()
        chat.deleteOrphanAttachments()
    }
    if (dir.exists()) {
        val files = checkNotNull(dir.listFiles()) { "无法读取附件目录" }
        cleanupUnusedFiles(db, dir, files.filter { it.isFile }.map { it.path })
    }
}
