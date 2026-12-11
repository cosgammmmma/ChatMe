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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ChatImage(val path: String, val mime: String)
data class ChatTurn(val role: String, val text: String, val images: List<ChatImage> = emptyList())

private val ALLOWED_IMAGE_MIMES = setOf("image/png", "image/jpeg", "image/webp", "image/gif")
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private const val MAX_IMAGES_PER_REQUEST = 4
private const val MAX_SINGLE_IMAGE_BYTES = 5L * 1024 * 1024
private const val MAX_TOTAL_IMAGE_BYTES = 12L * 1024 * 1024
private const val STREAM_ENCODE_CHUNK_BYTES = 24 * 1024

class Api(private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build()) {
    private val modelsHttp = http.newBuilder().callTimeout(if (http.callTimeoutMillis == 0) 30_000L else minOf(http.callTimeoutMillis.toLong(), 30_000L), TimeUnit.MILLISECONDS)
        .readTimeout(20, TimeUnit.SECONDS).build()

    suspend fun listModels(baseUrl: String, apiKey: String): List<ListedModel> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(modelsUrl(baseUrl)).header("Authorization", "Bearer $apiKey").build()
        receive(modelsHttp, request) { response, _ ->
            if (!response.isSuccessful) throw IOException(formatHttpError("获取模型失败", response))
            val source = response.body?.source() ?: throw IOException("模型列表为空")
            if (source.request(2L * 1024 * 1024 + 1)) throw IOException("模型列表超过 2 MiB")
            parseModelList(source.readUtf8())
        }
    }

    suspend fun streamChat(
        baseUrl: String, apiKey: String, model: String, messages: List<ChatTurn>,
        effort: String? = null,
        onReasoningDelta: (String) -> Unit = {},
        onDelta: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val images = messages.flatMap { it.images }
        require(images.size <= MAX_IMAGES_PER_REQUEST) { "每次请求最多 4 张图片" }
        var totalImageBytes = 0L
        images.forEach { image ->
            ensureActive()
            require(image.mime in ALLOWED_IMAGE_MIMES) { "不支持的图片格式" }
            val file = File(image.path)
            val len = if (file.isFile) file.length() else 0L
            require(len in 1..MAX_SINGLE_IMAGE_BYTES) { "图片为空或超过 5 MiB" }
            totalImageBytes += len
        }
        require(totalImageBytes <= MAX_TOTAL_IMAGE_BYTES) { "图片总量超过 12 MiB" }
        ensureActive()
        val request = Request.Builder().url(chatUrl(baseUrl)).header("Authorization", "Bearer $apiKey")
            .post(ChatRequestBody(model, effort, messages)).build()
        val delivery = Any()
        receive(http, request, delivery) { response, active ->
            if (!response.isSuccessful) throw IOException(formatHttpError("对话失败", response))
            if (response.body?.contentType()?.let { "${it.type}/${it.subtype}" } != "text/event-stream") {
                throw IOException("接口没有返回 text/event-stream")
            }
            val source = response.body!!.source()
            val full = StringBuilder()
            val fullReasoning = StringBuilder()
            val event = StringBuilder()
            var completed = false
            while (active() && !source.exhausted()) {
                val line = source.readUtf8LineStrict(1024 * 1024)
                if (line.isEmpty()) {
                    if (event.isEmpty()) continue
                    val data = event.toString().trim()
                    event.setLength(0)
                    if (data == "[DONE]") { completed = true; break }
                    val delta = parseDelta(data)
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

private class ChatRequestBody(
    private val model: String,
    private val effort: String?,
    private val messages: List<ChatTurn>,
) : RequestBody() {
    override fun contentType() = JSON_MEDIA_TYPE

    override fun writeTo(sink: BufferedSink) {
        sink.writeUtf8("{\"model\":")
        sink.writeJsonString(model)
        if (effort != null) {
            sink.writeUtf8(",\"reasoning_effort\":")
            sink.writeJsonString(effort)
        }
        sink.writeUtf8(",\"stream\":true,\"messages\":[")
        messages.forEachIndexed { i, turn ->
            if (i > 0) sink.writeByte(','.code)
            sink.writeUtf8("{\"role\":")
            sink.writeJsonString(turn.role)
            sink.writeUtf8(",\"content\":")
            if (turn.images.isEmpty()) {
                sink.writeJsonString(turn.text)
            } else {
                sink.writeUtf8("[{\"type\":\"text\",\"text\":")
                sink.writeJsonString(turn.text)
                sink.writeByte('}'.code)
                turn.images.forEach { image ->
                    sink.writeUtf8(",{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:")
                    sink.writeUtf8(image.mime)
                    sink.writeUtf8(";base64,")
                    streamBase64Image(File(image.path), sink)
                    sink.writeUtf8("\"}}")
                }
                sink.writeByte(']'.code)
            }
            sink.writeByte('}'.code)
        }
        sink.writeUtf8("]}")
    }
}

private fun streamBase64Image(file: File, sink: BufferedSink) {
    if (!file.isFile) throw IOException("图片文件已不存在")
    val nonClosingSink = object : OutputStream() {
        override fun write(b: Int) { sink.writeByte(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { sink.write(b, off, len) }
    }
    var totalRead = 0L
    val buf = ByteArray(STREAM_ENCODE_CHUNK_BYTES)
    FileInputStream(file).use { input ->
        Base64.getEncoder().wrap(nonClosingSink).use { encoder ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                totalRead += n
                if (totalRead > MAX_SINGLE_IMAGE_BYTES) throw IOException("图片超过 5 MiB")
                encoder.write(buf, 0, n)
            }
        }
    }
    if (totalRead == 0L) throw IOException("图片文件为空")
}

private fun BufferedSink.writeJsonString(value: String) {
    writeByte('"'.code)
    var chunkStart = 0
    for (i in value.indices) {
        val ch = value[i]
        val escaped = when (ch) {
            '\\' -> "\\\\"
            '"' -> "\\\""
            '\n' -> "\\n"
            '\r' -> "\\r"
            '\t' -> "\\t"
            else -> if (ch.code < 32) "\\u%04x".format(ch.code) else null
        }
        if (escaped != null) {
            if (i > chunkStart) writeUtf8(value, chunkStart, i)
            writeUtf8(escaped)
            chunkStart = i + 1
        }
    }
    if (chunkStart < value.length) writeUtf8(value, chunkStart, value.length)
    writeByte('"'.code)
}

internal data class Delta(val text: String, val reasoning: String, val finished: Boolean)
internal fun parseDelta(json: String): Delta {
    val root = Json.parse(json) as? Json.Obj ?: error("对话数据不是 JSON 对象")
    val errorNode = root.map["error"]
    if (errorNode != null && errorNode != Json.Null) {
        val detail = extractErrorNode(errorNode)
        throw IOException(if (detail.isNullOrBlank()) "服务返回流式错误" else "服务返回流式错误：$detail")
    }
    val choicesNode = root.map["choices"]
    if (choicesNode == null || choicesNode == Json.Null) return Delta("", "", false)
    val choices = choicesNode as? Json.Arr ?: error("对话数据 choices 格式错误")
    val choice = choices.items.firstOrNull()?.let { it as? Json.Obj ?: error("choice 不是对象") }
        ?: return Delta("", "", false)
    val reason = choice.map["finish_reason"]
    val finished = reason != null && reason != Json.Null
    if (finished) require(reason is Json.Str && reason.value.isNotBlank()) { "完成原因无效" }
    val deltaNode = choice.map["delta"]
    if (deltaNode == null || deltaNode == Json.Null) return Delta("", "", finished)
    val delta = deltaNode as? Json.Obj ?: error("对话数据 delta 格式错误")
    val text = when (val content = delta.map["content"]) {
        null, Json.Null -> ""
        is Json.Str -> content.value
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
    return Delta(text, reasoning, finished)
}

internal fun extractErrorMessage(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val fromJson = try {
        val obj = Json.parse(trimmed) as? Json.Obj
        obj?.let { extractErrorNode(it.map["error"]) ?: (it.map["message"] as? Json.Str)?.value }
    } catch (_: Exception) {
        null
    }
    val candidate = fromJson ?: trimmed.takeUnless { it.startsWith("<") } ?: return null
    return candidate
        .map { if (it.code < 32) ' ' else it }
        .joinToString("")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(200)
        .ifEmpty { null }
}

private fun extractErrorNode(node: Json?): String? = when (node) {
    is Json.Str -> node.value.trim().ifEmpty { null }
    is Json.Obj -> (node.map["message"] as? Json.Str)?.value?.trim()?.ifEmpty { null }
        ?: (node.map["type"] as? Json.Str)?.value?.trim()?.ifEmpty { null }
    else -> null
}

private fun formatHttpError(prefix: String, response: Response): String {
    val detail = try {
        response.body?.source()?.let { source ->
            source.request(16 * 1024)
            val chars = CharArray(4096)
            val count = source.buffer.clone().inputStream().bufferedReader(Charsets.UTF_8).use { it.read(chars) }
            if (count > 0) extractErrorMessage(String(chars, 0, count)) else null
        }
    } catch (_: Exception) {
        null
    }
    return if (detail.isNullOrBlank()) "$prefix ${response.code}" else "$prefix ${response.code}：$detail"
}

internal fun deltaText(json: String): String = parseDelta(json).text
internal fun deltaReasoning(json: String): String = parseDelta(json).reasoning
