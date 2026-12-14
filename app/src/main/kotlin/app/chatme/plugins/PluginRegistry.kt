package app.chatme.plugins

import app.chatme.core.BuiltInExtensions
import app.chatme.core.PluginApiV1
import app.chatme.core.PluginManifest

data class InstalledPlugin(val manifest: PluginManifest, val builtIn: Boolean, val enabled: Boolean)

class PluginState internal constructor(
    val plugins: List<InstalledPlugin>,
    val safeMode: Boolean = false,
    val warning: String = "",
    val ready: Boolean = false,
) {
    val registry = app.chatme.core.ExtensionRegistry().apply {
        if (ready) plugins.filter { it.enabled && (!safeMode || it.builtIn) }.forEach {
            register(it.manifest, it.builtIn)
        }
    }.freeze()
}

internal data class Record(val plugin: InstalledPlugin, val raw: String? = null)

/** Immutable candidate. Publish only after the corresponding file has been committed. */
internal data class PluginRegistry(
    val records: List<Record> = BuiltInExtensions.entries.map { Record(InstalledPlugin(it, true, true)) },
    val safe: Boolean = false,
) {
    fun install(raw: String, expectedId: String?): PluginRegistry {
        val next = PluginApiV1.parse(raw)
        require(expectedId == null || expectedId == next.id) { "更新文件与所选插件 ID 不符" }
        val old = records.find { it.plugin.manifest.id == next.id }
        if (old == null) {
            require(expectedId == null) { "原插件已卸载，请重新导入" }
            require(records.count { !it.plugin.builtIn } < MAX_EXTERNAL) { "最多安装 $MAX_EXTERNAL 个外部插件" }
            return copy(records = records + Record(InstalledPlugin(next, false, true), raw))
        }
        require(!old.plugin.builtIn) { "不能更新内置插件" }
        PluginApiV1.requireUpdate(old.plugin.manifest, next)
        return copy(records = records.map { if (it === old) Record(old.plugin.copy(manifest = next), raw) else it })
    }

    fun change(id: String, enabled: Boolean?): PluginRegistry {
        val old = records.singleOrNull { it.plugin.manifest.id == id } ?: error("插件已卸载")
        if (enabled == null) {
            require(!old.plugin.builtIn) { "内置插件只能禁用" }
            return copy(records = records - old)
        }
        return copy(records = records.map { if (it === old) it.copy(plugin = it.plugin.copy(enabled = enabled)) else it })
    }

    fun disable(includeBuiltIn: Boolean) = copy(records = records.map {
        if (includeBuiltIn || !it.plugin.builtIn) it.copy(plugin = it.plugin.copy(enabled = false)) else it
    })

    companion object { const val MAX_EXTERNAL = 32 }
}
