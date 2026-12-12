package app.chatme.ui

import app.chatme.data.BranchExport
import app.chatme.data.branchForExport
import app.chatme.data.exportConversationJson
import app.chatme.data.exportConversationMarkdown
import app.chatme.data.sanitizeExportFileName

internal enum class BuiltInFormat(val id: String, val label: String, val ext: String, val mime: String) {
    MARKDOWN("markdown", "Markdown (.md)", "md", "text/markdown"),
    JSON("json", "JSON (.json)", "json", "application/json"),
}

internal data class ExportDocument(val fileName: String, val content: String, val mime: String)

// Capture one visible state before opening the system picker. Never re-read the current chat on return.
internal class ExportSnapshot(
    val conversationId: String,
    val title: String,
    private val prompt: String,
    private val branch: BranchExport,
) {
    fun visibleBranch() = app.chatme.core.ConversationSnapshot(
        title, branch.messages.map { app.chatme.core.MessageSnapshot(it.role, it.text) },
    )

    fun format(format: BuiltInFormat, exportedAt: Long = System.currentTimeMillis()): ExportDocument {
        val content = when (format) {
            BuiltInFormat.MARKDOWN -> exportConversationMarkdown(title, prompt, branch)
            BuiltInFormat.JSON -> exportConversationJson(conversationId, title, prompt, branch, exportedAt)
        }
        return ExportDocument(sanitizeExportFileName(title, format.ext), content, format.mime)
    }
}

internal fun ChatState.exportSnapshot(): ExportSnapshot {
    val id = requireNotNull(conversationId) { "当前对话尚未发送消息" }
    require(!loading && id == sessionKey && messages.isNotEmpty()) { "对话尚未就绪" }
    val branch = branchForExport(
        messages.filter { it.conversationId == id },
        attachments.filter { it.conversationId == id },
        currentLeafId,
    )
    require(branch.messages.isNotEmpty()) { "分支中没有消息" }
    return ExportSnapshot(id, conversationTitle.ifBlank { "ChatMe 对话" }, systemPrompt, branch)
}
