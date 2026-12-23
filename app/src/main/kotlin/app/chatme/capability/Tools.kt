package app.chatme.capability

import app.chatme.core.Capability
import app.chatme.core.CapabilityBudget
import app.chatme.core.CapabilityDescriptor
import app.chatme.core.CapabilityKind
import app.chatme.core.CapabilitySource
import app.chatme.core.Json
import app.chatme.core.RiskLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ToolDefinition(
    val id: String,
    val name: String,
    val label: String,
    val description: String,
    val schema: String,
    val riskLevel: RiskLevel = RiskLevel.SAFE_LOCAL,
    val defaultEnabled: Boolean = riskLevel == RiskLevel.SAFE_LOCAL,
    val source: CapabilitySource = CapabilitySource.FIRST_PARTY,
    val readOnly: Boolean = riskLevel != RiskLevel.MUTATING_EXTERNAL,
    val stepKind: String = "tool",
) : Capability {
    override val descriptor: CapabilityDescriptor = CapabilityDescriptor(
        id = id,
        kind = CapabilityKind.TOOL,
        riskLevel = riskLevel,
        defaultEnabled = defaultEnabled,
        source = source,
        label = label,
        description = description,
        readOnly = readOnly,
    )

    init {
        require(name.matches(Regex("[a-zA-Z_][a-zA-Z0-9_]{0,63}")))
        require(label.isNotBlank() && description.isNotBlank())
        val obj = Json.parse(schema, uniqueKeys = true) as Json.Obj
        require(obj.map["type"] == Json.Str("object") && obj.map["properties"] is Json.Obj)
    }
}

/** Preparation is pure. Capture only validated immutable inputs for the approved operation. */
internal class PreparedTool(
    val preview: String,
    val targetUrl: String? = null,
    val execute: suspend () -> String,
)
internal class LocalTool(val definition: ToolDefinition, val bind: (suspend () -> LocalTool?)? = null,
                         val prepare: (Json.Obj) -> PreparedTool) {
    private val invalidated = kotlinx.coroutines.CompletableDeferred<Unit>()
    val revoked get() = invalidated.isCompleted
    fun revoke() { invalidated.complete(Unit) }
    suspend fun awaitRevocation() = invalidated.await()
}

/** A run keeps its exact registrations even while its conversation is off screen. */
class ToolRegistry internal constructor(
    entries: List<LocalTool>,
    val budget: CapabilityBudget = CapabilityBudget(),
    private val catalog: Boolean = false,
    private val requestOwned: Boolean = false,
    internal val hasBoundTools: Boolean = false,
) {
    private val byName = entries.associateBy { it.definition.name }
    internal val definitions = java.util.Collections.unmodifiableList(entries.map { it.definition })
    val defaultEnabledIds: Set<String>
        get() = byName.values
            .filter { it.definition.defaultEnabled && !it.revoked }
            .mapTo(linkedSetOf()) { it.definition.id }
    internal val isRevoked: Boolean
        get() = byName.values.any { it.revoked }

    init {
        require(entries.size == byName.size) { "工具名称重复" }
        require(entries.size == definitions.distinctBy { it.id }.size) { "工具 ID 重复" }
    }

    internal fun select(ids: Set<String>): ToolRegistry {
        val selected = byName.values.filter { it.definition.id in ids }
        require(selected.size == ids.size) { "工具未注册" }
        // Only the host catalog supplies templates. Subsets and injected registries keep run identity.
        check(selected.none { it.revoked }) { "工具已失效" }
        val handles = if (catalog) selected.map { LocalTool(it.definition, it.bind, it.prepare) } else selected
        return ToolRegistry(handles, budget, requestOwned = catalog || requestOwned)
    }

    internal suspend fun bindForRequest(ids: Set<String>): ToolRegistry {
        val selected = select(ids)
        if (selected.byName.values.none { it.bind != null }) return selected
        val bound = selected.byName.values.mapNotNull { tool ->
            val bind = tool.bind ?: return@mapNotNull tool
            bind()?.also { check(it.definition == tool.definition) }
        }
        return ToolRegistry(bound, budget, requestOwned = selected.requestOwned,
            hasBoundTools = bound.any { selected.byName.getValue(it.definition.name).bind != null })
    }

    internal fun withExtraTool(tool: LocalTool): ToolRegistry {
        check(!catalog) { "不能直接修改共享工具目录" }
        checkActive()
        require(tool.definition.name !in byName && definitions.none { it.id == tool.definition.id }) { "附加工具冲突：${tool.definition.name}" }
        return ToolRegistry(byName.values.toList() + tool, budget, requestOwned = requestOwned, hasBoundTools = hasBoundTools)
    }

    internal fun replaceTool(oldId: String, replacement: LocalTool): ToolRegistry {
        check(!catalog) { "不能直接修改共享工具目录" }
        checkActive()
        val remaining = byName.values.filter { it.definition.id != oldId }
        val replaced = remaining.size < byName.size
        require(remaining.none { it.definition.name == replacement.definition.name || it.definition.id == replacement.definition.id }) {
            "替换工具冲突：${replacement.definition.name}"
        }
        val entries = if (replaced) {
            byName.values.map { if (it.definition.id == oldId) replacement else it }
        } else {
            remaining + replacement
        }
        return ToolRegistry(entries, budget, requestOwned = requestOwned, hasBoundTools = hasBoundTools)
    }

    internal fun releaseAfter(run: kotlinx.coroutines.Job) {
        if (requestOwned) run.invokeOnCompletion { revoke() }
    }

    internal fun revoke() {
        check(!catalog) { "不能撤销共享目录" }
        byName.values.forEach { it.revoke() }
    }

    internal fun checkActive() = check(!isRevoked) { "工具已失效" }

    internal fun available(id: String) = byName.values.any { it.definition.id == id && !it.revoked }

    internal suspend fun watchRevocations(run: kotlinx.coroutines.Job) = kotlinx.coroutines.coroutineScope {
        byName.values.forEach { entry ->
            launch {
                entry.awaitRevocation()
                run.cancel()
            }
        }
    }

    internal fun parse(id: String, name: String, args: Json.Obj, generated: Boolean = false): ToolCall {
        checkActive()
        val entry = requireNotNull(byName[name]) { "模型请求了未声明的工具" }
        require(id.matches(Regex("[a-zA-Z0-9_.:-]{1,128}"))) { "调用 ID 无效" }
        val encoded = args.encoded()
        require(encoded.length <= 1024) { "工具请求过长" }
        val prepared = entry.prepare(args)
        require(prepared.preview.isNotBlank() && entry.definition.label.length + prepared.preview.length + 3 <= 512)
        prepared.preview.encodeToByteArray(throwOnInvalidSequence = true)
        return ToolCall(this, entry.definition, id, generated, encoded, prepared)
    }

    companion object {
        const val DEFAULT_SOFT_STEPS = CapabilityBudget.DEFAULT_SOFT_STEPS
        const val DEFAULT_MAX_STEPS = CapabilityBudget.DEFAULT_MAX_STEPS
        const val DEFAULT_MAX_CALLS_PER_ROUND = CapabilityBudget.DEFAULT_MAX_CALLS_PER_ROUND
        val empty = ToolRegistry(emptyList())
    }
}

private fun String.jsonQuoted(): String {
    encodeToByteArray(throwOnInvalidSequence = true)
    return buildString(length + 2) {
        append('"')
        for (ch in this@jsonQuoted) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                in '\u0000'..'\u001F' -> append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                else -> append(ch)
            }
        }
        append('"')
    }
}

internal fun Json.encoded(): String = when (this) {
    is Json.Str -> value.jsonQuoted()
    is Json.Num -> value.also { require(it.isFinite()) }.toString()
    is Json.Bool -> value.toString()
    Json.Null -> "null"
    is Json.Arr -> items.joinToString(",", "[", "]") { it.encoded() }
    is Json.Obj -> map.entries.joinToString(",", "{", "}") { (fieldName, item) -> fieldName.jsonQuoted() + ":" + item.encoded() }
}

internal fun Json.Obj.string(fieldName: String) = (map[fieldName] as? Json.Str)?.value ?: error("工具字段 $fieldName 无效")

class ToolCall internal constructor(
    internal val registry: ToolRegistry, internal val definition: ToolDefinition,
    val id: String, internal val generatedId: Boolean, internal val arguments: String,
    private val prepared: PreparedTool,
) {
    val preview get() = prepared.preview
    internal val targetUrl get() = prepared.targetUrl
    private val consumed = java.util.concurrent.atomic.AtomicBoolean()

    internal suspend fun execute(approved: Boolean): ToolResult = withContext(Dispatchers.Default) {
        check(approved && consumed.compareAndSet(false, true)) { "未授权或重复执行" }
        registry.checkActive()
        ensureActive()
        val value = prepared.execute()
        ensureActive()
        registry.checkActive()
        require(value.length <= MAX_RESULT_CHARS) { "工具结果过长" }
        value.encodeToByteArray(throwOnInvalidSequence = true)
        ToolResult(this@ToolCall, value)
    }

    /** Executes an approved call and converts non-cancellation, non-revocation errors to structured JSON. */
    internal suspend fun executeOrError(approved: Boolean): ToolResult = try {
        execute(approved)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        registry.checkActive()
        val code = if (e is IllegalArgumentException && e.message?.contains("过长") == true) {
            "result_too_long"
        } else {
            "execution_failed"
        }
        ToolResult.failure(this, ToolResult.STATUS_ERROR, code, e.message ?: "工具执行失败")
    }

    private companion object {
        const val MAX_RESULT_CHARS = 8192
    }
}

class ToolResult internal constructor(
    val call: ToolCall,
    val value: String,
    val status: String = STATUS_OK,
    val errorCode: String? = null,
) {
    val isError: Boolean get() = status != STATUS_OK

    companion object {
        const val STATUS_OK = "ok"
        const val STATUS_DENIED = "denied"
        const val STATUS_ERROR = "error"
        const val STATUS_BUDGET_REACHED = "budget_reached"

        internal fun failure(call: ToolCall, status: String, code: String, reason: String): ToolResult {
            val safeReason = reason.take(512).ifBlank { "工具执行未完成" }
            val payload = Json.Obj(
                linkedMapOf(
                    "ok" to Json.Bool(false),
                    "error" to Json.Obj(
                        linkedMapOf(
                            "code" to Json.Str(code),
                            "tool" to Json.Str(call.definition.name),
                            "message" to Json.Str(safeReason),
                        ),
                    ),
                ),
            ).encoded()
            return ToolResult(call, payload, status, code)
        }
    }
}
