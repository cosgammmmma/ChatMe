package app.chatme.core

import org.junit.Assert.*
import org.junit.Test

class SkillMatcherTest {
    private fun candidate(
        name: String,
        description: String,
        bodyBytes: Int = 128,
        source: CapabilitySource = CapabilitySource.FIRST_PARTY,
        enabled: Boolean = true,
        autoMatch: Boolean = true,
        attachmentTypes: Set<String> = emptySet(),
        keywords: Set<String> = emptySet(),
    ) = SkillCandidate(name, description, bodyBytes, source, enabled, autoMatch, attachmentTypes, keywords)

    @Test fun matchesByKeywordNameDescriptionAndAttachmentRespectingFlags() {
        val travels = candidate("travels-design", "纸飞机航空信笺风格设计", keywords = setOf("众生行迹", "纸飞机"))
        val pdfHelper = candidate("pdf-review", "审阅合同和文档要点", attachmentTypes = setOf("pdf"))
        val disabled = candidate("rhine-design", "科研终端", enabled = false, keywords = setOf("莱茵生命"))
        val manualOnly = candidate("custom-style", "手动风格", source = CapabilitySource.USER, autoMatch = false, keywords = setOf("手动"))
        val all = listOf(travels, pdfHelper, disabled, manualOnly)

        val byKeyword = SkillMatcher.match(all, SkillMatchInput("帮我按众生行迹风格做页面"))
        assertEquals(listOf("travels-design"), byKeyword.map { it.candidate.name })
        assertTrue(byKeyword.single().reasons.contains("keyword"))

        val byAttachment = SkillMatcher.match(all, SkillMatchInput("看下这个文件", attachmentMimes = listOf("application/pdf")))
        assertEquals(listOf("pdf-review"), byAttachment.map { it.candidate.name })
        assertTrue(byAttachment.single().reasons.contains("attachment"))

        assertTrue(SkillMatcher.match(all, SkillMatchInput("莱茵生命 手动")).isEmpty())

        val explicit = SkillMatcher.match(all, SkillMatchInput("你好", explicitNames = listOf("custom-style")))
        assertEquals(listOf("custom-style"), explicit.map { it.candidate.name })
        assertTrue(explicit.single().explicit)
    }

    @Test fun enforcesCountAndByteBudgetsDeterministically() {
        val list = List(5) { idx ->
            candidate("skill-$idx", "设计", bodyBytes = 60, keywords = setOf("设计"))
        }
        val matched = SkillMatcher.match(list, SkillMatchInput("设计"), maxCount = 3, maxBodyBytes = 150)
        assertEquals(listOf("skill-0", "skill-1"), matched.map { it.candidate.name })
    }

    @Test fun attachmentStrongMatchAndBoundedLightweightCatalogSplitCandidates() {
        val img = candidate("screenshot-notice", "提取截图通知待办\n多行描述", attachmentTypes = setOf("image"), keywords = setOf("通知"))
        val writing = candidate("daily-writing", "日常写作与润色", keywords = setOf("请假条"))
        val disabled = candidate("off-skill", "停用技能", enabled = false)
        val userCustom = candidate("my-style", "自定义口吻", source = CapabilitySource.USER, autoMatch = false)
        val all = listOf(img, writing, disabled, userCustom)

        // Strong attachment match ignores keyword-only skills and disabled skills
        val strong = SkillMatcher.matchAttachmentStrong(all, listOf("image/png"))
        assertEquals(listOf("screenshot-notice"), strong.map { it.candidate.name })
        assertTrue(SkillMatcher.matchAttachmentStrong(all, emptyList()).isEmpty())

        // Catalog excludes direct-injected skills and disabled skills, flattens description to one line
        val catalog = SkillMatcher.buildCatalog(all, excludeNames = setOf("screenshot-notice"))
        assertEquals(listOf("daily-writing", "my-style"), catalog.entries.map { it.name })
        assertFalse(catalog.truncated)

        // Catalog enforces count and byte budgets
        val bounded = SkillMatcher.buildCatalog(
            listOf(img, writing, userCustom),
            maxCount = 2,
            maxBytes = 1024,
        )
        assertEquals(2, bounded.entries.size)
        assertTrue(bounded.truncated)
        assertFalse(bounded.entries.any { '\n' in it.description })
    }
}
