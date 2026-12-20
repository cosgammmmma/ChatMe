package app.chatme.net

import app.chatme.core.Json
import app.chatme.core.WebSearchBackend
import app.chatme.core.WebSearchConfig
import app.chatme.core.WebSearchResult
import app.chatme.core.parseSearxngResults
import app.chatme.core.parseSerperResults
import app.chatme.core.parseTavilyResults
import app.chatme.core.validatePublicHttpsUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

fun interface WebSearchRunner {
    suspend fun search(query: String, maxResults: Int): List<WebSearchResult>
}

private val SEARCH_JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
private const val MAX_SEARCH_RESPONSE_BYTES = 1_048_576L

/**
 * Executes optional third-party web search queries (Tavily / Serper / SearXNG)
 * over public HTTPS with automatic redirects disabled and error-message secret scrubbing.
 */
class PublicWebSearchClient(
    private val client: OkHttpClient = createPublicHttpsClient(),
) {
    suspend fun search(
        config: WebSearchConfig,
        query: String,
        maxResults: Int = 5,
        authProvider: suspend () -> String?,
    ): List<WebSearchResult> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        require(cleanQuery.isNotEmpty() && cleanQuery.length <= 256) { "搜索关键词为空或过长" }
        require(config.backend != WebSearchBackend.NONE) { "尚未在高级设置中配置搜索服务" }
        val limit = maxResults.coerceIn(1, 8)
        val endpoint = validatePublicHttpsUrl(config.resolvedEndpoint)
        val auth = authProvider()?.trim()?.takeIf { it.isNotEmpty() }
        if (config.backend.requiresSecret && auth == null) {
            error("尚未配置 ${config.backend.label} 密钥，请在高级设置中填写")
        }

        val safeClient = client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        val request = when (config.backend) {
            WebSearchBackend.TAVILY -> {
                val payload = Json.Obj(
                    linkedMapOf(
                        "query" to Json.Str(cleanQuery),
                        "max_results" to Json.Num(limit.toDouble()),
                        "search_depth" to Json.Str("basic"),
                    ),
                ).encoded()
                Request.Builder()
                    .url(endpoint)
                    .header("Authorization", "Bearer $auth")
                    .header("Accept", "application/json")
                    .post(payload.toRequestBody(SEARCH_JSON_MEDIA))
                    .build()
            }
            WebSearchBackend.SERPER -> {
                val payload = Json.Obj(
                    linkedMapOf(
                        "q" to Json.Str(cleanQuery),
                        "num" to Json.Num(limit.toDouble()),
                    ),
                ).encoded()
                Request.Builder()
                    .url(endpoint)
                    .header("X-API-KEY", requireNotNull(auth))
                    .header("Accept", "application/json")
                    .post(payload.toRequestBody(SEARCH_JSON_MEDIA))
                    .build()
            }
            WebSearchBackend.SEARXNG -> {
                val base = endpoint.toHttpUrlOrNull() ?: error("SearXNG 地址无效")
                val urlBuilder = base.newBuilder()
                if (!base.encodedPath.endsWith("/search")) {
                    urlBuilder.addPathSegment("search")
                }
                val finalUrl = urlBuilder
                    .addQueryParameter("q", cleanQuery)
                    .addQueryParameter("format", "json")
                    .build()
                Request.Builder()
                    .url(finalUrl)
                    .header("Accept", "application/json")
                    .apply { if (auth != null) header("Authorization", "Bearer $auth") }
                    .get()
                    .build()
            }
            WebSearchBackend.NONE -> error("尚未配置搜索服务")
        }

        try {
            safeClient.newCall(request).execute().use { response ->
                if (response.code in 300..399) {
                    throw IOException("搜索服务返回重定向（HTTP ${response.code}），已拒绝跳转")
                }
                if (!response.isSuccessful) {
                    throw IOException("搜索服务请求失败（HTTP ${response.code}）")
                }
                val body = readLimitedUtf8(response, MAX_SEARCH_RESPONSE_BYTES)
                when (config.backend) {
                    WebSearchBackend.TAVILY -> parseTavilyResults(body, limit)
                    WebSearchBackend.SERPER -> parseSerperResults(body, limit)
                    WebSearchBackend.SEARXNG -> parseSearxngResults(body, limit)
                    WebSearchBackend.NONE -> emptyList()
                }
            }
        } catch (e: Exception) {
            if (auth != null && e.message?.contains(auth) == true) {
                throw IOException("搜索服务请求失败")
            }
            throw e
        }
    }
}
