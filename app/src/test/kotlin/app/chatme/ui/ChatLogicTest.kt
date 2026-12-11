package app.chatme.ui

import app.chatme.data.ModelTier
import app.chatme.data.resolveTarget
import app.chatme.data.reasoningEfforts
import app.chatme.data.MessageEntity
import app.chatme.data.ModelEntity
import app.chatme.data.AttachmentEntity
import org.junit.Assert.*
import org.junit.Test

class ChatLogicTest {
    @Test fun automaticTitleKeepsTheFirstSentenceOfTheFirstLine() {
        assertEquals("预算是 3.5 万元。", firstSentenceTitle("  预算是 3.5 万元。帮我列清单。"))
        assertEquals("Which option fits?", firstSentenceTitle("Which option fits? Give me a comparison."))
        assertEquals("周末去哪", firstSentenceTitle("\n周末去哪\n预算两百"))
        assertEquals("", firstSentenceTitle("  "))
    }

    private val model = ModelEntity("m", "p", "model", "Model", "UNKNOWN", "unknown",
        null, null, "low,high", false, 1)

    @Test fun advertisedLevelsOverridePresetsAndUnknownModelsOnlyOfferDefault() {
        val known = model.copy(remoteId = "gpt-6-sol", efforts = "")
        val official = "https://api.openai.com/v1"
        assertEquals(listOf("default", "none", "low", "medium", "high", "xhigh", "max"), reasoningEfforts(known, official))
        assertEquals(listOf("default"), reasoningEfforts(known, "https://example.org/v1"))
        assertEquals(listOf("default"), reasoningEfforts(known.copy(efforts = "default"), official))
        assertEquals(listOf("default", "custom"), reasoningEfforts(known.copy(efforts = "custom,default"), official))
    }

    @Test fun missingVisionOverrideBlocksOnlyImageRequestsAndNeverUsesAnotherProvider() {
        val profile = model.copy(id = "profile", isProfile = true, visionModelId = "vision")
        val vision = model.copy(id = "v", remoteId = "vision", vision = "YES")
        val catalog = listOf(model, vision.copy(removed = true), vision.copy(providerId = "other"))
        assertNull(profile.resolveTarget(null, catalog, hasImages = true))
        assertEquals(model, profile.resolveTarget(null, catalog))
        assertEquals(model, profile.copy(visionModelId = null).resolveTarget(null, catalog, hasImages = true))
    }

    @Test fun routesUseStableTierIdsAndNeverBorrowAnotherProvidersModel() {
        val route = ModelTier("t", "改名后的档位", "other")
        val profile = model.copy(isProfile = true, tiers = listOf(route), defaultTierId = route.id)
        val target = model.copy(id = "m2", remoteId = "other")
        assertEquals(target, profile.resolveTarget(null, listOf(target)))
        assertEquals(target, profile.resolveTarget("t", listOf(target)))
        assertNull(profile.resolveTarget("deleted", listOf(target)))
        assertNull(profile.resolveTarget("t", listOf(target.copy(providerId = "elsewhere"))))
        assertNull(profile.resolveTarget("t", listOf(target.copy(removed = true))))
        assertEquals(model, profile.copy(tiers = emptyList()).resolveTarget("t", listOf(model)))
    }

    @Test
    fun historyUsesPreviousMessagesAndAppendsCurrentUserOnlyOnce() {
        val old = listOf(MessageEntity("old", "c", null, "user", "previous", 1, true))
        val turns = ChatViewModel.requestHistory("identity", old, "current", listOf(PendingFile("x.png", "image/png", "/x.png")))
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
            val turns = ChatViewModel.requestHistory("identity", listOf(user, reply.copy(status = status)), "question", emptyList())
            assertEquals(listOf("system", "user"), turns.map { it.role })
            assertEquals(1, turns.count { it.text == "question" })
        }
        assertEquals(4, ChatViewModel.requestHistory("identity", listOf(user, reply.copy(status = "stopped")), "next", emptyList()).size)
    }

    @Test fun historyImagesStayWithTheirMessageAndFailedImagesAreExcluded() {
        val u = MessageEntity("u", "c", null, "user", "image", 1, true)
        val r = MessageEntity("r", "c", "u", "assistant", "reply", 2, true)
        val attachment = AttachmentEntity("a", "u", "c", "x.webp", "image/webp", "/old", 1)
        val turns = ChatViewModel.requestHistory("identity", listOf(u, r), "next", emptyList(), listOf(attachment))
        assertEquals("/old", turns[1].images.single().path)
        assertTrue(turns.last().images.isEmpty())
        val retry = ChatViewModel.requestHistory("identity", listOf(u, r.copy(status = "failed")), "retry", emptyList(), listOf(attachment))
        assertTrue(retry.flatMap { it.images }.isEmpty())
    }
}
