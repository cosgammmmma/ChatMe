package app.chatme.core

import java.net.URI
import java.net.URISyntaxException

const val PROVIDER_KIND_OPENAI = "openai"
const val PROVIDER_KIND_ANTHROPIC = "anthropic"
const val PROVIDER_KIND_GEMINI = "gemini"

/**
 * Built-in provider preset with default endpoint, wire protocol, local keyless hint,
 * and priority-ordered preferred chat model IDs/prefixes.
 */
data class ProviderPreset(
    val id: String,
    val label: String,
    val defaultName: String,
    val baseUrl: String,
    val kind: String = PROVIDER_KIND_OPENAI,
    val allowsLocalNoKey: Boolean = false,
    val isCustom: Boolean = false,
    val core: Boolean = false,
    val preferredModels: List<String> = emptyList(),
)

object ProviderPresets {
    private val TOKEN_SPLIT = Regex("[^a-z0-9]+")

    private val NON_CHAT_TOKENS = setOf(
        "embedding", "embeddings", "embed",
        "rerank", "reranker", "reranking",
        "tts", "whisper", "transcribe", "transcription", "asr", "stt",
        "audio", "speech", "realtime", "voice",
        "dall", "dalle", "imagen", "image", "images", "flux", "sdxl", "sd3", "diffusion", "kolors", "cogview", "wanx", "recraft", "ideogram",
        "sora", "veo", "video", "kling",
        "moderation", "guard", "shieldgemma",
        "ocr", "bge", "m3e", "bce", "aqa",
        "davinci", "babbage", "curie", "ada",
    )

    private val NON_CHAT_SUBSTRINGS = listOf(
        "embed", "rerank", "whisper", "transcrib", "cosyvoice", "sensevoice",
        "funaudio", "paraformer", "kokoro", "moderation", "imagen", "diffusion",
        "dall-e", "dalle", "text-to-speech", "speech-to-text",
    )

    private val SECONDARY_VARIANT_TOKENS = setOf(
        "mini", "lite", "nano", "preview", "exp", "experimental", "beta", "alpha", "coder", "search",
    )

    private val GENERIC_PREFERRED_MODELS = listOf(
        "deepseek-chat",
        "deepseek-v3",
        "gpt-4.1",
        "gpt-4o",
        "claude-sonnet-4",
        "claude-3-7-sonnet",
        "claude-3-5-sonnet",
        "claude-3.5-sonnet",
        "gemini-2.5-flash",
        "gemini-2.5-pro",
        "qwen-plus",
        "qwen3",
        "qwen2.5",
        "gpt-4.1-mini",
        "gpt-4o-mini",
    )

    val all: List<ProviderPreset> = listOf(
        // Core presets pinned at top
        ProviderPreset(
            id = "deepseek",
            label = "DeepSeek",
            defaultName = "DeepSeek",
            baseUrl = "https://api.deepseek.com",
            kind = PROVIDER_KIND_OPENAI,
            core = true,
            preferredModels = listOf("deepseek-chat", "deepseek-reasoner"),
        ),
        ProviderPreset(
            id = "openai",
            label = "OpenAI",
            defaultName = "OpenAI",
            baseUrl = "https://api.openai.com/v1",
            kind = PROVIDER_KIND_OPENAI,
            core = true,
            preferredModels = listOf("gpt-4.1", "gpt-4o", "gpt-5", "gpt-4.1-mini", "gpt-4o-mini", "o4-mini", "o3"),
        ),
        ProviderPreset(
            id = "anthropic",
            label = "Anthropic (Claude)",
            defaultName = "Claude",
            baseUrl = "https://api.anthropic.com/v1",
            kind = PROVIDER_KIND_ANTHROPIC,
            core = true,
            preferredModels = listOf("claude-sonnet-4", "claude-3-7-sonnet", "claude-3-5-sonnet", "claude-opus-4", "claude-haiku-4", "claude-3-5-haiku"),
        ),
        ProviderPreset(
            id = "gemini",
            label = "Gemini",
            defaultName = "Gemini",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            kind = PROVIDER_KIND_GEMINI,
            core = true,
            preferredModels = listOf("gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash", "gemini-1.5-pro", "gemini-1.5-flash"),
        ),
        ProviderPreset(
            id = "siliconflow",
            label = "硅基流动 (SiliconFlow)",
            defaultName = "硅基流动",
            baseUrl = "https://api.siliconflow.cn/v1",
            kind = PROVIDER_KIND_OPENAI,
            core = true,
            preferredModels = listOf(
                "deepseek-ai/DeepSeek-V3",
                "deepseek-ai/DeepSeek-R1",
                "Qwen/Qwen3-32B",
                "Qwen/Qwen2.5-72B-Instruct",
                "Qwen/Qwen2.5-7B-Instruct",
            ),
        ),
        ProviderPreset(
            id = "openrouter",
            label = "OpenRouter",
            defaultName = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            kind = PROVIDER_KIND_OPENAI,
            core = true,
            preferredModels = listOf(
                "anthropic/claude-sonnet-4",
                "anthropic/claude-3.5-sonnet",
                "openai/gpt-4.1",
                "openai/gpt-4o",
                "google/gemini-2.5-flash",
                "deepseek/deepseek-chat",
                "openrouter/auto",
            ),
        ),
        ProviderPreset(
            id = "ollama",
            label = "Ollama (本地)",
            defaultName = "Ollama",
            baseUrl = "http://127.0.0.1:11434/v1",
            kind = PROVIDER_KIND_OPENAI,
            allowsLocalNoKey = true,
            core = true,
            preferredModels = listOf("qwen3", "qwen2.5", "deepseek-r1", "llama3.3", "llama3.2", "llama3.1", "gemma3", "gemma2", "mistral"),
        ),
        ProviderPreset(
            id = "lmstudio",
            label = "LM Studio (本地)",
            defaultName = "LM Studio",
            baseUrl = "http://127.0.0.1:1234/v1",
            kind = PROVIDER_KIND_OPENAI,
            allowsLocalNoKey = true,
            core = true,
            preferredModels = listOf("qwen3", "qwen2.5", "deepseek-r1", "llama-3.3", "llama-3.2", "llama-3.1", "gemma-3", "mistral"),
        ),
        // Custom OpenAI-compatible third-party entry
        ProviderPreset(
            id = "custom-openai",
            label = "第三方 OpenAI 兼容（自定义）",
            defaultName = "",
            baseUrl = "",
            kind = PROVIDER_KIND_OPENAI,
            isCustom = true,
        ),
        // Preserved additional compatible presets
        ProviderPreset(
            id = "kimi",
            label = "Kimi",
            defaultName = "Kimi",
            baseUrl = "https://api.moonshot.cn/v1",
            kind = PROVIDER_KIND_OPENAI,
            preferredModels = listOf("kimi-k2", "moonshot-v1-auto", "moonshot-v1-32k", "moonshot-v1-8k"),
        ),
        ProviderPreset(
            id = "zhipu",
            label = "智谱",
            defaultName = "智谱",
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            kind = PROVIDER_KIND_OPENAI,
            preferredModels = listOf("glm-4.5", "glm-4-plus", "glm-4-air", "glm-4-flash"),
        ),
        ProviderPreset(
            id = "dashscope",
            label = "阿里云百炼",
            defaultName = "阿里云百炼",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            kind = PROVIDER_KIND_OPENAI,
            preferredModels = listOf("qwen-plus", "qwen-max", "qwen-turbo", "qwen3"),
        ),
        ProviderPreset(
            id = "doubao",
            label = "豆包",
            defaultName = "豆包",
            baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
            kind = PROVIDER_KIND_OPENAI,
            preferredModels = listOf("doubao-1-5-pro", "doubao-seed", "doubao-pro"),
        ),
        ProviderPreset(
            id = "minimax",
            label = "MiniMax",
            defaultName = "MiniMax",
            baseUrl = "https://api.minimax.cn/v1",
            kind = PROVIDER_KIND_OPENAI,
            preferredModels = listOf("MiniMax-M1", "MiniMax-Text-01", "abab6.5s-chat"),
        ),
        ProviderPreset(
            id = "stepfun",
            label = "阶跃星辰",
            defaultName = "阶跃星辰",
            baseUrl = "https://api.stepfun.com/v1",
            kind = PROVIDER_KIND_OPENAI,
            preferredModels = listOf("step-2", "step-1-8k", "step-1-flash"),
        ),
        ProviderPreset(
            id = "hunyuan",
            label = "腾讯混元",
            defaultName = "腾讯混元",
            baseUrl = "https://api.hunyuan.cloud.tencent.com/v1",
            kind = PROVIDER_KIND_OPENAI,
            preferredModels = listOf("hunyuan-turbos-latest", "hunyuan-turbo", "hunyuan-standard"),
        ),
        ProviderPreset(
            id = "gemini-openai",
            label = "Gemini (OpenAI 兼容)",
            defaultName = "Gemini",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            kind = PROVIDER_KIND_OPENAI,
            preferredModels = listOf("gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash", "gemini-1.5-pro"),
        ),
        ProviderPreset(
            id = "xai",
            label = "xAI",
            defaultName = "xAI",
            baseUrl = "https://api.x.ai/v1",
            kind = PROVIDER_KIND_OPENAI,
            preferredModels = listOf("grok-3", "grok-2", "grok-beta"),
        ),
        ProviderPreset(
            id = "mistral",
            label = "Mistral",
            defaultName = "Mistral",
            baseUrl = "https://api.mistral.ai/v1",
            kind = PROVIDER_KIND_OPENAI,
            preferredModels = listOf("mistral-large-latest", "mistral-medium-latest", "mistral-small-latest"),
        ),
    )

    val core: List<ProviderPreset> = all.filter { it.core }

    fun byId(id: String): ProviderPreset? = all.firstOrNull { it.id == id }

    fun match(baseUrl: String, kind: String = PROVIDER_KIND_OPENAI): ProviderPreset? {
        val normalizedUrl = baseUrl.trim().trimEnd('/').lowercase()
        if (normalizedUrl.isEmpty()) return null
        val protocol = kind.trim().lowercase().ifEmpty { PROVIDER_KIND_OPENAI }
        val nonCustom = all.filter { !it.isCustom && it.kind == protocol }
        nonCustom.firstOrNull { it.baseUrl.trimEnd('/').lowercase() == normalizedUrl }?.let { return it }

        val target = parseUri(normalizedUrl) ?: return null
        val targetHost = target.host?.lowercase() ?: return null
        if (protocol == PROVIDER_KIND_OPENAI && target.scheme == "http" && target.port > 0) {
            nonCustom.firstOrNull { it.allowsLocalNoKey && parseUri(it.baseUrl)?.port == target.port }?.let { return it }
        }
        return nonCustom.firstOrNull { !it.allowsLocalNoKey && parseUri(it.baseUrl)?.host?.lowercase() == targetHost }
    }

    /** Filters out obvious non-chat models (embeddings, rerankers, speech/audio, image/video gen, moderation). */
    fun isChatCandidate(modelId: String): Boolean {
        val lower = modelId.trim().lowercase()
        if (lower.isEmpty()) return false
        if (NON_CHAT_SUBSTRINGS.any { it in lower }) return false
        val tokens = TOKEN_SPLIT.split(lower).filter { it.isNotEmpty() }
        return tokens.none { it in NON_CHAT_TOKENS }
    }

    fun selectRecommendedModel(
        models: List<ListedModel>,
        baseUrl: String,
        kind: String = PROVIDER_KIND_OPENAI,
    ): ListedModel? = selectRecommended(models, baseUrl, kind) { it.id }

    fun <T> selectRecommended(
        items: List<T>,
        baseUrl: String,
        kind: String = PROVIDER_KIND_OPENAI,
        idOf: (T) -> String,
    ): T? {
        val candidates = items.filter { isChatCandidate(idOf(it)) }
        if (candidates.isEmpty()) return null
        val presetPatterns = match(baseUrl, kind)?.preferredModels.orEmpty()
        val patterns = (presetPatterns + GENERIC_PREFERRED_MODELS).distinct()

        // First pass: exact, stable dated/tagged prefix, or routed exact match (avoid letting mini/preview beat higher-priority stable models).
        pickByPatterns(candidates, patterns, maxScore = 2, idOf)?.let { return it }
        // Second pass: secondary variants (mini/lite/preview/coder) or routed prefixes.
        pickByPatterns(candidates, patterns, maxScore = 3, idOf)?.let { return it }
        return candidates.first()
    }

    private fun <T> pickByPatterns(
        candidates: List<T>,
        patterns: List<String>,
        maxScore: Int,
        idOf: (T) -> String,
    ): T? {
        for (pattern in patterns) {
            var best: T? = null
            var bestScore = Int.MAX_VALUE
            for (candidate in candidates) {
                val score = matchScore(idOf(candidate), pattern) ?: continue
                if (score <= maxScore && score < bestScore) {
                    best = candidate
                    bestScore = score
                    if (score == 0) return best
                }
            }
            if (best != null) return best
        }
        return null
    }

    private fun matchScore(modelId: String, pattern: String): Int? {
        val id = modelId.trim().lowercase()
        val p = pattern.trim().lowercase()
        if (id == p) return 0
        if (id.startsWith(p) && id.length > p.length && isBoundary(id[p.length])) {
            val restTokens = TOKEN_SPLIT.split(id.substring(p.length + 1)).filter { it.isNotEmpty() }
            return if (restTokens.any { it in SECONDARY_VARIANT_TOKENS }) 3 else 1
        }
        if (id.endsWith("/$p")) return 2
        val routed = "/$p"
        val idx = id.indexOf(routed)
        if (idx >= 0) {
            val after = idx + routed.length
            if (after < id.length && isBoundary(id[after])) return 3
        }
        return null
    }

    private fun isBoundary(ch: Char): Boolean = ch == '-' || ch == ':' || ch == '/' || ch == '_'

    private fun parseUri(raw: String): URI? = try {
        URI(raw)
    } catch (_: URISyntaxException) {
        null
    }
}
