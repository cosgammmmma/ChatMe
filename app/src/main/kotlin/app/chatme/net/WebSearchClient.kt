package app.chatme.net

import app.chatme.capability.encoded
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

fun interface WebSearchRunner {
    suspend fun search(query: String, maxResults: Int): List<WebSearchResult>
    suspend fun bind(): WebSearchRunner? = this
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
        admit: suspend ((String?) -> Unit) -> Unit,
    ): List<WebSearchResult> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        require(cleanQuery.isNotEmpty() && cleanQuery.length <= 256) { "搜索关键词为空或过长" }
        require(config.backend != WebSearchBackend.NONE) { "尚未在高级设置中配置搜索服务" }
        val limit = maxResults.coerceIn(1, 8)
        val endpoint = validatePublicHttpsUrl(config.resolvedEndpoint)

        val safeClient = client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        fun request(auth: String?): Request = when (config.backend) {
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

        fun read(response: okhttp3.Response): List<WebSearchResult> {
                if (response.code in 300..399) {
                    throw IOException("搜索服务返回重定向（HTTP ${response.code}），已拒绝跳转")
                }
                if (!response.isSuccessful) {
                    throw IOException("搜索服务请求失败（HTTP ${response.code}）")
                }
                val body = readLimitedUtf8(response, MAX_SEARCH_RESPONSE_BYTES)
                return when (config.backend) {
                    WebSearchBackend.TAVILY -> parseTavilyResults(body, limit)
                    WebSearchBackend.SERPER -> parseSerperResults(body, limit)
                    WebSearchBackend.SEARXNG -> parseSearxngResults(body, limit)
                    WebSearchBackend.NONE -> emptyList()
                }
        }
        coroutineScope {
            suspendCancellableCoroutine { continuation ->
                launch {
                    try {
                        admit { auth ->
                            check(!config.backend.requiresSecret || !auth.isNullOrBlank()) { "搜索密钥不可用" }
                            val call = safeClient.newCall(request(auth))
                            continuation.invokeOnCancellation { call.cancel() }
                            if (continuation.isActive) call.enqueue(object : okhttp3.Callback {
                                override fun onFailure(call: okhttp3.Call, e: IOException) {
                                    continuation.resumeWithException(IOException("搜索服务请求失败"))
                                }

                                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                                    val hits = try {
                                        response.use(::read)
                                    } catch (e: Exception) {
                                        continuation.resumeWithException(IOException("搜索服务响应无效"))
                                        return
                                    }
                                    continuation.resume(hits)
                                }
                            })
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        continuation.cancel(e)
                    }
                }
            }
        }
    }
}
