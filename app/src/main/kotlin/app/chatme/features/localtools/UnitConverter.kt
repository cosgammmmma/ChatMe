package app.chatme.features.localtools

import app.chatme.capability.CapabilityPlugin
import app.chatme.core.Json
import app.chatme.core.LocalUnitConverter
import app.chatme.core.RiskLevel
import app.chatme.net.LocalTool
import app.chatme.net.PreparedTool
import app.chatme.net.ToolDefinition
import app.chatme.net.encoded
import app.chatme.net.string

internal fun localToolsPlugin(): CapabilityPlugin = CapabilityPlugin("localtools", listOf(unitConverter))

private val unitField = LocalUnitConverter.canonicalUnits.joinToString(",", """{"type":"string","enum":[""", "]}") {
    Json.Str(it).encoded()
}

private val unitConverter = LocalTool(
    ToolDefinition(
        "local.units",
        "convert_units",
        "单位换算",
        "在同一类别内换算长度、面积、质量（常衡磅和盎司）、温度（非温差）、体积、时间或速度。value 为十进制字符串，整数最多 16 位，小数最多 12 位，不用指数。",
        """{"type":"object","properties":{"value":{"type":"string"},"from":$unitField,"to":$unitField},"required":["value","from","to"]}""",
        riskLevel = RiskLevel.SAFE_LOCAL,
    ),
) { args ->
    require(args.map.keys == setOf("value", "from", "to")) { "单位换算需要且仅接受 value、from 和 to" }
    val raw = args.string("value")
    val from = args.string("from")
    val to = args.string("to")
    val plan = LocalUnitConverter.prepare(raw, from, to)
    PreparedTool(plan.preview) { plan.result }
}
