package app.chatme.net

import app.chatme.capability.ToolCall
import app.chatme.capability.ToolRegistry
import app.chatme.core.Cap
import app.chatme.core.Json
import app.chatme.core.ListedModel
import app.chatme.core.NativeWebSearchWire
import app.chatme.core.parseModelList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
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

const val PROVIDER_OPENAI = "openai"
const val PROVIDER_ANTHROPIC = "anthropic"
const val PROVIDER_GEMINI = "gemini"
val SUPPORTED_PROVIDER_KINDS = setOf(PROVIDER_OPENAI, PROVIDER_ANTHROPIC, PROVIDER_GEMINI)

private const val ANTHROPIC_API_VERSION = "2023-06-01"
private const val ANTHROPIC_DEFAULT_MAX_TOKENS = 4096

data class ChatImage(val path: String, val mime: String)
data class ChatTurn(val role: String, val text: String, val images: List<ChatImage> = emptyList())
data class ChatOptions(
    val temperature: Float? = null,
    val topP: Float? = null,
    val maxTokens: Int? = null,
    val includeUsage: Boolean = false,
    val tools: ToolRegistry = ToolRegistry.empty,
    val rounds: List<ToolRound> = emptyList(),
    val onTool: ((ToolCall, String?) -> Unit)? = null,
    val onTools: ((List<Pair<ToolCall, String?>>) -> Unit)? = null,
    val nativeWebSearch: NativeWebSearchWire = NativeWebSearchWire.NONE,
)
data class ChatUsage(
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
) {
    val hasAny: Boolean get() = promptTokens != null || completionTokens != null
}

private val ALLOWED_IMAGE_MIMES = setOf("image/png", "image/jpeg", "image/webp", "image/gif")
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private const val MAX_IMAGES_PER_REQUEST = 4
private const val MAX_SINGLE_IMAGE_BYTES = 5L * 1024 * 1024
private const val MAX_TOTAL_IMAGE_BYTES = 12L * 1024 * 1024
private const val STREAM_ENCODE_CHUNK_BYTES = 24 * 1024

class Api(http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build()) {
    // Disallow HTTP/SSL redirects so auth headers (Authorization, x-api-key, x-goog-api-key) never leak or downgrade to cleartext.
    private val client = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val modelsHttp = client.newBuilder().callTimeout(if (http.callTimeoutMillis == 0) 30_000L else minOf(http.callTimeoutMillis.toLong(), 30_000L), TimeUnit.MILLISECONDS)
        .readTimeout(20, TimeUnit.SECONDS).build()

    suspend fun listModels(
        baseUrl: String,
        admit: suspend ((String) -> Unit) -> Unit,
        kind: String = PROVIDER_OPENAI,
    ): List<ListedModel> = withContext(Dispatchers.IO) {
        val protocol = normalizeProviderKind(kind)
        val builder = Request.Builder().url(modelsUrl(baseUrl, protocol))
        receive(modelsHttp, builder, protocol, admit) { response, _ ->
            if (!response.isSuccessful) throw IOException(formatHttpError("获取模型失败", response))
            val source = response.body?.source() ?: throw IOException("模型列表为空")
            if (source.request(2L * 1024 * 1024 + 1)) throw IOException("模型列表超过 2 MiB")
            val body = source.readUtf8()
            when (protocol) {
                PROVIDER_OPENAI -> parseModelList(body)
                PROVIDER_ANTHROPIC -> parseAnthropicModelList(body)
                PROVIDER_GEMINI -> parseGeminiModelList(body)
                else -> error("不支持的协议类型：$protocol")
            }
        }
    }

    suspend fun streamChat(
        baseUrl: String,
        admit: suspend ((String) -> Unit) -> Unit,
        model: String,
        messages: List<ChatTurn>,
        effort: String? = null,
        onReasoningDelta: (String) -> Unit = {},
        kind: String = PROVIDER_OPENAI,
        options: ChatOptions = ChatOptions(),
        onUsage: (ChatUsage) -> Unit = {},
        onDelta: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val protocol = normalizeProviderKind(kind)
        options.tools.checkActive()
        require(options.rounds.all { round -> round.entries.all { it.result.call.registry === options.tools } }) { "工具回传来源不匹配" }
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
        val requestUrl = chatUrl(baseUrl, protocol, model)
        val body: RequestBody = when (protocol) {
            PROVIDER_OPENAI -> OpenAiChatRequestBody(model, effort, options, messages)
            PROVIDER_ANTHROPIC -> AnthropicChatRequestBody(model, options, messages)
            PROVIDER_GEMINI -> GeminiChatRequestBody(options, messages)
            else -> error("不支持的协议类型：$protocol")
        }
        val builder = Request.Builder().url(requestUrl).post(body)
        val delivery = Any()
        receive(client, builder, protocol, admit, delivery) { response, active ->
            if (!response.isSuccessful) throw ReplyFailure("HTTP ${response.code}", formatHttpError("对话失败", response))
            if (response.body?.contentType()?.let { "${it.type}/${it.subtype}" } != "text/event-stream") {
                throw IOException("接口没有返回 text/event-stream")
            }
            val source = response.body!!.source()
            val full = StringBuilder()
            val fullReasoning = StringBuilder()
            val event = StringBuilder()
            var completed = false
            var failure: String? = null
            var promptTokens: Int? = null
            var completionTokens: Int? = null
            val tools = ToolStream(protocol, options.rounds.size)
            while (active() && !source.exhausted()) {
                val line = source.readUtf8LineStrict(1024 * 1024)
                if (line.isEmpty()) {
                    if (event.isEmpty()) continue
                    val data = event.toString().trim()
                    event.setLength(0)
                    if (data == "[DONE]") { completed = true; break }
                    val root = Json.parse(data, uniqueKeys = true) as? Json.Obj ?: error("对话数据不是 JSON 对象")
                    tools.accept(root)
                    val delta = when (protocol) {
                        PROVIDER_OPENAI -> parseDelta(root)
                        PROVIDER_ANTHROPIC -> parseAnthropicDelta(root)
                        PROVIDER_GEMINI -> parseGeminiDelta(root)
                        else -> error("不支持的协议类型：$protocol")
                    }
                    if (delta.promptTokens != null) promptTokens = delta.promptTokens
                    if (delta.completionTokens != null) completionTokens = delta.completionTokens
                    if (delta.finished) completed = true
                    delta.failure?.let { failure = it }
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
                    if (protocol == PROVIDER_ANTHROPIC && delta.finished) break
                } else if (line.startsWith("data:")) {
                    require(event.length + line.length <= 1024 * 1024) { "流式事件超过 1 MiB" }
                    if (event.isNotEmpty()) event.append('\n')
                    event.append(line.removePrefix("data:"))
                }
            }
            if (promptTokens != null || completionTokens != null) {
                synchronized(delivery) {
                    if (active()) onUsage(ChatUsage(promptTokens, completionTokens))
                }
            }
            failure?.let { throw ReplyFailure(it) }
            if (!completed || event.isNotEmpty()) throw ReplyFailure("回复意外中断，已保留收到的片段")
            val calls = tools.completeBatch(options.tools)
            if (calls.isNotEmpty()) {
                synchronized(delivery) {
                    if (active()) {
                        val batchHandler = options.onTools
                        if (batchHandler != null) {
                            batchHandler(calls)
                        } else {
                            val (firstCall, firstSig) = calls.first()
                            checkNotNull(options.onTool)(firstCall, firstSig)
                        }
                    }
                }
            } else if (full.isBlank() && fullReasoning.isNotBlank()) {
                throw ReplyFailure("仅收到思考过程，没有正文。可降低思考强度后重试")
            }
            full.toString()
        }
    }

    private suspend fun <T> receive(
        client: OkHttpClient, builder: Request.Builder, protocol: String,
        admit: suspend ((String) -> Unit) -> Unit, delivery: Any = Any(), read: (Response, () -> Boolean) -> T,
    ): T = coroutineScope {
        suspendCancellableCoroutine { continuation ->
            val callback = object : Callback {
                override fun onFailure(call: Call, e: IOException) { continuation.resumeWithException(e) }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use { read(it) { continuation.isActive } }
                        continuation.resume(result)
                    } catch (e: Exception) {
                        val headers = call.request().headers
                        val secret = headers["Authorization"]?.removePrefix("Bearer ") ?: headers["x-api-key"] ?: headers["x-goog-api-key"]
                        val failure = if (secret != null && e.message?.contains(secret) == true) {
                            if (e is ReplyFailure) ReplyFailure(e.summary) else IOException("服务响应无效")
                        } else e
                        continuation.resumeWithException(failure)
                    }
                }
            }
            launch {
                try {
                    admit { key ->
                        applyAuthHeaders(builder, protocol, key)
                        val call = client.newCall(builder.build())
                        continuation.invokeOnCancellation { synchronized(delivery) { call.cancel() } }
                        if (continuation.isActive) call.enqueue(callback)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    continuation.cancel(e)
                }
            }
        }
    }
}

fun normalizeProviderKind(raw: String): String {
    val kind = raw.trim().lowercase().ifEmpty { PROVIDER_OPENAI }
    require(kind in SUPPORTED_PROVIDER_KINDS) { "不支持的服务协议：$raw" }
    return kind
}

fun isLocalHttpHost(host: String): Boolean {
    val h = host.trim().lowercase().removePrefix("[").removeSuffix("]")
    if (h == "localhost" || h == "::1" || h == "0:0:0:0:0:0:0:1") return true
    if (h.contains(':')) {
        // IPv6 Unique Local Address fc00::/7 (fc.. / fd..)
        val firstBlock = h.substringBefore(':')
        return firstBlock.length == 4 &&
            (firstBlock.startsWith("fc") || firstBlock.startsWith("fd")) &&
            firstBlock.all { it in '0'..'9' || it in 'a'..'f' }
    }
    val parts = h.split('.')
    if (parts.size != 4) return false
    val octets = parts.map { part ->
        if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return false
        part.toIntOrNull()?.takeIf { it in 0..255 } ?: return false
    }
    val a = octets[0]
    val b = octets[1]
    return a == 127 || a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
}

fun isLocalHttpUrl(baseUrl: String): Boolean {
    val parsed = baseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return false
    return !parsed.isHttps && isLocalHttpHost(parsed.host)
}

fun modelsUrl(baseUrl: String, kind: String = PROVIDER_OPENAI): String {
    normalizeProviderKind(kind)
    return endpoint(baseUrl, "models")
}

fun chatUrl(baseUrl: String, kind: String = PROVIDER_OPENAI, model: String = ""): String = when (normalizeProviderKind(kind)) {
    PROVIDER_OPENAI -> endpoint(baseUrl, "chat/completions")
    PROVIDER_ANTHROPIC -> endpoint(baseUrl, "messages")
    PROVIDER_GEMINI -> {
        val cleanModel = model.trim().removePrefix("models/")
        require(
            cleanModel.isNotEmpty() &&
                !cleanModel.contains('/') &&
                !cleanModel.contains('?') &&
                !cleanModel.contains('#') &&
                !cleanModel.contains(".."),
        ) { "Gemini 模型 ID 无效" }
        val base = endpoint(baseUrl, "models/$cleanModel:streamGenerateContent").toHttpUrlOrNull()
            ?: error("接口地址无效")
        base.newBuilder().addQueryParameter("alt", "sse").build().toString()
    }
    else -> error("不支持的服务协议：$kind")
}

internal fun endpoint(baseUrl: String, path: String): String {
    val root = baseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: error("接口地址无效")
    require(root.username.isEmpty() && root.password.isEmpty() && root.query == null && root.fragment == null) {
        "接口地址不能包含凭据、查询参数或片段"
    }
    require(root.isHttps || isLocalHttpHost(root.host)) {
        "公网接口地址必须使用 HTTPS（仅本机或局域网地址允许 HTTP）"
    }
    return root.newBuilder().addPathSegments(path).build().toString()
}

private fun applyAuthHeaders(builder: Request.Builder, protocol: String, apiKey: String) {
    when (protocol) {
        PROVIDER_OPENAI -> if (apiKey.isNotEmpty()) builder.header("Authorization", "Bearer $apiKey")
        PROVIDER_ANTHROPIC -> {
            builder.header("anthropic-version", ANTHROPIC_API_VERSION)
            if (apiKey.isNotEmpty()) builder.header("x-api-key", apiKey)
        }
        PROVIDER_GEMINI -> if (apiKey.isNotEmpty()) builder.header("x-goog-api-key", apiKey)
    }
}

private class OpenAiChatRequestBody(
    private val model: String,
    private val effort: String?,
    private val options: ChatOptions,
    private val messages: List<ChatTurn>,
) : RequestBody() {
    override fun contentType() = JSON_MEDIA_TYPE

    override fun writeTo(sink: BufferedSink) {
        sink.writeUtf8("{\"model\":")
        sink.writeJsonString(model)
        if (options.includeUsage) sink.writeUtf8(",\"stream_options\":{\"include_usage\":true}")
        if (effort != null) {
            sink.writeUtf8(",\"reasoning_effort\":")
            sink.writeJsonString(effort)
        }
        options.temperature?.let { sink.writeUtf8(",\"temperature\":$it") }
        options.topP?.let { sink.writeUtf8(",\"top_p\":$it") }
        options.maxTokens?.let { sink.writeUtf8(",\"max_tokens\":$it") }
        sink.writeByte(','.code)
        sink.writeDefinition(PROVIDER_OPENAI, options.tools, options.nativeWebSearch)
        sink.writeUtf8("\"stream\":true,\"messages\":[")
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
        sink.writeRounds(PROVIDER_OPENAI, options.rounds)
        sink.writeUtf8("]}")
    }
}

private class AnthropicChatRequestBody(
    private val model: String,
    private val options: ChatOptions,
    private val messages: List<ChatTurn>,
) : RequestBody() {
    override fun contentType() = JSON_MEDIA_TYPE

    override fun writeTo(sink: BufferedSink) {
        val systemText = messages.filter { it.role == "system" && it.text.isNotBlank() }
            .joinToString("\n\n") { it.text }
        val turns = messages.filter { it.role != "system" }
        sink.writeUtf8("{\"model\":")
        sink.writeJsonString(model)
        sink.writeUtf8(",\"max_tokens\":${options.maxTokens ?: ANTHROPIC_DEFAULT_MAX_TOKENS}")
        options.temperature?.let { sink.writeUtf8(",\"temperature\":$it") }
        options.topP?.let { sink.writeUtf8(",\"top_p\":$it") }
        if (systemText.isNotEmpty()) {
            sink.writeUtf8(",\"system\":")
            sink.writeJsonString(systemText)
        }
        sink.writeByte(','.code)
        sink.writeDefinition(PROVIDER_ANTHROPIC, options.tools, options.nativeWebSearch)
        sink.writeUtf8("\"stream\":true,\"messages\":[")
        turns.forEachIndexed { i, turn ->
            if (i > 0) sink.writeByte(','.code)
            val role = if (turn.role == "assistant") "assistant" else "user"
            sink.writeUtf8("{\"role\":")
            sink.writeJsonString(role)
            sink.writeUtf8(",\"content\":")
            if (turn.images.isEmpty()) {
                sink.writeJsonString(turn.text)
            } else {
                sink.writeByte('['.code)
                var wrotePart = false
                turn.images.forEach { image ->
                    if (wrotePart) sink.writeByte(','.code)
                    wrotePart = true
                    sink.writeUtf8("{\"type\":\"image\",\"source\":{\"type\":\"base64\",\"media_type\":")
                    sink.writeJsonString(image.mime)
                    sink.writeUtf8(",\"data\":\"")
                    streamBase64Image(File(image.path), sink)
                    sink.writeUtf8("\"}}")
                }
                if (turn.text.isNotEmpty() || !wrotePart) {
                    if (wrotePart) sink.writeByte(','.code)
                    sink.writeUtf8("{\"type\":\"text\",\"text\":")
                    sink.writeJsonString(turn.text)
                    sink.writeByte('}'.code)
                }
                sink.writeByte(']'.code)
            }
            sink.writeByte('}'.code)
        }
        sink.writeRounds(PROVIDER_ANTHROPIC, options.rounds)
        sink.writeUtf8("]}")
    }
}

private class GeminiChatRequestBody(
    private val options: ChatOptions,
    private val messages: List<ChatTurn>,
) : RequestBody() {
    override fun contentType() = JSON_MEDIA_TYPE

    override fun writeTo(sink: BufferedSink) {
        val systemText = messages.filter { it.role == "system" && it.text.isNotBlank() }
            .joinToString("\n\n") { it.text }
        val turns = messages.filter { it.role != "system" }
        sink.writeByte('{'.code)
        var needComma = false
        if (systemText.isNotEmpty()) {
            sink.writeUtf8("\"systemInstruction\":{\"parts\":[{\"text\":")
            sink.writeJsonString(systemText)
            sink.writeUtf8("}]}")
            needComma = true
        }
        if (options.temperature != null || options.topP != null || options.maxTokens != null) {
            if (needComma) sink.writeByte(','.code)
            sink.writeUtf8("\"generationConfig\":{")
            var cfgComma = false
            options.temperature?.let {
                sink.writeUtf8("\"temperature\":$it")
                cfgComma = true
            }
            options.topP?.let {
                if (cfgComma) sink.writeByte(','.code)
                sink.writeUtf8("\"topP\":$it")
                cfgComma = true
            }
            options.maxTokens?.let {
                if (cfgComma) sink.writeByte(','.code)
                sink.writeUtf8("\"maxOutputTokens\":$it")
            }
            sink.writeByte('}'.code)
            needComma = true
        }
        if (needComma) sink.writeByte(','.code)
        sink.writeDefinition(PROVIDER_GEMINI, options.tools, options.nativeWebSearch)
        sink.writeUtf8("\"contents\":[")
        turns.forEachIndexed { i, turn ->
            if (i > 0) sink.writeByte(','.code)
            val role = if (turn.role == "assistant") "model" else "user"
            sink.writeUtf8("{\"role\":")
            sink.writeJsonString(role)
            sink.writeUtf8(",\"parts\":[")
            var partComma = false
            if (turn.text.isNotEmpty() || turn.images.isEmpty()) {
                sink.writeUtf8("{\"text\":")
                sink.writeJsonString(turn.text)
                sink.writeByte('}'.code)
                partComma = true
            }
            turn.images.forEach { image ->
                if (partComma) sink.writeByte(','.code)
                partComma = true
                sink.writeUtf8("{\"inlineData\":{\"mimeType\":")
                sink.writeJsonString(image.mime)
                sink.writeUtf8(",\"data\":\"")
                streamBase64Image(File(image.path), sink)
                sink.writeUtf8("\"}}")
            }
            sink.writeUtf8("]}")
        }
        sink.writeRounds(PROVIDER_GEMINI, options.rounds)
        sink.writeUtf8("]}")
    }
}

internal fun streamBase64Image(file: File, sink: BufferedSink) {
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

internal fun BufferedSink.writeJsonString(value: String) {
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

internal fun parseAnthropicModelList(json: String): List<ListedModel> {
    val root = Json.parse(json) as? Json.Obj ?: error("模型列表不是 JSON 对象")
    val data = root.map["data"] as? Json.Arr ?: error("模型列表缺少 data")
    val ids = HashSet<String>()
    return data.items.map { item ->
        val obj = item as? Json.Obj ?: error("模型条目不是对象")
        val id = (obj.map["id"] as? Json.Str)?.value?.trim() ?: error("模型缺少 id")
        require(id.isNotEmpty() && ids.add(id)) { "模型 id 为空或重复" }
        val display = (obj.map["display_name"] as? Json.Str)?.value?.trim()?.ifEmpty { null }
            ?: (obj.map["name"] as? Json.Str)?.value?.trim()?.ifEmpty { null }
            ?: id
        ListedModel(id = id, displayName = display, vision = Cap.UNKNOWN, contextWindow = null, maxOutput = null)
    }
}

internal fun parseGeminiModelList(json: String): List<ListedModel> {
    val root = Json.parse(json) as? Json.Obj ?: error("模型列表不是 JSON 对象")
    val models = root.map["models"] as? Json.Arr ?: error("模型列表缺少 models")
    val ids = HashSet<String>()
    return models.items.mapNotNull { item ->
        val obj = item as? Json.Obj ?: error("模型条目不是对象")
        val methods = (obj.map["supportedGenerationMethods"] as? Json.Arr)?.items
            ?.mapNotNull { (it as? Json.Str)?.value }
        if (methods != null && "generateContent" !in methods) return@mapNotNull null
        val rawName = (obj.map["name"] as? Json.Str)?.value?.trim() ?: error("模型缺少 name")
        val id = rawName.removePrefix("models/").trim()
        require(id.isNotEmpty() && ids.add(id)) { "模型 id 为空或重复" }
        val display = (obj.map["displayName"] as? Json.Str)?.value?.trim()?.ifEmpty { null } ?: id
        val ctx = (obj.map["inputTokenLimit"] as? Json.Num)?.value?.toInt()?.takeIf { it > 0 }
        val maxOut = (obj.map["outputTokenLimit"] as? Json.Num)?.value?.toInt()?.takeIf { it > 0 }
        ListedModel(id = id, displayName = display, vision = Cap.UNKNOWN, contextWindow = ctx, maxOutput = maxOut)
    }
}

// Only persist a local summary; provider error details can echo request data.
internal class ReplyFailure(val summary: String, detail: String = summary) : IOException(detail)

internal data class Delta(
    val text: String,
    val reasoning: String,
    val finished: Boolean,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val failure: String? = null,
)

private fun Json.Obj.optionalNonNegInt(key: String): Int? =
    (map[key] as? Json.Num)?.value?.toInt()?.takeIf { it >= 0 }

internal fun parseDelta(json: String) = parseDelta(Json.parse(json) as? Json.Obj ?: error("对话数据不是 JSON 对象"))

private fun parseDelta(root: Json.Obj): Delta {
    val errorNode = root.map["error"]
    if (errorNode != null && errorNode != Json.Null) {
        val detail = extractErrorNode(errorNode)
        throw ReplyFailure("服务返回流式错误", if (detail.isNullOrBlank()) "服务返回流式错误" else "服务返回流式错误：$detail")
    }
    val usageObj = root.map["usage"] as? Json.Obj
    val promptTokens = usageObj?.optionalNonNegInt("prompt_tokens")
        ?: usageObj?.optionalNonNegInt("input_tokens")
    val completionTokens = usageObj?.optionalNonNegInt("completion_tokens")
        ?: usageObj?.optionalNonNegInt("output_tokens")

    val choicesNode = root.map["choices"]
    if (choicesNode == null || choicesNode == Json.Null) {
        return Delta("", "", false, promptTokens, completionTokens)
    }
    val choices = choicesNode as? Json.Arr ?: error("对话数据 choices 格式错误")
    val choice = choices.items.firstOrNull()?.let { it as? Json.Obj ?: error("choice 不是对象") }
        ?: return Delta("", "", false, promptTokens, completionTokens)
    val reason = choice.map["finish_reason"]
    val finished = reason != null && reason != Json.Null
    if (finished) require(reason is Json.Str && reason.value.isNotBlank()) { "完成原因无效" }
    val failure = when ((reason as? Json.Str)?.value) {
        "length" -> "已达输出长度上限。可降低思考强度或提高输出上限"
        "content_filter" -> "服务端过滤了回复"
        "insufficient_system_resource" -> "服务端资源不足，请稍后重试"
        else -> null
    }
    val deltaNode = choice.map["delta"]
    if (deltaNode == null || deltaNode == Json.Null) {
        return Delta("", "", finished, promptTokens, completionTokens, failure)
    }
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
    return Delta(text, reasoning, finished, promptTokens, completionTokens, failure)
}

internal fun parseAnthropicDelta(json: String) = parseAnthropicDelta(Json.parse(json) as Json.Obj)

private fun parseAnthropicDelta(root: Json.Obj): Delta {
    val type = (root.map["type"] as? Json.Str)?.value ?: ""
    if (type == "error" || (root.map["error"] != null && root.map["error"] != Json.Null)) {
        val detail = extractErrorNode(root.map["error"])
        throw IOException(if (detail.isNullOrBlank()) "服务返回流式错误" else "服务返回流式错误：$detail")
    }
    return when (type) {
        "message_start" -> {
            val usage = (root.map["message"] as? Json.Obj)?.map?.get("usage") as? Json.Obj
            Delta("", "", false, promptTokens = usage?.optionalNonNegInt("input_tokens"))
        }
        "content_block_delta" -> {
            val delta = root.map["delta"] as? Json.Obj ?: return Delta("", "", false)
            when ((delta.map["type"] as? Json.Str)?.value) {
                "text_delta" -> Delta((delta.map["text"] as? Json.Str)?.value.orEmpty(), "", false)
                "thinking_delta" -> Delta("", (delta.map["thinking"] as? Json.Str)?.value.orEmpty(), false)
                else -> Delta("", "", false)
            }
        }
        "message_delta" -> {
            val usage = root.map["usage"] as? Json.Obj
            Delta("", "", false, completionTokens = usage?.optionalNonNegInt("output_tokens"))
        }
        "message_stop" -> Delta("", "", true)
        else -> Delta("", "", false)
    }
}

internal fun parseGeminiDelta(json: String) = parseGeminiDelta(Json.parse(json) as Json.Obj)

private fun parseGeminiDelta(root: Json.Obj): Delta {
    val errorNode = root.map["error"]
    if (errorNode != null && errorNode != Json.Null) {
        val detail = extractErrorNode(errorNode)
        throw IOException(if (detail.isNullOrBlank()) "服务返回流式错误" else "服务返回流式错误：$detail")
    }
    val usage = root.map["usageMetadata"] as? Json.Obj
    val promptTokens = usage?.optionalNonNegInt("promptTokenCount")
    val completionTokens = usage?.optionalNonNegInt("candidatesTokenCount")
    val candidates = root.map["candidates"] as? Json.Arr
        ?: return Delta("", "", false, promptTokens, completionTokens)
    val first = candidates.items.firstOrNull() as? Json.Obj
        ?: return Delta("", "", false, promptTokens, completionTokens)
    val finishReason = first.map["finishReason"]
    val finished = finishReason is Json.Str && finishReason.value.isNotBlank()
    val parts = ((first.map["content"] as? Json.Obj)?.map?.get("parts") as? Json.Arr)?.items.orEmpty()
    val text = StringBuilder()
    val reasoning = StringBuilder()
    parts.forEach { part ->
        val obj = part as? Json.Obj ?: return@forEach
        val chunk = (obj.map["text"] as? Json.Str)?.value.orEmpty()
        if (chunk.isEmpty()) return@forEach
        val isThought = (obj.map["thought"] as? Json.Bool)?.value == true
        if (isThought) reasoning.append(chunk) else text.append(chunk)
    }
    return Delta(text.toString(), reasoning.toString(), finished, promptTokens, completionTokens)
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
