package app.chatme.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import app.chatme.R
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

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
    "xAI" to R.drawable.vendor_xai,
    "Grok（xAI）" to R.drawable.vendor_grok,
    "Claude（Anthropic）" to R.drawable.vendor_claude,
    "Mistral" to R.drawable.vendor_mistral,
)

@Composable
internal fun ModelAvatar(photo: String, provider: String, size: Dp = 26.dp) {
    val image = remember(photo) {
        if (photo.isEmpty()) null else Base64.decode(photo, Base64.NO_WRAP).let {
            BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap()
        }
    }
    Box(Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center) {
        val preset = providerAvatars[provider]
        if (image != null) Image(image, null, Modifier.size(size), contentScale = ContentScale.Crop)
        else if (preset != null) Image(painterResource(preset), null, Modifier.size(size), contentScale = ContentScale.Crop)
        else Text(provider.trim().take(1).uppercase().ifEmpty { "M" },
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

internal suspend fun readAvatar(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    require(opts.outWidth > 0 && opts.outHeight > 0) { "图片无法读取" }
    opts.inJustDecodeBounds = false
    opts.inSampleSize = 1
    while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > 256) opts.inSampleSize *= 2
    val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: error("图片无法读取")
    val edge = minOf(bitmap.width, bitmap.height)
    val square = Bitmap.createBitmap(bitmap, (bitmap.width - edge) / 2, (bitmap.height - edge) / 2, edge, edge)
    val thumb = Bitmap.createScaledBitmap(square, 96, 96, true)
    val bytes = ByteArrayOutputStream()
    thumb.compress(Bitmap.CompressFormat.PNG, 100, bytes)
    Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
}
