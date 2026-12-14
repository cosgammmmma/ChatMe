package app.chatme.data

import androidx.room.withTransaction

// Caller holds SessionWrites. Only attachment commands and failed-send recovery replace file rows.
internal suspend fun AppDb.saveDraft(draft: PendingDraft) {
    val row = draft.row
    val id = row.id
    val revision = admission.revision(id)
    withTransaction {
        if (chat().conversation(id) == null) {
            check(draft.quick) { "对话已不存在" }
            if (row.draftText.isEmpty() && draft.files.isNullOrEmpty()) return@withTransaction
            chat().upsertConversation(row)
        }
        chat().updateDraft(id, row.draftText, System.currentTimeMillis())
        if (draft.quick && (row.draftText.isNotEmpty() || !draft.files.isNullOrEmpty()) && settings().get(KEY_LAST_CHAT) != id) {
            settings().upsert(AppSettingEntity(KEY_LAST_CHAT, id))
        }
        draft.files?.let { files ->
            chat().clearDraftAttachments(id)
            files.forEach { chat().upsertAttachment(it) }
        }
    }
    admission.draftSaved(id, revision, filesCommitted = draft.files != null)
}
