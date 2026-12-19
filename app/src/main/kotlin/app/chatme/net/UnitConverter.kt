package app.chatme.net

import app.chatme.core.Json
import app.chatme.core.RiskLevel
import java.math.MathContext

// 基准量 = (读数 - 零点) × 分子 / 分母。市亩与华氏度不预先舍入。
private class Scale(val base: String, factor: String, divisor: Int = 1, origin: String = "0") {
    val numerator = factor.toBigDecimal()
    val denominator = divisor.toBigDecimal()
    val zero = origin.toBigDecimal()
}

private val scales = mapOf(
    "毫米" to Scale("米", "0.001"), "厘米" to Scale("米", "0.01"),
    "米" to Scale("米", "1"), "千米" to Scale("米", "1000"),
    "英寸" to Scale("米", "0.0254"), "英尺" to Scale("米", "0.3048"),
    "码" to Scale("米", "0.9144"), "英里" to Scale("米", "1609.344"),

    "平方毫米" to Scale("平方米", "0.000001"), "平方厘米" to Scale("平方米", "0.0001"),
    "平方米" to Scale("平方米", "1"), "平方千米" to Scale("平方米", "1000000"),
    "公顷" to Scale("平方米", "10000"), "市亩" to Scale("平方米", "2000", 3),
    "平方英尺" to Scale("平方米", "0.09290304"),

    "毫克" to Scale("千克", "0.000001"), "克" to Scale("千克", "0.001"),
    "千克" to Scale("千克", "1"), "公吨" to Scale("千克", "1000"),
    "市斤" to Scale("千克", "0.5"), "磅" to Scale("千克", "0.45359237"),
    "盎司" to Scale("千克", "0.028349523125"),

    "摄氏度" to Scale("开尔文", "1", origin = "-273.15"),
    "华氏度" to Scale("开尔文", "5", 9, "-459.67"), "开尔文" to Scale("开尔文", "1"),
)

private val unitField = scales.keys.joinToString(",", """{"type":"string","enum":[""", "]}") { Json.Str(it).encoded() }

internal val unitConverter = LocalTool(ToolDefinition(
    "local.units", "convert_units", "单位换算",
    "在同一类别内换算长度、面积、质量（常衡磅和盎司）或温度（非温差）。value 为十进制字符串，整数最多 16 位，小数最多 12 位，不用指数。",
    """{"type":"object","properties":{"value":{"type":"string"},"from":$unitField,"to":$unitField},"required":["value","from","to"]}""",
    riskLevel = RiskLevel.SAFE_LOCAL,
)) { args ->
    require(args.map.keys == setOf("value", "from", "to")) { "单位换算需要且仅接受 value、from 和 to" }
    val raw = args.string("value")
    require(toolDecimal.matches(raw)) { "仅接受整数部分不超过 16 位、小数部分不超过 12 位的十进制字符串" }
    val value = raw.toBigDecimal()
    val from = args.string("from")
    val to = args.string("to")
    val source = requireNotNull(scales[from]) { "不支持的原单位" }
    val target = requireNotNull(scales[to]) { "不支持的目标单位" }
    require(source.base == target.base) { "不能跨类别换算" }
    require(source.base != "开尔文" || value >= source.zero) { "温度不能低于绝对零度" }
    PreparedTool("$raw $from → $to") {
        val denominator = source.denominator * target.numerator
        val numerator = (value - source.zero) * source.numerator * target.denominator + target.zero * denominator
        val result = numerator.divide(denominator, MathContext.DECIMAL128).stripTrailingZeros().toPlainString()
        "$result $to"
    }
}
