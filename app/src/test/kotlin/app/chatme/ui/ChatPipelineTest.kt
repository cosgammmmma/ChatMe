package app.chatme.ui

import app.chatme.core.CapabilityBudget
import app.chatme.core.Json
import app.chatme.data.*
import app.chatme.net.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ChatPipelineTest {
    private val model = ModelEntity("m", "p", "remote", "demo", "NO", "manual", null, null, removed = false, updatedAt = 1)
    private val binding = Binding(ProviderEntity("p", "demo", "https://example.invalid", "openai", 1, 1), 0, 0, 0)
    private val plan = planChat(model, "default", "", ChatParameters(), ToolRegistry.empty, false,
        listOf(MessageEntity("q", "s", null, "user", "hello", 1, true)), emptyList(), "openai")

    private class MemoryStore : ReplyStore {
        override val admission = Admission()
        val rows = mutableListOf<MessageEntity>()
        val saved = CompletableDeferred<Unit>()
        var failFinish = false
        override suspend fun create(run: ReplyRun, binding: Binding, model: ModelEntity, change: ReplyCreation, revision: Long?) {
            check(run === admission.active.value && rows.isEmpty())
            rows += change.reply
        }
        override suspend fun checkpoint(row: MessageEntity) {
            check(rows.last().status == "streaming" && rows.last().id == row.id)
            rows += row
            saved.complete(Unit)
        }
        override suspend fun finish(row: MessageEntity) {
            if (failFinish) throw java.io.IOException("disk full")
            check(rows.last().status == "streaming" && rows.last().id == row.id)
            rows += row
        }
        override suspend fun saveDraft(draft: PendingDraft) = error("regeneration must not touch drafts")
    }

    private val store = MemoryStore()
    private var sends = 0
    private var stopAfterDelta = false
    private val transport = object : ModelTransport {
        override suspend fun bind(id: String, ticket: Long) = binding
        override suspend fun checkCurrent(binding: Binding, model: ModelEntity) = error("no tools")
        override suspend fun stream(
            binding: Binding, model: ModelEntity, messages: List<ChatTurn>, effort: String, options: ChatOptions,
            onUsage: (ChatUsage) -> Unit, onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, beforeSend: () -> Unit,
        ): String {
            check(store.rows.single().status == "streaming" && messages.single().text == "hello")
            beforeSend()
            sends++
            onDelta("partial")
            if (stopAfterDelta) awaitCancellation()
            store.saved.await()
            onDelta(" answer")
            onUsage(ChatUsage(1, 2))
            return "partial answer"
        }
    }

    private fun start(pipeline: ChatPipeline, plan: ChatPlan = this.plan): Boolean {
        var claimed = false
        pipeline.startReply("s", "old", 0, emptyList(), null, { error("no draft") }, { claimed = true }) { run ->
            val row = MessageEntity(run.replyId, "s", "q", "assistant", "", 2, true, "streaming")
            PreparedReply(binding, plan, { ReplyCreation(row, null, listOf("q", row.id), emptyList()) }) {}
        }
        return claimed
    }

    @Test fun checkpointAndFailedFinishRetryUseSameRowWithoutResending(): Unit = runBlocking {
        withTimeout(5000) {
            val shown = mutableListOf<MessageEntity>()
            val pipeline = ChatPipeline(store, transport, this, { _, row, _ -> row?.let { shown.add(it) } })
            store.failFinish = true
            assertTrue(start(pipeline))
            val run = checkNotNull(store.admission.active.value)
            assertFalse(start(pipeline))
            run.job.join()
            assertEquals("partial", store.rows.last().text)
            assertEquals("unsaved", shown.last().status)
            assertFalse(start(pipeline))
            val terminal = checkNotNull(store.admission.unsaved.value)
            store.failFinish = false
            pipeline.retrySave(terminal)
            pipeline.retrySave(terminal)
            store.admission.unsaved.first { it == null }
            assertEquals(listOf("streaming", "streaming", "complete"), store.rows.map { it.status })
            assertTrue(store.rows.all { it.id == run.replyId })
            assertEquals("partial answer", store.rows.last().text)
            assertEquals(2, store.rows.last().completionTokens)
            assertEquals(1, sends)
        }
    }

    @Test fun cancellationFinalizesOnceAndReleasesOwner(): Unit = runBlocking {
        withTimeout(5000) {
            stopAfterDelta = true
            val visible = CompletableDeferred<Unit>()
            val pipeline = ChatPipeline(store, transport, this, { _, row, _ -> if (row?.text == "partial") visible.complete(Unit) })
            assertTrue(start(pipeline))
            visible.await()
            val run = checkNotNull(store.admission.active.value)
            pipeline.stop(run)
            run.job.join()
            assertNull(store.admission.active.value)
            assertEquals("partial", store.rows.single { it.status == "stopped" }.text)
            assertEquals(1, sends)
        }
    }

    private fun toolTransport(names: List<String>) = object : ModelTransport {
        override suspend fun bind(id: String, ticket: Long) = binding
        override suspend fun checkCurrent(binding: Binding, model: ModelEntity) = Unit
        override suspend fun stream(
            binding: Binding, model: ModelEntity, messages: List<ChatTurn>, effort: String, options: ChatOptions,
            onUsage: (ChatUsage) -> Unit, onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, beforeSend: () -> Unit,
        ): String {
            sends++
            beforeSend()
            onDelta("正在处理…")
            options.onTools?.invoke(names.mapIndexed { index, name ->
                options.tools.parse("t${index + 1}", name, Json.Obj(emptyMap())) to null
            })
            return "正在处理…"
        }
    }

    @Test fun revokingQueuedToolPreventsExecution() = checkRevocation(queued = true)

    @Test fun revokingRunningToolDiscardsLateResult() = checkRevocation(queued = false)

    private fun checkRevocation(queued: Boolean): Unit = runBlocking {
        withTimeout(5000) {
            val started = CompletableDeferred<Unit>()
            val lateReturn = CompletableDeferred<Unit>()
            val queuedStarted = CompletableDeferred<Unit>()
            val definition = ToolDefinition("slow_step", "slow_step", "慢速工具", "等待撤销",
                """{"type":"object","properties":{}}""")
            val running = LocalTool(definition) {
                PreparedTool("执行中") {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } catch (e: CancellationException) {
                        // Simulate a tool that returns a value despite cancellation.
                        lateReturn.complete(Unit)
                        "late-result"
                    }
                }
            }
            val waiting = LocalTool(definition.copy(id = "queued_step", name = "queued_step")) {
                PreparedTool("排队中") {
                    queuedStarted.complete(Unit)
                    "queued-result"
                }
            }
            val tools = if (queued) listOf(running, waiting) else listOf(running)
            val registry = ToolRegistry(tools, CapabilityBudget(maxConcurrentReadOnly = 1))
            val shown = mutableListOf<MessageEntity>()
            val pipeline = ChatPipeline(store, toolTransport(tools.map { it.definition.name }), this,
                { _, row, _ -> row?.let { shown.add(it) } })
            assertTrue(start(pipeline, plan.copy(tools = registry)))
            started.await()
            val run = checkNotNull(store.admission.active.value)
            val ids = tools.indices.map { "t${it + 1}" }
            assertEquals(ids, store.rows.last().history().filter { it.status == STEP_STATUS_RUNNING }.map { it.id })
            assertFalse(queuedStarted.isCompleted)
            (if (queued) waiting else running).revoke()
            run.job.join()

            assertTrue(run.job.isCancelled)
            assertTrue(lateReturn.isCompleted)
            assertFalse(queuedStarted.isCompleted)
            assertNull(store.admission.active.value)
            assertEquals(1, sends)
            val terminal = store.rows.single { it.status == "stopped" }
            assertEquals(ids, terminal.history().filter { it.status == STEP_STATUS_STOPPED }.map { it.id })
            for (row in store.rows + shown) {
                assertTrue(row.history().all { it.result.isEmpty() })
                assertFalse(row.text.contains("-result"))
            }
        }
    }

    @Test fun stoppingDuringToolExecutionNormalizesRunningStepAndPreservesInitialSteps(): Unit = runBlocking {
        withTimeout(5000) {
            val started = CompletableDeferred<Unit>()
            val blockingTool = LocalTool(
                ToolDefinition(
                    id = "slow_step",
                    name = "slow_step",
                    label = "慢速工具",
                    description = "blocks until cancelled",
                    schema = """{"type":"object","properties":{}}""",
                    readOnly = true,
                ),
            ) {
                PreparedTool("分析任务") {
                    started.complete(Unit)
                    awaitCancellation()
                }
            }
            val registry = ToolRegistry(listOf(blockingTool))
            val initialStep = ToolRecord(
                "chatme", "document:pdf", "doc:0:pdf", "文档处理 · brief.pdf", "已提取 3 页",
                STEP_STATUS_COMPLETED, STEP_KIND_DOCUMENT,
            )
            val toolPlan = ChatPlan(
                model, "default", listOf(ChatTurn("user", "分析")), ChatParameters(), registry,
                initialSteps = listOf(initialStep),
            )
            val pipeline = ChatPipeline(store, toolTransport(listOf("slow_step")), this, { _, _, _ -> })
            assertTrue(start(pipeline, toolPlan))
            started.await()
            val run = checkNotNull(store.admission.active.value)
            // Verify running step was checkpointed before stop
            assertTrue(store.rows.last().history().any { it.id == "t1" && it.status == STEP_STATUS_RUNNING })
            pipeline.stop(run)
            run.job.join()

            val finalRow = store.rows.last()
            assertEquals("stopped", finalRow.status)
            assertEquals("正在处理…", finalRow.text)
            val steps = finalRow.history()
            assertEquals(2, steps.size)
            assertEquals(STEP_STATUS_COMPLETED, steps[0].status)
            assertEquals(STEP_KIND_DOCUMENT, steps[0].kind)
            assertEquals(STEP_STATUS_STOPPED, steps[1].status)
            assertEquals("已手动停止", steps[1].error)
            assertEquals(1, sends)
        }
    }

    @Test fun plainReplyUsesSingleRequestAndMultiToolRoundUsesTwoRequests(): Unit = runBlocking {
        withTimeout(5000) {
            // 1. Plain reply without tool calls must issue exactly 1 model request
            val plainPipeline = ChatPipeline(store, transport, this, { _, _, _ -> })
            assertTrue(start(plainPipeline))
            checkNotNull(store.admission.active.value).job.join()
            assertEquals(1, sends)
            assertEquals("complete", store.rows.last().status)
            assertTrue(store.rows.last().history().isEmpty())

            // 2. Multi-tool batch in round 1 + final answer in round 2 must issue exactly 2 model requests
            val store2 = MemoryStore()
            var toolSends = 0
            val t1 = LocalTool(ToolDefinition("local.a", "tool_a", "工具A", "A", """{"type":"object","properties":{}}""", readOnly = true)) {
                PreparedTool("预览A") { "resA" }
            }
            val t2 = LocalTool(ToolDefinition("local.b", "tool_b", "工具B", "B", """{"type":"object","properties":{}}""", readOnly = true)) {
                PreparedTool("预览B") { "resB" }
            }
            val reg = ToolRegistry(listOf(t1, t2))
            val twoRoundTransport = object : ModelTransport {
                override suspend fun bind(id: String, ticket: Long) = binding
                override suspend fun checkCurrent(binding: Binding, model: ModelEntity) = Unit
                override suspend fun stream(
                    binding: Binding, model: ModelEntity, messages: List<ChatTurn>, effort: String, options: ChatOptions,
                    onUsage: (ChatUsage) -> Unit, onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, beforeSend: () -> Unit,
                ): String {
                    toolSends++
                    beforeSend()
                    return if (toolSends == 1) {
                        onDelta("先算两步")
                        options.onTools?.invoke(listOf(
                            options.tools.parse("c1", "tool_a", Json.Obj(emptyMap())) to null,
                            options.tools.parse("c2", "tool_b", Json.Obj(emptyMap())) to null,
                        ))
                        "先算两步"
                    } else {
                        assertEquals(1, options.rounds.size)
                        assertEquals(listOf("c1", "c2"), options.rounds.single().entries.map { it.result.call.id })
                        onDelta("合并结果")
                        "合并结果"
                    }
                }
            }
            val pipeline2 = ChatPipeline(store2, twoRoundTransport, this, { _, _, _ -> })
            var claimed = false
            pipeline2.startReply("s2", "old", 0, emptyList(), null, { error("no draft") }, { claimed = true }) { run ->
                val row = MessageEntity(run.replyId, "s2", "q", "assistant", "", 2, true, "streaming")
                PreparedReply(binding, plan.copy(tools = reg), { ReplyCreation(row, null, listOf("q", row.id), emptyList()) }) {}
            }
            assertTrue(claimed)
            checkNotNull(store2.admission.active.value).job.join()
            assertEquals(2, toolSends)
            val finalRow = store2.rows.last()
            assertEquals("complete", finalRow.status)
            assertEquals("先算两步\n\n合并结果", finalRow.text)
            assertEquals(listOf("c1", "c2"), finalRow.history().map { it.id })
            assertTrue(finalRow.history().all { it.status == STEP_STATUS_COMPLETED })
        }
    }
}
