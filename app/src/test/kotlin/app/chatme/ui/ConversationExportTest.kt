package app.chatme.ui

import app.chatme.data.AttachmentEntity
import app.chatme.data.BranchExport
import app.chatme.data.MessageEntity
import app.chatme.data.exportConversationJson
import app.chatme.data.exportConversationMarkdown
import org.junit.Assert.*
import org.junit.Test

class ConversationExportTest {
    private fun message(id: Int, parent: Int?) =
        MessageEntity("$id", "chat", parent?.toString(), if (parent == null) "user" else "assistant", "正文$id", id.toLong(), true)

    @Test fun matchesLegacyFormatWithoutCrossingBranchOrReadingDraft() {
        val path = listOf(message(1, null), message(2, 1).copy(reasoning = "思考", completionTokens = 5))
        val file = AttachmentEntity("f", "1", "chat", "a.txt", "text/plain", "/private/file", 2)
        val state = ChatState(
            sessionKey = "chat", conversationId = "chat", currentLeafId = "2", conversationTitle = "标题",
            systemPrompt = "prompt", draft = "草稿", messages = path + message(3, 1),
            attachments = listOf(file, file.copy(messageId = "3", name = "other"), file.copy(messageId = null)),
        )
        val snapshot = state.exportSnapshot()
        val expected = BranchExport(path, listOf(file))
        val md = snapshot.format(BuiltInFormat.MARKDOWN)
        assertEquals("标题.md", md.fileName)
        assertEquals("text/markdown", md.mime)
        assertEquals(exportConversationMarkdown("标题", "prompt", expected), md.content)
        val json = snapshot.format(BuiltInFormat.JSON, 123)
        assertEquals("标题.json", json.fileName)
        assertEquals(exportConversationJson("chat", "标题", "prompt", expected, 123), json.content)
        assertFalse(json.content.contains(file.localPath))
        assertThrows(IllegalArgumentException::class.java) { state.copy(sessionKey = "other").exportSnapshot() }
    }

    @Test fun longBranchUsesIterativeTraversal() {
        val chain = (1..10000).map { message(it, if (it > 1) it - 1 else null) }
        val state = ChatState(sessionKey = "chat", conversationId = "chat", messages = chain, currentLeafId = "10000")
        val md = state.exportSnapshot().format(BuiltInFormat.MARKDOWN)
        assertEquals(10000, md.content.lineSequence().count { it.startsWith("正文") })
    }
}
