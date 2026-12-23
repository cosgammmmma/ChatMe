package app.chatme.features.web

import app.chatme.capability.CapabilityPlugin
import app.chatme.core.CapabilitySource
import app.chatme.core.RiskLevel
import app.chatme.core.validatePublicHttpsUrl
import app.chatme.net.WebSearchRunner
import app.chatme.capability.LocalTool
import app.chatme.capability.PreparedTool
import app.chatme.capability.ToolDefinition
import app.chatme.capability.string

internal fun webPlugin(fetch: suspend (String) -> String, search: WebSearchRunner?) = CapabilityPlugin("web", buildList {
    add(createWebFetchTool(fetch))
    if (search != null) add(createWebSearchTool(search))
})

internal fun createWebFetchTool(fetch: suspend (String) -> String) = LocalTool(
    ToolDefinition(
        id = "web.fetch",
        name = "fetch_webpage",
        label = "网页正文抓取",
        description = "Fetch and extract readable text from a public HTTPS webpage URL. Redirects and private network addresses are blocked.",
        schema = """{"type":"object","properties":{"url":{"type":"string","description":"Public HTTPS URL to read"}},"required":["url"]}""",
        riskLevel = RiskLevel.READ_NETWORK,
        defaultEnabled = true,
        source = CapabilitySource.FIRST_PARTY,
        readOnly = true,
    ),
) { args ->
    require(args.map.keys == setOf("url")) { "网页抓取仅接受 url 参数" }
    val safeUrl = validatePublicHttpsUrl(args.string("url"))
    PreparedTool("抓取网页：$safeUrl", targetUrl = safeUrl) { fetch(safeUrl) }
}
