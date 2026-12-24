package app.chatme.runtime

import app.chatme.capability.*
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

    @Test fun activateSkillMountsDynamicSystemSlotAndStopsWhenInvalidated(): Unit = runBlocking {
        withTimeout(5000) {
            val secretBody = "UNIQUE-DYNAMIC-SKILL-BODY-9981"
            val entry = app.chatme.skills.SkillEntry(
                skill = app.chatme.core.SkillFormat.create("daily-writing", "日常写作润色", secretBody),
                enabled = true,
                source = app.chatme.core.CapabilitySource.FIRST_PARTY,
                autoMatch = true,
            )
            val skillState = kotlinx.coroutines.flow.MutableStateFlow(
                app.chatme.skills.SkillState(ready = true, active = true, builtInEntries = listOf(entry)),
            )
            val skillAccess = SkillAccess(skillState)
            val host = app.chatme.testCapabilities()
            val slot = DynamicSkillSlot(skillAccess, directSkills = null)
            val activateTool = checkNotNull(host.createActivateSkillTool(slot))
            val reg = ToolRegistry(listOf(activateTool))
            val dynamicPlan = ChatPlan(
                model = model,
                effort = "default",
                turns = listOf(ChatTurn("system", "host"), ChatTurn("user", "帮我写请假条")),
                params = ChatParameters(),
                tools = reg,
                validateContext = { slot.validate() },
                dynamicSkillSlot = slot,
            )

            val seenSystems = mutableListOf<String>()
            var callCount = 0
            val dynamicTransport = object : ModelTransport {
                override suspend fun bind(id: String, ticket: Long) = binding
                override suspend fun checkCurrent(binding: Binding, model: ModelEntity) = Unit
                override suspend fun stream(
                    binding: Binding, model: ModelEntity, messages: List<ChatTurn>, effort: String, options: ChatOptions,
                    onUsage: (ChatUsage) -> Unit, onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, beforeSend: () -> Unit,
                ): String {
                    callCount++
                    beforeSend()
                    seenSystems += messages.filter { it.role == "system" }.joinToString("\n") { it.text }
                    return if (callCount == 1) {
                        options.onTools?.invoke(listOf(
                            options.tools.parse("act1", "activate_skill", Json.Obj(mapOf("name" to Json.Str("daily-writing")))) to null,
                        ))
                        ""
                    } else {
                        onDelta("按技能写成请假条")
                        "按技能写成请假条"
                    }
                }
            }

            val pipeline = ChatPipeline(store, dynamicTransport, this, { _, _, _ -> })
            assertTrue(start(pipeline, dynamicPlan))
            checkNotNull(store.admission.active.value).job.join()

            assertEquals(2, callCount)
            assertTrue("round 1 must not contain full skill body", !seenSystems[0].contains(secretBody))
            assertTrue("round 2 must mount dynamic skill body in system slot", seenSystems[1].contains(secretBody))
            val finalRow = store.rows.last()
            assertEquals("complete", finalRow.status)
            assertEquals("按技能写成请假条", finalRow.text)
            val record = finalRow.history().single()
            assertEquals(STEP_KIND_SKILL, record.kind)
            assertEquals(STEP_STATUS_COMPLETED, record.status)
            assertTrue(record.result.length <= 512)
            assertTrue("toolTrace must not contain full skill body", !record.result.contains(secretBody))

            // Now verify disabling skill after activation blocks round 2 in beforeSend
            val store2 = MemoryStore()
            val slot2 = DynamicSkillSlot(skillAccess, directSkills = null)
            val reg2 = ToolRegistry(listOf(checkNotNull(host.createActivateSkillTool(slot2))))
            val dynamicPlan2 = dynamicPlan.copy(tools = reg2, validateContext = { slot2.validate() }, dynamicSkillSlot = slot2)
            var callCount2 = 0
            val invalidatedTransport = object : ModelTransport {
                override suspend fun bind(id: String, ticket: Long) = binding
                override suspend fun checkCurrent(binding: Binding, model: ModelEntity) = Unit
                override suspend fun stream(
                    binding: Binding, model: ModelEntity, messages: List<ChatTurn>, effort: String, options: ChatOptions,
                    onUsage: (ChatUsage) -> Unit, onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, beforeSend: () -> Unit,
                ): String {
                    callCount2++
                    if (callCount2 == 2) {
                        // Disable skill center after round 1 activation succeeded, before round 2 sends
                        skillState.value = skillState.value.copy(active = false)
                    }
                    beforeSend()
                    if (callCount2 == 1) {
                        options.onTools?.invoke(listOf(
                            options.tools.parse("act2", "activate_skill", Json.Obj(mapOf("name" to Json.Str("daily-writing")))) to null,
                        ))
                    }
                    return ""
                }
            }
            var publishedError: String? = null
            val pipeline2 = ChatPipeline(store2, invalidatedTransport, this, { _, _, err -> if (err != null) publishedError = err })
            var claimed2 = false
            pipeline2.startReply("s-inv", "old", 0, emptyList(), null, { error("no draft") }, { claimed2 = true }) { run ->
                val row = MessageEntity(run.replyId, "s-inv", "q", "assistant", "", 2, true, "streaming")
                PreparedReply(binding, dynamicPlan2, { ReplyCreation(row, null, listOf("q", row.id), emptyList()) }) {}
            }
            assertTrue(claimed2)
            checkNotNull(store2.admission.active.value).job.join()
            assertEquals("failed", store2.rows.last().status)
            assertTrue(publishedError.orEmpty().contains("技能中心已停用"))
        }
    }

    @Test fun loopStatusTracksPhasesRoundsAndCheckpointsAcrossToolContinuation(): Unit = runBlocking {
        withTimeout(5000) {
            val phases = mutableListOf<app.chatme.data.LoopStatus>()
            val toolReady = CompletableDeferred<Unit>()
            val toolRelease = CompletableDeferred<Unit>()
            val stepTool = LocalTool(
                ToolDefinition("local.step", "run_step", "执行步骤", "step", """{"type":"object","properties":{}}""", readOnly = true),
            ) {
                PreparedTool("步骤预览") {
                    toolReady.complete(Unit)
                    toolRelease.await()
                    "step-ok"
                }
            }
            val reg = ToolRegistry(listOf(stepTool))
            var round = 0
            val stagedTransport = object : ModelTransport {
                override suspend fun bind(id: String, ticket: Long) = binding
                override suspend fun checkCurrent(binding: Binding, model: ModelEntity) = Unit
                override suspend fun stream(
                    binding: Binding, model: ModelEntity, messages: List<ChatTurn>, effort: String, options: ChatOptions,
                    onUsage: (ChatUsage) -> Unit, onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, beforeSend: () -> Unit,
                ): String {
                    round++
                    beforeSend()
                    store.admission.active.value?.loopStatus?.value?.let { phases += it }
                    return if (round == 1) {
                        options.onTools?.invoke(listOf(options.tools.parse("s1", "run_step", Json.Obj(emptyMap())) to null))
                        ""
                    } else {
                        onDelta("最终答复")
                        store.admission.active.value?.loopStatus?.value?.let { phases += it }
                        "最终答复"
                    }
                }
            }

            val pipeline = ChatPipeline(store, stagedTransport, this, { _, _, _ -> })
            assertTrue(start(pipeline, plan.copy(tools = reg)))
            toolReady.await()
            val run = checkNotNull(store.admission.active.value)
            assertEquals(app.chatme.data.LoopPhase.EXECUTING, run.loopStatus.value.phase)
            assertEquals(1, run.loopStatus.value.roundIndex)
            assertTrue(store.rows.last().history().any { it.id == "s1" && it.status == STEP_STATUS_RUNNING })
            toolRelease.complete(Unit)
            run.job.join()

            assertEquals("complete", store.rows.last().status)
            assertEquals(app.chatme.data.LoopPhase.DELIVERING, run.loopStatus.value.phase)
            assertEquals(2, run.loopStatus.value.roundIndex)
            assertEquals(1, run.loopStatus.value.completedSteps)
            assertTrue(phases.any { it.phase == app.chatme.data.LoopPhase.PLANNING && it.roundIndex == 1 })
            assertTrue(phases.any { it.phase == app.chatme.data.LoopPhase.PLANNING && it.roundIndex == 2 && it.completedSteps == 1 })
            assertTrue(phases.any { it.phase == app.chatme.data.LoopPhase.DELIVERING && it.roundIndex == 2 })
        }
    }

    @Test fun streamingSteerCreatesTextOnlyContinuationRoundAndRecordsTrace(): Unit = runBlocking {
        withTimeout(5000) {
            val streamStarted = CompletableDeferred<Unit>()
            val allowFinishRound1 = CompletableDeferred<Unit>()
            var callCount = 0
            val capturedRounds = mutableListOf<List<ToolRound>>()
            val steerTransport = object : ModelTransport {
                override suspend fun bind(id: String, ticket: Long) = binding
                override suspend fun checkCurrent(binding: Binding, model: ModelEntity) = Unit
                override suspend fun stream(
                    binding: Binding, model: ModelEntity, messages: List<ChatTurn>, effort: String, options: ChatOptions,
                    onUsage: (ChatUsage) -> Unit, onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, beforeSend: () -> Unit,
                ): String {
                    callCount++
                    beforeSend()
                    capturedRounds += options.rounds
                    return if (callCount == 1) {
                        onDelta("第一段回答")
                        streamStarted.complete(Unit)
                        allowFinishRound1.await()
                        "第一段回答"
                    } else {
                        onDelta("补充示例回答")
                        "补充示例回答"
                    }
                }
            }

            val pipeline = ChatPipeline(store, steerTransport, this, { _, _, _ -> })
            assertTrue(start(pipeline))
            streamStarted.await()

            // Cross-session steer must be rejected
            assertEquals(app.chatme.data.SteerEnqueueStatus.SESSION_MISMATCH, pipeline.steer("other-session", "误发").status)
            // Overlong steer must be rejected
            assertEquals(app.chatme.data.SteerEnqueueStatus.TOO_LONG, pipeline.steer("s", "x".repeat(2001)).status)

            val accepted = pipeline.steer("s", "顺便举个例子")
            assertTrue(accepted.accepted)
            assertEquals(1, accepted.queuedCount)
            assertEquals(1, store.admission.active.value?.loopStatus?.value?.queuedSteers)

            allowFinishRound1.complete(Unit)
            checkNotNull(store.admission.active.value).job.join()

            assertEquals(2, callCount)
            assertEquals(1, capturedRounds[1].size)
            assertTrue(capturedRounds[1].single().entries.isEmpty())
            assertEquals(listOf("顺便举个例子"), capturedRounds[1].single().steeredTexts)

            val finalRow = store.rows.last()
            assertEquals("complete", finalRow.status)
            assertEquals("第一段回答\n\n补充示例回答", finalRow.text)
            val steerSteps = finalRow.history().filter { it.kind == app.chatme.data.STEP_KIND_STEER }
            assertEquals(1, steerSteps.size)
            assertTrue(steerSteps.single().summary.contains("顺便举个例子"))
        }
    }

    @Test fun approvalWaitSteerDoesNotAutoApproveAndMergesIntoToolContinuation(): Unit = runBlocking {
        withTimeout(5000) {
            val confirmTool = LocalTool(
                ToolDefinition(
                    "local.confirm", "need_confirm", "需确认工具", "confirm",
                    """{"type":"object","properties":{}}""",
                    riskLevel = app.chatme.core.RiskLevel.MUTATING_EXTERNAL,
                    readOnly = false,
                ),
            ) { PreparedTool("预览") { "tool-done" } }
            val reg = ToolRegistry(listOf(confirmTool))
            var callCount = 0
            var round2Steers: List<String> = emptyList()
            val approvalTransport = object : ModelTransport {
                override suspend fun bind(id: String, ticket: Long) = binding
                override suspend fun checkCurrent(binding: Binding, model: ModelEntity) = Unit
                override suspend fun stream(
                    binding: Binding, model: ModelEntity, messages: List<ChatTurn>, effort: String, options: ChatOptions,
                    onUsage: (ChatUsage) -> Unit, onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, beforeSend: () -> Unit,
                ): String {
                    callCount++
                    beforeSend()
                    return if (callCount == 1) {
                        options.onTools?.invoke(listOf(options.tools.parse("c1", "need_confirm", Json.Obj(emptyMap())) to null))
                        ""
                    } else {
                        round2Steers = options.rounds.single().steeredTexts
                        onDelta("工具加插话完成")
                        "工具加插话完成"
                    }
                }
            }

            val pipeline = ChatPipeline(store, approvalTransport, this, { _, _, _ -> })
            assertTrue(start(pipeline, plan.copy(tools = reg)))

            // Wait until approval dialog is pending
            while (store.admission.approval.value == null) kotlinx.coroutines.delay(10)
            val pendingApproval = checkNotNull(store.admission.approval.value)

            // Queue steer while approval is pending -> must NOT auto-approve or reject approval
            assertTrue(pipeline.steer("s", "结果请用表格").accepted)
            assertFalse(pendingApproval.decision.isCompleted)

            // Now approve tool execution
            pipeline.decide("s", pendingApproval.call, approved = true)
            checkNotNull(store.admission.active.value).job.join()

            assertEquals(2, callCount)
            assertEquals(listOf("结果请用表格"), round2Steers)
            val finalRow = store.rows.last()
            assertEquals("complete", finalRow.status)
            assertEquals(1, finalRow.history().count { it.kind == app.chatme.data.STEP_KIND_STEER })
        }
    }

    @Test fun stopClosesSteerQueueAndReturnsUnconsumedItemsOnce(): Unit = runBlocking {
        withTimeout(5000) {
            val unconsumedCalls = mutableListOf<Pair<String, List<String>>>()
            val streamStarted = CompletableDeferred<Unit>()
            val blockingTransport = object : ModelTransport {
                override suspend fun bind(id: String, ticket: Long) = binding
                override suspend fun checkCurrent(binding: Binding, model: ModelEntity) = Unit
                override suspend fun stream(
                    binding: Binding, model: ModelEntity, messages: List<ChatTurn>, effort: String, options: ChatOptions,
                    onUsage: (ChatUsage) -> Unit, onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, beforeSend: () -> Unit,
                ): String {
                    beforeSend()
                    onDelta("半截回复")
                    streamStarted.complete(Unit)
                    awaitCancellation()
                }
            }
            val pipeline = ChatPipeline(
                store = store,
                adapter = blockingTransport,
                scope = this,
                publish = { _, _, _ -> },
                onUnconsumedSteers = { session, items -> unconsumedCalls += session to items.map { it.text } },
            )
            assertTrue(start(pipeline))
            streamStarted.await()

            for (i in 1..5) assertTrue(pipeline.steer("s", "补充$i").accepted)
            assertEquals(app.chatme.data.SteerEnqueueStatus.QUEUE_FULL, pipeline.steer("s", "补充6").status)

            val run = checkNotNull(store.admission.active.value)
            pipeline.stop(run)
            // Queue closes immediately upon stop
            assertEquals(app.chatme.data.SteerEnqueueStatus.CLOSED, pipeline.steer("s", "晚了").status)
            run.job.join()

            assertEquals("stopped", store.rows.last().status)
            assertEquals(1, unconsumedCalls.size)
            assertEquals("s", unconsumedCalls.single().first)
            assertEquals(listOf("补充1", "补充2", "补充3", "补充4", "补充5"), unconsumedCalls.single().second)
        }
    }

    @Test fun multimodalSteerFeedsImagesAndDocTextIntoContinuationAndKeepsBase64OutOfTrace(): Unit = runBlocking {
        withTimeout(5000) {
            val streamStarted = CompletableDeferred<Unit>()
            val allowFinishRound1 = CompletableDeferred<Unit>()
            var callCount = 0
            val capturedRounds = mutableListOf<List<ToolRound>>()
            val multiTransport = object : ModelTransport {
                override suspend fun bind(id: String, ticket: Long) = binding
                override suspend fun checkCurrent(binding: Binding, model: ModelEntity) = Unit
                override suspend fun stream(
                    binding: Binding, model: ModelEntity, messages: List<ChatTurn>, effort: String, options: ChatOptions,
                    onUsage: (ChatUsage) -> Unit, onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, beforeSend: () -> Unit,
                ): String {
                    callCount++
                    capturedRounds += options.rounds
                    beforeSend()
                    return if (callCount == 1) {
                        streamStarted.complete(Unit)
                        allowFinishRound1.await()
                        onDelta("第一段回答")
                        "第一段回答"
                    } else {
                        onDelta("结合附件后的回答")
                        "结合附件后的回答"
                    }
                }
            }
            val pipeline = ChatPipeline(store, multiTransport, this, { _, _, _ -> })
            assertTrue(start(pipeline))
            streamStarted.await()

            val tooMany = List(7) { idx ->
                app.chatme.data.SteerAttachment("p$idx.png", "image/png", "/tmp/p$idx.png", sizeBytes = 100)
            }
            assertEquals(
                app.chatme.data.SteerEnqueueStatus.TOO_MANY_ATTACHMENTS,
                pipeline.steer("s", app.chatme.data.SteerInput("太多", tooMany)).status,
            )
            val tooLarge = listOf(
                app.chatme.data.SteerAttachment("huge.png", "image/png", "/tmp/huge.png", sizeBytes = 17L * 1024 * 1024),
            )
            assertEquals(
                app.chatme.data.SteerEnqueueStatus.ATTACHMENTS_TOO_LARGE,
                pipeline.steer("s", app.chatme.data.SteerInput("太大", tooLarge)).status,
            )

            val accepted = pipeline.steer(
                "s",
                app.chatme.data.SteerInput(
                    text = "请对照这两份材料",
                    attachments = listOf(
                        app.chatme.data.SteerAttachment("shot.png", "image/png", "/tmp/shot.png", sizeBytes = 1024),
                        app.chatme.data.SteerAttachment(
                            name = "notice.pdf",
                            mime = "application/pdf",
                            localPath = "/tmp/notice.pdf",
                            documentText = "周五前提交材料",
                            sizeBytes = 2048,
                        ),
                    ),
                ),
            )
            assertTrue(accepted.accepted)
            assertEquals(2, store.admission.active.value?.loopStatus?.value?.queuedSteerAttachments)

            allowFinishRound1.complete(Unit)
            checkNotNull(store.admission.active.value).job.join()

            assertEquals(2, callCount)
            val round = capturedRounds[1].single()
            assertEquals(listOf(ChatImage("/tmp/shot.png", "image/png")), round.steeredImages)
            assertTrue(round.steeredTexts.single().contains("请对照这两份材料"))
            assertTrue(round.steeredTexts.single().contains("[附件：notice.pdf]\n周五前提交材料"))

            val finalRow = store.rows.last()
            assertFalse(finalRow.toolTrace.contains("base64"))
            assertFalse(finalRow.toolTrace.contains("data:image"))
            val steerStep = finalRow.history().single { it.kind == app.chatme.data.STEP_KIND_STEER }
            assertTrue(steerStep.summary.contains("shot.png"))
            assertTrue(steerStep.summary.contains("notice.pdf"))
        }
    }

    @Test fun queuedSteerAttachmentPathsAreRetainedInPendingPathsAndRefilledOnStop(): Unit = runBlocking {
        withTimeout(5000) {
            val streamStarted = CompletableDeferred<Unit>()
            val unconsumed = mutableListOf<List<SteerInput>>()
            val blockingTransport = object : ModelTransport {
                override suspend fun bind(id: String, ticket: Long) = binding
                override suspend fun checkCurrent(binding: Binding, model: ModelEntity) = Unit
                override suspend fun stream(
                    binding: Binding, model: ModelEntity, messages: List<ChatTurn>, effort: String, options: ChatOptions,
                    onUsage: (ChatUsage) -> Unit, onReasoningDelta: (String) -> Unit, onDelta: (String) -> Unit, beforeSend: () -> Unit,
                ): String {
                    beforeSend()
                    streamStarted.complete(Unit)
                    awaitCancellation()
                }
            }
            val pipeline = ChatPipeline(
                store = store,
                adapter = blockingTransport,
                scope = this,
                publish = { _, _, _ -> },
                onUnconsumedSteers = { _, items -> unconsumed += items },
            )
            assertTrue(start(pipeline))
            streamStarted.await()

            val attachment = SteerAttachment(
                name = "photo.jpg",
                mime = "image/jpeg",
                localPath = "/tmp/steer-photo.jpg",
                renderedImages = listOf("/tmp/steer-page-1.png"),
                sizeBytes = 512,
            )
            assertTrue(pipeline.steer("s", SteerInput("补充图片", listOf(attachment))).accepted)
            val retained = store.admission.pendingPaths()
            assertTrue("/tmp/steer-photo.jpg" in retained)
            assertTrue("/tmp/steer-page-1.png" in retained)

            val run = checkNotNull(store.admission.active.value)
            pipeline.stop(run)
            run.job.join()

            assertEquals(1, unconsumed.size)
            assertEquals("补充图片", unconsumed.single().single().text)
            assertEquals(listOf(attachment), unconsumed.single().single().attachments)
        }
    }
}
