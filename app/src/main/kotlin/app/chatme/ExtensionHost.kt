package app.chatme

import app.chatme.plugins.PluginState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class ExtensionHost {
    private val current = MutableStateFlow(PluginState(emptyList()))
    val active = current.asStateFlow()

    // Close admission before disk IO. Failure restores the exact previous revision.
    internal fun commit(save: () -> PluginState) {
        val previous = current.value
        current.value = PluginState(previous.plugins, previous.safeMode, previous.warning)
        var next = previous
        try {
            next = save()
        } finally {
            current.value = next
        }
    }
}
