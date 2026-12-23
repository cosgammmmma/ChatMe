package app.chatme.net

import app.chatme.capability.ToolRegistry
import app.chatme.capability.ToolResult
import app.chatme.core.Json
import app.chatme.core.NativeWebSearchWire
import app.chatme.core.WebSearchBackend
import app.chatme.core.WebSearchConfig
import app.chatme.core.WebSearchResult
import app.chatme.features.web.TOOL_ID_WEB_SEARCH
import app.chatme.features.web.TOOL_NAME_WEB_SEARCH
import app.chatme.features.web.createWebFetchTool
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress

class WebCapabilitiesTest {
    private fun makeUrl(scheme: String, host: String, path: String = "/") = "$scheme://$host$path"

    private fun stubClient(handler: (okhttp3.Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor { chain -> handler(chain.request()) }
            .build()

    private fun fixedDns(vararg ips: String): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = ips.map { InetAddress.getByName(it) }
    }

    @Test fun publicOnlyDnsBlocksPrivateAddressesAndAllowsPublic() {
        val blockedDns = PublicOnlyDns(fixedDns("127.0.0.1"))
        assertThrows(IOException::class.java) { blockedDns.lookup("example.com") }

        val mixedDns = PublicOnlyDns(fixedDns("1.1.1.1", "10.0.0.5"))
        assertThrows(IOException::class.java) { mixedDns.lookup("example.com") }

        val okDns = PublicOnlyDns(fixedDns("1.1.1.1"))
        assertEquals(1, okDns.lookup("example.com").size)
    }

    @Test fun fetchWebpageExtractsReadableHtmlAndBlocksRedirectsAndBinary() = runBlocking {
        val targetUrl = makeUrl("https", "example.com", "/post")
        val htmlClient = stubClient { req ->
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(
                    "<html><head><title>测试文章</title></head><body><nav>导航</nav><article><p>正文第一段，验证网页正文抓取工具在公网 HTTPS 下正确提取内容并过滤脚本与导航信息，确保输出结构化 JSON。</p></article></body></html>"
                        .toResponseBody("text/html; charset=utf-8".toMediaType()),
                )
                .build()
        }
        val fetchReg = ToolRegistry(listOf(createWebFetchTool { fetchPublicWebpage(htmlClient, it) }))
        val call = fetchReg.parse("f1", "fetch_webpage", Json.Obj(linkedMapOf("url" to Json.Str(targetUrl))))
        assertTrue(call.preview.contains(targetUrl))
        val res = call.execute(approved = true)
        assertEquals(ToolResult.STATUS_OK, res.status)
        val parsed = Json.parse(res.value) as Json.Obj
        assertEquals(Json.Str("测试文章"), parsed.map["title"])
        assertTrue((parsed.map["content"] as Json.Str).value.contains("正文第一段"))

        // Redirects must be blocked, never followed.
        val redirectClient = stubClient { req ->
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(302)
                .message("Found")
                .header("Location", makeUrl("https", "example.org", "/other"))
                .body("".toResponseBody("text/plain".toMediaType()))
                .build()
        }
        val redirReg = ToolRegistry(listOf(createWebFetchTool { fetchPublicWebpage(redirectClient, it) }))
        val redirCall = redirReg.parse("f2", "fetch_webpage", Json.Obj(linkedMapOf("url" to Json.Str(targetUrl))))
        val redirRes = redirCall.executeOrError(approved = true)
        assertEquals(ToolResult.STATUS_ERROR, redirRes.status)
        assertTrue(redirRes.value.contains("重定向"))

        // Non-text binary content types must be rejected.
        val binaryClient = stubClient { req ->
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(ByteArray(16).toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }
        val binReg = ToolRegistry(listOf(createWebFetchTool { fetchPublicWebpage(binaryClient, it) }))
        val binCall = binReg.parse("f3", "fetch_webpage", Json.Obj(linkedMapOf("url" to Json.Str(targetUrl))))
        val binRes = binCall.executeOrError(approved = true)
        assertEquals(ToolResult.STATUS_ERROR, binRes.status)
        assertTrue(binRes.value.contains("不支持的网页内容类型"))
    }

    @Test fun webSearchClientSupportsTavilySerperSearxngAndScrubsSecret() = runBlocking {
        var capturedAuth = ""
        val hitUrl = makeUrl("https", "example.com", "/result")
        val client = stubClient { req ->
            capturedAuth = req.header("Authorization") ?: req.header("X-API-KEY").orEmpty()
            val body = when {
                req.url.host.contains("tavily") -> """{"results":[{"title":"Tavily Hit","url":"$hitUrl","content":"Summary"}]}"""
                req.url.host.contains("serper") -> """{"organic":[{"title":"Serper Hit","link":"$hitUrl","snippet":"Snippet"}]}"""
                else -> """{"results":[{"title":"SearX Hit","url":"$hitUrl","content":"Local"}]}"""
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }
        val searchClient = PublicWebSearchClient(client)

        val tavilyHits = searchClient.search(WebSearchConfig.parse(true, "tavily", ""), "chatme", 3) { it("tvly-secret-123") }
        assertEquals("Bearer tvly-secret-123", capturedAuth)
        assertEquals(listOf(WebSearchResult("Tavily Hit", hitUrl, "Summary")), tavilyHits)

        val serperHits = searchClient.search(WebSearchConfig.parse(true, "serper", ""), "chatme", 3) { it("serper-secret-456") }
        assertEquals("serper-secret-456", capturedAuth)
        assertEquals(listOf(WebSearchResult("Serper Hit", hitUrl, "Snippet")), serperHits)

        val searxCfg = WebSearchConfig.parse(true, "searxng", makeUrl("https", "example.org", ""))
        val searxHits = searchClient.search(searxCfg, "chatme", 3) { it(null) }
        assertEquals(listOf(WebSearchResult("SearX Hit", hitUrl, "Local")), searxHits)

        // Secret must be scrubbed if echoed in an exception.
        val leakClient = stubClient { throw IOException("upstream echoed tvly-secret-999") }
        val err = assertThrows(IOException::class.java) {
            runBlocking {
                PublicWebSearchClient(leakClient).search(
                    WebSearchConfig.parse(true, "tavily", ""),
                    "chatme",
                    3,
                ) { it("tvly-secret-999") }
            }
        }
        assertFalse(err.message.orEmpty().contains("tvly-secret-999"))
    }

    @Test fun writeDefinitionEncodesNativeWebSearchAcrossAllProtocols() {
        val emptyTools = ToolRegistry.empty
        val calcOnly = app.chatme.testCapabilities().tools.select(setOf("calculator"))

        val geminiOnly = Buffer().apply {
            writeDefinition(PROVIDER_GEMINI, emptyTools, NativeWebSearchWire.GEMINI_GOOGLE_SEARCH)
        }.readUtf8()
        assertEquals(""""tools":[{"googleSearch":{}}],""", geminiOnly)

        val geminiCombined = Buffer().apply {
            writeDefinition(PROVIDER_GEMINI, calcOnly, NativeWebSearchWire.GEMINI_GOOGLE_SEARCH)
        }.readUtf8()
        assertTrue(geminiCombined.contains(""""functionDeclarations":"""))
        assertTrue(geminiCombined.contains(""""googleSearch":{}"""))

        val anthropicCombined = Buffer().apply {
            writeDefinition(PROVIDER_ANTHROPIC, calcOnly, NativeWebSearchWire.ANTHROPIC_WEB_SEARCH)
        }.readUtf8()
        assertTrue(anthropicCombined.contains(""""name":"calculator""""))
        assertTrue(anthropicCombined.contains(""""type":"web_search_20250305""""))

        val openAiSearch = Buffer().apply {
            writeDefinition(PROVIDER_OPENAI, emptyTools, NativeWebSearchWire.OPENAI_WEB_SEARCH_OPTIONS)
        }.readUtf8()
        assertEquals(""""web_search_options":{},""", openAiSearch)

        val openRouterSearch = Buffer().apply {
            writeDefinition(PROVIDER_OPENAI, emptyTools, NativeWebSearchWire.OPENROUTER_WEB_PLUGIN)
        }.readUtf8()
        assertEquals(""""plugins":[{"id":"web"}],""", openRouterSearch)

        val genericOpenAi = Buffer().apply {
            writeDefinition(PROVIDER_OPENAI, emptyTools, NativeWebSearchWire.NONE)
        }.readUtf8()
        assertEquals("", genericOpenAi)
    }

    @Test fun searchToolEncodesStructuredResults() = runBlocking {
        val rUrl = makeUrl("https", "example.com", "/doc")
        val reg = app.chatme.testCapabilities { q, _ ->
            listOf(WebSearchResult("Result for $q", rUrl, "Key snippet"))
        }.tools
        assertTrue(reg.available(TOOL_ID_WEB_SEARCH))
        val call = reg.parse("s1", TOOL_NAME_WEB_SEARCH, Json.Obj(linkedMapOf("query" to Json.Str("Android 16"))))
        val res = call.execute(approved = true)
        assertEquals(ToolResult.STATUS_OK, res.status)
        assertTrue(res.value.contains("Result for Android 16"))
        assertTrue(res.value.contains(rUrl))
    }
}
