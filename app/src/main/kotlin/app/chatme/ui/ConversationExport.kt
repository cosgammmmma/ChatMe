package app.chatme.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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

// Retain only while the picker is open. Never put chat content into saved instance state.
internal class PendingExport {
    private var document by androidx.compose.runtime.mutableStateOf<ExportDocument?>(null)
    var owner: ActionRequest? = null
        private set
    val busy get() = document != null

    fun begin(value: ExportDocument, request: ActionRequest?) {
        check(!busy) { "已有导出任务" }
        document = value
        owner = request
    }

    fun take(state: ChatState, registry: app.chatme.core.ExtensionRegistry): ExportDocument? {
        val result = document?.takeIf { owner?.valid(state, registry) != false }
        clear()
        return result
    }

    fun clear() {
        document = null
        owner = null
    }
}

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
