package app.chatme.core

import java.net.URI
import java.net.URISyntaxException

/** Supported optional third-party web search API backends configured in advanced settings. */
enum class WebSearchBackend(
    val id: String,
    val label: String,
    val requiresSecret: Boolean,
    val defaultEndpoint: String,
) {
    NONE("none", "未配置", false, ""),
    TAVILY("tavily", "Tavily", true, "https://api.tavily.com/search"),
    SERPER("serper", "Serper", true, "https://google.serper.dev/search"),
    SEARXNG("searxng", "SearXNG", false, "");

    companion object {
        fun fromId(raw: String?): WebSearchBackend {
            val normalized = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.id == normalized } ?: NONE
        }
    }
}

/** Protocol-level wire encoding for provider-native web search pass-through. */
enum class NativeWebSearchWire {
    NONE,
    GEMINI_GOOGLE_SEARCH,
    ANTHROPIC_WEB_SEARCH,
    OPENAI_WEB_SEARCH_OPTIONS,
    OPENROUTER_WEB_PLUGIN,
}

/** Non-secret web search settings persisted in AppSettingEntity (API keys live strictly in Keys). */
data class WebSearchConfig(
    val nativeWebSearch: Boolean = true,
    val backend: WebSearchBackend = WebSearchBackend.NONE,
    val endpoint: String = "",
    val autoAllowReadNetwork: Boolean = false,
) {
    val resolvedEndpoint: String
        get() = endpoint.trim().ifEmpty { backend.defaultEndpoint }

    fun isSearchApiReady(hasSecret: Boolean): Boolean =
        backend != WebSearchBackend.NONE &&
            resolvedEndpoint.isNotBlank() &&
            (!backend.requiresSecret || hasSecret)

    companion object {
        fun parse(
            nativeWebSearch: Boolean,
            backendId: String,
            rawEndpoint: String,
            autoAllowReadNetwork: Boolean = false,
        ): WebSearchConfig {
            val backend = WebSearchBackend.fromId(backendId)
            val trimmed = rawEndpoint.trim()
            val validatedEndpoint = when (backend) {
                WebSearchBackend.NONE -> ""
                WebSearchBackend.SEARXNG -> {
                    require(trimmed.isNotEmpty()) { "SearXNG 必须填写公网 HTTPS 地址" }
                    validatePublicHttpsUrl(trimmed)
                }
                WebSearchBackend.TAVILY, WebSearchBackend.SERPER -> {
                    if (trimmed.isEmpty()) "" else validatePublicHttpsUrl(trimmed)
                }
            }
            return WebSearchConfig(
                nativeWebSearch = nativeWebSearch,
                backend = backend,
                endpoint = validatedEndpoint,
                autoAllowReadNetwork = autoAllowReadNetwork,
            )
        }
    }
}

/** Single normalized web search result returned to the model. */
data class WebSearchResult(
    val title: String,
    val url: String,
    val snippet: String,
)

/** Readable text extracted from an HTML document. */
data class ExtractedWebPage(
    val title: String,
    val description: String,
    val content: String,
    val truncated: Boolean,
)

private val BLOCKED_HOST_SUFFIXES = listOf(
    ".localhost",
    ".local",
    ".internal",
    ".localdomain",
    ".home.arpa",
    ".arpa",
    ".lan",
)

private val BLOCKED_EXACT_HOSTS = setOf(
    "localhost",
    "metadata.google.internal",
    "metadata",
    "instance-data",
)

/**
 * Validates that [raw] is a public HTTPS URL without embedded credentials,
 * rejecting non-HTTPS schemes, localhost/internal suffixes, single-label hosts,
 * and non-public IP literals to defend against SSRF.
 */
fun validatePublicHttpsUrl(raw: String): String {
    val trimmed = raw.trim()
    require(trimmed.isNotEmpty() && trimmed.length <= 2048) { "网址为空或过长" }
    require(trimmed.none { it.code < 32 || it.isWhitespace() }) { "网址包含非法空白或控制字符" }
    val uri = try {
        URI(trimmed)
    } catch (_: URISyntaxException) {
        throw IllegalArgumentException("网址格式无效")
    }
    require(uri.scheme?.lowercase() == "https") { "仅允许访问公网 HTTPS 网址" }
    require(uri.rawUserInfo == null) { "网址不能包含账号或密码凭据" }
    val rawHost = uri.host?.trim()?.lowercase() ?: throw IllegalArgumentException("网址缺少有效主机名")
    val host = rawHost.removePrefix("[").removeSuffix("]").trimEnd('.')
    require(host.isNotEmpty()) { "网址缺少有效主机名" }
    require(host !in BLOCKED_EXACT_HOSTS && BLOCKED_HOST_SUFFIXES.none { host.endsWith(it) }) {
        "禁止访问本机或内网域名"
    }
    if (looksLikeIpLiteral(host)) {
        require(isPublicIpAddress(host)) { "禁止访问内网、回环或保留 IP 地址" }
    } else {
        require('.' in host) { "仅允许访问包含完整域名的公网地址" }
    }
    val port = uri.port
    require(port == -1 || port in 1..65535) { "端口无效" }
    val rebuilt = URI(
        "https",
        null,
        uri.host,
        port,
        uri.rawPath?.ifEmpty { "/" } ?: "/",
        uri.rawQuery,
        null,
    )
    return rebuilt.toASCIIString()
}

private fun looksLikeIpLiteral(host: String): Boolean {
    if (':' in host) return true
    if (host.all { it.isDigit() || it == '.' }) return true
    if (host.startsWith("0x") && host.substring(2).all { it.isDigit() || it in 'a'..'f' }) return true
    return false
}

/**
 * Returns true strictly for globally routable unicast IPv4/IPv6 addresses.
 * Rejects loopback, RFC1918 private, CGNAT (100.64/10), link-local/cloud metadata (169.254/16),
 * multicast, unspecified, documentation, benchmark, reserved, and IPv6 ULA/link-local/mapped-private ranges.
 */
fun isPublicIpAddress(rawIp: String): Boolean {
    val clean = rawIp.trim().lowercase().removePrefix("[").removeSuffix("]").substringBefore('%')
    if (clean.isEmpty()) return false
    return if (':' in clean) isPublicIpv6(clean) else isPublicIpv4(clean)
}

private fun isPublicIpv4(ip: String): Boolean {
    val parts = ip.split('.')
    if (parts.size != 4) return false
    val octets = IntArray(4)
    for (i in 0 until 4) {
        val part = parts[i]
        if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return false
        if (part.length > 1 && part.startsWith('0')) return false
        val value = part.toIntOrNull() ?: return false
        if (value !in 0..255) return false
        octets[i] = value
    }
    val a = octets[0]
    val b = octets[1]
    val c = octets[2]
    if (a == 0) return false // 0.0.0.0/8 unspecified
    if (a == 10) return false // 10.0.0.0/8 RFC1918
    if (a == 100 && b in 64..127) return false // 100.64.0.0/10 CGNAT
    if (a == 127) return false // 127.0.0.0/8 loopback
    if (a == 169 && b == 254) return false // 169.254.0.0/16 link-local & cloud metadata
    if (a == 172 && b in 16..31) return false // 172.16.0.0/12 RFC1918
    if (a == 192 && b == 0 && c == 0) return false // 192.0.0.0/24 IETF protocol assignments
    if (a == 192 && b == 0 && c == 2) return false // 192.0.2.0/24 TEST-NET-1
    if (a == 192 && b == 168) return false // 192.168.0.0/16 RFC1918
    if (a == 198 && b in 18..19) return false // 198.18.0.0/15 benchmarking
    if (a == 198 && b == 51 && c == 100) return false // 198.51.100.0/24 TEST-NET-2
    if (a == 203 && b == 0 && c == 113) return false // 203.0.113.0/24 TEST-NET-3
    if (a >= 224) return false // 224.0.0.0/4 multicast + 240.0.0.0/4 reserved/broadcast
    return true
}

private fun isPublicIpv6(ip: String): Boolean {
    val bytes = parseIpv6Bytes(ip) ?: return false
    val allZero = bytes.all { it.toInt() == 0 }
    if (allZero) return false // ::
    val isLoopback = (0 until 15).all { bytes[it].toInt() == 0 } && bytes[15].toInt() == 1
    if (isLoopback) return false // ::1
    val b0 = bytes[0].toInt() and 0xFF
    val b1 = bytes[1].toInt() and 0xFF
    if ((b0 and 0xFE) == 0xFC) return false // fc00::/7 ULA
    if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return false // fe80::/10 link-local
    if (b0 == 0xFE && (b1 and 0xC0) == 0xC0) return false // fec0::/10 deprecated site-local
    if (b0 == 0xFF) return false // ff00::/8 multicast
    if (b0 == 0x20 && b1 == 0x01 && (bytes[2].toInt() and 0xFF) == 0x0D && (bytes[3].toInt() and 0xFF) == 0xB8) {
        return false // 2001:db8::/32 documentation
    }
    // IPv4-mapped ::ffff:a.b.c.d or IPv4-compatible ::a.b.c.d
    val prefixZero = (0 until 10).all { bytes[it].toInt() == 0 }
    val isMapped = prefixZero && (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF
    val isCompat = prefixZero && bytes[10].toInt() == 0 && bytes[11].toInt() == 0
    if (isMapped || isCompat) {
        val v4 = "${bytes[12].toInt() and 0xFF}.${bytes[13].toInt() and 0xFF}.${bytes[14].toInt() and 0xFF}.${bytes[15].toInt() and 0xFF}"
        return isPublicIpv4(v4)
    }
    // Only allow global unicast 2000::/3
    return (b0 and 0xE0) == 0x20
}

private fun parseIpv6Bytes(ip: String): ByteArray? {
    val halves = ip.split("::")
    if (halves.size > 2) return null
    fun parseSide(side: String): List<Int>? {
        if (side.isEmpty()) return emptyList()
        val rawParts = side.split(':')
        val groups = mutableListOf<Int>()
        for ((idx, part) in rawParts.withIndex()) {
            if ('.' in part) {
                if (idx != rawParts.lastIndex) return null
                val v4 = part.split('.')
                if (v4.size != 4) return null
                val octets = v4.map { o ->
                    if (o.isEmpty() || o.length > 3 || !o.all { it.isDigit() }) return null
                    o.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
                }
                groups += (octets[0] shl 8) or octets[1]
                groups += (octets[2] shl 8) or octets[3]
            } else {
                if (part.isEmpty() || part.length > 4 || !part.all { it in '0'..'9' || it in 'a'..'f' }) return null
                groups += part.toInt(16)
            }
        }
        return groups
    }
    val left = parseSide(halves[0]) ?: return null
    val right = if (halves.size == 2) parseSide(halves[1]) ?: return null else emptyList()
    val total = left.size + right.size
    if (halves.size == 1 && total != 8) return null
    if (halves.size == 2 && total >= 8) return null
    val missing = 8 - total
    val full = ArrayList<Int>(8)
    full.addAll(left)
    repeat(missing) { full.add(0) }
    full.addAll(right)
    val bytes = ByteArray(16)
    for (i in 0 until 8) {
        bytes[i * 2] = ((full[i] ushr 8) and 0xFF).toByte()
        bytes[i * 2 + 1] = (full[i] and 0xFF).toByte()
    }
    return bytes
}

private val URL_CANDIDATE_REGEX = Regex("""https://[A-Za-z0-9._~:/?#\[\]@!$&'()*+,;=%-]+""", RegexOption.IGNORE_CASE)
private val TRAILING_URL_PUNCT = setOf('.', ',', ';', ':', '!', '?', ')', ']', '}')

/** Extracts deduplicated valid public HTTPS URLs from free-form text or shared content. */
fun extractPublicHttpsUrls(text: String, limit: Int = 5): List<String> {
    if (text.isBlank() || limit <= 0) return emptyList()
    val found = LinkedHashSet<String>()
    for (match in URL_CANDIDATE_REGEX.findAll(text)) {
        var candidate = match.value
        while (candidate.isNotEmpty() && candidate.last() in TRAILING_URL_PUNCT) {
            candidate = candidate.dropLast(1)
        }
        runCatching { validatePublicHttpsUrl(candidate) }.getOrNull()?.let { valid ->
            found += valid
            if (found.size >= limit) return found.toList()
        }
    }
    return found.toList()
}

/**
 * Determines whether native provider web search should be passed through on the wire.
 * Generic OpenAI-compatible endpoints (DeepSeek, SiliconFlow, Ollama, custom relays) are kept
 * at [NativeWebSearchWire.NONE] so unsupported fields never trigger HTTP 400 errors.
 */
fun resolveNativeWebSearchWire(
    protocolKind: String,
    baseUrl: String,
    modelRemoteId: String,
    enabled: Boolean,
): NativeWebSearchWire {
    if (!enabled) return NativeWebSearchWire.NONE
    val kind = protocolKind.trim().lowercase()
    return when (kind) {
        PROVIDER_KIND_GEMINI -> NativeWebSearchWire.GEMINI_GOOGLE_SEARCH
        PROVIDER_KIND_ANTHROPIC -> NativeWebSearchWire.ANTHROPIC_WEB_SEARCH
        PROVIDER_KIND_OPENAI -> {
            val host = runCatching { URI(baseUrl.trim()).host?.lowercase().orEmpty() }.getOrDefault("")
            val model = modelRemoteId.trim().lowercase()
            when {
                host == "openrouter.ai" || host.endsWith(".openrouter.ai") ->
                    NativeWebSearchWire.OPENROUTER_WEB_PLUGIN
                (host == "api.openai.com" || host.endsWith(".openai.com")) &&
                    (model.contains("search-preview") || model.contains("-search")) ->
                    NativeWebSearchWire.OPENAI_WEB_SEARCH_OPTIONS
                else -> NativeWebSearchWire.NONE
            }
        }
        else -> NativeWebSearchWire.NONE
    }
}

private val HTML_COMMENT_REGEX = Regex("""<!--[\s\S]*?-->""")
private val STRIP_BLOCKS_REGEX = Regex(
    """<(script|style|noscript|svg|iframe|canvas|template|nav|header|footer|aside)\b[^>]*>[\s\S]*?</\1\s*>""",
    setOf(RegexOption.IGNORE_CASE),
)
private val TITLE_REGEX = Regex("""<title\b[^>]*>([\s\S]*?)</title\s*>""", RegexOption.IGNORE_CASE)
private val META_TAG_REGEX = Regex("""<meta\b[^>]*>""", RegexOption.IGNORE_CASE)
private val META_NAME_REGEX = Regex("""\b(?:name|property)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
private val META_CONTENT_REGEX = Regex("""\bcontent\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
private val ARTICLE_REGEX = Regex("""<article\b[^>]*>([\s\S]*?)</article\s*>""", RegexOption.IGNORE_CASE)
private val MAIN_REGEX = Regex("""<main\b[^>]*>([\s\S]*?)</main\s*>""", RegexOption.IGNORE_CASE)
private val BODY_REGEX = Regex("""<body\b[^>]*>([\s\S]*?)</body\s*>""", RegexOption.IGNORE_CASE)
private val BLOCK_BREAK_REGEX = Regex(
    """<\s*(?:br\s*/?|/\s*(?:p|div|li|tr|h[1-6]|section|article|blockquote|pre|dt|dd))\s*>""",
    RegexOption.IGNORE_CASE,
)
private val ANY_TAG_REGEX = Regex("""<[^>]+>""")
private val HTML_ENTITY_REGEX = Regex("""&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);""")

/** Extracts title, meta description, and cleaned readable text from an HTML page. */
fun extractReadableHtml(html: String, maxChars: Int = 5500): ExtractedWebPage {
    val limit = maxChars.coerceIn(200, 7000)
    val noComments = HTML_COMMENT_REGEX.replace(html, " ")
    val title = TITLE_REGEX.find(noComments)?.groupValues?.get(1)
        ?.let { normalizeInlineText(decodeHtmlEntities(ANY_TAG_REGEX.replace(it, " "))) }
        .orEmpty()
        .take(200)
    val description = extractMetaDescription(noComments).take(400)

    val cleanedDom = STRIP_BLOCKS_REGEX.replace(noComments, "\n")
    val preferred = ARTICLE_REGEX.find(cleanedDom)?.groupValues?.get(1)?.let(::htmlFragmentToText)
        ?.takeIf { it.length >= 120 }
        ?: MAIN_REGEX.find(cleanedDom)?.groupValues?.get(1)?.let(::htmlFragmentToText)
            ?.takeIf { it.length >= 120 }
        ?: BODY_REGEX.find(cleanedDom)?.groupValues?.get(1)?.let(::htmlFragmentToText)
        ?: htmlFragmentToText(cleanedDom)

    val truncated = preferred.length > limit
    val content = if (truncated) preferred.take(limit).trimEnd() else preferred
    return ExtractedWebPage(
        title = title,
        description = description,
        content = content,
        truncated = truncated,
    )
}

private fun extractMetaDescription(html: String): String {
    for (match in META_TAG_REGEX.findAll(html)) {
        val tag = match.value
        val name = META_NAME_REGEX.find(tag)?.groupValues?.get(1)?.lowercase() ?: continue
        if (name == "description" || name == "og:description" || name == "twitter:description") {
            val content = META_CONTENT_REGEX.find(tag)?.groupValues?.get(1) ?: continue
            val clean = normalizeInlineText(decodeHtmlEntities(content))
            if (clean.isNotEmpty()) return clean
        }
    }
    return ""
}

private fun htmlFragmentToText(fragment: String): String {
    val withBreaks = BLOCK_BREAK_REGEX.replace(fragment, "\n")
    val withoutTags = ANY_TAG_REGEX.replace(withBreaks, " ")
    val decoded = decodeHtmlEntities(withoutTags)
    val lines = decoded.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        .map { normalizeInlineText(it) }
    val out = StringBuilder()
    var lastBlank = true
    for (line in lines) {
        if (line.isEmpty()) {
            if (!lastBlank && out.isNotEmpty()) {
                out.append('\n')
                lastBlank = true
            }
        } else {
            if (out.isNotEmpty()) out.append('\n')
            out.append(line)
            lastBlank = false
        }
    }
    return out.toString().trim()
}

private fun normalizeInlineText(raw: String): String =
    raw.replace(Regex("""[ \t\u00A0\u200B]+"""), " ").trim()

internal fun decodeHtmlEntities(input: String): String = HTML_ENTITY_REGEX.replace(input) { match ->
    val token = match.groupValues[1]
    when {
        token.equals("amp", ignoreCase = true) -> "&"
        token.equals("lt", ignoreCase = true) -> "<"
        token.equals("gt", ignoreCase = true) -> ">"
        token.equals("quot", ignoreCase = true) -> "\""
        token.equals("apos", ignoreCase = true) -> "'"
        token.equals("nbsp", ignoreCase = true) -> " "
        token.equals("mdash", ignoreCase = true) -> "—"
        token.equals("ndash", ignoreCase = true) -> "–"
        token.equals("hellip", ignoreCase = true) -> "…"
        token.startsWith("#x", ignoreCase = true) -> {
            val cp = token.substring(2).toIntOrNull(16)
            if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else match.value
        }
        token.startsWith("#") -> {
            val cp = token.substring(1).toIntOrNull()
            if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else match.value
        }
        else -> match.value
    }
}

/** Parses Tavily `/search` JSON response into normalized [WebSearchResult] entries. */
fun parseTavilyResults(json: String, maxResults: Int = 5): List<WebSearchResult> {
    val root = Json.parse(json) as? Json.Obj ?: error("Tavily 返回格式无效")
    val items = (root.map["results"] as? Json.Arr)?.items.orEmpty()
    return items.mapNotNull { item ->
        val obj = item as? Json.Obj ?: return@mapNotNull null
        val url = (obj.map["url"] as? Json.Str)?.value?.trim().orEmpty()
        if (url.isEmpty()) return@mapNotNull null
        val title = (obj.map["title"] as? Json.Str)?.value?.trim().orEmpty().ifEmpty { url }
        val snippet = (obj.map["content"] as? Json.Str)?.value?.trim().orEmpty()
        WebSearchResult(title.take(180), url.take(512), normalizeInlineText(snippet).take(400))
    }.take(maxResults.coerceIn(1, 10))
}

/** Parses Serper `/search` JSON response into normalized [WebSearchResult] entries. */
fun parseSerperResults(json: String, maxResults: Int = 5): List<WebSearchResult> {
    val root = Json.parse(json) as? Json.Obj ?: error("Serper 返回格式无效")
    val items = (root.map["organic"] as? Json.Arr)?.items.orEmpty()
    return items.mapNotNull { item ->
        val obj = item as? Json.Obj ?: return@mapNotNull null
        val url = (obj.map["link"] as? Json.Str)?.value?.trim().orEmpty()
        if (url.isEmpty()) return@mapNotNull null
        val title = (obj.map["title"] as? Json.Str)?.value?.trim().orEmpty().ifEmpty { url }
        val snippet = (obj.map["snippet"] as? Json.Str)?.value?.trim().orEmpty()
        WebSearchResult(title.take(180), url.take(512), normalizeInlineText(snippet).take(400))
    }.take(maxResults.coerceIn(1, 10))
}

/** Parses SearXNG `format=json` response into normalized [WebSearchResult] entries. */
fun parseSearxngResults(json: String, maxResults: Int = 5): List<WebSearchResult> {
    val root = Json.parse(json) as? Json.Obj ?: error("SearXNG 返回格式无效")
    val items = (root.map["results"] as? Json.Arr)?.items.orEmpty()
    return items.mapNotNull { item ->
        val obj = item as? Json.Obj ?: return@mapNotNull null
        val url = (obj.map["url"] as? Json.Str)?.value?.trim().orEmpty()
        if (url.isEmpty()) return@mapNotNull null
        val title = (obj.map["title"] as? Json.Str)?.value?.trim().orEmpty().ifEmpty { url }
        val snippet = (obj.map["content"] as? Json.Str)?.value?.trim().orEmpty()
        WebSearchResult(title.take(180), url.take(512), normalizeInlineText(snippet).take(400))
    }.take(maxResults.coerceIn(1, 10))
}
