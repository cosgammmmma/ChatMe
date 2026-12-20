package app.chatme.net

import app.chatme.core.LocalCalculator
import app.chatme.core.RiskLevel

internal val toolDecimal = LocalCalculator.DECIMAL_PATTERN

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

internal val webFetchTool = createWebFetchTool()

internal val builtInTools = ToolRegistry(
    listOf(calculator, unitConverter, dateTimeTool, checklistTool, webFetchTool),
)

internal fun createBuiltInTools(
    webSearchRunner: WebSearchRunner? = null,
): ToolRegistry {
    val list = buildList {
        add(calculator)
        add(unitConverter)
        add(dateTimeTool)
        add(checklistTool)
        add(webFetchTool)
        if (webSearchRunner != null) {
            add(createWebSearchTool(webSearchRunner))
        }
    }
    return ToolRegistry(list)
}
