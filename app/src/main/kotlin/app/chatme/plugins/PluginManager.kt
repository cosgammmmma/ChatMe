package app.chatme.plugins

import app.chatme.ExtensionHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class PluginManager(directory: File, private val host: ExtensionHost) {
    private val store = PluginStore(directory)
    private val gate = Mutex()
    private var registry = PluginRegistry()
    private val mutable = MutableStateFlow(PluginState(registry.records.map { it.plugin }))
    val state = mutable.asStateFlow()

    suspend fun start(forceSafe: Boolean = false) = withContext(Dispatchers.IO + NonCancellable) {
        gate.withLock {
            if (mutable.value.ready && !forceSafe) return@withLock
            try {
                val (initial, warning) = store.load(forceSafe || registry.safe)
                publish(initial, warning)
            } catch (_: IOException) {
                publish(registry.copy(safe = true), "无法读写插件目录，外部插件已暂停。请检查存储空间后重试。", ready = false)
            }
        }
    }

    private fun publish(next: PluginRegistry, warning: String = "", ready: Boolean = true) {
        host.replace(next.active)
        registry = next
        mutable.value = PluginState(next.records.map { it.plugin }, next.safe, warning, ready)
    }

    private suspend fun change(edit: (PluginRegistry) -> PluginRegistry) = withContext(Dispatchers.IO + NonCancellable) {
        gate.withLock {
            check(mutable.value.ready) { "插件尚未加载完成" }
            val next = edit(registry)
            store.save(next)
            publish(next)
        }
    }

    suspend fun install(raw: String, expectedId: String? = null) = change { it.install(raw, expectedId) }
    suspend fun setEnabled(id: String, enabled: Boolean) = change { it.change(id, enabled) }
    suspend fun uninstall(id: String) = change { it.change(id, null) }
    suspend fun disableExternal() = change { it.disable(includeBuiltIn = false) }
    suspend fun disableAll() = change { it.disable(includeBuiltIn = true) }
    suspend fun setSafeMode(active: Boolean) = change { it.copy(safe = active) }
}
