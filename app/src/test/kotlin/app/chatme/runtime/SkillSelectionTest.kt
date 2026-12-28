package app.chatme.runtime

import app.chatme.core.SkillFormat
import app.chatme.data.ChatParameters
import app.chatme.data.ModelEntity
import app.chatme.net.ChatTurn
import app.chatme.net.ToolRound
import app.chatme.skills.SkillEntry
import app.chatme.skills.SkillState
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class SkillSelectionTest {
    private fun item(name: String, body: String) = SkillEntry(SkillFormat.create(name, "private description", body), true)
    private val a = item("first", "FIRST-BODY")
    private val b = item("second", "SECOND-BODY")
    private val library = MutableStateFlow(SkillState(true, true, listOf(a, b)))
    private val access = SkillAccess(library)
    private val model = ModelEntity("m", "p", "model", "model", "UNKNOWN", "unknown",
        null, null, "low,high", false, 1)
    private val use = SkillSelection(listOf(b, a), false)

    @Test fun activeSkillAppearsOncePerRequestAcrossSuccessiveRounds() {
        val slot = DynamicSkillSlot(access, directSkills = null)
        val base = ChatPlan(model, "default", listOf(ChatTurn("system", "host"), ChatTurn("user", "hi")),
            ChatParameters(), app.chatme.capability.ToolRegistry.empty, dynamicSkillSlot = slot)
        val target = base.prepareInitial("openai").prepareInitial("openai")
        assertTrue(slot.activate("first").ok)

        fun assertSingleSlot(turns: List<ChatTurn>) {
            assertEquals(listOf("system", "system", "user"), turns.map { it.role })
            assertTrue(turns[1].text.contains("FIRST-BODY"))
            assertEquals(1, turns.sumOf { Regex("FIRST-BODY").findAll(it.text).count() })
        }

        // The loop reuses the same target, never a previous request's expanded turns.
        repeat(3) { index ->
            val rounds = List(index + 1) { ToolRound(emptyList(), "step", listOf("more")) }
            assertSingleSlot(target.prepareRound("openai", rounds).turns)
            assertSingleSlot(target.prepareInitial("openai").turns)
        }
    }

    @Test fun promptsRemainIndependentAndExpandedTextCountsTowardBudget() {
        fun plan(limit: Int, selected: SkillSelection?) = planChat(
            model.copy(contextWindow = limit), "default", "system",
            ChatParameters(null, null, null, null), app.chatme.testCapabilities().tools.select(emptySet()), true,
            emptyList(), emptyList(), "openai", "hello", listOf(PendingFile("x.png", "image/png", "/x.png")),
            selected, access,
        )
        val plain = plan(512, null)
        val extra = plan(512, use)
        assertEquals(plain.turns.first(), extra.turns.first())
        assertEquals(plain.turns.last(), extra.turns.last())
        assertEquals("hello", extra.turns.last().text)
        val slot = extra.turns[1]
        assertEquals("system", slot.role)
        assertTrue(slot.text.contains("FIRST-BODY") && slot.text.indexOf("SECOND-BODY") < slot.text.indexOf("FIRST-BODY"))
        assertFalse(slot.text.contains("private description"))
        assertTrue(extra.params.maxTokens!! < plain.params.maxTokens!!)
        assertTrue(extra.tools.definitions.isEmpty())
        assertTrue(runCatching { plan(18, use) }.isFailure)
        assertEquals("hello", plan(18, null).turns.last().text)
    }

    @Test fun autoMatchedBuiltInSkillMountsIntoSystemSlotWithoutTouchingUserText() {
        val builtIn = SkillEntry(
            skill = SkillFormat.create("travels-design", "纸飞机、星轨、航空信笺风格界面", "TRAVELS-RULE"),
            enabled = true,
            source = app.chatme.core.CapabilitySource.FIRST_PARTY,
            autoMatch = true,
            keywords = setOf("众生行迹", "纸飞机"),
        )
        val autoLib = MutableStateFlow(SkillState(ready = true, active = true, builtInEntries = listOf(builtIn)))
        val autoAccess = SkillAccess(autoLib)
        val matched = planChat(
            model.copy(contextWindow = 1024), "default", "host-system",
            ChatParameters(null, null, null, null), app.chatme.testCapabilities().tools.select(emptySet()), true,
            emptyList(), emptyList(), "openai", "帮我按众生行迹风格设计一个页面", emptyList(),
            skills = null, skillAccess = autoAccess,
        )
        assertEquals(ChatTurn("system", "host-system"), matched.turns[0])
        assertEquals("system", matched.turns[1].role)
        assertTrue(matched.turns[1].text.contains("TRAVELS-RULE"))
        assertEquals("帮我按众生行迹风格设计一个页面", matched.turns.last().text)

        val unrelated = planChat(
            model.copy(contextWindow = 1024), "default", "host-system",
            ChatParameters(null, null, null, null), app.chatme.testCapabilities().tools.select(emptySet()), true,
            emptyList(), emptyList(), "openai", "今天天气怎么样", emptyList(),
            skills = null, skillAccess = autoAccess,
        )
        assertEquals(2, unrelated.turns.size)
        assertEquals("今天天气怎么样", unrelated.turns.last().text)
    }

    @Test fun staleSnapshotsCannotAuthorizeTheNextRound() {
        access.validate(use)
        library.value = SkillState(true, true, listOf(a, b, item("third", "new")))
        assertTrue(access.valid(use))
        library.value = library.value.copy(entries = listOf(a, b.copy(enabled = false)))
        library.value = library.value.copy(entries = listOf(a, b.copy()))
        assertFalse(access.valid(use))
    }

    @Test fun limitsAreInUtf8AndOneShotDoesNotClearAnotherWindow() {
        val large = item("big", "雪".repeat(12000))
        assertFalse(SkillSelection(listOf(large, item("other", large.skill.body)), true).withinLimit)
        assertFalse(SkillSelection(listOf(a, a), false).withinLimit)
        assertFalse(SkillSelection(List(5) { item("a-it" + it, "x") }, true).withinLimit)
        val source = ChatState(skillSelection = use)
        val other = ChatState(skillSelection = SkillSelection(listOf(b, a), false))
        assertNull(source.afterSkillUse(source))
        assertSame(other.skillSelection, other.afterSkillUse(source))
    }

    @Test fun searchMatchesNameAndDescriptionButNotInstructions() {
        assertTrue(a.matchesSearch("  FIRST  "))
        assertTrue(a.matchesSearch("Private Descr"))
        assertTrue(a.matchesSearch("  "))
        assertFalse(a.matchesSearch("first-body"))
    }

    @Test fun combinedBodyBudgetCountsUtf8BytesAndRoundsOnce() {
        val text = "雪".repeat(5_461) + "a" // Exactly 16 KiB
        val four = List(4) { item("note-$it", text) }
        val full = SkillSelection(four, false)
        assertTrue(full.withinLimit)
        assertEquals(estimateSkillTokens(text.repeat(4)), full.estimatedTokens)
        assertFalse(SkillSelection(four.dropLast(1) + item("more", text + "x"), false).withinLimit)
    }

    @Test fun bundledPresetsAreStandaloneSkillFiles() {
        val assetsRoot = File(System.getProperty("chatme.root")!!, "app/src/main/assets")
        val loaded = app.chatme.skills.loadBuiltInSkills(app.chatme.testCapabilities().specs) { path -> File(assetsRoot, path).readBytes() }
        assertEquals(
            setOf("screenshot-notice", "document-summary", "web-summary", "daily-writing", "daily-translate", "daily-summary"),
            loaded.map { it.skill.name }.toSet(),
        )
        for (entry in loaded) {
            assertTrue(entry.enabled)
            assertTrue(entry.autoMatch)
            assertTrue("${entry.skill.name} tokens=${estimateSkillTokens(entry.skill.body)}", estimateSkillTokens(entry.skill.body) in 80..2000)
        }
        // Optional showcase design samples remain valid SKILL.md assets but are NOT default built-ins.
        assertEquals(listOf("travels-design", "rhine-design"), app.chatme.features.skills.optionalSampleSkillIds)
        for (sampleId in app.chatme.features.skills.optionalSampleSkillIds) {
            assertTrue(loaded.none { it.skill.name == sampleId })
            val parsed = SkillFormat.decode(File(assetsRoot, "skills/$sampleId/SKILL.md").readBytes())
            assertEquals(sampleId, parsed.name)
            assertTrue(estimateSkillTokens(parsed.body) in 80..2000)
        }
    }

    @Test fun firstPartyBuiltInSkillsAutoMountForScreenshotNoticePdfDocxWithoutAffectingCustomSkills() {
        val assetsRoot = File(System.getProperty("chatme.root")!!, "app/src/main/assets")
        val builtIns = app.chatme.skills.loadBuiltInSkills(app.chatme.testCapabilities().specs) { path -> File(assetsRoot, path).readBytes() }
        val custom = SkillEntry(SkillFormat.create("my-tone", "自定义口吻", "CUSTOM-TONE-RULE"), enabled = true)
        val lib = MutableStateFlow(SkillState(ready = true, active = true, entries = listOf(custom), builtInEntries = builtIns))
        val builtInAccess = SkillAccess(lib)

        fun planWith(text: String, files: List<PendingFile> = emptyList(), manual: SkillSelection? = null) = planChat(
            model.copy(vision = "YES", contextWindow = 16384), "default", "host-system",
            ChatParameters(null, null, null, null), app.chatme.testCapabilities().tools.select(emptySet()), true,
            emptyList(), emptyList(), "openai", text, files,
            skills = manual, skillAccess = builtInAccess,
        )

        // 1. Screenshot image auto-mounts screenshot-notice in system slot without mutating user turn
        val imgPlan = planWith("帮我看看这张图", listOf(PendingFile("shot.png", "image/png", "/shot.png")))
        assertEquals("system", imgPlan.turns[1].role)
        assertTrue(imgPlan.turns[1].text.contains("【技能 screenshot-notice】"))
        assertFalse(imgPlan.turns[1].text.contains("【技能 document-summary】"))
        assertEquals("帮我看看这张图", imgPlan.turns.last().text)

        // 2. Notification text (no attachment) auto-mounts screenshot-notice via keywords
        val noticePlan = planWith("帮我提取这条群通知的待办和时间：周五前提交材料")
        assertEquals("system", noticePlan.turns[1].role)
        assertTrue(noticePlan.turns[1].text.contains("【技能 screenshot-notice】"))

        // 3. PDF / DOCX auto-mounts document-summary and ignores unrelated keywords inside appended attachment body
        val pdfText = "帮我看看\n\n[附件：report.pdf；PDF 提取文字开始（第 1 页 / 共 1 页）]\n正文提到了众生行迹纸飞机\n[附件正文结束]"
        val pdfPlan = planWith(pdfText, listOf(PendingFile("report.pdf", "application/pdf", "/report.pdf")))
        assertEquals("system", pdfPlan.turns[1].role)
        assertTrue(pdfPlan.turns[1].text.contains("【技能 document-summary】"))
        assertFalse(pdfPlan.turns[1].text.contains("【技能 travels-design】"))
        assertFalse(pdfPlan.turns[1].text.contains("【技能 screenshot-notice】"))

        // 4. Web URL auto-mounts web-summary in system slot without mutating user turn
        val webPrompt = "帮我总结这个网页 " + "https" + "://" + "example.com/article"
        val webPlan = planWith(webPrompt)
        assertEquals("system", webPlan.turns[1].role)
        assertTrue(webPlan.turns[1].text.contains("【技能 web-summary】"))
        assertEquals(webPrompt, webPlan.turns.last().text)

        val docxPlan = planWith(
            "",
            listOf(PendingFile("spec.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "/spec.docx")),
        )
        assertEquals("system", docxPlan.turns[1].role)
        assertTrue(docxPlan.turns[1].text.contains("【技能 document-summary】"))

        // 5. Everyday writing, translation, and summary auto-mount in system slot
        val writingPlan = planWith("帮我写一封礼貌的请假条，明天上午去看牙")
        assertEquals("system", writingPlan.turns[1].role)
        assertTrue(writingPlan.turns[1].text.contains("【技能 daily-writing】"))
        assertEquals("帮我写一封礼貌的请假条，明天上午去看牙", writingPlan.turns.last().text)

        val translatePlan = planWith("请帮我把这句话翻译成英文：今天下午三点开会")
        assertEquals("system", translatePlan.turns[1].role)
        assertTrue(translatePlan.turns[1].text.contains("【技能 daily-translate】"))

        val summaryPlan = planWith("帮我总结一下这段会议纪要的重点")
        assertEquals("system", summaryPlan.turns[1].role)
        assertTrue(summaryPlan.turns[1].text.contains("【技能 daily-summary】"))

        // 6. Optional design samples (travels-design / rhine-design) do NOT auto-mount by default
        val sampleKeywordPlan = planWith("聊聊众生行迹和莱茵生命的设计")
        assertEquals(2, sampleKeywordPlan.turns.size)

        // 7. Unrelated plain chat mounts nothing
        val plainPlan = planWith("今天北京天气怎么样")
        assertEquals(2, plainPlan.turns.size)

        // 8. Manual user custom skill coexists cleanly with auto-mounted built-in skill
        val combinedPlan = planWith(
            "帮我总结这份文档",
            listOf(PendingFile("a.pdf", "application/pdf", "/a.pdf")),
            manual = SkillSelection(listOf(custom), keep = false),
        )
        assertTrue(combinedPlan.turns[1].text.contains("CUSTOM-TONE-RULE"))
        assertTrue(combinedPlan.turns[1].text.contains("【技能 document-summary】"))

        // 9. Disabling a built-in skill suppresses auto-mounting
        lib.value = lib.value.copy(builtInEntries = builtIns.map {
            if (it.skill.name == "screenshot-notice") it.copy(enabled = false) else it
        })
        val disabledImgPlan = planWith("看看", listOf(PendingFile("shot.png", "image/png", "/shot.png")))
        assertEquals(2, disabledImgPlan.turns.size)
    }

    @Test fun manualAndAutoMatchedSkillsValidatePerRoundIdentityAcrossStateChanges() {
        val manual = item("custom-guide", "CUSTOM-GUIDE-BODY")
        val autoBuiltIn = SkillEntry(
            skill = SkillFormat.create("auto-notice", "通知提取", "AUTO-NOTICE-BODY"),
            enabled = true,
            source = app.chatme.core.CapabilitySource.FIRST_PARTY,
            autoMatch = true,
            keywords = setOf("群通知"),
        )
        val state = MutableStateFlow(SkillState(ready = true, active = true, entries = listOf(manual), builtInEntries = listOf(autoBuiltIn)))
        val skillAccess = SkillAccess(state)

        val resolved = skillAccess.resolveForRequest(
            manual = SkillSelection(listOf(manual), keep = false),
            userText = "帮我看这条群通知",
            attachmentMimes = emptyList(),
        )
        assertNotNull(resolved)
        assertEquals(listOf("custom-guide", "auto-notice"), resolved!!.entries.map { it.skill.name })
        assertTrue(skillAccess.valid(resolved))

        // Disabling and re-enabling (creating a new instance with same name) must invalidate next round
        state.value = state.value.copy(builtInEntries = listOf(autoBuiltIn.copy(enabled = false)))
        state.value = state.value.copy(builtInEntries = listOf(autoBuiltIn.copy()))
        assertFalse(skillAccess.valid(resolved))
    }

    @Test fun twoStageCatalogModeDirectInjectsManualAndAttachmentAndCatalogsRemainingEnabledSkills() {
        val manual = item("custom-guide", "CUSTOM-GUIDE-BODY")
        val imgSkill = SkillEntry(
            skill = SkillFormat.create("screenshot-notice", "截图通知待办提取", "IMG-BODY-SECRET"),
            enabled = true,
            source = app.chatme.core.CapabilitySource.FIRST_PARTY,
            autoMatch = true,
            attachmentTypes = setOf("image"),
            keywords = setOf("群通知"),
        )
        val kwSkill = SkillEntry(
            skill = SkillFormat.create("daily-writing", "日常写作润色", "WRITING-BODY-SECRET"),
            enabled = true,
            source = app.chatme.core.CapabilitySource.FIRST_PARTY,
            autoMatch = true,
            keywords = setOf("请假条"),
        )
        val disabledSkill = item("disabled-one", "DISABLED-BODY").copy(enabled = false)
        val state = MutableStateFlow(
            SkillState(ready = true, active = true, entries = listOf(manual, disabledSkill), builtInEntries = listOf(imgSkill, kwSkill)),
        )
        val skillAccess = SkillAccess(state)

        // 1. Plain prompt with enableSkillCatalog=true: no direct body injection, lightweight catalog injected without bodies
        val plainCatalogPlan = planChat(
            model.copy(contextWindow = 4096), "default", "host-system",
            ChatParameters(), app.chatme.testCapabilities().tools.select(emptySet()), true,
            emptyList(), emptyList(), "openai", "帮我写请假条", emptyList(),
            skills = null, skillAccess = skillAccess, enableSkillCatalog = true,
        )
        assertNull(plainCatalogPlan.directSkills)
        assertEquals(listOf("custom-guide", "daily-writing", "screenshot-notice"), plainCatalogPlan.skillCatalog.entries.map { it.name })
        val systemText = plainCatalogPlan.turns.filter { it.role == "system" }.joinToString("\n") { it.text }
        assertTrue(systemText.contains("daily-writing"))
        assertTrue(systemText.contains("screenshot-notice"))
        assertFalse(systemText.contains("WRITING-BODY-SECRET"))
        assertFalse(systemText.contains("IMG-BODY-SECRET"))
        assertFalse(systemText.contains("disabled-one"))

        // 2. Manual + image attachment: both direct-injected, remaining skill stays in catalog
        val mixedPlan = planChat(
            model.copy(vision = "YES", contextWindow = 4096), "default", "host-system",
            ChatParameters(), app.chatme.testCapabilities().tools.select(emptySet()), true,
            emptyList(), emptyList(), "openai", "看看这张图", listOf(PendingFile("a.png", "image/png", "/a.png")),
            skills = SkillSelection(listOf(manual), keep = false), skillAccess = skillAccess, enableSkillCatalog = true,
        )
        assertEquals(listOf("custom-guide", "screenshot-notice"), mixedPlan.directSkills!!.entries.map { it.skill.name })
        assertEquals(listOf("daily-writing"), mixedPlan.skillCatalog.entries.map { it.name })
        val mixedSystem = mixedPlan.turns.filter { it.role == "system" }.joinToString("\n") { it.text }
        assertTrue(mixedSystem.contains("CUSTOM-GUIDE-BODY"))
        assertTrue(mixedSystem.contains("IMG-BODY-SECRET"))
        assertTrue(mixedSystem.contains("daily-writing"))
        assertFalse(mixedSystem.contains("WRITING-BODY-SECRET"))

        // 3. Paused skill center injects no empty catalog
        state.value = state.value.copy(active = false)
        val pausedPlan = planChat(
            model.copy(contextWindow = 4096), "default", "host-system",
            ChatParameters(), app.chatme.testCapabilities().tools.select(emptySet()), true,
            emptyList(), emptyList(), "openai", "你好", emptyList(),
            skills = null, skillAccess = skillAccess, enableSkillCatalog = true,
        )
        assertTrue(pausedPlan.skillCatalog.isEmpty)
        assertEquals(2, pausedPlan.turns.size)
    }

    @Test fun dynamicSkillSlotEnforcesIdempotencyQuotaConflictsAndLiveIdentity() {
        val s1 = item("skill-a", "BODY-ALPHA-" + "x".repeat(600))
        val s2 = item("skill-b", "BODY-BETA")
        val s3 = item("skill-c", "BODY-GAMMA")
        val s4 = item("skill-d", "BODY-DELTA")
        val s5 = item("skill-e", "BODY-EPSILON")
        val large1 = item("skill-large-1", "L".repeat(36 * 1024))
        val large2 = item("skill-large-2", "M".repeat(36 * 1024))
        val disabled = item("skill-off", "BODY-OFF").copy(enabled = false)
        val conflictUser = item("dup-name", "DUP-USER")
        val conflictBuiltIn = item("dup-name", "DUP-BUILTIN")

        val state = MutableStateFlow(
            SkillState(
                ready = true,
                active = true,
                entries = listOf(s1, s2, s3, s4, s5, large1, large2, disabled, conflictUser),
                builtInEntries = listOf(conflictBuiltIn),
            ),
        )
        val access = SkillAccess(state)
        val slot = DynamicSkillSlot(access, directSkills = SkillSelection(listOf(s1), keep = false))

        // Already active in directSkills -> idempotent
        val dupDirect = slot.activate("skill-a")
        assertTrue(dupDirect.ok)
        assertTrue(dupDirect.alreadyActive)
        assertTrue(dupDirect.summary.length <= 512)
        assertFalse(dupDirect.summary.contains("BODY-ALPHA"))

        // Structured failures
        assertEquals("not_found", slot.activate("missing-skill").errorCode)
        assertEquals("disabled", slot.activate("skill-off").errorCode)
        assertEquals("name_conflict", slot.activate("dup-name").errorCode)
        val byteSlot = DynamicSkillSlot(access, directSkills = SkillSelection(listOf(large1), keep = false))
        assertEquals("quota_bytes_exceeded", byteSlot.activate("skill-large-2").errorCode)

        // Activate s2, s3, s4 (total 4 including s1) -> succeed, summary <= 512 and excludes body
        val r2 = slot.activate("skill-b")
        assertTrue(r2.ok)
        assertFalse(r2.alreadyActive)
        assertTrue(r2.summary.length <= 512)
        assertFalse(r2.summary.contains("BODY-BETA"))

        // Repeated dynamic activation -> idempotent
        val r2Again = slot.activate("skill-b")
        assertTrue(r2Again.ok)
        assertTrue(r2Again.alreadyActive)

        assertTrue(slot.activate("skill-c").ok)
        assertTrue(slot.activate("skill-d").ok)
        // 5th skill exceeds shared 4-skill quota
        assertEquals("quota_count_exceeded", slot.activate("skill-e").errorCode)

        // applyDynamicTo injects dynamic bodies into system slot before user turn
        val turns = slot.applyDynamicTo(listOf(ChatTurn("system", "host"), ChatTurn("user", "hi")))
        assertEquals(3, turns.size)
        assertEquals("system", turns[1].role)
        assertTrue(turns[1].text.contains("BODY-BETA"))
        assertTrue(turns[1].text.contains("BODY-GAMMA"))
        assertTrue(turns[1].text.contains("BODY-DELTA"))
        assertEquals("user", turns[2].role)

        // Live validation succeeds while entries are unchanged
        slot.validate()

        // Re-importing s2 (new object instance) invalidates live identity (toggle via empty list so MutableStateFlow emits)
        val s2Reimported = s2.copy()
        state.value = state.value.copy(entries = emptyList())
        state.value = state.value.copy(entries = listOf(s1, s2Reimported, s3, s4, s5, large1, large2, disabled, conflictUser))
        val err = runCatching { slot.validate() }.exceptionOrNull()
        assertTrue(err is IllegalStateException)
    }
}
