package app.chatme.data

import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import app.chatme.net.ToolCall
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import java.util.UUID

internal class ReplyRun(val session: String, val leaf: String?, val job: Job) {
    val replyId = UUID.randomUUID().toString()
    var visible: MessageEntity? = null
}

internal class Approval(val run: ReplyRun, val call: ToolCall) {
    val decision = CompletableDeferred<Boolean>()
}

internal class Admission {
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

    suspend fun <T> restore(action: suspend () -> T): T = withContext(NonCancellable) {
        synchronized(this@Admission) {
            check(ready && !restoring && writers == 0 && active.value == null) { "正在写入或生成，请稍后重试" }
            check(unsaved.value == null) { "请先保存未落盘的回复" }
            check(dirtyDrafts.isEmpty()) { "有草稿尚未保存，请重新编辑保存后再恢复" }
            restoring = true
        }
        var committed = false
        try {
            action().also { committed = true }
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
    private val dirtyDrafts = mutableSetOf<String>()
    @Synchronized fun draftPending(id: String) = id in dirtyDrafts
    @Synchronized fun editing(id: String): Boolean {
        if (!ready || restoring || id in deleted) return false
        dirtyDrafts.add(id)
        edited(id)
        return true
    }
    @Synchronized fun draftSaved(id: String, expected: Long) {
        if (revision(id) == expected) dirtyDrafts.remove(id)
    }
    private val revisions = mutableMapOf<String, Long>()
    fun revision(id: String) = revisions[id] ?: 0L
    fun edited(id: String) { revisions[id] = revision(id) + 1 }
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
