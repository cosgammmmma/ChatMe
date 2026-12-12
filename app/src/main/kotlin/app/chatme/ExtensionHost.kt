package app.chatme

import app.chatme.core.BuiltInExtensions
import app.chatme.core.ExtensionManifest
import app.chatme.core.ExtensionRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Publish whole revisions so menus and command resolution always use the same registrations. */
class ExtensionHost {
    private val current = MutableStateFlow(build(BuiltInExtensions.entries))
    val active = current.asStateFlow()

    fun replace(entries: List<ExtensionManifest>) {
        current.value = build(entries)
    }

    private fun build(entries: List<ExtensionManifest>) = ExtensionRegistry().apply {
        entries.forEach { register(it, builtIn = it in BuiltInExtensions.entries) }
    }
}
