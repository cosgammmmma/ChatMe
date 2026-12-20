package app.chatme.skills

import app.chatme.core.CapabilitySource
import app.chatme.core.SkillFormat

internal data class BuiltInSkillSpec(
    val id: String,
    val keywords: Set<String> = emptySet(),
    val attachmentTypes: Set<String> = emptySet(),
)

/** First-party everyday skills enabled and auto-mounted on demand by default. */
internal val builtInSkillSpecs: List<BuiltInSkillSpec> = listOf(
    BuiltInSkillSpec(
        id = "screenshot-notice",
        keywords = setOf("截图", "通知", "待办", "日程", "提醒", "群消息", "聊天记录", "提取信息", "提取关键信息", "整理待办", "todo", "screenshot"),
        attachmentTypes = setOf("image"),
    ),
    BuiltInSkillSpec(
        id = "document-summary",
        keywords = setOf("总结文档", "文档摘要", "提炼要点", "合同要点", "论文总结", "pdf总结", "docx总结", "文档整理"),
        attachmentTypes = setOf("pdf", "docx"),
    ),
    BuiltInSkillSpec(
        id = "web-summary",
        keywords = setOf("https://", "总结网页", "网页总结", "总结链接", "看下这个链接", "帮我读网页", "联网搜索", "查一下最新", "搜一下"),
    ),
    BuiltInSkillSpec(
        id = "daily-writing",
        keywords = setOf("帮我写", "写一封", "写一段", "润色", "改写", "扩写", "缩写", "文案", "邮件草稿", "请假条", "通知文案", "回复话术", "朋友圈文案", "道歉信", "感谢信", "polish", "rewrite"),
    ),
    BuiltInSkillSpec(
        id = "daily-translate",
        keywords = setOf("翻译", "译成", "翻成", "英译中", "中译英", "translate", "translation", "英文怎么说", "中文是什么意思"),
    ),
    BuiltInSkillSpec(
        id = "daily-summary",
        keywords = setOf("总结一下", "帮我总结", "概括一下", "会议纪要", "重点整理", "总结这段", "划重点", "tldr", "tl;dr", "summarize"),
    ),
)

/** Optional showcase/design sample skills kept in assets for manual import, not auto-mounted by default. */
internal val optionalSampleSkillIds: List<String> = listOf(
    "travels-design",
    "rhine-design",
)

internal fun loadBuiltInSkills(readAsset: (String) -> ByteArray): List<SkillEntry> =
    builtInSkillSpecs.map { spec ->
        val bytes = readAsset("skills/${spec.id}/SKILL.md")
        SkillEntry(
            skill = SkillFormat.decode(bytes),
            enabled = true,
            source = CapabilitySource.FIRST_PARTY,
            autoMatch = true,
            attachmentTypes = spec.attachmentTypes,
            keywords = spec.keywords,
        )
    }
