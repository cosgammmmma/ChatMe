package app.chatme.runtime

import app.chatme.core.CapabilityBudget
import app.chatme.core.ExecutionContext
import app.chatme.core.ExecutionDecision
import app.chatme.core.RiskPolicy
import app.chatme.core.extractPublicHttpsUrls
import app.chatme.data.MessageEntity
import app.chatme.data.Binding
import app.chatme.data.ReplyRun
import app.chatme.net.ChatImage
import app.chatme.net.ChatOptions
import app.chatme.net.ChatUsage
import app.chatme.data.ModelTransport
import app.chatme.data.includingRound
import app.chatme.net.ReplyFailure
import app.chatme.capability.ToolCall
import app.chatme.net.ToolCallEntry
import app.chatme.capability.ToolRegistry
import app.chatme.capability.ToolResult
import app.chatme.net.ToolRound
import app.chatme.data.STEP_KIND_TOOL
import app.chatme.data.STEP_STATUS_COMPLETED
import app.chatme.data.STEP_STATUS_FAILED
import app.chatme.data.STEP_STATUS_RUNNING
import app.chatme.data.ToolRecord
import app.chatme.data.normalizeInterruptedTrace
import app.chatme.data.traceJson
import app.chatme.data.Approval
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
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

internal data class ToolBatchOutcome(
    val entries: List<ToolCallEntry>,
    val allBudgetBlocked: Boolean,
    val softBudgetReached: Boolean,
)

/**
 * Evaluates risk policy per call, enforces soft/hard step budgets, runs read-only batches
 * concurrently up to [CapabilityBudget.maxConcurrentReadOnly], and converts denials or
 * tool runtime failures into structured error results so the model can finish with text.
 */
internal suspend fun executeToolBatch(
    calls: List<Pair<ToolCall, String?>>,
    tools: ToolRegistry,
    completedSteps: Int,
    budget: CapabilityBudget = tools.budget,
    requestApproval: suspend (ToolCall) -> Boolean,
    beforeExecute: suspend () -> Unit = {},
    onExecuteStart: suspend (List<ToolCall>) -> Unit = {},
    executionContext: () -> ExecutionContext = { ExecutionContext.EMPTY },
): ToolBatchOutcome {
    val results = arrayOfNulls<ToolResult>(calls.size)
    val toExecute = mutableListOf<Pair<Int, ToolCall>>()
    var plannedSteps = 0
    var budgetBlockedCount = 0

    for ((index, pair) in calls.withIndex()) {
        val (call, _) = pair
        check(call.registry === tools)
        tools.checkActive()
        if (budget.hardLimitReached(completedSteps + plannedSteps)) {
            results[index] = ToolResult.failure(
                call,
                ToolResult.STATUS_BUDGET_REACHED,
                "max_steps_reached",
                "已达到本次回复总步数上限（${budget.maxSteps}），请直接用已有结果回答用户。",
            )
            budgetBlockedCount++
            continue
        }
        plannedSteps++
        when (RiskPolicy.evaluate(call.definition.descriptor, enabled = true, context = executionContext(), targetUrl = call.targetUrl)) {
            ExecutionDecision.AUTO_ALLOW -> toExecute += index to call
            ExecutionDecision.REQUIRE_CONFIRM -> {
                val approved = requestApproval(call)
                if (approved) {
                    toExecute += index to call
                } else {
                    results[index] = ToolResult.failure(
                        call,
                        ToolResult.STATUS_DENIED,
                        "user_denied",
                        "用户拒绝了本次工具调用，请勿重复请求该工具，请直接用已有信息回答。",
                    )
                }
            }
            ExecutionDecision.DENY -> {
                results[index] = ToolResult.failure(
                    call,
                    ToolResult.STATUS_DENIED,
                    "policy_denied",
                    "当前策略不允许执行该工具。",
                )
            }
        }
    }

    if (toExecute.isNotEmpty()) {
        beforeExecute()
        onExecuteStart(toExecute.map { it.second })
        if (RiskPolicy.canRunConcurrently(toExecute.map { it.second.definition.descriptor })) {
            val semaphore = Semaphore(budget.maxConcurrentReadOnly)
            coroutineScope {
                toExecute.map { (idx, call) ->
                    async { semaphore.withPermit { idx to call.executeOrError(approved = true) } }
                }.awaitAll()
            }.forEach { (idx, res) -> results[idx] = res }
        } else {
            for ((idx, call) in toExecute) {
                results[idx] = call.executeOrError(approved = true)
            }
        }
    }

    val entries = calls.mapIndexed { idx, (_, sig) -> ToolCallEntry(checkNotNull(results[idx]), sig) }
    val nextCompleted = completedSteps + plannedSteps
    return ToolBatchOutcome(
        entries = entries,
        allBudgetBlocked = calls.isNotEmpty() && budgetBlockedCount == calls.size,
        softBudgetReached = budget.softBudgetReached(nextCompleted),
    )
}

internal class ChatPipeline(
    private val store: ReplyStore,
    private val adapter: ModelTransport,
    private val scope: CoroutineScope,
    private val publish: (String, MessageEntity?, String?) -> Unit,
    private val afterCommit: suspend () -> Unit = {},
    private val onUnconsumedSteers: (String, List<app.chatme.data.SteerInput>) -> Unit = { _, _ -> },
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

    fun steer(session: String, text: String): app.chatme.data.SteerEnqueueResult =
        steer(session, app.chatme.data.SteerInput(text = text))

    fun steer(session: String, input: app.chatme.data.SteerInput): app.chatme.data.SteerEnqueueResult {
        val run = active ?: return app.chatme.data.SteerEnqueueResult(app.chatme.data.SteerEnqueueStatus.CLOSED)
        if (run.session != session) {
            return app.chatme.data.SteerEnqueueResult(app.chatme.data.SteerEnqueueStatus.SESSION_MISMATCH)
        }
        return run.enqueueSteer(session, input)
    }

    val isSending: Boolean
        get() = active != null

    fun isSendingSession(session: String): Boolean = active?.session == session

    fun stop(expected: ReplyRun?) {
        if (active === expected && expected != null) {
            expected.steers.close()
            expected.job.cancel()
        }
    }

    fun cancelForSession(id: String): Job? = active?.takeIf { it.session == id }?.also { it.steers.close() }?.job?.also { it.cancel() }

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
                val unconsumed = run.steers.closeAndDrain()
                run.loopStatus.value = run.loopStatus.value.copy(queuedSteers = 0, queuedSteerAttachments = 0)
                if (unconsumed.isNotEmpty()) onUnconsumedSteers(session, unconsumed)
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
        val initialSteps = target.initialSteps
        val explicitUrls = linkedSetOf<String>().apply {
            val latestUserText = target.turns.lastOrNull { it.role == "user" }?.text.orEmpty()
            addAll(extractPublicHttpsUrls(latestUserText, limit = 16))
        }
        val rounds = mutableListOf<ToolRound>()
        val roundSteerTraces = mutableListOf<List<Pair<String, String>>>()
        val checkpoints = Mutex()
        fun prepareSteers(steers: List<app.chatme.data.SteerInput>): Triple<List<String>, List<ChatImage>, List<Pair<String, String>>> {
            val texts = mutableListOf<String>()
            val images = mutableListOf<ChatImage>()
            val traces = mutableListOf<Pair<String, String>>()
            steers.forEach { steer ->
                val textParts = mutableListOf<String>()
                if (steer.text.isNotBlank()) {
                    textParts += steer.text
                    explicitUrls.addAll(extractPublicHttpsUrls(steer.text, limit = 16))
                }
                steer.attachments.forEach { attachment ->
                    if (attachment.mime.startsWith("image/")) {
                        images += ChatImage(attachment.localPath, attachment.mime)
                    }
                    attachment.renderedImages.forEach { pagePath ->
                        images += ChatImage(pagePath, "image/png")
                    }
                    if (attachment.documentText.isNotBlank()) {
                        explicitUrls.addAll(extractPublicHttpsUrls(attachment.documentText, limit = 16))
                        textParts += "[附件：${attachment.name}]\n${attachment.documentText}"
                    }
                }
                val mergedText = textParts.joinToString("\n\n").trim()
                if (mergedText.isNotEmpty()) texts += mergedText
                val names = steer.attachments.joinToString("、") { it.name }
                val singleLine = steer.text.replace(Regex("\\s+"), " ").trim()
                val summary = when {
                    singleLine.isNotEmpty() && steer.attachments.isNotEmpty() ->
                        "补充指令 · $singleLine（附 ${steer.attachments.size} 个附件：$names）"
                    steer.attachments.isNotEmpty() ->
                        "补充指令 · 附 ${steer.attachments.size} 个附件：$names"
                    else -> "补充指令 · $singleLine"
                }.take(512)
                val resultSummary = when {
                    steer.text.isNotBlank() && steer.attachments.isNotEmpty() ->
                        "${steer.text}\n[附件：${steer.attachments.size} 个（$names）]"
                    steer.attachments.isNotEmpty() ->
                        "[附件：${steer.attachments.size} 个（$names）]"
                    else -> steer.text
                }.take(1024)
                traces += summary to resultSummary
            }
            return Triple(texts, images, traces)
        }
        fun buildTrace(runningCalls: List<ToolCall> = emptyList()): String {
            val records = mutableListOf<ToolRecord>()
            records += initialSteps
            rounds.forEachIndexed { roundIdx, round ->
                round.entries.forEach { entry ->
                    val completed = entry.result
                    val tool = completed.call.definition
                    val ok = completed.status == ToolResult.STATUS_OK
                    records += ToolRecord(
                        source = "chatme",
                        tool = tool.id,
                        id = completed.call.id,
                        summary = "${tool.label} · ${completed.call.preview}".take(512),
                        result = completed.value,
                        status = if (ok) STEP_STATUS_COMPLETED else STEP_STATUS_FAILED,
                        kind = tool.stepKind,
                        error = if (ok) "" else (completed.errorCode ?: completed.status).take(1024),
                    )
                }
                roundSteerTraces.getOrNull(roundIdx).orEmpty().forEachIndexed { steerIdx, (summary, resultText) ->
                    records += ToolRecord(
                        source = "chatme",
                        tool = "steer",
                        id = "steer:$roundIdx:$steerIdx",
                        summary = summary,
                        result = resultText,
                        status = STEP_STATUS_COMPLETED,
                        kind = app.chatme.data.STEP_KIND_STEER,
                    )
                }
            }
            runningCalls.forEach { call ->
                val tool = call.definition
                records += ToolRecord(
                    source = "chatme",
                    tool = tool.id,
                    id = call.id,
                    summary = "${tool.label} · ${call.preview}".take(512),
                    result = "",
                    status = STEP_STATUS_RUNNING,
                    kind = tool.stepKind,
                )
            }
            return records.take(app.chatme.data.MAX_TRACE_RECORDS).traceJson()
        }
        suspend fun saveCheckpoint() = checkpoints.withLock {
            store.checkpoint(checkNotNull(pending.assistant).copy(text = full.toString(), reasoning = fullReasoning.toString()))
        }
        if (initialSteps.isNotEmpty()) {
            val initialTrace = buildTrace()
            pending.assistant = reply.copy(toolTrace = initialTrace)
            pending.run.visible = (pending.run.visible ?: reply).copy(toolTrace = initialTrace)
            publish(sessionKey, pending.run.visible, null)
            saveCheckpoint()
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
                var completedSteps = 0
                var roundIndex = 1
                val maxSteps = target.tools.budget.maxSteps
                var budgetWarned = false
                fun setLoopPhase(phase: app.chatme.data.LoopPhase) {
                    pending.run.loopStatus.value = pending.run.loopStatus.value.copy(
                        phase = phase,
                        roundIndex = roundIndex,
                        completedSteps = completedSteps,
                        maxSteps = maxSteps,
                    )
                }
                while (true) {
                    setLoopPhase(app.chatme.data.LoopPhase.PLANNING)
                    var requestedCalls: List<Pair<ToolCall, String?>> = emptyList()
                    val roundTurns = target.turnsForRound()
                    val budget = if (rounds.isEmpty()) target.params.maxTokens else withContext(Dispatchers.Default) {
                        target.roundBudget(binding.provider.kind, rounds)
                    }
                    val previous = usageRef.get()
                    var started = false
                    var deliveringSet = false
                    val text = adapter.stream(
                        binding, target.model, roundTurns, target.effort,
                        onReasoningDelta = { piece ->
                            fullReasoning.append(piece)
                            if (firstToken.compareAndSet(true, false)) launch { flushUi() } else uiDirty.set(true)
                        },
                        options = ChatOptions(
                            tools = target.tools,
                            rounds = rounds.toList(),
                            onTools = { batch -> requestedCalls = batch },
                            temperature = target.params.temperature,
                            topP = target.params.topP,
                            maxTokens = budget,
                            nativeWebSearch = target.nativeWebSearch,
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
                            if (!deliveringSet && piece.isNotEmpty()) {
                                deliveringSet = true
                                setLoopPhase(app.chatme.data.LoopPhase.DELIVERING)
                            }
                            full.append(piece)
                            if (firstToken.compareAndSet(true, false)) launch { flushUi() } else uiDirty.set(true)
                        },
                    )
                    if (requestedCalls.isEmpty()) {
                        val steered = pending.run.steers.drain()
                        if (steered.isEmpty()) {
                            setLoopPhase(app.chatme.data.LoopPhase.DELIVERING)
                            break
                        }
                        if (completedSteps >= maxSteps) {
                            pending.run.loopStatus.value = pending.run.loopStatus.value.copy(queuedSteers = 0, queuedSteerAttachments = 0)
                            onUnconsumedSteers(sessionKey, steered)
                            full.append("\n\n（已达到本次回复步数上限，未执行的补充指令已放回草稿。）")
                            setLoopPhase(app.chatme.data.LoopPhase.DELIVERING)
                            saveCheckpoint()
                            break
                        }
                        completedSteps++
                        val (steeredTexts, steeredImages, steerTraces) = prepareSteers(steered)
                        rounds += ToolRound(entries = emptyList(), text = text, steeredTexts = steeredTexts, steeredImages = steeredImages)
                        roundSteerTraces += steerTraces
                        val trace = buildTrace()
                        pending.assistant = (pending.assistant ?: reply).copy(toolTrace = trace)
                        pending.run.visible = (pending.run.visible ?: reply).copy(
                            text = full.toString(),
                            reasoning = fullReasoning.toString(),
                            toolTrace = trace,
                        )
                        if (text.isNotBlank()) full.append("\n\n")
                        pending.run.loopStatus.value = pending.run.loopStatus.value.copy(
                            phase = app.chatme.data.LoopPhase.STEERED,
                            roundIndex = roundIndex,
                            completedSteps = completedSteps,
                            maxSteps = maxSteps,
                            queuedSteers = pending.run.steers.queuedCount,
                            queuedSteerAttachments = pending.run.steers.queuedAttachmentCount,
                        )
                        publish(sessionKey, pending.run.visible, null)
                        saveCheckpoint()
                        roundIndex++
                        continue
                    }
                    val existingIds = rounds.flatMapTo(hashSetOf()) { round -> round.entries.map { it.result.call.id } }
                    val batchIds = HashSet<String>()
                    for ((call, _) in requestedCalls) {
                        check(call.id !in existingIds && batchIds.add(call.id)) { "工具调用 ID 重复" }
                    }
                    ensureActive()
                    setLoopPhase(app.chatme.data.LoopPhase.EXECUTING)
                    val outcome = executeToolBatch(
                        calls = requestedCalls,
                        tools = target.tools,
                        completedSteps = completedSteps,
                        requestApproval = { call ->
                            val prompt = Approval(pending.run, call)
                            approval.value = prompt
                            try {
                                prompt.decision.await()
                            } finally {
                                approval.compareAndSet(prompt, null)
                            }
                        },
                        beforeExecute = {
                            adapter.checkCurrent(binding, target.model)
                            target.validateContext?.invoke()
                            target.tools.checkActive()
                        },
                        onExecuteStart = { executingCalls ->
                            val runningTrace = buildTrace(executingCalls)
                            pending.assistant = (pending.assistant ?: reply).copy(toolTrace = runningTrace)
                            pending.run.visible = (pending.run.visible ?: reply).copy(
                                text = full.toString(),
                                reasoning = fullReasoning.toString(),
                                toolTrace = runningTrace,
                            )
                            publish(sessionKey, pending.run.visible, null)
                            saveCheckpoint()
                        },
                        executionContext = {
                            ExecutionContext(
                                explicitUrls = explicitUrls.toSet(),
                                autoAllowReadNetwork = target.autoAllowReadNetwork,
                            )
                        },
                    )
                    ensureActive()
                    val steeredAfterBatch = pending.run.steers.drain()
                    if (outcome.allBudgetBlocked && budgetWarned) {
                        if (steeredAfterBatch.isNotEmpty()) {
                            pending.run.loopStatus.value = pending.run.loopStatus.value.copy(queuedSteers = 0, queuedSteerAttachments = 0)
                            onUnconsumedSteers(sessionKey, steeredAfterBatch)
                        }
                        full.append("\n\n（已达到本次回复工具调用上限，已停止继续调用。）")
                        setLoopPhase(app.chatme.data.LoopPhase.DELIVERING)
                        saveCheckpoint()
                        break
                    }
                    if (outcome.allBudgetBlocked) budgetWarned = true
                    completedSteps += outcome.entries.count { it.result.status != ToolResult.STATUS_BUDGET_REACHED }
                    val (steeredTexts, steeredImages, steerTraces) = prepareSteers(steeredAfterBatch)
                    rounds += ToolRound(outcome.entries, text, steeredTexts, steeredImages)
                    roundSteerTraces += steerTraces
                    val trace = buildTrace()
                    pending.assistant = (pending.assistant ?: reply).copy(toolTrace = trace)
                    pending.run.visible = (pending.run.visible ?: reply).copy(
                        text = full.toString(),
                        reasoning = fullReasoning.toString(),
                        toolTrace = trace,
                    )
                    if (text.isNotBlank()) full.append("\n\n")
                    val softNotice = if (outcome.softBudgetReached && !outcome.allBudgetBlocked) {
                        "已接近工具步数预算（$completedSteps/$maxSteps）"
                    } else null
                    if (steeredAfterBatch.isNotEmpty()) {
                        pending.run.loopStatus.value = pending.run.loopStatus.value.copy(
                            phase = app.chatme.data.LoopPhase.STEERED,
                            roundIndex = roundIndex,
                            completedSteps = completedSteps,
                            maxSteps = maxSteps,
                            queuedSteers = pending.run.steers.queuedCount,
                            queuedSteerAttachments = pending.run.steers.queuedAttachmentCount,
                        )
                    } else {
                        setLoopPhase(app.chatme.data.LoopPhase.PLANNING)
                    }
                    roundIndex++
                    publish(sessionKey, pending.run.visible, softNotice)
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
            val finalTrace = when (status) {
                "stopped" -> assistant?.normalizeInterruptedTrace("已手动停止") ?: "[]"
                "failed" -> assistant?.normalizeInterruptedTrace("因请求异常中止") ?: "[]"
                else -> assistant?.toolTrace ?: "[]"
            }
            val terminal = assistant?.copy(text = full.toString(), reasoning = fullReasoning.toString(), toolTrace = finalTrace,
                status = status, promptTokens = usage?.promptTokens, completionTokens = usage?.completionTokens)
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
