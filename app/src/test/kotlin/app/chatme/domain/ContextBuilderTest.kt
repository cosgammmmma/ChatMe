package app.chatme.domain

import app.chatme.capability.PreparedTool
import app.chatme.capability.ToolCall
import app.chatme.capability.ToolDefinition
import app.chatme.capability.ToolRegistry
import app.chatme.capability.ToolResult
import app.chatme.data.ChatParameters
import app.chatme.data.ModelEntity
import app.chatme.net.ChatImage
import app.chatme.net.ChatTurn
import app.chatme.net.ToolCallEntry
import app.chatme.net.ToolRound
import app.chatme.net.toolTokens
import app.chatme.net.writeRounds
import app.chatme.runtime.ChatPlan
import app.chatme.runtime.prepareInitial
import app.chatme.runtime.prepareRound
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ContextBuilderTest {
    private val model = ModelEntity("m", "p", "demo", "Demo", "YES", "manual", null, null, "", false, 1)
    private val tools = ToolRegistry.empty
    private val images = listOf(ChatImage("first", "image/png"), ChatImage("second", "image/jpeg"))
    private val latest = ChatTurn("user", "你好", images)
    private val turns = listOf(ChatTurn("system", "s"), ChatTurn("user", "a"), ChatTurn("assistant", "b"),
        ChatTurn("system", "d"), ChatTurn("user", "c"), ChatTurn("assistant", "e"), latest)

    private fun plan(window: Int) = ChatPlan(model.copy(contextWindow = window), "default", turns, ChatParameters(), tools)

    @Test fun onlyRemovesOldestCompletePairsUntilPositive() {
        // Six one-byte turns cost 5 each, the last six-byte turn costs 6.
        val untouched = plan(37).prepareInitial("openai")
        assertSame(turns, untouched.turns)
        assertEquals(1, untouched.params.maxTokens)
        val first = plan(36).prepareInitial("openai")
        assertEquals(listOf(turns.first()) + turns.drop(3), first.turns)
        assertEquals(10, first.params.maxTokens)
        val second = plan(26).prepareInitial("openai")
        assertEquals(listOf(turns[0], turns[3], latest), second.turns)
        assertSame(latest, second.turns.last())
        assertEquals(10, second.params.maxTokens)
        val failure = runCatching { plan(16).prepareInitial("openai") }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals("预计超出模型上下文，请减少消息或附件内容", failure?.message)
    }

    private fun entry(id: String, value: String, error: Boolean = false): ToolCallEntry {
        val definition = ToolDefinition("demo", "demo", "Demo", "Demo", """{"type":"object","properties":{}}""")
        val call = ToolCall(tools, definition, id, false, "{}", PreparedTool("preview") { value })
        val result = if (error) ToolResult(call, value, ToolResult.STATUS_ERROR, "failed") else ToolResult(call, value)
        return ToolCallEntry(result, "sig$id")
    }

    private fun withRecentRounds(vararg entries: ToolCallEntry) = listOf(
        ToolRound(entries.toList(), "old"),
        ToolRound(listOf(entry("next", "ok")), "next"),
        ToolRound(listOf(entry("last", "ok")), "last"),
    )

    @Test fun shortResultFitsAfterRemovingTheOnlyHistoryPair() {
        val rounds = withRecentRounds(entry("one", "42"))
        for (kind in listOf("openai", "anthropic", "gemini")) {
            val original = toolTokens(kind, tools, rounds)
            // Remaining turns cost 21; exceed the window by one before removing the 10-unit pair.
            val request = plan(original.toInt() + 20).copy(turns = turns.drop(3)).prepareRound(kind, rounds)
            assertSame(rounds, request.rounds)
            assertEquals("42", request.rounds.first().result.value)
            assertEquals(original, toolTokens(kind, tools, request.rounds))
            assertEquals(listOf(turns[3], latest), request.turns)
            assertEquals(9, request.maxTokens)
        }
    }

    @Test fun mixedResultsOnlyFoldWhenTheIndividualEstimateDrops() {
        val long = "a".repeat(600)
        val rounds = withRecentRounds(entry("one", long), entry("two", "42"), entry("three", "b".repeat(129)))
        for (kind in listOf("openai", "anthropic", "gemini")) {
            val original = toolTokens(kind, tools, rounds)
            val request = plan(original.toInt() + 36).prepareRound(kind, rounds)
            val entries = request.rounds.first().entries
            assertTrue(entries.first().result.value.contains("已折叠"))
            for (i in 1..2) assertSame(rounds.first().entries[i].result, entries[i].result)
            assertTrue(toolTokens(kind, tools, request.rounds) < original)
            assertEquals(long, rounds.first().result.value)
        }
    }

    @Test fun rejectsFoldWhenWholeRequestCostIsEqualOrHigher() {
        val rounds = withRecentRounds(entry("one", "a".repeat(600)))
        for (candidateCost in listOf(10L, 11L)) {
            val request = ContextBuilder.prepare(model.copy(contextWindow = 46), turns, null, rounds) {
                if (it === rounds) 10L else candidateCost
            }
            assertSame(rounds, request.rounds)
            assertEquals(10, request.maxTokens)
        }
    }

    @Test fun foldsOnlyOutgoingResultsBeforeTrimmingAndKeepsWireOrder() {
        val prefix = "a".repeat(127) + "😀"
        val long = prefix + "b".repeat(1000)
        val other = "c".repeat(600)
        val old = ToolRound(listOf(entry("one", long), entry("two", other, true)), "step", listOf("x", "y"), images)
        val rounds = listOf(old, ToolRound(emptyList(), "next", listOf("more")),
            ToolRound(listOf(entry("three", "z".repeat(500))), "last"))
        for (kind in listOf("openai", "anthropic", "gemini")) {
            fun wire(items: List<ToolRound>) = Buffer().apply { writeRounds(kind, items, encodeImages = false) }.readUtf8()
            val original = wire(rounds)
            val used = 36 + toolTokens(kind, tools, rounds).toInt()
            val untouched = plan(used + 1).prepareRound(kind, rounds)
            assertSame(rounds, untouched.rounds)
            assertEquals(1, untouched.maxTokens)
            val folded = plan(used).prepareRound(kind, rounds)
            assertSame(turns, folded.turns)
            assertSame(rounds[1], folded.rounds[1])
            assertSame(rounds[2], folded.rounds[2])
            val entries = folded.rounds.first().entries
            assertSame(old.result.call, entries.first().result.call)
            assertTrue(entries.last().result.isError)
            assertEquals("failed", entries.last().result.errorCode)
            val expected = original.replace(long, "demo [ok] $prefix…（已折叠，原 1128 字符）")
                .replace(other, "demo [error/failed] ${other.take(128)}…（已折叠，原 600 字符）")
            assertEquals(expected, wire(folded.rounds))
            val reduced = 36 + toolTokens(kind, tools, folded.rounds).toInt()
            assertEquals(used - reduced, folded.maxTokens)
            val trimmed = plan(reduced).prepareRound(kind, rounds)
            assertEquals(expected, wire(trimmed.rounds))
            assertEquals(listOf(turns.first()) + turns.drop(3), trimmed.turns)
            assertEquals(10, trimmed.maxTokens)
            assertEquals(original, wire(rounds))
        }
    }
}
