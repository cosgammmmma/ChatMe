package app.chatme.features.localtools

import app.chatme.capability.ArtifactToolBinding
import app.chatme.capability.CapabilityPlugin
import app.chatme.core.LocalCalculator
import app.chatme.core.RiskLevel
import app.chatme.capability.LocalTool
import app.chatme.capability.PreparedTool
import app.chatme.capability.ToolDefinition
import app.chatme.capability.string
import java.time.Clock

internal fun localToolsPlugin(clock: Clock = Clock.systemDefaultZone()): CapabilityPlugin = CapabilityPlugin(
    "localtools",
    listOf(calculator, unitConverter, createDateTimeTool(clock), checklistTool, draftTool, calendarEventTool),
    artifactToolBindings = listOf(
        ArtifactToolBinding(checklistTool.definition.id, "清单", "upsertChecklistFactory", ::upsertChecklistTool),
        ArtifactToolBinding(draftTool.definition.id, "草稿", "upsertDraftFactory", ::upsertDraftTool),
        ArtifactToolBinding(calendarEventTool.definition.id, "日历事件", "upsertCalendarEventFactory", ::upsertCalendarEventTool),
    ),
)

internal val calculator = LocalTool(
    ToolDefinition(
        "calculator",
        "calculator",
        "计算器",
        "计算精确十进制四则运算表达式（支持 + - * /、括号、负号与小数，不用科学计数法）。优先传 expression，也兼容旧参数 a、op、b。",
        """{"type":"object","properties":{"expression":{"type":"string"},"a":{"type":"string"},"op":{"type":"string","enum":["+","-","*","/"]},"b":{"type":"string"}}}""",
        riskLevel = RiskLevel.SAFE_LOCAL,
    ),
) { args ->
    val plan = when (args.map.keys) {
        setOf("expression") -> LocalCalculator.prepare(args.string("expression"))
        setOf("a", "op", "b") -> LocalCalculator.prepareBinary(
            args.string("a"),
            args.string("op"),
            args.string("b"),
        )
        else -> throw IllegalArgumentException("计算器请提供 expression，或同时提供 a、op、b")
    }
    PreparedTool(plan.normalizedExpression) { plan.result }
}
