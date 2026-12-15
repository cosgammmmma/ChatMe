package app.chatme.data

import kotlinx.coroutines.ensureActive

// One atomic branch change. Only a normal send consumes a draft and may create a conversation.
internal data class ReplyCreation(
    val reply: MessageEntity, val user: MessageEntity?, val path: List<String>,
    val files: List<AttachmentEntity>, val conversation: ConversationEntity? = null,
)

internal interface ReplyStore {
    val admission: Admission
    suspend fun create(run: ReplyRun, binding: Binding, model: ModelEntity, change: ReplyCreation, revision: Long?)
    suspend fun checkpoint(row: MessageEntity)
    suspend fun finish(row: MessageEntity)
    suspend fun saveDraft(draft: PendingDraft)
}

internal class RoomReplyStore(private val db: AppDb) : ReplyStore {
    override val admission = db.admission

    override suspend fun create(run: ReplyRun, binding: Binding, model: ModelEntity, change: ReplyCreation, revision: Long?) {
        binding.admit(db, model) {
            run.job.ensureActive()
            val chat = db.chat()
            val id = run.session
            val existing = chat.conversation(id)
            check(existing?.currentLeafId == run.leaf) { "分支已变化，请重新打开对话" }
            val now = change.user?.createdAt ?: change.reply.createdAt
            change.conversation?.let { row ->
                val pending = admission.pendingDraft(id)
                check(revision == admission.revision(id) && (pending == null || pending.row.draftText == row.draftText)) {
                    "草稿已变化，请重新发送"
                }
                if (existing == null) chat.upsertConversation(row.copy(draftText = ""))
                else if (existing.title.isBlank()) chat.updateTitle(id, row.title, now)
                // A failed edit can supersede different text on disk.
                chat.consumeDraft(id, if (pending != null) existing?.draftText.orEmpty() else row.draftText)
            }
            change.user?.let { chat.insertMessage(it) }
            change.files.forEach {
                chat.upsertAttachment(it)
                if (change.conversation != null) chat.deleteDraftAttachment(id, it.localPath)
            }
            syncActiveBranch(chat, id, change.path, run.replyId, now)
            chat.insertMessage(change.reply)
        }
    }

    override suspend fun checkpoint(row: MessageEntity) {
        check(db.chat().checkpoint(row.conversationId, row.id, row.text, row.reasoning, row.toolTrace) == 1) { "回复已失效" }
    }

    override suspend fun finish(row: MessageEntity) {
        check(db.chat().finish(row.conversationId, row.id, row.text, row.reasoning, row.toolTrace,
            row.status, row.promptTokens, row.completionTokens, row.failureSummary) == 1) { "回复已失效" }
    }

    override suspend fun saveDraft(draft: PendingDraft) = db.saveDraft(draft)
}
