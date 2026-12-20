package app.chatme.net

import app.chatme.core.CapabilitySource
import app.chatme.core.Json
import app.chatme.core.RiskLevel
import app.chatme.core.extractReadableHtml
import app.chatme.core.validatePublicHttpsUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

internal const val TOOL_ID_WEB_FETCH = "web.fetch"
internal const val TOOL_NAME_WEB_FETCH = "fetch_webpage"

private const val MAX_FETCH_BYTES = 1_536_000L
private const val MAX_EXTRACTED_CHARS = 5_500

private val ALLOWED_TEXT_MEDIA_TYPES = setOf(
    "text/html",
    "application/xhtml+xml",
    "text/plain",
    "text/markdown",
    "application/json",
    "application/xml",
    "text/xml",
)

internal fun createWebFetchTool(
    client: OkHttpClient = createPublicHttpsClient(),
): LocalTool = LocalTool(
    ToolDefinition(
        id = TOOL_ID_WEB_FETCH,
        name = TOOL_NAME_WEB_FETCH,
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
    PreparedTool("抓取网页：$safeUrl") {
        fetchPublicWebpage(client, safeUrl)
    }
}

internal suspend fun fetchPublicWebpage(
    client: OkHttpClient,
    validatedUrl: String,
    maxContentChars: Int = MAX_EXTRACTED_CHARS,
): String = withContext(Dispatchers.IO) {
    val safeUrl = validatePublicHttpsUrl(validatedUrl)
    val safeClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    val request = Request.Builder()
        .url(safeUrl)
        .header("Accept", "text/html, application/xhtml+xml, text/plain, text/markdown;q=0.9")
        .header("User-Agent", "ChatMe/3.0 (Android; PublicWebFetch)")
        .get()
        .build()
    safeClient.newCall(request).execute().use { response ->
        if (response.code in 300..399) {
            val target = response.header("Location")?.trim()?.take(200)
            val detail = if (!target.isNullOrEmpty()) "（目标：$target）" else ""
            throw IOException("网页返回重定向 HTTP ${response.code}$detail，已按安全策略停止自动跳转")
        }
        if (!response.isSuccessful) {
            throw IOException("网页访问失败（HTTP ${response.code}）")
        }
        val mediaType = response.body?.contentType()?.let { "${it.type}/${it.subtype}".lowercase() } ?: "text/html"
        if (mediaType !in ALLOWED_TEXT_MEDIA_TYPES) {
            throw IOException("不支持的网页内容类型：$mediaType")
        }
        val raw = readLimitedUtf8(response, MAX_FETCH_BYTES)
        val (title, description, content, truncated) = if (mediaType == "text/html" || mediaType == "application/xhtml+xml") {
            val page = extractReadableHtml(raw, maxContentChars)
            Quad(page.title, page.description, page.content, page.truncated)
        } else {
            val clean = raw.trim()
            val cut = clean.length > maxContentChars
            Quad("", "", if (cut) clean.take(maxContentChars).trimEnd() else clean, cut)
        }
        Json.Obj(
            linkedMapOf(
                "ok" to Json.Bool(true),
                "url" to Json.Str(safeUrl),
                "title" to Json.Str(title),
                "description" to Json.Str(description),
                "content" to Json.Str(content),
                "truncated" to Json.Bool(truncated),
            ),
        ).encoded()
    }
}

private data class Quad(
    val title: String,
    val description: String,
    val content: String,
    val truncated: Boolean,
)
