package app.chatme.data

data class BranchInfo(
    val siblingIds: List<String>,
    val currentIndex: Int,
) {
    val count: Int get() = siblingIds.size
    val canPrev: Boolean get() = currentIndex > 0
    val canNext: Boolean get() = currentIndex < siblingIds.lastIndex
    val prevId: String? get() = siblingIds.getOrNull(currentIndex - 1)
    val nextId: String? get() = siblingIds.getOrNull(currentIndex + 1)
}

data class BranchExport(
    val messages: List<MessageEntity>,
    val attachments: List<AttachmentEntity>,
)

/**
 * Resolves the root-to-leaf path strictly by walking [MessageEntity.parentId] upward
 * from [currentLeafId] (ignoring stale [MessageEntity.active] flags).
 * Falls back to the latest active/created message only when [currentLeafId] is null or missing.
 */
internal fun resolveBranchPath(
    allMessages: List<MessageEntity>,
    currentLeafId: String?,
): List<MessageEntity> {
    if (allMessages.isEmpty()) return emptyList()
    val byId = allMessages.associateBy { it.id }
    val leaf = currentLeafId?.let { byId[it] }
        ?: allMessages.lastOrNull { it.active }
        ?: allMessages.last()
    val path = ArrayList<MessageEntity>()
    val visited = HashSet<String>()
    var cursor: MessageEntity? = leaf
    while (cursor != null && visited.add(cursor.id)) {
        path.add(cursor)
        cursor = cursor.parentId?.let { byId[it] }
    }
    path.reverse()
    return path
}

/**
 * Walks downward from [startId] to a leaf, choosing the latest child at each branch split.
 */
internal fun descendToLeaf(allMessages: List<MessageEntity>, startId: String): String {
    val childrenByParent = allMessages.groupBy { it.parentId }
    val visited = HashSet<String>()
    var current = startId
    while (visited.add(current)) {
        val children = childrenByParent[current].orEmpty()
        if (children.isEmpty()) break
        val next = children.maxWithOrNull(compareBy<MessageEntity> { it.createdAt }.thenBy { it.id }) ?: break
        if (next.id in visited) break
        current = next.id
    }
    return current
}

/**
 * Computes branch switcher metadata for every message on [path] that has sibling alternatives.
 */
internal fun computeBranchInfos(
    allMessages: List<MessageEntity>,
    path: List<MessageEntity>,
): Map<String, BranchInfo> {
    if (allMessages.isEmpty() || path.isEmpty()) return emptyMap()
    val grouped = allMessages.groupBy { it.parentId to it.role }
    val result = LinkedHashMap<String, BranchInfo>()
    path.forEach { message ->
        val siblings = grouped[message.parentId to message.role]
            .orEmpty()
            .sortedWith(compareBy<MessageEntity> { it.createdAt }.thenBy { it.id })
        if (siblings.size > 1) {
            val idx = siblings.indexOfFirst { it.id == message.id }
            if (idx >= 0) {
                result[message.id] = BranchInfo(siblings.map { it.id }, idx)
            }
        }
    }
    return result
}

/**
 * Returns only persisted message attachments belonging to [path], never leaking off-branch files.
 */
internal fun branchAttachments(
    path: List<MessageEntity>,
    allAttachments: List<AttachmentEntity>,
): List<AttachmentEntity> {
    if (path.isEmpty() || allAttachments.isEmpty()) return emptyList()
    val ids = path.mapTo(HashSet(path.size)) { it.id }
    return allAttachments.filter { it.messageId != null && it.messageId in ids }
}

/**
 * Shared branch-isolated snapshot for requests and future DOCX/PDF/ZIP export.
 */
internal fun branchForExport(
    allMessages: List<MessageEntity>,
    allAttachments: List<AttachmentEntity>,
    currentLeafId: String?,
): BranchExport {
    val path = resolveBranchPath(allMessages, currentLeafId)
    return BranchExport(path, branchAttachments(path, allAttachments))
}

/**
 * Collects [rootId] and every descendant reachable via [MessageEntity.parentId].
 */
internal fun subtreeIds(allMessages: List<MessageEntity>, rootId: String): Set<String> {
    val childrenByParent = allMessages.groupBy { it.parentId }
    val result = LinkedHashSet<String>()
    val queue = ArrayDeque<String>()
    if (allMessages.any { it.id == rootId }) {
        queue.add(rootId)
        result.add(rootId)
    }
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        childrenByParent[current].orEmpty().forEach { child ->
            if (result.add(child.id)) queue.add(child.id)
        }
    }
    return result
}

/**
 * Picks the deterministic replacement leaf after deleting [targetId] and its [deletedIds] subtree:
 * 1) adjacent remaining sibling's leaf (prefer previous sibling, else next);
 * 2) parent's remaining descendant leaf (or parent itself if it becomes a leaf);
 * 3) latest remaining message's leaf, or null if conversation becomes empty.
 */
internal fun nextLeafAfterDelete(
    allMessages: List<MessageEntity>,
    targetId: String,
    deletedIds: Set<String>,
): String? {
    val remaining = allMessages.filterNot { it.id in deletedIds }
    if (remaining.isEmpty()) return null
    val target = allMessages.firstOrNull { it.id == targetId }
        ?: return descendToLeaf(remaining, remaining.last().id)

    val allSiblings = allMessages
        .filter { it.parentId == target.parentId && it.role == target.role }
        .sortedWith(compareBy<MessageEntity> { it.createdAt }.thenBy { it.id })
    val targetIdx = allSiblings.indexOfFirst { it.id == targetId }
    val adjacentSibling = allSiblings.take(targetIdx.coerceAtLeast(0)).lastOrNull { it.id !in deletedIds }
        ?: allSiblings.drop((targetIdx + 1).coerceAtLeast(0)).firstOrNull { it.id !in deletedIds }
    if (adjacentSibling != null) {
        return descendToLeaf(remaining, adjacentSibling.id)
    }

    val parentId = target.parentId
    if (parentId != null && remaining.any { it.id == parentId }) {
        return descendToLeaf(remaining, parentId)
    }

    val latestRoot = remaining.filter { it.parentId == null }
        .maxWithOrNull(compareBy<MessageEntity> { it.createdAt }.thenBy { it.id })
        ?: remaining.last()
    return descendToLeaf(remaining, latestRoot.id)
}

/**
 * Synchronizes Room `messages.active` flags and `conversations.currentLeafId` with the resolved path.
 */
internal suspend fun syncActiveBranch(
    chat: ChatDao,
    conversationId: String,
    pathIds: List<String>,
    leafId: String?,
    now: Long,
) {
    chat.deactivateAllMessages(conversationId)
    pathIds.chunked(500).forEach { chunk ->
        chat.activateMessages(conversationId, chunk)
    }
    chat.updateCurrentLeaf(conversationId, leafId, now)
}
