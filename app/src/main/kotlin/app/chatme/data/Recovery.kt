package app.chatme.data

import androidx.room.withTransaction
import app.chatme.ui.deletePickedFile
import java.io.File

/** Recover interrupted streams and retain files owned by saved messages or drafts. */
internal suspend fun recoverStorage(db: AppDb, dir: File) {
    db.withTransaction {
        db.chat().interruptUnfinished()
        db.chat().deleteOrphanDraftAttachments()
    }
    val referenced = db.chat().allAttachments().map { File(it.localPath).canonicalPath }.toSet()
    if (dir.exists()) {
        val files = checkNotNull(dir.listFiles()) { "无法读取附件目录" }
        files.filter { it.isFile && it.canonicalPath !in referenced }.forEach { deletePickedFile(dir, it.path) }
    }
}
