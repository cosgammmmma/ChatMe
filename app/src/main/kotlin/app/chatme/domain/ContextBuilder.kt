package app.chatme.domain

import app.chatme.capability.ToolResult
import app.chatme.data.ModelEntity
import app.chatme.net.ChatTurn
import app.chatme.net.ToolRound

internal object ContextBuilder {
    private const val OVERFLOW = "预计超出模型上下文，请减少消息或附件内容"

    class Request(val turns: List<ChatTurn>, val rounds: List<ToolRound>, val maxTokens: Int?)

    fun outputBudget(model: ModelEntity, turns: List<ChatTurn>, requested: Int?, extra: Long = 0): Int? =
        prepare(model, turns, requested, emptyList()) { extra }.maxTokens

    // shortcut: UTF-8 text estimate, replace when provider-specific tokenizers are available.
    private fun textCost(text: String) = (text.encodeToByteArray().size + 2L) / 3
    private fun estimate(turn: ChatTurn) = 4L + textCost(turn.text)

    fun prepare(
        model: ModelEntity, turns: List<ChatTurn>, requested: Int?, rounds: List<ToolRound>,
        extra: (List<ToolRound>) -> Long,
    ): Request {
        var outgoing = rounds
        var history = turns
        val limit = model.contextWindow?.let { window ->
            val available = window.toLong() - turns.sumOf(::estimate)
            val originalCost = extra(rounds)
            var remaining = available - originalCost
            if (remaining <= 0 && rounds.size > 2) {
                val candidate = rounds.mapIndexed { index, round ->
                    if (index >= rounds.size - 2) round else round.copy(entries = round.entries.map {
                        it.copy(result = summarize(it.result))
                    })
                }
                val foldedCost = extra(candidate)
                if (foldedCost < originalCost) {
                    outgoing = candidate
                    remaining = available - foldedCost
                }
            }
            if (remaining <= 0) {
                val dialogue = turns.filterNot { it.role == "system" }
                var removed = 0
                require(dialogue.indices.all { i ->
                    dialogue[i].role == (if (i % 2 == 0) "user" else "assistant")
                }) { OVERFLOW }
                while (remaining <= 0 && removed + 2 < dialogue.size) {
                    remaining += estimate(dialogue[removed]) + estimate(dialogue[removed + 1])
                    removed += 2
                }
                var index = 0
                history = turns.filter { it.role == "system" || index++ >= removed }
            }
            require(remaining > 0) { OVERFLOW }
            remaining.toInt()
        }
        val budget = listOfNotNull(requested, model.maxOutput, limit).minOrNull()?.also {
            require(it > 0) { "模型输出上限无效" }
        }
        return Request(history, outgoing, budget)
    }

    private fun summarize(result: ToolResult): ToolResult {
        val value = result.value
        val count = value.codePointCount(0, value.length)
        if (count <= 128) return result
        val prefix = value.substring(0, value.offsetByCodePoints(0, 128))
        val error = result.errorCode?.let { "/$it" }.orEmpty()
        val summary = "${result.call.definition.name} [${result.status}$error] $prefix…（已折叠，原 $count 字符）"
        if (textCost(summary) >= textCost(value)) return result
        return ToolResult(result.call, summary, result.status, result.errorCode)
    }
}
