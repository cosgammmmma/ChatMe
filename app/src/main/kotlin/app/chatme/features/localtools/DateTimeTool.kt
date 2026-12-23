package app.chatme.features.localtools

import app.chatme.core.LocalDateTimeEngine
import app.chatme.core.RiskLevel
import app.chatme.capability.LocalTool
import app.chatme.capability.PreparedTool
import app.chatme.capability.ToolDefinition
import java.time.Clock

internal fun createDateTimeTool(clock: Clock): LocalTool = LocalTool(
    ToolDefinition(
        id = "local.datetime",
        name = "date_time",
        label = "日期时间",
        description = "本地查询当前日期时间与星期、日期加减（days/weeks/months/years）、两日期间隔天数与工作日，或目标日期倒计时。日期格式 YYYY-MM-DD。",
        schema = """{"type":"object","properties":{"action":{"type":"string","enum":["now","weekday","add","diff","countdown"]},"date":{"type":"string"},"start_date":{"type":"string"},"end_date":{"type":"string"},"target_date":{"type":"string"},"days":{"type":"integer"},"weeks":{"type":"integer"},"months":{"type":"integer"},"years":{"type":"integer"},"timezone":{"type":"string"}},"required":["action"]}""",
        riskLevel = RiskLevel.SAFE_LOCAL,
    ),
) { args ->
    val prepared = LocalDateTimeEngine.prepare(args, clock)
    PreparedTool(prepared.preview) { prepared.execute() }
}
