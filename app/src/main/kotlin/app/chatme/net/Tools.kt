package app.chatme.net

import app.chatme.core.Json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ToolDefinition(
    val id: String, val name: String, val label: String, val description: String, val schema: String,
) {
    init {
        require(id.matches(Regex("[a-zA-Z0-9_.:-]{1,128}")) && name.matches(Regex("[a-zA-Z_][a-zA-Z0-9_]{0,63}")))
        require(label.isNotBlank() && description.isNotBlank())
        val obj = Json.parse(schema, uniqueKeys = true) as Json.Obj
        require(obj.map["type"] == Json.Str("object") && obj.map["properties"] is Json.Obj)
    }
}

/** Preparation is pure. Capture only validated immutable inputs for the approved operation. */
internal class PreparedTool(val preview: String, val execute: suspend () -> String)
internal class LocalTool(val definition: ToolDefinition, val prepare: (Json.Obj) -> PreparedTool) {
    private val invalidated = kotlinx.coroutines.CompletableDeferred<Unit>()
    val revoked get() = invalidated.isCompleted
    fun revoke() { invalidated.complete(Unit) }
    suspend fun awaitRevocation() = invalidated.await()
}

/** A run keeps its exact registrations even while its conversation is off screen. */
class ToolRegistry internal constructor(entries: List<LocalTool>) {
    private val byName = entries.associateBy { it.definition.name }
    internal val definitions = java.util.Collections.unmodifiableList(entries.map { it.definition })
    init {
        require(entries.size == byName.size) { "工具名称重复" }
        require(entries.size == definitions.distinctBy { it.id }.size) { "工具 ID 重复" }
    }

    internal fun select(ids: Set<String>): ToolRegistry {
        val selected = byName.values.filter { it.definition.id in ids }
        require(selected.size == ids.size) { "工具未注册" }
        return ToolRegistry(selected).also { it.checkActive() }
    }

    internal fun checkActive() = check(byName.values.none { it.revoked }) { "工具已失效" }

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
        const val MAX_ROUNDS = 3
        val empty = ToolRegistry(emptyList())
    }
}

internal fun Json.Obj.string(key: String) = (map[key] as? Json.Str)?.value ?: error("工具字段 $key 无效")

class ToolCall internal constructor(
    internal val registry: ToolRegistry, internal val definition: ToolDefinition,
    val id: String, internal val generatedId: Boolean, internal val arguments: String,
    private val prepared: PreparedTool,
) {
    val preview get() = prepared.preview
    private val consumed = java.util.concurrent.atomic.AtomicBoolean()

    internal suspend fun execute(approved: Boolean): ToolResult = withContext(Dispatchers.Default) {
        check(approved && consumed.compareAndSet(false, true)) { "未授权或重复执行" }
        registry.checkActive()
        ensureActive()
        val value = prepared.execute()
        ensureActive()
        registry.checkActive()
        require(value.length <= 8192) { "工具结果过长" }
        value.encodeToByteArray(throwOnInvalidSequence = true)
        ToolResult(this@ToolCall, value)
    }
}

class ToolResult internal constructor(val call: ToolCall, val value: String)
