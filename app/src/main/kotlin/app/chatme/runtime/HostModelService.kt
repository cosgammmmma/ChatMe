package app.chatme.runtime

import app.chatme.data.AppDb
import app.chatme.data.Binding
import app.chatme.data.ModelEntity
import app.chatme.data.ModelTransport
import app.chatme.data.ProviderEntity
import app.chatme.data.loadChatParameters
import app.chatme.domain.ContextBuilder
import app.chatme.net.ChatOptions
import app.chatme.net.ChatTurn
import app.chatme.net.ChatUsage
import app.chatme.skills.SkillEntry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal data class ModelChoice(val provider: ProviderEntity, val model: ModelEntity)

internal class SkillTrial(entry: SkillEntry, question: String, val epoch: Long) {
    val selection = SkillSelection(listOf(entry), false)
    val turns = selection.applyTo(listOf(ChatTurn("user", question.trim().also {
        require(it.isNotEmpty() && it.length <= 4096) { "请输入 1–4096 字的测试问题" }
    })))
}

internal class HostModelService(
    private val db: AppDb,
    private val adapter: ModelTransport,
    @Suppress("unused") private val state: StateFlow<ChatState>,
    private val skillAccess: SkillAccess? = null,
) {
    suspend fun choices(): List<ModelChoice> {
        val providers = db.providers().all().associateBy { it.id }
        return db.models().all().filterNot { it.hidden || it.removed }.mapNotNull { model ->
            providers[model.providerId]?.let { ModelChoice(it, model) }
        }
    }

    private data class Output(val binding: Binding, val text: String, val usage: String)

    private suspend fun runOnce(
        choice: ModelChoice, epoch: Long, turns: List<ChatTurn>, checkSource: () -> Unit,
    ): Output {
        val model = choice.model
        val binding = adapter.bind(choice.provider.id, epoch)
        val provider = binding.provider
        check(provider == choice.provider && !model.hidden) {
            "模型或服务已变化，请重新选择"
        }
        val budget = ContextBuilder.outputBudget(model, turns, minOf(2048, loadChatParameters(db).maxTokens ?: 2048))
        var usage: ChatUsage? = null
        var length = 0
        fun count(piece: String) {
            length += piece.length
            require(length <= 32768) { "模型回复过长" }
        }
        val answer = adapter.stream(
            binding, model, turns, "default",
            ChatOptions(maxTokens = budget, includeUsage = true), { usage = it }, ::count, ::count, checkSource,
        )
        check(answer.isNotBlank()) { "模型未返回正文" }
        val summary = "输入 ${usage?.promptTokens ?: "—"} · 输出 ${usage?.completionTokens ?: "—"} Token"
        return Output(binding, answer, summary)
    }

    /** Standalone, user-confirmed trial. No history, prompt library, selected tools or database writes. */
    suspend fun trial(
        preview: SkillTrial, choice: ModelChoice,
    ): Pair<String, String> = coroutineScope {
        val access = checkNotNull(skillAccess)
        val owner = this
        fun checkSource() {
            owner.ensureActive()
            access.validate(preview.selection)
            check(preview.epoch == db.admission.ticket()) { "数据已恢复，请重新预览" }
        }
        checkSource()
        val guard = launch(start = CoroutineStart.UNDISPATCHED) {
            access.availability.first { !access.valid(preview.selection) }
            owner.cancel()
        }
        try {
            val output = runOnce(choice, preview.epoch, preview.turns, ::checkSource)
            adapter.checkCurrent(output.binding, choice.model)
            checkSource()
            output.text to output.usage
        } finally {
            guard.cancel()
        }
    }
}
