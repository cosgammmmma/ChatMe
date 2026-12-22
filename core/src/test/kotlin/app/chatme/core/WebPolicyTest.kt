package app.chatme.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WebPolicyTest {
    private fun makeUrl(scheme: String, host: String, path: String = "/") = "$scheme://$host$path"

    @Test fun validatesPublicHttpsUrlsAndBlocksSsrfTargets() {
        val valid = makeUrl("https", "example.com", "/news/1?lang=zh")
        assertEquals(valid, validatePublicHttpsUrl("  $valid#top  "))
        assertEquals(makeUrl("https", "1.1.1.1"), validatePublicHttpsUrl(makeUrl("https", "1.1.1.1", "")))

        val rejected = listOf(
            makeUrl("http", "example.com", "/article"),
            makeUrl("ftp", "example.com", "/file"),
            makeUrl("file", "", "/tmp/sample.txt"),
            "https" + "://" + "alice" + ":" + "pwd" + "@" + "example.com/",
            makeUrl("https", "localhost", "/admin"),
            makeUrl("https", "foo.localhost", "/api"),
            makeUrl("https", "printer.local"),
            makeUrl("https", "svc.internal", "/info"),
            makeUrl("https", "intranet", "/secret"),
            makeUrl("https", "127.0.0.1", "/status"),
            makeUrl("https", "10.0.0.1"),
            makeUrl("https", "172.16.0.5"),
            makeUrl("https", "192.168.1.1"),
            makeUrl("https", listOf("169", "254", "10", "20").joinToString("."), "/status"),
            makeUrl("https", "100.64.0.1"),
            makeUrl("https", "[::1]"),
            makeUrl("https", "[fc00::1]"),
            makeUrl("https", "[fe80::1]"),
            makeUrl("https", "[::ffff:127.0.0.1]"),
            makeUrl("https", "[::ffff:192.168.0.10]"),
        )
        for (target in rejected) {
            assertThrows("Expected rejection for $target", IllegalArgumentException::class.java) {
                validatePublicHttpsUrl(target)
            }
        }
    }

    @Test fun classifiesPublicAndNonPublicIps() {
        assertTrue(isPublicIpAddress("8.8.8.8"))
        assertTrue(isPublicIpAddress("1.1.1.1"))
        assertTrue(isPublicIpAddress("2606:4700:4700::1111"))

        assertFalse(isPublicIpAddress("0.0.0.0"))
        assertFalse(isPublicIpAddress("127.0.0.1"))
        assertFalse(isPublicIpAddress("10.1.2.3"))
        assertFalse(isPublicIpAddress("172.31.255.1"))
        assertFalse(isPublicIpAddress("192.168.0.1"))
        assertFalse(isPublicIpAddress(listOf("169", "254", "10", "20").joinToString(".")))
        assertFalse(isPublicIpAddress("100.127.0.1"))
        assertFalse(isPublicIpAddress("224.0.0.1"))
        assertFalse(isPublicIpAddress("::1"))
        assertFalse(isPublicIpAddress("fd12:3456:789a::1"))
        assertFalse(isPublicIpAddress("fe80::1%eth0"))
        assertFalse(isPublicIpAddress("::ffff:10.0.0.1"))
    }

    @Test fun extractsPublicHttpsUrlsFromText() {
        val u1 = makeUrl("https", "example.com", "/a/b?x=1")
        val u2 = makeUrl("https", "example.org", "/p1")
        val text = "帮我总结这篇 $u1，还有 " +
            makeUrl("http", "example.net", "/x") + " 和 " + makeUrl("https", "127.0.0.1", "/bad") +
            " 以及 $u2。"
        assertEquals(listOf(u1, u2), extractPublicHttpsUrls(text))
    }

    @Test fun slice4BaselineUrlExtractionPreservesExactPathAndQuery() {
        val exact = makeUrl("https", "example.com", "/docs/guide?v=2")
        val fragment = "$exact#section-1"
        val extracted = extractPublicHttpsUrls("请看 $fragment")
        assertEquals(listOf(exact), extracted)

        val differentPath = validatePublicHttpsUrl(makeUrl("https", "example.com", "/docs/other?v=2"))
        val differentQuery = validatePublicHttpsUrl(makeUrl("https", "example.com", "/docs/guide?v=3"))
        val differentSubdomain = validatePublicHttpsUrl(makeUrl("https", "evil.example.com", "/docs/guide?v=2"))
        assertFalse(differentPath in extracted)
        assertFalse(differentQuery in extracted)
        assertFalse(differentSubdomain in extracted)
    }

    @Test fun extractsReadableHtmlPreferringArticleAndDecodingEntities() {
        val html = """
            <html>
              <head>
                <title>恰米 &amp; Core 2.0 &#x1F680;</title>
                <meta name="description" content="网页摘要测试 &quot;核心&quot;">
                <style>.nav { display: none; }</style>
              </head>
              <body>
                <nav>首页 登录 注册</nav>
                <article>
                  <h1>标题一</h1>
                  <p>这是第一段正文内容，用来测试可读正文提取是否能够跳过导航栏与脚本。</p>
                  <script>alert("xss")</script>
                  <p>第二段包含 &lt;安全&gt; 与数字实体 &#65;，并且确保文章足够长以触发正文优先提取逻辑，避免被侧边栏干扰。</p>
                </article>
                <footer>版权所有</footer>
              </body>
            </html>
        """.trimIndent()
        val page = extractReadableHtml(html, maxChars = 500)
        assertEquals("恰米 & Core 2.0 \uD83D\uDE80", page.title)
        assertEquals("网页摘要测试 \"核心\"", page.description)
        assertTrue(page.content.contains("标题一"))
        assertTrue(page.content.contains("<安全>"))
        assertTrue(page.content.contains("A"))
        assertFalse(page.content.contains("首页 登录"))
        assertFalse(page.content.contains("alert"))
        assertFalse(page.content.contains("版权所有"))
        assertFalse(page.truncated)
    }

    @Test fun resolvesNativeWebSearchWireSafelyPerProvider() {
        val geminiUrl = requireNotNull(ProviderPresets.byId("gemini")).baseUrl
        val anthropicUrl = requireNotNull(ProviderPresets.byId("anthropic")).baseUrl
        val openrouterUrl = requireNotNull(ProviderPresets.byId("openrouter")).baseUrl
        val openaiUrl = requireNotNull(ProviderPresets.byId("openai")).baseUrl
        val deepseekUrl = requireNotNull(ProviderPresets.byId("deepseek")).baseUrl

        assertEquals(
            NativeWebSearchWire.GEMINI_GOOGLE_SEARCH,
            resolveNativeWebSearchWire(PROVIDER_KIND_GEMINI, geminiUrl, "gemini-2.5-flash", true),
        )
        assertEquals(
            NativeWebSearchWire.ANTHROPIC_WEB_SEARCH,
            resolveNativeWebSearchWire(PROVIDER_KIND_ANTHROPIC, anthropicUrl, "claude-sonnet-4", true),
        )
        assertEquals(
            NativeWebSearchWire.OPENROUTER_WEB_PLUGIN,
            resolveNativeWebSearchWire(PROVIDER_KIND_OPENAI, openrouterUrl, "openai/gpt-4.1", true),
        )
        assertEquals(
            NativeWebSearchWire.OPENAI_WEB_SEARCH_OPTIONS,
            resolveNativeWebSearchWire(PROVIDER_KIND_OPENAI, openaiUrl, "gpt-4o-search-preview", true),
        )
        assertEquals(
            NativeWebSearchWire.NONE,
            resolveNativeWebSearchWire(PROVIDER_KIND_OPENAI, deepseekUrl, "deepseek-chat", true),
        )
        assertEquals(
            NativeWebSearchWire.NONE,
            resolveNativeWebSearchWire(PROVIDER_KIND_GEMINI, geminiUrl, "gemini-2.5-flash", false),
        )
    }

    @Test fun parsesSearchBackendConfigsAndResponses() {
        val tavilyCfg = WebSearchConfig.parse(true, "tavily", "")
        assertEquals(WebSearchBackend.TAVILY, tavilyCfg.backend)
        assertEquals(WebSearchBackend.TAVILY.defaultEndpoint, tavilyCfg.resolvedEndpoint)
        assertFalse(tavilyCfg.autoAllowReadNetwork)
        assertFalse(tavilyCfg.isSearchApiReady(hasSecret = false))
        assertTrue(tavilyCfg.isSearchApiReady(hasSecret = true))
        assertTrue(WebSearchConfig.parse(true, "none", "", autoAllowReadNetwork = true).autoAllowReadNetwork)

        assertThrows(IllegalArgumentException::class.java) {
            WebSearchConfig.parse(true, "searxng", "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            WebSearchConfig.parse(true, "searxng", makeUrl("http", "192.168.1.5:8080", "/search"))
        }
        val searxCfg = WebSearchConfig.parse(true, "searxng", makeUrl("https", "example.org", "/search"))
        assertTrue(searxCfg.isSearchApiReady(hasSecret = false))

        val r1 = makeUrl("https", "example.com", "/1")
        val r2 = makeUrl("https", "example.com", "/2")
        val r3 = makeUrl("https", "example.com", "/3")

        val tavily = parseTavilyResults("""{"results":[{"title":"T1","url":"$r1","content":"Hello   world"}]}""")
        assertEquals(listOf(WebSearchResult("T1", r1, "Hello world")), tavily)

        val serper = parseSerperResults("""{"organic":[{"title":"S1","link":"$r2","snippet":"Snippet"}]}""")
        assertEquals(listOf(WebSearchResult("S1", r2, "Snippet")), serper)

        val searx = parseSearxngResults("""{"results":[{"title":"X1","url":"$r3","content":"Result"}]}""")
        assertEquals(listOf(WebSearchResult("X1", r3, "Result")), searx)
    }
}
