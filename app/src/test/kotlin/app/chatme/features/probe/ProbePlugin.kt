package app.chatme.features.probe

import app.chatme.capability.CapabilityPlugin
import app.chatme.capability.LocalTool
import app.chatme.capability.PreparedTool
import app.chatme.capability.ToolDefinition
import app.chatme.capability.string

internal fun probePlugin() = CapabilityPlugin("probe", listOf(LocalTool(
    ToolDefinition("probe.count", "probe_count", "字符计数", "Count Unicode code points",
        """{"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}"""),
) { args ->
    require(args.map.keys == setOf("text"))
    val text = args.string("text")
    PreparedTool("字符计数") { text.codePointCount(0, text.length).toString() }
}))
