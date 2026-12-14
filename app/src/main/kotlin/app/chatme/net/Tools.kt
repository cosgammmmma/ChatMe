package app.chatme.net

import app.chatme.core.Json
import java.math.BigDecimal
import java.math.MathContext

internal data class ToolDefinition(val name: String, val schema: String)

internal object ToolRegistry {
    const val MAX_ROUNDS = 3
    val calculator = ToolDefinition("calculator", """{"type":"object","properties":{"a":{"type":"string"},"op":{"type":"string","enum":["+","-","*","/"]},"b":{"type":"string"}},"required":["a","op","b"]}""")
    private val decimal = Regex("-?[0-9]{1,16}(\\.[0-9]{1,12})?")
    private val identifier = Regex("[a-zA-Z0-9_.:-]{1,128}")

    fun parse(id: String, name: String, args: Json.Obj): ToolCall {
        require(name == calculator.name && identifier.matches(id)) { "未知工具或调用 ID 无效" }
        require(args.map.keys == setOf("a", "op", "b")) { "计算器参数不完整或包含未知字段" }
        fun number(key: String): BigDecimal {
            val value = args.string(key)
            require(decimal.matches(value)) { "计算器仅接受整数部分不超过 16 位、小数部分不超过 12 位的十进制字符串" }
            return value.toBigDecimal()
        }
        val op = args.string("op")
        val b = number("b")
        require(op in setOf("+", "-", "*", "/") && !(op == "/" && b.signum() == 0)) { "运算符无效或除数为零" }
        return ToolCall(id, number("a"), op, b)
    }
}

internal fun Json.Obj.string(key: String) = (map[key] as? Json.Str)?.value ?: error("工具字段 $key 无效")

data class ToolCall internal constructor(
    val id: String, val a: BigDecimal, val op: String, val b: BigDecimal, val generatedId: Boolean = false,
) {
    val expression get() = "${a.toPlainString()} $op ${b.toPlainString()}"
    internal val arguments get() = """{"a":"${a.toPlainString()}","op":"$op","b":"${b.toPlainString()}"}"""
}

data class ToolResult internal constructor(val call: ToolCall, val value: String) {
    val label get() = "计算器 · ${call.expression} = $value"
    internal fun json() = """{"id":"${call.id}","name":"calculator","arguments":${call.arguments},"result":"$value"}"""
}

internal object ToolExecutor {
    fun execute(call: ToolCall, approved: Boolean): ToolResult {
        check(approved) { "已拒绝计算" }
        val result = when (call.op) {
            "+" -> call.a + call.b
            "-" -> call.a - call.b
            "*" -> call.a * call.b
            "/" -> call.a.divide(call.b, MathContext.DECIMAL128)
            else -> error("未知计算方式")
        }
        return ToolResult(call, result.stripTrailingZeros().toPlainString())
    }
}

internal fun List<ToolResult>.traceJson() = joinToString(",", "[", "]") { it.json() }

// Backup records are inert: never dispatch restored arguments to the executor.
internal fun readTrace(items: List<Json>): List<ToolResult> {
    require(items.size <= ToolRegistry.MAX_ROUNDS) { "计算记录过多" }
    val ids = mutableSetOf<String>()
    return items.map {
        val row = it as? Json.Obj ?: error("计算记录无效")
        val call = ToolRegistry.parse(row.string("id"), row.string("name"), row.map["arguments"] as? Json.Obj ?: error("缺少参数"))
        val value = row.string("result")
        require(ids.add(call.id) && value.length <= 96 && value.matches(Regex("-?[0-9]+(\\.[0-9]+)?"))) { "计算记录无效" }
        ToolResult(call, value)
    }
}

internal fun String.toolLabels() = readTrace((Json.parse(this) as Json.Arr).items).joinToString("\n") { it.label }
