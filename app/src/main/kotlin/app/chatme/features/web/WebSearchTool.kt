package app.chatme.features.web

import app.chatme.net.WebSearchRunner
import app.chatme.capability.LocalTool
import app.chatme.capability.ToolDefinition
import app.chatme.capability.PreparedTool
import app.chatme.capability.string
import app.chatme.capability.encoded

import app.chatme.core.CapabilitySource
import app.chatme.core.Json
import app.chatme.core.RiskLevel

internal const val TOOL_ID_WEB_SEARCH = "web.search"
internal const val TOOL_NAME_WEB_SEARCH = "search_web"

internal fun createWebSearchTool(
    runner: WebSearchRunner,
    bound: Boolean = false,
): LocalTool = LocalTool(
    ToolDefinition(
        id = TOOL_ID_WEB_SEARCH,
        name = TOOL_NAME_WEB_SEARCH,
        label = "联网搜索",
        description = "Search the public web for up-to-date information using the user's configured search backend.",
        schema = """{"type":"object","properties":{"query":{"type":"string","description":"Search query"},"max_results":{"type":"integer","minimum":1,"maximum":8}},"required":["query"]}""",
        riskLevel = RiskLevel.READ_NETWORK,
        defaultEnabled = true,
        source = CapabilitySource.FIRST_PARTY,
        readOnly = true,
    ),
    bind = if (bound) null else suspend { runner.bind()?.let { createWebSearchTool(it, bound = true) } },
) { args ->
    require(args.map.keys.all { it in setOf("query", "max_results") } && "query" in args.map) {
        "搜索参数无效，仅支持 query 与可选 max_results"
    }
    val query = args.string("query").trim()
    require(query.isNotEmpty() && query.length <= 256) { "搜索关键词为空或过长" }
    val maxResults = (args.map["max_results"] as? Json.Num)?.value?.toInt()?.coerceIn(1, 8) ?: 5
    PreparedTool("联网搜索：$query") {
        val hits = runner.search(query, maxResults)
        val items = hits.map { hit ->
            Json.Obj(
                linkedMapOf(
                    "title" to Json.Str(hit.title),
                    "url" to Json.Str(hit.url),
                    "snippet" to Json.Str(hit.snippet),
                ),
            )
        }
        Json.Obj(
            linkedMapOf(
                "ok" to Json.Bool(true),
                "query" to Json.Str(query),
                "results" to Json.Arr(items),
            ),
        ).encoded()
    }
}
