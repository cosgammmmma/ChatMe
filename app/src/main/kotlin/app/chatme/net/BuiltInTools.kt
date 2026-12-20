package app.chatme.net

import app.chatme.core.RiskLevel
import java.math.MathContext

internal val toolDecimal = Regex("-?[0-9]{1,16}(\\.[0-9]{1,12})?")

internal val calculator = LocalTool(ToolDefinition(
    "calculator", "calculator", "计算器", "Calculate a op b. Use decimal strings without exponents.",
    """{"type":"object","properties":{"a":{"type":"string"},"op":{"type":"string","enum":["+","-","*","/"]},"b":{"type":"string"}},"required":["a","op","b"]}""",
    riskLevel = RiskLevel.SAFE_LOCAL,
)) { args ->
    require(args.map.keys == setOf("a", "op", "b")) { "计算器参数不完整或包含未知字段" }
    fun number(key: String) = args.string(key).also {
        require(toolDecimal.matches(it)) { "计算器仅接受整数部分不超过 16 位、小数部分不超过 12 位的十进制字符串" }
    }.toBigDecimal()
    val a = number("a")
    val op = args.string("op")
    val b = number("b")
    require(op in setOf("+", "-", "*", "/") && !(op == "/" && b.signum() == 0)) { "运算符无效或除数为零" }
    PreparedTool("${a.toPlainString()} $op ${b.toPlainString()}") {
        when (op) {
            "+" -> a + b
            "-" -> a - b
            "*" -> a * b
            "/" -> a.divide(b, MathContext.DECIMAL128)
            else -> error("未知计算方式")
        }.stripTrailingZeros().toPlainString()
    }
}

internal val webFetchTool = createWebFetchTool()

internal val builtInTools = ToolRegistry(listOf(calculator, unitConverter, webFetchTool))

internal fun createBuiltInTools(
    webSearchRunner: WebSearchRunner? = null,
): ToolRegistry {
    val list = buildList {
        add(calculator)
        add(unitConverter)
        add(webFetchTool)
        if (webSearchRunner != null) {
            add(createWebSearchTool(webSearchRunner))
        }
    }
    return ToolRegistry(list)
}
