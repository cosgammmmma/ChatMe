package app.chatme.data

import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import app.chatme.capability.ToolCall
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import java.util.UUID

enum class LoopPhase {
    PLANNING,
    EXECUTING,
    STEERED,
    DELIVERING,
}

data class LoopStatus(
    val phase: LoopPhase = LoopPhase.PLANNING,
    val roundIndex: Int = 1,
    val completedSteps: Int = 0,
    val maxSteps: Int = 12,
    val queuedSteers: Int = 0,
    val queuedSteerAttachments: Int = 0,
)

internal data class SteerAttachment(
    val name: String,
    val mime: String,
    val localPath: String,
    val documentText: String = "",
    val renderedImages: List<String> = emptyList(),
    val draftDocumentJson: String? = null,
    val sizeBytes: Long = 0L,
) {
    val allLocalPaths: List<String>
        get() = buildList {
            add(localPath)
            addAll(renderedImages)
        }
}

internal data class SteerInput(
    val text: String = "",
    val attachments: List<SteerAttachment> = emptyList(),
) {
    val hasContent: Boolean get() = text.isNotBlank() || attachments.isNotEmpty()
    val totalAttachmentBytes: Long get() = attachments.sumOf { it.sizeBytes.coerceAtLeast(0L) }
}

enum class SteerEnqueueStatus {
    ACCEPTED,
    EMPTY,
    TOO_LONG,
    TOO_MANY_ATTACHMENTS,
    ATTACHMENTS_TOO_LARGE,
    QUEUE_FULL,
    CLOSED,
    SESSION_MISMATCH,
}

data class SteerEnqueueResult(
    val status: SteerEnqueueStatus,
    val queuedCount: Int = 0,
) {
    val accepted: Boolean get() = status == SteerEnqueueStatus.ACCEPTED
}

/**
 * Thread-safe, closeable per-run soft-steering queue bound to a single session and [ReplyRun].
 * Unconsumed items stay strictly in memory and are returned once on close/finalize for draft refill.
 */
internal class PendingSteerQueue(
    val session: String,
    private val maxChars: Int = MAX_STEER_CHARS,
    private val maxQueued: Int = MAX_QUEUED_STEERS,
    private val maxQueuedAttachments: Int = MAX_QUEUED_ATTACHMENTS,
    private val maxQueuedAttachmentBytes: Long = MAX_QUEUED_ATTACHMENT_BYTES,
) {
    private val lock = Any()
    private val items = ArrayDeque<SteerInput>()
    private var closed = false

    val queuedCount: Int
        get() = synchronized(lock) { items.size }

    val queuedAttachmentCount: Int
        get() = synchronized(lock) { items.sumOf { it.attachments.size } }

    val isClosed: Boolean
        get() = synchronized(lock) { closed }

    fun activeAttachmentPaths(): Set<String> = synchronized(lock) {
        if (items.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>()
        items.forEach { item ->
            item.attachments.forEach { attachment -> out.addAll(attachment.allLocalPaths) }
        }
        out
    }

    fun enqueue(expectedSession: String, raw: String): SteerEnqueueResult =
        enqueue(expectedSession, SteerInput(text = raw))

    fun enqueue(expectedSession: String, input: SteerInput): SteerEnqueueResult {
        if (expectedSession != session) return SteerEnqueueResult(SteerEnqueueStatus.SESSION_MISMATCH)
        val trimmed = input.text.trim()
        val files = input.attachments
        if (trimmed.isEmpty() && files.isEmpty()) return SteerEnqueueResult(SteerEnqueueStatus.EMPTY)
        if (trimmed.length > maxChars) return SteerEnqueueResult(SteerEnqueueStatus.TOO_LONG)
        synchronized(lock) {
            if (closed) return SteerEnqueueResult(SteerEnqueueStatus.CLOSED)
            if (items.size >= maxQueued) return SteerEnqueueResult(SteerEnqueueStatus.QUEUE_FULL, items.size)
            val nextAttachments = items.sumOf { it.attachments.size } + files.size
            if (nextAttachments > maxQueuedAttachments) {
                return SteerEnqueueResult(SteerEnqueueStatus.TOO_MANY_ATTACHMENTS, items.size)
            }
            val nextBytes = items.sumOf { it.totalAttachmentBytes } + input.totalAttachmentBytes
            if (nextBytes > maxQueuedAttachmentBytes) {
                return SteerEnqueueResult(SteerEnqueueStatus.ATTACHMENTS_TOO_LARGE, items.size)
            }
            items.addLast(SteerInput(text = trimmed, attachments = files))
            return SteerEnqueueResult(SteerEnqueueStatus.ACCEPTED, items.size)
        }
    }

    fun drain(): List<SteerInput> = synchronized(lock) {
        if (items.isEmpty()) return emptyList()
        val out = items.toList()
        items.clear()
        out
    }

    /** Stops accepting new steers immediately without discarding already queued items yet. */
    fun close() {
        synchronized(lock) { closed = true }
    }

    /** Atomically closes the queue and returns any unconsumed items exactly once. */
    fun closeAndDrain(): List<SteerInput> = synchronized(lock) {
        closed = true
        if (items.isEmpty()) return emptyList()
        val out = items.toList()
        items.clear()
        out
    }

    companion object {
        const val MAX_STEER_CHARS = 2000
        const val MAX_QUEUED_STEERS = 5
        const val MAX_QUEUED_ATTACHMENTS = 6
        const val MAX_QUEUED_ATTACHMENT_BYTES = 16L * 1024 * 1024
    }
}

internal class ReplyRun(val session: String, val leaf: String?, val job: Job) {
    var revokeWeb: (() -> Unit)? = null // guarded by providerWrites
    val replyId = UUID.randomUUID().toString()
    var visible: MessageEntity? = null
    val loopStatus = MutableStateFlow(LoopStatus())
    val steers = PendingSteerQueue(session)
    private val retainedSteerPaths = LinkedHashSet<String>()

    fun retainSteerPaths(paths: Collection<String>) {
        if (paths.isEmpty()) return
        synchronized(retainedSteerPaths) { retainedSteerPaths.addAll(paths) }
    }

    fun releaseSteerPaths(paths: Collection<String>) {
        if (paths.isEmpty()) return
        synchronized(retainedSteerPaths) { retainedSteerPaths.removeAll(paths.toSet()) }
    }

    fun activeSteerPaths(): Set<String> {
        val out = LinkedHashSet<String>()
        synchronized(retainedSteerPaths) { out.addAll(retainedSteerPaths) }
        out.addAll(steers.activeAttachmentPaths())
        return out
    }

    fun enqueueSteer(expectedSession: String, raw: String): SteerEnqueueResult =
        enqueueSteer(expectedSession, SteerInput(text = raw))

    fun enqueueSteer(expectedSession: String, input: SteerInput): SteerEnqueueResult {
        val result = steers.enqueue(expectedSession, input)
        if (result.accepted) {
            retainSteerPaths(input.attachments.flatMap { it.allLocalPaths })
            loopStatus.value = loopStatus.value.copy(
                queuedSteers = result.queuedCount,
                queuedSteerAttachments = steers.queuedAttachmentCount,
            )
        }
        return result
    }
}

internal class Approval(val run: ReplyRun, val call: ToolCall) {
    val decision = CompletableDeferred<Boolean>()
}

// Ordinary typing leaves Room's attachment rows alone. Failed sends must restore them too.
internal data class PendingDraft(val row: ConversationEntity, val quick: Boolean, val files: List<AttachmentEntity>? = null)

internal class Admission {
    var hasSearchSecret: () -> Boolean = { false }
    @Volatile var searchBlocked = false
    @Volatile var webGeneration = 0L
        private set

    fun invalidateWeb() {
        webGeneration++
        active.value?.revokeWeb?.invoke()
    }
    val writes = SessionWrites(this)
    val restored = MutableStateFlow(0L)
    private var writers = 0
    @Volatile var restoring = false
        private set

    @Synchronized fun ticket(): Long {
        check(ready && !restoring) { "正在恢复数据，请稍后重试" }
        return restored.value
    }

    @Synchronized private fun enter(epoch: Long): Boolean {
        if (!ready || restoring || restored.value != epoch) return false
        writers++
        return true
    }

    // A retained UI callback can outlive its composition. Cover the handoff to the VM's write/job.
    fun dispatch(epoch: Long, action: () -> Unit) {
        if (!enter(epoch)) return
        try {
            action()
        } finally {
            synchronized(this) { writers-- }
        }
    }

    suspend fun <T> write(epoch: Long = ticket(), action: suspend () -> T): T {
        check(enter(epoch)) { "数据已恢复或正在恢复，请重新操作" }
        try {
            return action()
        } finally {
            synchronized(this) { writers-- }
        }
    }

    suspend fun <T> restore(action: suspend (committed: () -> Unit) -> T): T = withContext(NonCancellable) {
        synchronized(this@Admission) {
            check(ready && !restoring && writers == 0 && active.value == null) { "正在写入或生成，请稍后重试" }
            check(unsaved.value == null) { "请先保存未落盘的回复" }
            check(dirtyDrafts.isEmpty()) { "有草稿尚未保存，请重新编辑保存后再恢复" }
            restoring = true
        }
        var committed = false
        try {
            action { committed = true }
        } finally {
            synchronized(this@Admission) {
                restoring = false
                if (committed) {
                    keyEpoch++
                    restored.value++
                }
            }
        }
    }
    val deleted = mutableSetOf<String>()
    private val dirtyDrafts = mutableMapOf<String, PendingDraft>()
    @Synchronized fun draftPending(id: String) = id in dirtyDrafts
    @Synchronized fun pendingDraft(id: String) = dirtyDrafts[id]
    @Synchronized fun pendingQuick() = dirtyDrafts.values.firstOrNull { it.quick && it.row.id !in deleted }?.row?.id
    @Synchronized fun pendingPaths(): List<String> =
        dirtyDrafts.values.flatMap { draft -> draft.files.orEmpty().map { it.localPath } } +
            active.value?.activeSteerPaths().orEmpty()
    @Synchronized fun editing(draft: PendingDraft, epoch: Long): Boolean {
        val id = draft.row.id
        if (!ready || restoring || epoch != restored.value || id in deleted) return false
        dirtyDrafts[id] = draft.copy(files = draft.files ?: dirtyDrafts[id]?.files)
        edited(id)
        return true
    }
    @Synchronized fun draftSaved(id: String, expected: Long, filesCommitted: Boolean = false) {
        if (revision(id) == expected) dirtyDrafts.remove(id)
        else if (filesCommitted) dirtyDrafts[id]?.let { dirtyDrafts[id] = it.copy(files = null) }
    }
    private val revisions = mutableMapOf<String, Long>()
    @Synchronized fun revision(id: String) = revisions[id] ?: 0L
    @Synchronized fun edited(id: String) { revisions[id] = revision(id) + 1 }
    val active = MutableStateFlow<ReplyRun?>(null)
    val approval = MutableStateFlow<Approval?>(null)
    val unsaved = MutableStateFlow<MessageEntity?>(null)
    @Volatile var ready = true
    val bindings = mutableMapOf<String, Long>() // guarded by providerWrites
    @Volatile var keyEpoch = 0L

    @Synchronized fun claim(run: ReplyRun): Boolean = ready && !restoring && unsaved.value == null &&
        run.session !in deleted && active.compareAndSet(null, run)
    fun release(run: ReplyRun) = active.compareAndSet(run, null)
}

internal class SessionWrites(private val admission: Admission) {
    private val mutex = Mutex()
    suspend fun <T> withLock(action: suspend () -> T): T = admission.write { mutex.withLock { action() } }
}
