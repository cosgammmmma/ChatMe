package app.chatme.features.localtools

import app.chatme.core.LocalChecklistEngine
import app.chatme.core.RiskLevel
import app.chatme.net.LocalTool
import app.chatme.net.PreparedTool
import app.chatme.net.ToolDefinition

internal val checklistTool: LocalTool = LocalTool(
    ToolDefinition(
        id = "local.checklist",
        name = "organize_checklist",
        label = "清单整理",
        description = "纯本地整理待办草稿或清单：自动去重、识别已完成与优先级/时间线索，并输出结构化结果与可复制 Markdown 清单（不写入外部系统）。",
        schema = """{"type":"object","properties":{"title":{"type":"string"},"items":{"type":"array","items":{"type":"string"}},"raw_text":{"type":"string"},"sort_by":{"type":"string","enum":["priority","original"]}}}""",
        riskLevel = RiskLevel.SAFE_LOCAL,
    ),
) { args ->
    val prepared = LocalChecklistEngine.prepare(args)
    PreparedTool(prepared.preview) { prepared.execute() }
}
