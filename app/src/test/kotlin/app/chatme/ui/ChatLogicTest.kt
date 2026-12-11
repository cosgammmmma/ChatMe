package app.chatme.ui

import app.chatme.data.MessageEntity
import app.chatme.data.ModelEntity
import app.chatme.data.AttachmentEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteModeEntity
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
        assertEquals(listOf(app.chatme.net.ChatImage("/x.png", "image/png")), turns.last().images)
    }

    @Test
    fun removedModelsAndUnavailableSavedEffortsRequireUserChoice() {
        assertEquals("", ChatViewModel.selectionIssue(model, "high"))
        assertTrue(ChatViewModel.selectionIssue(model, "max").contains("重新选择档位"))
        assertTrue(ChatViewModel.selectionIssue(model.copy(removed = true), "high").contains("已不再列出"))
        assertTrue(ChatViewModel.selectionIssue(null, "high").isNotEmpty())
    }

    @Test
    fun failedAndInterruptedTurnsNeverPolluteRetryHistory() {
        val user = MessageEntity("u", "c", null, "user", "question", 1, true)
        val reply = MessageEntity("r", "c", "u", "assistant", "partial", 2, true, "failed")
        for (status in listOf("failed", "streaming", "interrupted")) {
            val turns = ChatViewModel.requestHistory(model, listOf(user, reply.copy(status = status)), "question", emptyList())
            assertEquals(listOf("system", "user"), turns.map { it.role })
            assertEquals(1, turns.count { it.text == "question" })
        }
        assertEquals(4, ChatViewModel.requestHistory(model, listOf(user, reply.copy(status = "stopped")), "next", emptyList()).size)
    }

    @Test fun historyImagesStayWithTheirMessageAndFailedImagesAreExcluded() {
        val u = MessageEntity("u", "c", null, "user", "image", 1, true)
        val r = MessageEntity("r", "c", "u", "assistant", "reply", 2, true)
        val attachment = AttachmentEntity("a", "u", "c", "x.webp", "image/webp", "/old", 1)
        val turns = ChatViewModel.requestHistory(model, listOf(u, r), "next", emptyList(), listOf(attachment))
        assertEquals("/old", turns[1].images.single().path)
        assertTrue(turns.last().images.isEmpty())
        val retry = ChatViewModel.requestHistory(model, listOf(u, r.copy(status = "failed")), "retry", emptyList(), listOf(attachment))
        assertTrue(retry.flatMap { it.images }.isEmpty())
    }

    @Test fun systemPromptPriorityConversationOverGlobalOverDefault() {
        assertEquals(
            "本对话设定",
            ChatViewModel.resolveSystemPrompt(model, "  本对话设定 ", "全局设定"),
        )
        assertEquals(
            "全局设定",
            ChatViewModel.resolveSystemPrompt(model, "   ", " 全局设定 "),
        )
        assertEquals(
            "你是 meme，当前模型是 Model。",
            ChatViewModel.resolveSystemPrompt(model, "", " "),
        )
        val turns = ChatViewModel.requestHistory(model, emptyList(), "hi", emptyList(), systemPrompt = "自定义系统词")
        assertEquals("system", turns.first().role)
        assertEquals("自定义系统词", turns.first().text)
    }

    @Test fun resolveSelectionIssueHandlesRouteModeEdgeCases() {
        val provider = ProviderEntity("p", "DeepSeek", "https://api.deepseek.com", "openai", 1, 1)
        val mode = RouteModeEntity("mode1", "实验", 1, 1)
        val rc = RouteCaseEntity("case1", "mode1", 0, "low", "p", "m", "high")
        assertEquals("", ChatViewModel.resolveSelectionIssue("mode1", "case1", mode, rc, provider, model, "high"))
        assertTrue(ChatViewModel.resolveSelectionIssue("mode1", "case1", null, rc, provider, model, "high").contains("自定义模式已删除"))
        assertTrue(ChatViewModel.resolveSelectionIssue("mode1", "case1", mode, null, provider, model, "high").contains("路由情况已不存在"))
        assertTrue(ChatViewModel.resolveSelectionIssue("mode1", "case1", mode, rc, null, model, "high").contains("供应商已删除"))
        assertTrue(ChatViewModel.resolveSelectionIssue("mode1", "case1", mode, rc, provider, model.copy(removed = true), "high").contains("路由情况「low」"))
        assertTrue(ChatViewModel.resolveSelectionIssue("mode1", "case1", mode, rc, provider, model, "max").contains("重新选择档位"))
    }
}
