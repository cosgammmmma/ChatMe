package app.chatme.runtime

import app.chatme.data.DEFAULT_SYSTEM_TEXT
import app.chatme.data.MessageEntity
import app.chatme.data.ModelEntity
import app.chatme.data.AttachmentEntity
import app.chatme.data.PromptEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteModeEntity
import app.chatme.data.SYSTEM_PROMPT_ID
import app.chatme.core.DefaultModelResolver
import app.chatme.core.ModelTarget
import app.chatme.data.compilePrompts
import app.chatme.domain.ContextBuilder
import app.chatme.domain.RouteModelResolver
import app.chatme.net.ChatTurn
import app.chatme.ui.chat.formatCollapsedStepLabel
import app.chatme.ui.chat.formatLoopStatusLabel
import app.chatme.ui.chat.formatQueuedSteersLabel
import app.chatme.ui.theme.hexColor
import app.chatme.ui.theme.parseBubbleColor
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
            "prompt", app.chatme.data.ChatParameters(0.5f, 0.8f, 80, 3),
            app.chatme.testCapabilities().tools.select(setOf("calculator")), true, rows, attachments, "openai", text)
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
    @Test fun contextBudgetReservesInputAndNeverTruncatesIt() {
        val turns = listOf(ChatTurn("user", "你好"))
        assertEquals(14, ContextBuilder.outputBudget(model.copy(contextWindow = 20), turns, 100))
        assertEquals(8, ContextBuilder.outputBudget(model.copy(maxOutput = 8), turns, 100))
        assertNull(ContextBuilder.outputBudget(model, turns, null))
        assertTrue(runCatching { ContextBuilder.outputBudget(model.copy(contextWindow = 6), turns, 4) }.isFailure)
    }

    @Test fun modelTargetDefaultsAndRouteResolverSeamWorkCleanly() {
        val direct = ModelTarget(providerId = "p", modelId = "m", effort = "high")
        assertEquals(direct, DefaultModelResolver.resolve(direct).target)
        assertEquals("", DefaultModelResolver.resolve(direct).issue)

        val provider = ProviderEntity("p", "DeepSeek", "https://api.deepseek.com", "openai", 1, 1)
        val mode = RouteModeEntity("mode1", "实验", 1, 1)
        val rc = RouteCaseEntity("case1", "mode1", 0, "快速", "p", "m", "low")
        val resolver = RouteModelResolver("mode1", "case1", listOf(mode), listOf(rc), listOf(provider), listOf(model))
        val resolved = resolver.resolve(ModelTarget(effort = "default"))
        assertEquals(ModelTarget("p", "m", "low"), resolved.target)
        assertEquals("Model · 快速", resolved.label)
        assertEquals("", resolved.issue)
    }

    private val model = ModelEntity("m", "p", "model", "Model", "UNKNOWN", "unknown",
        null, null, "low,high", false, 1)

    @Test
    fun historyUsesPreviousMessagesAndAppendsCurrentUserOnlyOnce() {
        val old = listOf(MessageEntity("old", "c", null, "user", "previous", 1, true))
        val turns = requestHistory(model, old, "current", listOf(PendingFile("x.png", "image/png", "/x.png")))
        assertEquals(listOf("system", "user", "user"), turns.map { it.role })
        assertEquals(1, turns.count { it.text == "current" })
        assertEquals(listOf(app.chatme.net.ChatImage("/x.png", "image/png")), turns.last().images)
    }

    @Test
    fun removedModelsAndUnavailableSavedEffortsRequireUserChoice() {
        assertEquals("", selectionIssue(model, "high"))
        assertTrue(selectionIssue(model, "max").contains("重新选择档位"))
        assertTrue(selectionIssue(model.copy(removed = true), "high").contains("已不再列出"))
        assertTrue(selectionIssue(null, "high").isNotEmpty())
    }

    @Test
    fun failedAndInterruptedTurnsNeverPolluteRetryHistory() {
        val user = MessageEntity("u", "c", null, "user", "question", 1, true)
        val reply = MessageEntity("r", "c", "u", "assistant", "partial", 2, true, "failed")
        for (status in listOf("failed", "streaming", "interrupted")) {
            val turns = requestHistory(model, listOf(user, reply.copy(status = status)), "question", emptyList())
            assertEquals(listOf("system", "user"), turns.map { it.role })
            assertEquals(1, turns.count { it.text == "question" })
        }
        assertEquals(4, requestHistory(model, listOf(user, reply.copy(status = "stopped")), "next", emptyList()).size)
    }

    @Test fun historyImagesStayWithTheirMessageAndFailedImagesAreExcluded() {
        val u = MessageEntity("u", "c", null, "user", "image", 1, true)
        val r = MessageEntity("r", "c", "u", "assistant", "reply", 2, true)
        val attachment = AttachmentEntity("a", "u", "c", "x.webp", "image/webp", "/old", 1)
        val turns = requestHistory(model, listOf(u, r), "next", emptyList(), listOf(attachment))
        assertEquals("/old", turns[1].images.single().path)
        assertTrue(turns.last().images.isEmpty())
        val retry = requestHistory(model, listOf(u, r.copy(status = "failed")), "retry", emptyList(), listOf(attachment))
        assertTrue(retry.flatMap { it.images }.isEmpty())
    }

    @Test fun systemPromptPriorityConversationOverGlobalOverDefault() {
        assertEquals(
            "本对话设定",
            resolveSystemPrompt(model, "  本对话设定 ", "全局设定"),
        )
        assertEquals(
            "全局设定",
            resolveSystemPrompt(model, "   ", " 全局设定 "),
        )
        assertEquals(
            DEFAULT_SYSTEM_TEXT.replace(app.chatme.data.MODEL_NAME_TOKEN, "Model"),
            resolveSystemPrompt(model, "", " "),
        )
        val turns = requestHistory(model, emptyList(), "hi", emptyList(), systemPrompt = "自定义系统词")
        assertEquals("system", turns.first().role)
        assertEquals("自定义系统词", turns.first().text)
    }

    @Test fun resolveSelectionIssueHandlesRouteModeEdgeCases() {
        val provider = ProviderEntity("p", "DeepSeek", "https://api.deepseek.com", "openai", 1, 1)
        val mode = RouteModeEntity("mode1", "实验", 1, 1)
        val rc = RouteCaseEntity("case1", "mode1", 0, "low", "p", "m", "high")
        assertEquals("", resolveSelectionIssue("mode1", "case1", mode, rc, provider, model, "high"))
        assertTrue(resolveSelectionIssue("mode1", "case1", null, rc, provider, model, "high").contains("自定义模式已删除"))
        assertTrue(resolveSelectionIssue("mode1", "case1", mode, null, provider, model, "high").contains("路由情况已不存在"))
        assertTrue(resolveSelectionIssue("mode1", "case1", mode, rc, null, model, "high").contains("供应商已删除"))
        assertTrue(resolveSelectionIssue("mode1", "case1", mode, rc, provider, model.copy(removed = true), "high").contains("路由情况「low」"))
        assertTrue(resolveSelectionIssue("mode1", "case1", mode, rc, provider, model, "max").contains("重新选择档位"))
    }

    @Test fun emptyStoppedAssistantTurnIsExcludedWhilePartialStoppedIsKept() {
        val u1 = MessageEntity("u1", "c", null, "user", "first", 1, true)
        val r1Empty = MessageEntity("r1", "c", "u1", "assistant", "", 2, true, "stopped")
        val turns = requestHistory(model, listOf(u1, r1Empty), "second", emptyList())
        assertEquals(listOf("system", "user"), turns.map { it.role })
        assertEquals("second", turns.last().text)
    }

    @Test fun visionContextIdsExcludeOldMessagesOutsideContextWindow() {
        val u1 = MessageEntity("u1", "c", null, "user", "old image", 1, true)
        val a1 = MessageEntity("a1", "c", "u1", "assistant", "ok", 2, true)
        val u2 = MessageEntity("u2", "c", "a1", "user", "text only", 3, true)
        val a2 = MessageEntity("a2", "c", "u2", "assistant", "sure", 4, true)
        val path = listOf(u1, a1, u2, a2)
        assertEquals(setOf("u2", "a2"), includedHistoryIdsForContext(path, 3, reserveForNewUser = true))
        assertEquals(emptySet<String>(), includedHistoryIdsForContext(path, 1, reserveForNewUser = true))
        assertEquals(setOf("u2", "a2"), includedHistoryIdsForContext(path, 2, reserveForNewUser = false))
    }

    @Test fun applyCatalogSnapshotClearsProviderNameWhenProviderDeleted() {
        val initial = ChatState(providerId = "p1", providerName = "OldProvider", model = model)
        val updated = applyCatalogSnapshot(initial, CatalogSnapshot(emptyList(), emptyList(), emptyList(), emptyList()))
        assertEquals("", updated.providerName)
        assertNull(updated.model)
    }

    @Test fun applyCatalogSnapshotAdoptsNewDefaultOnlyOnEmptyUnselectedChat() {
        val provider = ProviderEntity("p", "DeepSeek", "https://api.deepseek.com", "openai", 1, 1)
        val catalog = CatalogSnapshot(
            providers = listOf(provider),
            models = listOf(model),
            modes = emptyList(),
            cases = emptyList(),
            defaults = app.chatme.data.ChatDefaults(modelId = model.id, effort = "low"),
        )
        val emptyQuick = ChatState(recovering = false)
        assertNull(applyCatalogSnapshot(emptyQuick, catalog, adoptDefaults = false).model)

        val adopted = applyCatalogSnapshot(emptyQuick, catalog, adoptDefaults = true)
        assertEquals(provider.id, adopted.providerId)
        assertEquals(model.id, adopted.model?.id)
        assertEquals("low", adopted.effort)

        val existingChat = ChatState(conversationId = "c1", recovering = false)
        assertNull(applyCatalogSnapshot(existingChat, catalog, adoptDefaults = true).model)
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
        val expected = "${DEFAULT_SYSTEM_TEXT.replace(app.chatme.data.MODEL_NAME_TOKEN, "Model")}\n\n请简明回答。"
        assertEquals(expected, compilePrompts(prompts, "Model"))
        assertEquals(expected, resolveSystemPrompt(model, "", "", prompts))
        assertEquals("全局覆盖", resolveSystemPrompt(model, "", "全局覆盖", prompts))
        assertEquals("对话覆盖 Model", resolveSystemPrompt(model, "对话覆盖 {模型显示名称}", "全局覆盖", prompts))

        val allOff = prompts.map { it.copy(enabled = false) }
        assertEquals("", resolveSystemPrompt(model, "", "", allOff))
        val turnsWithoutSystem = requestHistory(model, emptyList(), "hi", emptyList(), systemPrompt = "")
        assertEquals(listOf("user"), turnsWithoutSystem.map { it.role })
    }

    @Test fun bubbleColorHexParsingRoundTrip() {
        assertEquals(0x4D6BFE, parseBubbleColor("#4D6BFE"))
        assertEquals(0x4D6BFE, parseBubbleColor("4d6bfe"))
        assertNull(parseBubbleColor("#12345"))
        assertNull(parseBubbleColor("zzzzzz"))
        assertEquals("#4D6BFE", hexColor(0xFF4D6BFE.toInt()))
    }

    @Test fun roundBudgetAccountsForPureTextSteeringRoundsEvenWithoutTools() {
        val model = ModelEntity("m", "p", "demo", "Demo", "NO", "manual", 120, 100, "", false, 1)
        val plan = planChat(
            model, "default", "sys", app.chatme.data.ChatParameters(), app.chatme.capability.ToolRegistry.empty,
            confirmed = false, path = emptyList(), attachments = emptyList(), kind = "openai", newText = "hi",
        )
        val initial = plan.roundBudget("openai", emptyList())!!
        val steered = app.chatme.net.ToolRound(emptyList(), "初步回复", listOf("补充要求：请列出三点"))
        val afterSteer = plan.roundBudget("openai", listOf(steered))!!
        assertTrue("expected $afterSteer < $initial", afterSteer < initial)

        val hugeSteer = app.chatme.net.ToolRound(emptyList(), "回复", listOf("长".repeat(300)))
        assertThrows(IllegalArgumentException::class.java) {
            plan.roundBudget("openai", listOf(hugeSteer))
        }
    }

    @Test fun liveLoopStatusAndSteerStepLabelsFormatClearly() {
        assertEquals(
            "规划中 · 第 1 轮",
            formatLoopStatusLabel(app.chatme.data.LoopStatus(app.chatme.data.LoopPhase.PLANNING, roundIndex = 1)),
        )
        assertEquals(
            "执行中 · 第 2 轮 · 已完成 2/12 步",
            formatLoopStatusLabel(app.chatme.data.LoopStatus(app.chatme.data.LoopPhase.EXECUTING, roundIndex = 2, completedSteps = 2, maxSteps = 12)),
        )
        assertEquals(
            "已吸收新要求 · 第 3 轮 · 已完成 3/12 步",
            formatLoopStatusLabel(app.chatme.data.LoopStatus(app.chatme.data.LoopPhase.STEERED, roundIndex = 3, completedSteps = 3, maxSteps = 12)),
        )
        assertEquals(
            "整理交付 · 第 4 轮",
            formatLoopStatusLabel(app.chatme.data.LoopStatus(app.chatme.data.LoopPhase.DELIVERING, roundIndex = 4)),
        )
        assertEquals(null, formatQueuedSteersLabel(0))
        assertEquals("已排队 2 条补充指令（等待当前步完成）", formatQueuedSteersLabel(2))

        val steerOnly = listOf(
            app.chatme.data.ToolRecord(
                source = "steer", tool = "user_steer", id = "steer-1",
                summary = "补充：请给结论", result = "请给结论",
                kind = app.chatme.data.STEP_KIND_STEER,
            ),
        )
        assertEquals("已吸收 1 条补充要求", formatCollapsedStepLabel(steerOnly))

        val mixed = steerOnly + app.chatme.data.ToolRecord(
            source = "local", tool = "units", id = "t1",
            summary = "换算", result = "1000m",
            kind = app.chatme.data.STEP_KIND_TOOL,
        )
        assertEquals("已完成 2 步（工具 1 · 插话 1）", formatCollapsedStepLabel(mixed))
    }
}
