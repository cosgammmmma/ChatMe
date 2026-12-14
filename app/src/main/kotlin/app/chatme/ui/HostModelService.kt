package app.chatme.ui

import app.chatme.core.ExtensionPoint
import app.chatme.core.ExtensionRegistry
import app.chatme.data.AppDb
import app.chatme.data.AppSettingEntity
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.loadChatParameters
import app.chatme.data.providerCredentials
import app.chatme.net.ChatOptions
import app.chatme.net.ChatTurn
import app.chatme.net.ChatUsage
import app.chatme.net.ModelTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.job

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

    fun plugin(text: String): List<ChatTurn> {
        require(text.isNotBlank() && text.encodeToByteArray().size <= 16 * 1024) { "AI 请求需为 16 KiB 以内的非空文本" }
        return listOf(ChatTurn("user", text))
    }
}

internal data class ModelChoice(val provider: ProviderEntity, val model: ModelEntity)
internal data class ModelResult(val preview: ActionPreview, val usage: String)

internal class HostModelService(
    private val db: AppDb,
    private val adapter: ModelTransport,
    private val keyFor: (String) -> String?,
    private val state: StateFlow<ChatState>,
) {
    fun valid(request: ActionRequest, active: app.chatme.plugins.PluginState) =
        request.source.restoreEpoch == db.admission.ticket() && request.valid(state.value, active.registry)

    suspend fun lastUsage() = db.settings().get("last_plugin_usage")

    suspend fun choices(): List<ModelChoice> {
        val providers = db.providers().all().associateBy { it.id }
        return db.models().all().filterNot { it.hidden || it.removed }.mapNotNull { model ->
            providers[model.providerId]?.let { ModelChoice(it, model) }
        }
    }

    suspend fun invoke(
        preview: ActionPreview, choice: ModelChoice, active: StateFlow<app.chatme.plugins.PluginState>,
    ): ModelResult = coroutineScope {
        val request = preview.request
        val epoch = request.source.restoreEpoch
        check(epoch == db.admission.ticket()) { "数据已恢复，请重新预览" }
        require(request.entry.point == ExtensionPoint.MESSAGE && request.valid(state.value, active.value.registry))
        val turns = ContextBuilder.plugin(preview.content)
        val owner = this
        val invocation = coroutineContext.job
        preview.invocation.getAndSet(invocation)?.cancel()
        fun checkSource() {
            owner.ensureActive()
            if (preview.invocation.get() !== invocation || !request.valid(state.value, active.value.registry)) {
                throw CancellationException("操作已失效")
            }
        }
        val guard = launch(start = CoroutineStart.UNDISPATCHED) {
            combine(state, active) { chat, registry -> request.valid(chat, registry.registry) }.first { !it }
            owner.cancel()
        }
        try {
            val model = choice.model
            val binding = providerCredentials(db, choice.provider.id, keyFor)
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
            val answer = adapter.stream(binding, model, turns, "default",
                ChatOptions(maxTokens = budget, includeUsage = true), { usage = it }, ::count, ::count) { enqueue ->
                binding.admit(db, model, epoch) {
                    checkSource()
                    enqueue()
                }
            }
            check(answer.isNotBlank()) { "模型未返回正文" }
            val summary = "输入 ${usage?.promptTokens ?: "—"} · 输出 ${usage?.completionTokens ?: "—"} Token"
            val record = "${request.entry.id} · ${provider.name} / ${model.remoteId} · $summary"
            binding.admit(db, model, epoch) {
                checkSource()
                db.settings().upsert(AppSettingEntity("last_plugin_usage", record))
                checkSource()
            }
            checkSource()
            ModelResult(ActionPreview(request, answer), record)
        } finally {
            preview.invocation.compareAndSet(invocation, null)
            guard.cancel()
        }
    }
}
