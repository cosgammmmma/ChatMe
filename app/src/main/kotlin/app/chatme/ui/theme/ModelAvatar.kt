package app.chatme.ui.theme

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.chatme.R

private val providerAvatars = mapOf(
    "DeepSeek" to R.drawable.vendor_deepseek,
    "Kimi" to R.drawable.vendor_kimi,
    "智谱" to R.drawable.vendor_zhipu,
    "阿里云百炼" to R.drawable.vendor_bailian,
    "豆包" to R.drawable.vendor_doubao,
    "MiniMax" to R.drawable.vendor_minimax,
    "阶跃星辰" to R.drawable.vendor_stepfun,
    "腾讯混元" to R.drawable.vendor_hunyuan,
    "OpenAI" to R.drawable.vendor_openai,
    "Gemini" to R.drawable.vendor_gemini,
    "Gemini (原生)" to R.drawable.vendor_gemini,
    "Gemini (OpenAI 兼容)" to R.drawable.vendor_gemini,
    "xAI" to R.drawable.vendor_xai,
    "Grok（xAI）" to R.drawable.vendor_grok,
    "Claude (Anthropic)" to R.drawable.vendor_claude,
    "Claude（Anthropic）" to R.drawable.vendor_claude,
    "Mistral" to R.drawable.vendor_mistral,
)

private fun resolveVendorAvatar(provider: String): Int? {
    providerAvatars[provider]?.let { return it }
    val p = provider.lowercase()
    return when {
        "deepseek" in p -> R.drawable.vendor_deepseek
        "kimi" in p || "moonshot" in p -> R.drawable.vendor_kimi
        "智谱" in p || "zhipu" in p || "glm" in p -> R.drawable.vendor_zhipu
        "百炼" in p || "qwen" in p || "dashscope" in p -> R.drawable.vendor_bailian
        "豆包" in p || "doubao" in p || "volces" in p -> R.drawable.vendor_doubao
        "minimax" in p -> R.drawable.vendor_minimax
        "阶跃" in p || "stepfun" in p -> R.drawable.vendor_stepfun
        "混元" in p || "hunyuan" in p -> R.drawable.vendor_hunyuan
        "openai" in p -> R.drawable.vendor_openai
        "gemini" in p -> R.drawable.vendor_gemini
        "grok" in p -> R.drawable.vendor_grok
        "xai" in p || "x.ai" in p -> R.drawable.vendor_xai
        "claude" in p || "anthropic" in p -> R.drawable.vendor_claude
        "mistral" in p -> R.drawable.vendor_mistral
        else -> null
    }
}

@Composable
internal fun ModelAvatar(provider: String, size: Dp = 26.dp) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        val preset = resolveVendorAvatar(provider)
        if (preset != null) {
            Image(painterResource(preset), null, Modifier.size(size), contentScale = ContentScale.Crop)
        } else {
            Text(
                provider.trim().take(1).uppercase().ifEmpty { "M" },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}
