package app.chatme.domain

import app.chatme.data.ModelEntity
import app.chatme.net.ChatTurn

internal object ContextBuilder {
    // shortcut: UTF-8 text estimate, replace when provider-specific tokenizers are available.
    fun outputBudget(model: ModelEntity, turns: List<ChatTurn>, requested: Int?, extra: Long = 0): Int? {
        val limit = model.contextWindow?.let { window ->
            val remaining = window.toLong() - extra - turns.sumOf { 4L + (it.text.encodeToByteArray().size + 2) / 3 }
            require(remaining > 0) { "预计超出模型上下文，请减少消息或附件内容" }
            remaining.toInt()
        }
        return listOfNotNull(requested, model.maxOutput, limit).minOrNull()?.also {
            require(it > 0) { "模型输出上限无效" }
        }
    }
}
