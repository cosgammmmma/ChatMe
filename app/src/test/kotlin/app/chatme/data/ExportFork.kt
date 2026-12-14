package app.chatme.data

import app.chatme.ui.ChatState
import org.junit.Assert.assertFalse

internal object ExportFork {
    val question = MessageEntity("q", "chat", null, "user", "给出一个算例", 1, true)
    val first = MessageEntity(
        "a", "chat", "q", "assistant", "乘法回答", 2, true, reasoning = "乘法思路", completionTokens = 5,
        toolTrace = """[{"id":"calcA","name":"calculator","arguments":{"a":"6","op":"*","b":"7"},"result":"42"}]""",
        failureSummary = "mock-key-A",
    )
    val second = MessageEntity(
        "b", "chat", "q", "assistant", "加法回答", 3, false, reasoning = "加法思路", completionTokens = 8,
        toolTrace = """[{"id":"calcB","name":"calculator","arguments":{"a":"13","op":"+","b":"18"},"result":"31"}]""",
        failureSummary = "mock-key-B",
    )
    val state = ChatState(
        sessionKey = "chat", conversationId = "chat", currentLeafId = first.id, conversationTitle = "标题",
        systemPrompt = "prompt", draft = "未发草稿", messages = listOf(question, first, second),
        attachments = listOf(
            AttachmentEntity("f0", "q", "chat", "题目.txt", "text/plain", "/private-marker/q", 1),
            AttachmentEntity("fa", "a", "chat", "乘法.pdf", "application/pdf", "/private-marker/a", 2),
            AttachmentEntity("fb", "b", "chat", "加法.png", "image/png", "/private-marker/b", 3),
            AttachmentEntity("fd", null, "chat", "未发.txt", "text/plain", "/private-marker/draft", 4),
        ),
    )

    fun assertPrivateDataAbsent(raw: String) {
        for (marker in listOf(state.draft, "未发.txt", "private-marker", "mock-key-", "localPath", "failureSummary")) {
            assertFalse("泄漏 $marker", raw.contains(marker))
        }
    }
}
