package app.chatme.net

import app.chatme.core.ListedModel
import app.chatme.core.parseModelList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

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
        messages: List<Pair<String, String>>,
        effort: String? = null,
        onDelta: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val payload = buildString {
            append("{\"model\":").append(jsonString(model))
            if (effort != null) append(",\"reasoning_effort\":").append(jsonString(effort))
            append(",\"stream\":true,\"messages\":[")
            messages.forEachIndexed { i, (role, text) ->
                if (i > 0) append(',')
                append("{\"role\":").append(jsonString(role))
                append(",\"content\":").append(jsonString(text)).append('}')
            }
            append("]}")
        }
        val request = Request.Builder()
            .url(chatUrl(baseUrl))
            .header("Authorization", "Bearer $apiKey")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()
        val full = StringBuilder()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                error("对话失败 ${response.code}: ${response.body?.string().orEmpty().take(300)}")
            }
            val source = response.body?.source() ?: error("对话没有返回内容")
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val piece = deltaText(data)
                if (piece.isNotEmpty()) {
                    full.append(piece)
                    onDelta(piece)
                }
            }
        }
        full.toString()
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
    val marker = "\"content\":"
    val at = json.indexOf(marker)
    if (at < 0) return ""
    var i = at + marker.length
    while (i < json.length && json[i].isWhitespace()) i++
    if (i >= json.length || json[i] != '"') return ""
    i++
    val out = StringBuilder()
    while (i < json.length) {
        val ch = json[i++]
        when (ch) {
            '"' -> return out.toString()
            '\\' -> {
                if (i >= json.length) return out.toString()
                out.append(
                    when (val esc = json[i++]) {
                        'n' -> '\n'
                        'r' -> '\r'
                        't' -> '\t'
                        'u' -> {
                            if (i + 4 > json.length) return out.toString()
                            val hex = json.substring(i, i + 4)
                            i += 4
                            hex.toInt(16).toChar()
                        }
                        else -> esc
                    },
                )
            }
            else -> out.append(ch)
        }
    }
    return out.toString()
}
