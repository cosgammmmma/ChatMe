package app.chatme.net

import app.chatme.core.Json
import app.chatme.core.ListedModel
import app.chatme.core.parseModelList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ChatImage(val path: String, val mime: String)
data class ChatTurn(val role: String, val text: String, val images: List<ChatImage> = emptyList())

class Api(private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build()) {
    private val modelsHttp = http.newBuilder().callTimeout(if (http.callTimeoutMillis == 0) 30_000L else minOf(http.callTimeoutMillis.toLong(), 30_000L), TimeUnit.MILLISECONDS)
        .readTimeout(20, TimeUnit.SECONDS).build()

    suspend fun listModels(baseUrl: String, apiKey: String): List<ListedModel> = withContext(Dispatchers.IO) {
        val url = modelsUrl(baseUrl).toHttpUrl()
        val anthropic = url.isHttps && url.host == "api.anthropic.com"
        val models = mutableListOf<ListedModel>()
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        var bytesLeft = 2L * 1024 * 1024
        do {
            val page = url.newBuilder()
            val request = Request.Builder().header("Authorization", "Bearer $apiKey")
            if (anthropic) {
                request.header("anthropic-version", "2026-10-21")
                page.addQueryParameter("limit", "100")
                cursor?.let { page.addQueryParameter("after_id", it) }
            }
            val root = receive(modelsHttp, request.url(page.build()).build()) { response, _ ->
                if (!response.isSuccessful) throw IOException("获取模型失败 ${response.code}")
                val source = response.body?.source() ?: throw IOException("模型列表为空")
                if (source.request(bytesLeft + 1)) throw IOException("模型列表超过 2 MiB")
                bytesLeft -= source.buffer.size
                Json.parse(source.readUtf8()) as? Json.Obj ?: error("模型列表不是 JSON 对象")
            }
            models.addAll(parseModelList(root, anthropic))
            cursor = if (anthropic && root.map["has_more"] == Json.Bool(true)) {
                val next = (root.map["last_id"] as? Json.Str)?.value
                require(!next.isNullOrBlank() && cursors.add(next)) { "模型列表分页位置无效" }
                next
            } else null
        } while (cursor != null)
        models
    }

    suspend fun streamChat(
        baseUrl: String, apiKey: String, model: String, messages: List<ChatTurn>,
        effort: String? = null, maxOutput: Int? = null, onReasoningDelta: (String) -> Unit = {}, onDelta: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val images = messages.flatMap { it.images }
        require(images.size <= 4) { "每次请求最多 4 张图片" }
        require(images.sumOf { File(it.path).length() } <= 12L * 1024 * 1024) { "图片总量超过 12 MiB" }
        val chat = chatUrl(baseUrl).toHttpUrl()
        val nativeClaude = effort != null && chat.isHttps && chat.host == "api.anthropic.com"
        val payload = buildString {
            append("{\"model\":").append(jsonString(model))
            if (nativeClaude) {
                append(",\"output_config\":{\"effort\":").append(jsonString(checkNotNull(effort))).append('}')
                append(",\"max_tokens\":").append(minOf(8192, maxOutput ?: 8192))
                val system = messages.filter { it.role == "system" }.joinToString("\n\n") { it.text }
                if (system.isNotEmpty()) append(",\"system\":").append(jsonString(system))
            } else if (effort == "none" && chat.host == "api.deepseek.com") {
                append(",\"thinking\":{\"type\":\"disabled\"}")
            } else if (effort != null) {
                append(",\"reasoning_effort\":").append(jsonString(effort))
            }
            append(",\"stream\":true,\"messages\":[")
            val turns = if (nativeClaude) messages.filterNot { it.role == "system" } else messages
            turns.forEachIndexed { i, turn ->
                if (i > 0) append(',')
                append("{\"role\":").append(jsonString(turn.role)).append(",\"content\":")
                if (turn.images.isEmpty()) append(jsonString(turn.text)) else {
                    append("[{\"type\":\"text\",\"text\":").append(jsonString(turn.text)).append('}')
                    turn.images.forEach { image ->
                        ensureActive()
                        val file = File(image.path)
                        require(image.mime in setOf("image/png", "image/jpeg", "image/webp", "image/gif")) { "不支持的图片格式" }
                        require(file.length() in 1..5L * 1024 * 1024) { "图片为空或超过 5 MiB" }
                        val data = Base64.getEncoder().encodeToString(file.readBytes())
                        if (nativeClaude) {
                            append(",{\"type\":\"image\",\"source\":{\"type\":\"base64\",\"media_type\":")
                            append(jsonString(image.mime)).append(",\"data\":").append(jsonString(data)).append("}}")
                        } else {
                            append(",{\"type\":\"image_url\",\"image_url\":{\"url\":")
                            append(jsonString("data:${image.mime};base64,$data")).append("}}")
                        }
                    }
                    append(']')
                }
                append('}')
            }
            append("]}")
        }
        ensureActive()
        val request = Request.Builder().header("Authorization", "Bearer $apiKey").apply {
            if (nativeClaude) url(endpoint(baseUrl, "messages")).header("anthropic-version", "2026-10-21")
            else url(chat)
        }
            .post(payload.toRequestBody("application/json".toMediaType())).build()
        val delivery = Any()
        receive(http, request, delivery) { response, active ->
            if (!response.isSuccessful) throw IOException("对话失败 ${response.code}")
            if (response.body?.contentType()?.let { "${it.type}/${it.subtype}" } != "text/event-stream") {
                throw IOException("接口没有返回 text/event-stream")
            }
            val source = response.body!!.source()
            val fullReasoning = StringBuilder()
            val full = StringBuilder()
            val event = StringBuilder()
            var completed = false
            while (active() && !source.exhausted()) {
                val line = source.readUtf8LineStrict(1024 * 1024)
                if (line.isEmpty()) {
                    if (event.isEmpty()) continue
                    val data = event.toString().trim()
                    event.setLength(0)
                    if (!nativeClaude && data == "[DONE]") { completed = true; break }
                    val delta = if (nativeClaude) parseClaudeDelta(data) else parseDelta(data)
                    if (delta.finished) completed = true
                    synchronized(delivery) {
                        if (active() && (delta.text.isNotEmpty() || delta.reasoning.isNotEmpty())) {
                            require(full.length + fullReasoning.length + delta.text.length + delta.reasoning.length <= 2 * 1024 * 1024) {
                                "回复超过 2 Mi 字符，请缩小问题范围"
                            }
                            if (delta.reasoning.isNotEmpty()) {
                                fullReasoning.append(delta.reasoning)
                                onReasoningDelta(delta.reasoning)
                            }
                            if (delta.text.isNotEmpty()) {
                                full.append(delta.text)
                                onDelta(delta.text)
                            }
                        }
                    }
                    if (delta.finished) break
                } else if (line.startsWith("data:")) {
                    require(event.length + line.length <= 1024 * 1024) { "流式事件超过 1 MiB" }
                    if (event.isNotEmpty()) event.append('\n')
                    event.append(line.removePrefix("data:"))
                }
            }
            if (!completed || event.isNotEmpty()) throw IOException("回复意外中断，已保留收到的片段")
            full.toString()
        }
    }

    private suspend fun <T> receive(client: OkHttpClient, request: Request, delivery: Any = Any(), read: (Response, () -> Boolean) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { synchronized(delivery) { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { continuation.resumeWithException(e) }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use { read(it) { continuation.isActive } }
                        continuation.resume(result)
                    } catch (e: Exception) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }
}

fun modelsUrl(baseUrl: String): String = endpoint(baseUrl, "models")
fun chatUrl(baseUrl: String): String = endpoint(baseUrl, "chat/completions")

internal fun endpoint(baseUrl: String, path: String): String {
    val root = baseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: error("接口地址无效")
    require(root.username.isEmpty() && root.password.isEmpty() && root.query == null && root.fragment == null) { "接口地址不能包含凭据、查询参数或片段" }
    return root.newBuilder().addPathSegments(path).build().toString()
}

private fun jsonString(value: String): String = buildString {
    append('"')
    value.forEach { ch ->
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch.code < 32) append("\\u%04x".format(ch.code)) else append(ch)
        }
    }
    append('"')
}

internal data class Delta(val text: String, val finished: Boolean, val reasoning: String = "")

private fun parseClaudeDelta(json: String): Delta {
    val event = Json.parse(json) as? Json.Obj ?: error("对话数据不是 JSON 对象")
    return when ((event.map["type"] as? Json.Str)?.value) {
        "error" -> throw IOException("服务返回流式错误")
        "message_stop" -> Delta("", true)
        "content_block_delta" -> {
            val delta = event.map["delta"] as? Json.Obj ?: error("对话数据缺少 delta")
            when (delta.map["type"]) {
                Json.Str("text_delta") -> Delta(
                    (delta.map["text"] as? Json.Str)?.value ?: error("回复内容不是文字"), false,
                )
                Json.Str("thinking_delta") -> Delta(
                    "", false, (delta.map["thinking"] as? Json.Str)?.value ?: error("推理内容不是文字"),
                )
                else -> Delta("", false)
            }
        }
        else -> Delta("", false)
    }
}

internal fun parseDelta(json: String): Delta {
    val root = Json.parse(json) as? Json.Obj ?: error("对话数据不是 JSON 对象")
    root.map["error"]?.let { throw IOException("服务返回流式错误") }
    val choices = root.map["choices"] as? Json.Arr ?: error("对话数据缺少 choices")
    val choice = choices.items.firstOrNull()?.let { it as? Json.Obj ?: error("choice 不是对象") }
        ?: return Delta("", false)
    val reason = choice.map["finish_reason"]
    val finished = reason != null && reason != Json.Null
    if (finished) require(reason is Json.Str && reason.value.isNotBlank()) { "完成原因无效" }
    val delta = choice.map["delta"] as? Json.Obj ?: error("对话数据缺少 delta")
    val text = when (val content = delta.map["content"]) {
        null, Json.Null -> ""
        is Json.Str -> content.value
        is Json.Arr -> buildString {
            for (part in content.items) {
                val block = part as? Json.Obj ?: error("回复内容块无效")
                if (block.map["type"] == Json.Str("text")) {
                    append((block.map["text"] as? Json.Str)?.value ?: error("回复内容不是文字"))
                }
            }
        }
        else -> error("回复内容不是文字")
    }
    val rawReasoning = delta.map["reasoning_content"]
    val rawReasoningAlt = delta.map["reasoning"]
    val reasoning = when {
        rawReasoning != null && rawReasoning != Json.Null -> {
            if (rawReasoning !is Json.Str) error("推理内容不是文字")
            if (rawReasoning.value.isNotEmpty() || rawReasoningAlt == null || rawReasoningAlt == Json.Null) {
                rawReasoning.value
            } else {
                (rawReasoningAlt as? Json.Str)?.value ?: error("推理内容不是文字")
            }
        }
        rawReasoningAlt != null && rawReasoningAlt != Json.Null ->
            (rawReasoningAlt as? Json.Str)?.value ?: error("推理内容不是文字")
        else -> ""
    }
    return Delta(text, finished, reasoning)
}

internal fun deltaText(json: String): String = parseDelta(json).text

internal fun deltaReasoning(json: String): String = parseDelta(json).reasoning
