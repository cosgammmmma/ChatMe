package app.chatme.data

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import java.util.UUID

internal class ReplyRun(val session: String, val leaf: String?, val job: Job) {
    val replyId = UUID.randomUUID().toString()
}

internal class Admission {
    val writes = Mutex()
    val active = MutableStateFlow<ReplyRun?>(null)
    @Volatile var ready = true
    val bindings = mutableMapOf<String, Long>() // guarded by providerWrites
    var keyEpoch = 0L

    @Synchronized fun claim(run: ReplyRun): Boolean = ready && active.compareAndSet(null, run)
    fun release(run: ReplyRun) = active.compareAndSet(run, null)
}
