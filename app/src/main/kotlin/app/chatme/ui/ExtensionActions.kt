package app.chatme.ui

import app.chatme.core.ExtensionManifest
import app.chatme.core.ExtensionPoint
import app.chatme.core.ExtensionRegistry
import app.chatme.core.MessageSnapshot
import app.chatme.data.sanitizeExportFileName

// This binding stays in the host. Templates receive no database IDs, paths, prompts or draft.
internal class ActionRequest(
    val registry: ExtensionRegistry,
    val entry: ExtensionManifest,
    val source: ChatState,
    val messageId: String? = null,
) {
    fun valid(current: ChatState, active: ExtensionRegistry): Boolean =
        active === registry && active.entries.any { it == entry } &&
            current.restoreEpoch == source.restoreEpoch &&
            current.sessionInstance === source.sessionInstance &&
            current.conversationId != null && current.conversationId == source.conversationId &&
            current.sessionKey == current.conversationId && current.sessionKey == source.sessionKey &&
            current.currentLeafId == source.currentLeafId && current.messages == source.messages &&
            current.conversationTitle == source.conversationTitle &&
            !current.loading && !current.recovering && !current.importing && !current.sending

    fun render(): ActionPreview {
        require(valid(source, registry)) { "对话或操作已变化" }
        val content = when (entry.point) {
            ExtensionPoint.MESSAGE -> {
                val message = source.messages.firstOrNull {
                    it.id == messageId && it.conversationId == source.conversationId
                } ?: error("所选消息已不在当前分支")
                registry.commands.message(entry.id, MessageSnapshot(message.role, message.text))
            }
            ExtensionPoint.EXPORT -> registry.commands.export(entry.id, source.exportSnapshot().visibleBranch())
        }
        require(content.isNotBlank()) { "操作结果为空" }
        return ActionPreview(this, content)
    }
}

internal class ActionPreview(val request: ActionRequest, val content: String) {
    // Reuse the invocation's coroutine identity. A retry supersedes only this preview.
    internal val invocation = java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.Job?>()

    fun appendTo(current: ChatState, active: ExtensionRegistry): String? {
        if (request.entry.point != ExtensionPoint.MESSAGE || !request.valid(current, active)) return null
        return if (current.draft.isEmpty()) content else current.draft + "\n\n" + content
    }

    fun document(): ExportDocument {
        val ext = requireNotNull(request.entry.extension)
        val mime = when (ext) {
            "md" -> "text/markdown"
            "csv" -> "text/csv"
            else -> "text/plain"
        }
        return ExportDocument(sanitizeExportFileName(request.source.conversationTitle, ext), content, mime)
    }
}
