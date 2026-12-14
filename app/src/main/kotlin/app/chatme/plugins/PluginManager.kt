package app.chatme.plugins

import app.chatme.ExtensionHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class PluginManager(directory: File, private val host: ExtensionHost) {
    private val store = PluginStore(directory)
    private val gate = Mutex()
    private var registry = PluginRegistry()
    val state = host.active
    private var started = false

    suspend fun start(forceSafe: Boolean = false) = withContext(Dispatchers.IO + NonCancellable) {
        gate.withLock {
            if (started && state.value.ready && !forceSafe) return@withLock
            host.commit {
                try {
                    val (initial, warning) = store.load(forceSafe || registry.safe)
                    snapshot(initial, warning).also { registry = initial; started = true }
                } catch (_: IOException) {
                    registry = registry.copy(safe = true)
                    snapshot(registry, "无法读写插件目录，外部插件已暂停。请检查存储空间后重试。", ready = false)
                }
            }
        }
    }

    private fun snapshot(next: PluginRegistry, warning: String = "", ready: Boolean = true) =
        PluginState(java.util.Collections.unmodifiableList(next.records.map { it.plugin }), next.safe, warning, ready)

    private suspend fun change(edit: (PluginRegistry) -> PluginRegistry) = withContext(Dispatchers.IO + NonCancellable) {
        gate.withLock {
            check(started && state.value.ready) { "插件尚未加载完成" }
            val next = edit(registry)
            val candidate = snapshot(next)
            host.commit {
                store.save(next)
                registry = next
                candidate
            }
        }
    }

    suspend fun install(raw: String, expectedId: String? = null) = change { it.install(raw, expectedId) }
    suspend fun setEnabled(id: String, enabled: Boolean) = change { it.change(id, enabled) }
    suspend fun uninstall(id: String) = change { it.change(id, null) }
    suspend fun disableExternal() = change { it.disable(includeBuiltIn = false) }
    suspend fun disableAll() = change { it.disable(includeBuiltIn = true) }
    suspend fun setSafeMode(active: Boolean) = change { it.copy(safe = active) }
}
