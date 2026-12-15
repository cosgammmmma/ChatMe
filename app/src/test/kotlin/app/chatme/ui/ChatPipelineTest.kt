package app.chatme.ui

import app.chatme.data.*
import app.chatme.net.*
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

    private fun start(pipeline: ChatPipeline): Boolean {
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
}
