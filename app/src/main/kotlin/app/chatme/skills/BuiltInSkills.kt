package app.chatme.skills

import app.chatme.core.CapabilitySource
import app.chatme.core.SkillFormat

internal data class BuiltInSkillSpec(
    val id: String,
    val keywords: Set<String> = emptySet(),
    val attachmentTypes: Set<String> = emptySet(),
)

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
        id = "travels-design",
        keywords = setOf("众生行迹", "纸飞机", "星轨", "航空信笺", "票根", "travels-design"),
    ),
    BuiltInSkillSpec(
        id = "rhine-design",
        keywords = setOf("莱茵生命", "科研终端", "奶油白", "石墨黑", "rhine-design"),
    ),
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
