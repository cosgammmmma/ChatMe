package app.chatme.ui

import app.chatme.data.MessageEntity
import app.chatme.data.ModelEntity
import org.junit.Assert.*
import org.junit.Test

class ChatLogicTest {
    private val model = ModelEntity("m", "p", "model", "Model", "UNKNOWN", "unknown",
        null, null, "low,high", false, 1)

    @Test
    fun historyUsesPreviousMessagesAndAppendsCurrentUserOnlyOnce() {
        val old = listOf(MessageEntity("old", "c", null, "user", "previous", 1, true))
        val turns = ChatViewModel.requestHistory(model, old, "current", listOf(PendingFile("x.png", "image/png", "/x.png")))
        assertEquals(listOf("system", "user", "user"), turns.map { it.role })
        assertEquals(1, turns.count { it.text == "current" })
        assertEquals(listOf("/x.png"), turns.last().images)
    }

    @Test
    fun removedModelsAndUnavailableSavedEffortsRequireUserChoice() {
        assertEquals("", ChatViewModel.selectionIssue(model, "high"))
        assertTrue(ChatViewModel.selectionIssue(model, "max").contains("重新选择档位"))
        assertTrue(ChatViewModel.selectionIssue(model.copy(removed = true), "high").contains("已不再列出"))
        assertTrue(ChatViewModel.selectionIssue(null, "high").isNotEmpty())
    }
}
