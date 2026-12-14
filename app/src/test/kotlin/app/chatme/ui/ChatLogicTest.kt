package app.chatme.ui

import app.chatme.data.DEFAULT_SYSTEM_TEXT
import app.chatme.data.MessageEntity
import app.chatme.data.ModelEntity
import app.chatme.data.AttachmentEntity
import app.chatme.data.PromptEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteModeEntity
import app.chatme.data.SYSTEM_PROMPT_ID
import app.chatme.data.compilePrompts
import org.junit.Assert.*
import org.junit.Test

class ChatLogicTest {
    @Test fun plansFreezeSelectedBranchAndOnlyItsImages() {
        val user = MessageEntity("u", "c", null, "user", "question", 1, true)
        val answer = MessageEntity("a", "c", "u", "assistant", "old", 2, true)
        val path = mutableListOf(user, answer)
        val image = AttachmentEntity("i", "u", "c", "photo", "image/png", "/photo", 1)
        val attachments = listOf(image, image.copy(messageId = "side", localPath = "/side"))
        fun plan(rows: List<MessageEntity>, text: String? = null) = planChat(model.copy(maxOutput = 30), "high",
            "prompt", app.chatme.data.ChatParameters(0.5f, 0.8f, 80, 3), app.chatme.net.builtInTools, true, rows, attachments, "openai", text)
        val send = plan(path, "next")
        val edit = plan(listOf(user.copy(text = "edited")))
        val regenerate = plan(path.dropLast(1))
        path.clear()
        assertEquals(listOf("prompt", "question", "old", "next"), send.turns.map { it.text })
        assertEquals(listOf("prompt", "edited"), edit.turns.map { it.text })
        assertEquals(listOf("prompt", "question"), regenerate.turns.map { it.text })
        for (plan in listOf(send, edit, regenerate)) {
            assertEquals(listOf("/photo"), plan.turns.flatMap { it.images }.map { it.path })
            assertEquals(30, plan.params.maxTokens)
            assertEquals("high", plan.effort)
            assertEquals("calculator", plan.tools.definitions.single().id)
        }
    }
    @Test fun pluginBudgetReservesInputAndNeverTruncatesIt() {
        val turns = ContextBuilder.plugin("你好")
        assertEquals(14, ContextBuilder.outputBudget(model.copy(contextWindow = 20), turns, 100))
        assertEquals(8, ContextBuilder.outputBudget(model.copy(maxOutput = 8), turns, 100))
        assertNull(ContextBuilder.outputBudget(model, turns, null))
        assertTrue(runCatching { ContextBuilder.outputBudget(model.copy(contextWindow = 6), turns, 4) }.isFailure)
        assertTrue(runCatching { ContextBuilder.plugin("中".repeat(5500)) }.isFailure)
    }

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

    @Test fun emptyStoppedAssistantTurnIsExcludedWhilePartialStoppedIsKept() {
        val u1 = MessageEntity("u1", "c", null, "user", "first", 1, true)
        val r1Empty = MessageEntity("r1", "c", "u1", "assistant", "", 2, true, "stopped")
        val turns = ChatViewModel.requestHistory(model, listOf(u1, r1Empty), "second", emptyList())
        assertEquals(listOf("system", "user"), turns.map { it.role })
        assertEquals("second", turns.last().text)
    }

    @Test fun visionContextIdsExcludeOldMessagesOutsideContextWindow() {
        val u1 = MessageEntity("u1", "c", null, "user", "old image", 1, true)
        val a1 = MessageEntity("a1", "c", "u1", "assistant", "ok", 2, true)
        val u2 = MessageEntity("u2", "c", "a1", "user", "text only", 3, true)
        val a2 = MessageEntity("a2", "c", "u2", "assistant", "sure", 4, true)
        val path = listOf(u1, a1, u2, a2)
        assertEquals(setOf("u2", "a2"), ChatViewModel.includedHistoryIdsForContext(path, 3, reserveForNewUser = true))
        assertEquals(emptySet<String>(), ChatViewModel.includedHistoryIdsForContext(path, 1, reserveForNewUser = true))
        assertEquals(setOf("u2", "a2"), ChatViewModel.includedHistoryIdsForContext(path, 2, reserveForNewUser = false))
    }

    @Test fun applyCatalogSnapshotClearsProviderNameWhenProviderDeleted() {
        val initial = ChatState(providerId = "p1", providerName = "OldProvider", model = model)
        val updated = applyCatalogSnapshot(initial, CatalogSnapshot(emptyList(), emptyList(), emptyList(), emptyList()))
        assertEquals("", updated.providerName)
        assertNull(updated.model)
    }

    @Test fun firstSentenceTitleExtractsFirstSentenceAndTruncates() {
        assertEquals("你好，请问今天天气怎么样？", firstSentenceTitle("你好，请问今天天气怎么样？第二句话不要。"))
        assertEquals("Hello world.", firstSentenceTitle("Hello world. Second sentence."))
        assertEquals("第一行", firstSentenceTitle("  第一行\n第二行"))
        assertEquals("", firstSentenceTitle("   \n  "))
        assertEquals(48, firstSentenceTitle("a".repeat(80)).length)
    }

    @Test fun promptCompilationAndPrecedence() {
        val prompts = listOf(
            PromptEntity(SYSTEM_PROMPT_ID, "系统", DEFAULT_SYSTEM_TEXT, enabled = true),
            PromptEntity(2, "风格", "请简明回答。", enabled = true),
            PromptEntity(3, "停用", "不应出现", enabled = false),
        )
        assertEquals("你是 meme，当前模型是 Model。\n\n请简明回答。", compilePrompts(prompts, "Model"))
        assertEquals("你是 meme，当前模型是 Model。\n\n请简明回答。", resolveSystemPrompt(model, "", "", prompts))
        assertEquals("全局覆盖", resolveSystemPrompt(model, "", "全局覆盖", prompts))
        assertEquals("对话覆盖 Model", resolveSystemPrompt(model, "对话覆盖 {模型显示名称}", "全局覆盖", prompts))

        val allOff = prompts.map { it.copy(enabled = false) }
        assertEquals("", resolveSystemPrompt(model, "", "", allOff))
        val turnsWithoutSystem = ChatViewModel.requestHistory(model, emptyList(), "hi", emptyList(), systemPrompt = "")
        assertEquals(listOf("user"), turnsWithoutSystem.map { it.role })
    }

    @Test fun bubbleColorHexParsingRoundTrip() {
        assertEquals(0x4D6BFE, parseBubbleColor("#4D6BFE"))
        assertEquals(0x4D6BFE, parseBubbleColor("4d6bfe"))
        assertNull(parseBubbleColor("#12345"))
        assertNull(parseBubbleColor("zzzzzz"))
        assertEquals("#4D6BFE", hexColor(0xFF4D6BFE.toInt()))
    }
}
