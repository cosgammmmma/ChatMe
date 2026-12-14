package app.chatme.data

import androidx.room.withTransaction
import java.io.File

/** Recover interrupted streams and retain files owned by saved messages or drafts. */
internal suspend fun recoverStorage(db: AppDb, dir: File) {
    db.withTransaction {
        db.chat().interruptUnfinished()
        db.chat().deleteOrphanAttachments()
    }
    if (dir.exists()) {
        val files = checkNotNull(dir.listFiles()) { "无法读取附件目录" }
        cleanupUnusedFiles(db, dir, files.filter { it.isFile }.map { it.path })
    }
}
