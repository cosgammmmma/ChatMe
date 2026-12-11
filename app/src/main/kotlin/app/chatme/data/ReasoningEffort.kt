package app.chatme.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun reasoningEfforts(model: ModelEntity?, baseUrl: String?): List<String> {
    val default = listOf("default")
    if (model == null || model.removed) return default
    val host = baseUrl?.toHttpUrlOrNull()?.host
    val advertised = model.efforts.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    if (advertised.isNotEmpty()) return (default + advertised).distinct()

    val id = model.remoteId.replace(snapshotDate, "")
    val levels = when (host) {
        "api.anthropic.com" -> when (id) {
            "claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5", "claude-opus-5", "claude-sonnet-5",
            "claude-opus-4-8", "claude-opus-4-7" -> listOf("low", "medium", "high", "xhigh", "max")
            "claude-opus-4-6", "claude-sonnet-4-6" -> listOf("low", "medium", "high", "max")
            else -> emptyList()
        }
        "api.openai.com" -> when (id) {
            "gpt-6-sol", "gpt-6-luna", "gpt-6.1-terra" -> listOf("none", "low", "medium", "high", "xhigh", "max")
            "gpt-6-astra", "gpt-6.1-sol", "gpt-6.2-sol", "gpt-6.2-astra" -> listOf("low", "medium", "high", "xhigh", "max")
            "gpt-5.2", "gpt-5.4", "gpt-5.4-mini", "gpt-5.4-nano", "gpt-5.5" -> listOf("none", "low", "medium", "high", "xhigh")
            "gpt-5.1" -> listOf("none", "low", "medium", "high")
            "gpt-5", "gpt-5-mini", "gpt-5-nano" -> listOf("minimal", "low", "medium", "high")
            "o3", "o3-mini", "o4-mini" -> listOf("low", "medium", "high")
            else -> emptyList()
        }
        "api.x.ai", "api.grok.com" -> when (id) {
            "grok-4.7", "grok-4.6" -> listOf("low", "medium", "high", "xhigh")
            "grok-4.5" -> listOf("low", "medium", "high")
            "grok-4.3" -> listOf("none", "low", "medium")
            "grok-3-mini" -> listOf("low", "high")
            else -> emptyList()
        }
        "api.deepseek.com" -> when (id) {
            "deepseek-flash", "deepseek-v4-flash", "deepseek-v4-pro" -> listOf("none", "low", "high", "max")
            else -> emptyList()
        }
        "generativelanguage.googleapis.com" -> when (id) {
            "gemini-4-neon", "gemini-4-hydrogen" -> listOf("low", "medium", "high", "xhigh")
            "gemini-3-flash-preview", "gemini-3.1-flash-lite", "gemini-3.1-flash-lite-preview" -> listOf("minimal", "low", "medium", "high")
            "gemini-2.5-flash", "gemini-2.5-flash-lite" -> listOf("none", "low", "medium", "high")
            "gemini-2.5-pro" -> listOf("low", "medium", "high")
            else -> emptyList()
        }
        "api.mistral.ai" -> when (id) {
            "mistral-small-2603", "mistral-medium-3-5" -> listOf("none", "high")
            "mistral-large-4", "mistral-large-4-0" -> listOf("low", "medium", "high")
            "zai-glm-5-3", "zai-glm-5-3-flash" -> listOf("low", "high", "max")
            else -> emptyList()
        }
        else -> emptyList()
    }
    return default + levels
}

private val snapshotDate = Regex("-\\d{4}-\\d{2}-\\d{2}$")
