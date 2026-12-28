package app.chatme.runtime

import app.chatme.data.Admission
import app.chatme.data.AttachmentEntity
import app.chatme.data.BranchInfo
import app.chatme.data.ConversationEntity
import app.chatme.data.MessageEntity
import app.chatme.data.branchAttachments
import app.chatme.data.computeBranchInfos
import app.chatme.data.descendToLeaf
import app.chatme.data.nextLeafAfterDelete
import app.chatme.data.resolveBranchPath
import app.chatme.data.subtreeIds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class BranchController(
    private val admission: Admission,
    private val scope: CoroutineScope,
    private val streamer: ChatPipeline,
    private val messages: suspend (String) -> List<MessageEntity>,
    private val attachments: suspend (String) -> List<AttachmentEntity>,
    private val transaction: suspend (suspend () -> Unit) -> Unit,
    private val syncActiveBranch: suspend (String, List<String>, String?, Long) -> Unit,
    private val deleteChunk: suspend (String, List<String>) -> Unit,
    private val cleanup: suspend (List<String>) -> Unit,
    private val project: (String, Projection, String?) -> Unit,
    private val notice: (String, String) -> Unit,
) {
    private val writes = admission.writes
    private val deletedSessions = admission.deleted

    class Projection(
        val path: List<MessageEntity>,
        val leafId: String?,
        val branches: Map<String, BranchInfo>,
        val historyFiles: List<AttachmentEntity>,
    )

    // Called under the same session write lock as the rest of the load.
    suspend fun resolveTarget(
        id: String, targetMessageId: String?, conversation: ConversationEntity, attachments: List<AttachmentEntity>,
    ): Projection {
        val allMessages = messages(id)
        val preferredLeaf = if (!streamer.isSendingSession(id) && targetMessageId != null && allMessages.any { it.id == targetMessageId }) {
            descendToLeaf(allMessages, targetMessageId)
        } else conversation.currentLeafId
        val path = resolveBranchPath(allMessages, preferredLeaf).map { row ->
            admission.unsaved.value?.takeIf { it.id == row.id }?.copy(status = "unsaved") ?: row
        }
        val leafId = path.lastOrNull()?.id
        val branches = computeBranchInfos(allMessages, path)
        val historyFiles = branchAttachments(path, attachments)
        val result = Projection(path, leafId, branches, historyFiles)
        if (targetMessageId != null && leafId != null && leafId != conversation.currentLeafId) {
            transaction {
                syncActiveBranch(id, path.map { it.id }, leafId, System.currentTimeMillis())
            }
            project(id, result, null)
        }
        return result
    }

    fun switchBranch(id: String, session: String, targetMessageId: String, sending: Boolean) {
        if (sending || streamer.isSending) return
        scope.launch {
            try {
                writes.withLock {
                    if (id in deletedSessions) return@withLock
                    val allMessages = messages(id)
                    if (allMessages.none { it.id == targetMessageId }) error("目标分支消息已不存在")
                    val leafId = descendToLeaf(allMessages, targetMessageId)
                    val path = resolveBranchPath(allMessages, leafId)
                    val allAttachments = attachments(id)
                    val now = System.currentTimeMillis()
                    transaction {
                        syncActiveBranch(id, path.map { it.id }, leafId, now)
                    }
                    project(session, Projection(path, leafId, computeBranchInfos(allMessages, path), branchAttachments(path, allAttachments)), "")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(session, "切换分支失败：${e.message}")
            }
        }
    }

    fun deleteMessage(id: String, session: String, messageId: String) {
        if (streamer.isSendingSession(id)) return
        scope.launch {
            try {
                writes.withLock {
                    if (id in deletedSessions || streamer.isSendingSession(id)) return@withLock
                    val allMessages = messages(id)
                    val deletedIds = subtreeIds(allMessages, messageId)
                    if (deletedIds.isEmpty()) return@withLock
                    val allAttachments = attachments(id)
                    val removedPaths = allAttachments
                        .filter { it.messageId != null && it.messageId in deletedIds }
                        .map { it.localPath }
                    val nextLeafId = nextLeafAfterDelete(allMessages, messageId, deletedIds)
                    val remaining = allMessages.filterNot { it.id in deletedIds }
                    val newPath = resolveBranchPath(remaining, nextLeafId)
                    val actualLeafId = newPath.lastOrNull()?.id
                    val now = System.currentTimeMillis()
                    transaction {
                        deletedIds.toList().chunked(500).forEach { chunk ->
                            deleteChunk(id, chunk)
                        }
                        syncActiveBranch(id, newPath.map { it.id }, actualLeafId, now)
                    }
                    if (admission.unsaved.value?.id in deletedIds) admission.unsaved.value = null
                    val remainingAttachments = allAttachments.filterNot { it.messageId in deletedIds }
                    val cleanupNotice = try {
                        cleanup(removedPaths)
                        ""
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        "消息已删除，附件清理失败：${e.message}"
                    }
                    project(session, Projection(newPath, actualLeafId, computeBranchInfos(remaining, newPath),
                        branchAttachments(newPath, remainingAttachments)), cleanupNotice)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(session, "删除消息失败：${e.message}")
            }
        }
    }
}
