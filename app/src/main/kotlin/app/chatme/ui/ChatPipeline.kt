package app.chatme.ui

import app.chatme.data.MessageEntity
import app.chatme.data.Binding
import app.chatme.data.ReplyRun
import app.chatme.net.ChatOptions
import app.chatme.net.ChatUsage
import app.chatme.data.ModelTransport
import app.chatme.data.includingRound
import app.chatme.net.ReplyFailure
import app.chatme.net.ToolCall
import app.chatme.net.ToolRegistry
import app.chatme.net.ToolRound
import app.chatme.data.ToolRecord
import app.chatme.data.traceJson
import app.chatme.data.Approval
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import app.chatme.data.ReplyCreation
import app.chatme.data.ReplyStore
import app.chatme.data.PendingDraft

internal class PreparedReply(
    val binding: Binding, val plan: ChatPlan, val creation: () -> ReplyCreation, val published: (Long?) -> Unit,
)

internal const val STREAM_UI_THROTTLE_MS = 64L

internal class ChatPipeline(
    private val store: ReplyStore,
    private val adapter: ModelTransport,
    private val scope: CoroutineScope,
    private val publish: (String, MessageEntity?, String?) -> Unit,
    private val afterCommit: suspend () -> Unit = {},
) {
    private val admission = store.admission
    private val writes = admission.writes
    private val active get() = admission.active.value
    private val approval = admission.approval

    fun decide(session: String, call: ToolCall, approved: Boolean) {
        val pending = approval.value ?: return
        if (pending.run === active && pending.run.session == session &&
            pending.call === call) pending.decision.complete(approved)
    }

    val isSending: Boolean
        get() = active != null

    fun isSendingSession(session: String): Boolean = active?.session == session

    fun stop(expected: ReplyRun?) {
        if (active === expected) expected?.job?.cancel()
    }

    fun cancelForSession(id: String): Job? = active?.takeIf { it.session == id }?.job?.also { it.cancel() }

    private class PendingReply(val run: ReplyRun) {
        var assistant: MessageEntity? = null
    }

    fun startReply(
        session: String, leaf: String?, epoch: Long, paths: List<String>,
        draft: PendingDraft?, restoreInput: () -> Unit, onClaim: () -> Unit,
        prepare: suspend (ReplyRun) -> PreparedReply,
    ) {
        lateinit var run: ReplyRun
        val revision = draft?.let { admission.revision(session) }
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val pending = PendingReply(run)
            var failure: String? = null
            var status = "complete"
            val full = StringBuffer()
            val reasoning = StringBuffer()
            val usage = AtomicReference<ChatUsage?>(null)
            try {
                app.chatme.data.readingFiles(paths) {
                    val prepared = prepare(run)
                    writes.withLock {
                        run.job.ensureActive()
                        check(active === run && session !in admission.deleted)
                        prepared.plan.validateContext?.invoke()
                        val change = prepared.creation()
                        check(prepared.binding.ticket == epoch && change.reply.id == run.replyId && change.reply.conversationId == session)
                        check((draft != null) == (change.conversation != null))
                        withContext(NonCancellable) {
                            store.create(run, prepared.binding, prepared.plan.model, change, revision)
                            pending.assistant = change.reply
                            afterCommit()
                        }
                        if (revision != null) admission.draftSaved(session, revision, filesCommitted = true)
                        prepared.published(revision)
                    }
                    ensureActive()
                    streamReply(prepared.binding, prepared.plan, pending, full, reasoning, usage)
                }
            } catch (e: CancellationException) {
                status = "stopped"
                throw e
            } catch (e: Exception) {
                status = "failed"
                val summary = when (e) {
                    is ReplyFailure -> e.summary
                    is java.net.SocketTimeoutException -> "网络读写超时"
                    is java.net.UnknownHostException -> "无法解析服务地址"
                    is java.net.SocketException, is java.io.EOFException, is java.net.ProtocolException -> "网络连接中断"
                    else -> "请求异常（${e.javaClass.simpleName}）"
                }
                pending.assistant = pending.assistant?.copy(failureSummary = summary)
                failure = "请求失败：${e.message}"
            } finally {
                finalizeReply(session, pending.assistant, full, reasoning, usage.get(), status, failure,
                    revision, draft, epoch, restoreInput)
            }
        }
        run = ReplyRun(session, leaf, job)
        if (!admission.claim(run)) {
            job.cancel()
            return
        }
        job.invokeOnCompletion { admission.release(run) }
        onClaim()
        job.start()
    }

    private suspend fun streamReply(
        binding: Binding,
        target: ChatPlan,
        pending: PendingReply,
        full: StringBuffer,
        fullReasoning: StringBuffer,
        usageRef: AtomicReference<ChatUsage?>,
    ) {
        val reply = checkNotNull(pending.assistant)
        val sessionKey = pending.run.session
        val rounds = mutableListOf<ToolRound>()
        val checkpoints = Mutex()
        suspend fun saveCheckpoint() = checkpoints.withLock {
            store.checkpoint(checkNotNull(pending.assistant).copy(text = full.toString(), reasoning = fullReasoning.toString()))
        }
        val uiDirty = AtomicBoolean(false)
        val firstToken = AtomicBoolean(true)
        var shownReasoning = ""
        fun flushUi() {
            val text = full.toString()
            if (shownReasoning.length != fullReasoning.length) shownReasoning = fullReasoning.toString()
            val reasoning = shownReasoning
            pending.run.visible = checkNotNull(pending.assistant).copy(text = text, reasoning = reasoning)
            publish(sessionKey, pending.run.visible, null)
        }
        coroutineScope {
            val revocations = launch { target.tools.watchRevocations(pending.run.job) }
            val uiFlusher = launch {
                while (true) {
                    delay(if (full.isEmpty()) 240L else STREAM_UI_THROTTLE_MS)
                    if (uiDirty.compareAndSet(true, false)) flushUi()
                }
            }
            val checkpoint = launch {
                while (true) {
                    delay(1000)
                    saveCheckpoint()
                }
            }
            try {
                while (true) {
                    var requested: ToolCall? = null
                    var signature: String? = null
                    val budget = if (rounds.isEmpty()) target.params.maxTokens else withContext(Dispatchers.Default) {
                        target.roundBudget(binding.provider.kind, rounds)
                    }
                    val previous = usageRef.get()
                    var started = false
                    val text = adapter.stream(
                        binding, target.model, target.turns, target.effort,
                        onReasoningDelta = { piece ->
                            fullReasoning.append(piece)
                            if (firstToken.compareAndSet(true, false)) launch { flushUi() } else uiDirty.set(true)
                        },
                        options = ChatOptions(
                            tools = target.tools,
                            rounds = rounds.toList(),
                            onTool = { call, token -> requested = call; signature = token },
                            temperature = target.params.temperature,
                            topP = target.params.topP,
                            maxTokens = budget,
                        ),
                        onUsage = { usage -> usageRef.set(previous.includingRound(usage)) },
                        beforeSend = {
                            pending.run.job.ensureActive()
                            target.validateContext?.invoke()
                            target.tools.checkActive()
                            check(!started)
                            started = true
                            usageRef.set(ChatUsage())
                        },
                        onDelta = { piece ->
                            full.append(piece)
                            if (firstToken.compareAndSet(true, false)) launch { flushUi() } else uiDirty.set(true)
                        },
                    )
                    val call = requested ?: break
                    check(rounds.size < ToolRegistry.MAX_ROUNDS) { "已达到每条回复 3 次工具调用上限" }
                    check(rounds.none { it.result.call.id == call.id }) { "工具调用 ID 重复" }
                    ensureActive()
                    check(call.registry === target.tools)
                    target.tools.checkActive()
                    val prompt = Approval(pending.run, call)
                    approval.value = prompt
                    val approved = try {
                        prompt.decision.await()
                    } finally {
                        approval.compareAndSet(prompt, null)
                    }
                    ensureActive()
                    if (!approved) throw CancellationException("已拒绝工具调用")
                    adapter.checkCurrent(binding, target.model)
                    target.tools.checkActive()
                    val result = call.execute(approved)
                    rounds += ToolRound(result, text, signature)
                    val trace = rounds.map { round ->
                        val completed = round.result
                        val tool = completed.call.definition
                        ToolRecord("chatme", tool.id, completed.call.id,
                            "${tool.label} · ${completed.call.preview}", completed.value)
                    }.traceJson()
                    pending.assistant = reply.copy(toolTrace = trace)
                    pending.run.visible = (pending.run.visible ?: reply).copy(toolTrace = trace)
                    if (text.isNotBlank()) full.append("\n\n")
                    publish(sessionKey, pending.run.visible, null)
                    saveCheckpoint()
                }
            } finally {
                revocations.cancel()
                uiFlusher.cancelAndJoin()
                checkpoint.cancelAndJoin()
            }
        }
    }

    fun retrySave(row: MessageEntity) {
        if (isSending || admission.unsaved.value !== row) return
        scope.launch {
            try {
                withContext(NonCancellable) {
                    writes.withLock {
                        if (admission.unsaved.value !== row) return@withLock
                        store.finish(row)
                        admission.unsaved.compareAndSet(row, null)
                        publish(row.conversationId, row, "回复已保存")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                publish(row.conversationId, null, "本地保存失败：${e.message}")
            }
        }
    }

    private suspend fun finalizeReply(
        session: String,
        assistant: MessageEntity?,
        full: StringBuffer,
        fullReasoning: StringBuffer,
        usage: ChatUsage?,
        status: String,
        initialFailure: String?,
        restoreRevision: Long?,
        draft: PendingDraft?, epoch: Long, restoreInput: () -> Unit,
    ) {
        withContext(NonCancellable) {
            var failure = initialFailure
            val terminal = assistant?.copy(text = full.toString(), reasoning = fullReasoning.toString(), status = status,
                promptTokens = usage?.promptTokens, completionTokens = usage?.completionTokens)
            try {
                terminal?.let { writes.withLock { store.finish(it) } }
            } catch (e: Exception) {
                admission.unsaved.value = terminal
                failure = "回复未保存，请重试本地保存：${e.message}"
            }
            if (initialFailure != null && terminal != null && restoreRevision != null) {
                try {
                    writes.withLock {
                        if (restoreRevision == admission.revision(session)) {
                            checkNotNull(draft)
                            if (!admission.editing(draft, epoch)) return@withLock
                            restoreInput()
                            store.saveDraft(draft)
                        }
                    }
                } catch (e: Exception) {
                    failure = "草稿保存失败：${e.message}"
                }
            }
            val shown = if (terminal != null && admission.unsaved.value === terminal) terminal.copy(status = "unsaved") else terminal
            publish(session, shown, failure)
        }
    }
}
