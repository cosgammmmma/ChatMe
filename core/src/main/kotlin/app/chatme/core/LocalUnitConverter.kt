package app.chatme.core

import java.math.MathContext

/** Pure JVM exact-decimal unit conversion engine for SAFE_LOCAL convert_units tool. */
object LocalUnitConverter {
    // 基准量 = (读数 - 零点) × 分子 / 分母。市亩、华氏度与速度不预先舍入。
    private class Scale(val base: String, factor: String, divisor: Int = 1, origin: String = "0") {
        val numerator = factor.toBigDecimal()
        val denominator = divisor.toBigDecimal()
        val zero = origin.toBigDecimal()
    }

    private val scales: Map<String, Scale> = linkedMapOf(
        // 长度
        "毫米" to Scale("米", "0.001"),
        "厘米" to Scale("米", "0.01"),
        "米" to Scale("米", "1"),
        "千米" to Scale("米", "1000"),
        "英寸" to Scale("米", "0.0254"),
        "英尺" to Scale("米", "0.3048"),
        "码" to Scale("米", "0.9144"),
        "英里" to Scale("米", "1609.344"),

        // 面积
        "平方毫米" to Scale("平方米", "0.000001"),
        "平方厘米" to Scale("平方米", "0.0001"),
        "平方米" to Scale("平方米", "1"),
        "平方千米" to Scale("平方米", "1000000"),
        "公顷" to Scale("平方米", "10000"),
        "市亩" to Scale("平方米", "2000", 3),
        "平方英尺" to Scale("平方米", "0.09290304"),

        // 质量
        "毫克" to Scale("千克", "0.000001"),
        "克" to Scale("千克", "0.001"),
        "千克" to Scale("千克", "1"),
        "公吨" to Scale("千克", "1000"),
        "市斤" to Scale("千克", "0.5"),
        "磅" to Scale("千克", "0.45359237"),
        "盎司" to Scale("千克", "0.028349523125"),

        // 温度
        "摄氏度" to Scale("开尔文", "1", origin = "-273.15"),
        "华氏度" to Scale("开尔文", "5", 9, "-459.67"),
        "开尔文" to Scale("开尔文", "1"),

        // 体积 / 容积
        "毫升" to Scale("升", "0.001"),
        "升" to Scale("升", "1"),
        "立方米" to Scale("升", "1000"),
        "美制加仑" to Scale("升", "3.785411784"),

        // 时间
        "毫秒" to Scale("秒", "0.001"),
        "秒" to Scale("秒", "1"),
        "分钟" to Scale("秒", "60"),
        "小时" to Scale("秒", "3600"),
        "天" to Scale("秒", "86400"),

        // 速度
        "米/秒" to Scale("米/秒", "1"),
        "千米/时" to Scale("米/秒", "1000", 3600),
        "英里/时" to Scale("米/秒", "1609.344", 3600),
    )

    private val aliases: Map<String, String> = mapOf(
        "mm" to "毫米", "cm" to "厘米", "m" to "米", "km" to "千米", "公里" to "千米",
        "in" to "英寸", "ft" to "英尺", "yd" to "码", "mi" to "英里",
        "mg" to "毫克", "g" to "克", "kg" to "千克", "公斤" to "千克", "吨" to "公吨", "斤" to "市斤", "lb" to "磅", "oz" to "盎司",
        "℃" to "摄氏度", "°C" to "摄氏度", "℉" to "华氏度", "°F" to "华氏度", "K" to "开尔文",
        "ml" to "毫升", "mL" to "毫升", "L" to "升", "l" to "升", "m³" to "立方米",
        "ms" to "毫秒", "s" to "秒", "min" to "分钟", "h" to "小时", "hr" to "小时", "d" to "天",
        "m/s" to "米/秒", "km/h" to "千米/时", "mph" to "英里/时",
    )

    val canonicalUnits: Set<String> get() = scales.keys

    data class ConversionPlan(
        val preview: String,
        val result: String,
    )

    fun normalizeUnit(raw: String): String = aliases[raw] ?: raw

    fun prepare(rawValue: String, rawFrom: String, rawTo: String): ConversionPlan {
        require(LocalCalculator.DECIMAL_PATTERN.matches(rawValue)) {
            "仅接受整数部分不超过 16 位、小数部分不超过 12 位的十进制字符串"
        }
        val value = rawValue.toBigDecimal()
        val from = normalizeUnit(rawFrom)
        val to = normalizeUnit(rawTo)
        val source = requireNotNull(scales[from]) { "不支持的原单位" }
        val target = requireNotNull(scales[to]) { "不支持的目标单位" }
        require(source.base == target.base) { "不能跨类别换算" }
        require(source.base != "开尔文" || value >= source.zero) { "温度不能低于绝对零度" }

        val denominator = source.denominator * target.numerator
        val numerator = (value - source.zero) * source.numerator * target.denominator + target.zero * denominator
        val numeric = numerator.divide(denominator, MathContext.DECIMAL128)
        val formatted = if (numeric.signum() == 0) "0" else numeric.stripTrailingZeros().toPlainString()
        return ConversionPlan(
            preview = "$rawValue $from → $to",
            result = "$formatted $to",
        )
    }
}
