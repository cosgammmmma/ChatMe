package app.chatme.net

import app.chatme.core.ListedModel
import app.chatme.core.Json
import app.chatme.core.parseModelList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ChatTurn(val role: String, val text: String, val images: List<String> = emptyList())

class Api(private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(0, TimeUnit.MILLISECONDS)
    .build()) {

    suspend fun listModels(baseUrl: String, apiKey: String): List<ListedModel> = withContext(Dispatchers.IO) {
        val url = modelsUrl(baseUrl)
        val call = Request.Builder().url(url).header("Authorization", "Bearer $apiKey").get().build()
        http.newCall(call).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("获取模型失败 ${response.code}: ${body.take(300)}")
            parseModelList(body)
        }
    }

    /** OpenAI-compatible chat. Calls onDelta with each text piece, then returns the full text. */
    suspend fun streamChat(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: List<ChatTurn>,
        effort: String? = null,
        onDelta: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val payload = buildString {
            append("{\"model\":").append(jsonString(model))
            if (effort != null) append(",\"reasoning_effort\":").append(jsonString(effort))
            append(",\"stream\":true,\"messages\":[")
            messages.forEachIndexed { i, turn ->
                if (i > 0) append(',')
                append("{\"role\":").append(jsonString(turn.role))
                append(",\"content\":")
                if (turn.images.isEmpty()) {
                    append(jsonString(turn.text))
                } else {
                    append("[{")
                    append("\"type\":\"text\",\"text\":").append(jsonString(turn.text)).append("}")
                    turn.images.forEach { path ->
                        val file = File(path)
                        val mime = if (file.name.endsWith(".png", true)) "image/png" else "image/jpeg"
                        val data = Base64.getEncoder().encodeToString(file.readBytes())
                        append(",{\"type\":\"image_url\",\"image_url\":{\"url\":")
                        append(jsonString("data:$mime;base64,$data")).append("}}")
                    }
                    append("]")
                }
                append('}')
            }
            append("]}")
        }
        val request = Request.Builder()
            .url(chatUrl(baseUrl))
            .header("Authorization", "Bearer $apiKey")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()
        ensureActive()
        suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            val delivery = Any()
            continuation.invokeOnCancellation { synchronized(delivery) { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val full = StringBuilder()
                        response.use {
                            if (!it.isSuccessful) {
                                throw IOException("对话失败 ${it.code}: ${it.body?.string().orEmpty().take(300)}")
                            }
                            val source = it.body?.source() ?: throw IOException("对话没有返回内容")
                            while (continuation.isActive && !source.exhausted()) {
                                val line = source.readUtf8Line() ?: break
                                if (!line.startsWith("data:")) continue
                                val data = line.removePrefix("data:").trim()
                                if (data == "[DONE]") break
                                val piece = deltaText(data)
                                synchronized(delivery) {
                                    if (piece.isNotEmpty() && continuation.isActive) {
                                        full.append(piece)
                                        onDelta(piece)
                                    }
                                }
                            }
                        }
                        continuation.resume(full.toString())
                    } catch (e: Exception) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }
    }
}

fun modelsUrl(baseUrl: String): String = endpoint(baseUrl, "models")

fun chatUrl(baseUrl: String): String = endpoint(baseUrl, "chat/completions")

/** `https://api.deepseek.com` -> `/models`. A base that already ends in `/v1` stays on `/v1/...`. */
internal fun endpoint(baseUrl: String, path: String): String {
    val root = baseUrl.trim().trimEnd('/')
    require(root.startsWith("https://") || root.startsWith("http://")) { "接口地址需要以 http:// 或 https:// 开头" }
    return "$root/$path"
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

/** Pulls choices[0].delta.content. Missing content (role or tool chunks) yields "". */
internal fun deltaText(json: String): String {
    val root = Json.parse(json) as? Json.Obj ?: error("对话数据不是 JSON 对象")
    root.map["error"]?.let { throw IOException("服务返回错误：$it") }
    val choices = root.map["choices"] as? Json.Arr ?: error("对话数据缺少 choices")
    val choice = choices.items.firstOrNull() as? Json.Obj ?: return ""
    val delta = choice.map["delta"] as? Json.Obj ?: return ""
    return (delta.map["content"] as? Json.Str)?.value.orEmpty()
}
