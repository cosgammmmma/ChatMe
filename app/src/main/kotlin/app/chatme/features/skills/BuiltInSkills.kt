package app.chatme.features.skills

import app.chatme.capability.BuiltInSkillSpec
import app.chatme.capability.CapabilityPlugin
import app.chatme.core.RiskLevel
import app.chatme.core.SkillActivator
import app.chatme.capability.LocalTool
import app.chatme.capability.PreparedTool
import app.chatme.capability.ToolDefinition
import app.chatme.capability.string

private val validSkillName = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")

internal val activateSkillDefinition = ToolDefinition(
    id = "local.activate_skill",
    name = "activate_skill",
    label = "加载技能",
    description = "按名称从轻量技能目录中加载某项技能的完整步骤，在下一轮对话中生效。仅在任务需要该技能指导时调用。",
    schema = """{"type":"object","properties":{"name":{"type":"string","description":"技能目录中列出的技能名称"}},"required":["name"],"additionalProperties":false}""",
    riskLevel = RiskLevel.SAFE_LOCAL,
    defaultEnabled = true,
    readOnly = true,
    stepKind = "skill",
)

internal fun activateSkillTool(activator: SkillActivator): LocalTool = LocalTool(activateSkillDefinition) { args ->
    val name = args.string("name").trim()
    require(name.length in 1..64 && validSkillName.matches(name)) { "技能名称无效" }
    PreparedTool(preview = name) {
        val result = activator.activate(name)
        if (!result.ok) {
            val code = result.errorCode?.takeIf { it.isNotBlank() } ?: "skill_unavailable"
            throw IllegalStateException("[$code] ${result.summary}".take(512))
        }
        val prefix = if (result.alreadyActive) "技能 ${result.name} 已处于激活状态" else "已加载技能 ${result.name}"
        val detail = result.summary.trim()
        val message = if (detail.isNotEmpty()) "$prefix：$detail" else prefix
        message.take(512)
    }
}

/** First-party everyday skills enabled and auto-mounted on demand by default. */
internal fun skillsPlugin() = CapabilityPlugin(
    id = "skills",
    tools = emptyList(),
    skills = listOf(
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
    ),
    activateSkillFactory = ::activateSkillTool,
)

/** Optional showcase/design sample skills kept in assets for manual import, not auto-mounted by default. */
internal val optionalSampleSkillIds: List<String> = listOf(
    "travels-design",
    "rhine-design",
)
