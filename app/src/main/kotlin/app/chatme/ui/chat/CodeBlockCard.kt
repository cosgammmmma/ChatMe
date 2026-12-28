package app.chatme.ui.chat

import app.chatme.markdown.highlightCodeSpans
import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val highlightCache = LruCache<String, AnnotatedString>(128)

@Composable
internal fun CodeBlockCard(
    language: String,
    code: String,
    onCopy: () -> Unit,
    cacheable: Boolean,
) {
    val darkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val cacheKey = "$darkTheme|$language|$code"
    var highlighted by remember(cacheKey) { mutableStateOf(highlightCache.get(cacheKey)) }
    LaunchedEffect(cacheKey, cacheable) {
        val current = highlighted
        if (current == null) {
            val styled = withContext(Dispatchers.Default) {
                val spans = highlightCodeSpans(code, language, darkTheme)
                buildAnnotatedString {
                    append(code)
                    spans.forEach { span ->
                        addStyle(
                            SpanStyle(
                                color = span.rgb?.let { Color(it or (0xFF shl 24)) } ?: Color.Unspecified,
                                fontWeight = if (span.bold) FontWeight.Bold else null,
                            ),
                            span.start,
                            span.end,
                        )
                    }
                }
            }
            if (cacheable) highlightCache.put(cacheKey, styled)
            highlighted = styled
        } else if (cacheable && highlightCache.get(cacheKey) == null) {
            highlightCache.put(cacheKey, current)
        }
    }
    val bgColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
    val borderColor = MaterialTheme.colorScheme.outlineVariant
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 10.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = language.ifBlank { "代码" },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
            )
            TextButton(onClick = onCopy) {
                Icon(Icons.Default.ContentCopy, null, Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("复制代码", fontSize = 12.sp)
            }
        }
        SelectionContainer {
            Text(
                text = highlighted ?: AnnotatedString(code),
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp),
            )
        }
    }
}
