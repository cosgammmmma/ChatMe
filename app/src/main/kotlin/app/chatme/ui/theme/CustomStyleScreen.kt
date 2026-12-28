package app.chatme.ui.theme

import app.chatme.ui.chat.bubbleInk
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun CustomStyleScreen(appearance: Appearance, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    var colorOpen by rememberSaveable { mutableStateOf(false) }
    var fontList by remember { mutableStateOf(emptyList<String>()) }
    var fontChoice by remember { mutableStateOf<CompletableDeferred<String?>?>(null) }

    fun load(uri: Uri?, font: Boolean) {
        if (uri == null || busy) return
        busy = true
        problem = ""
        scope.launch {
            try {
                if (font) {
                    importChatFont(context, uri, appearance) { names ->
                        val selection = CompletableDeferred<String?>()
                        fontChoice = selection
                        fontList = names
                        selection.await()
                    }
                } else {
                    importWallpaper(context, uri, appearance)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.localizedMessage ?: "文件导入失败"
            } finally {
                fontChoice = null
                fontList = emptyList()
                busy = false
            }
        }
    }

    val wallpaperPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { load(it, false) }
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { load(it, true) }
    val bubble = appearance.bubbleRgb?.let { Color(it or 0xff000000.toInt()) } ?: colors.primaryContainer

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回设置") }
            Text("自定义风格", style = MaterialTheme.typography.titleLarge)
        }
        ChatStyleLayer(appearance, Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Surface(
                    Modifier.align(Alignment.End),
                    color = bubble.chatFill(),
                    contentColor = bubbleInk(bubble),
                    shape = RoundedCornerShape(18.dp, 18.dp, 5.dp, 18.dp),
                ) {
                    Text("你好，ChatMe", Modifier.padding(horizontal = 14.dp, vertical = 9.dp))
                }
                Text("你好！这是对话样式预览。", color = colors.onBackground, style = MaterialTheme.typography.bodyLarge)
            }
        }
        Text("对话壁纸", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { wallpaperPicker.launch(arrayOf("image/*")) }, enabled = !busy) {
                Text(if (appearance.wallpaper == null) "选择图片" else "更换壁纸")
            }
            if (appearance.wallpaper != null) {
                TextButton(onClick = { appearance.setWallpaperFile(null) }, enabled = !busy) { Text("移除壁纸") }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("上层背景透明度", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text("${appearance.transparency}%", style = MaterialTheme.typography.labelLarge)
        }
        Slider(
            value = appearance.transparency.toFloat(),
            onValueChange = { appearance.setTransparencyPercent(it.roundToInt()) },
            valueRange = 0f..100f,
            enabled = appearance.wallpaper != null,
            modifier = Modifier.semantics { contentDescription = "上层背景透明度" },
        )
        HorizontalDivider()
        Text("对话字体", style = MaterialTheme.typography.titleMedium)
        Text(appearance.fontName.ifBlank { "跟随默认字体" }, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { fontPicker.launch(arrayOf("*/*")) }, enabled = !busy) { Text("导入字体包") }
            if (appearance.font != null) {
                TextButton(onClick = { appearance.setFontFile(null) }, enabled = !busy) { Text("恢复默认字体") }
            }
        }
        Text("支持 TTF、OTF、TTC 和 ZIP 字体包", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        HorizontalDivider()
        Text("用户气泡颜色", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { colorOpen = true }) {
                Box(Modifier.size(16.dp).background(bubble, CircleShape))
                Spacer(Modifier.width(8.dp))
                Text(appearance.bubbleRgb?.let(::hexColor) ?: "选择颜色")
            }
            if (appearance.bubbleRgb != null) {
                TextButton(onClick = { appearance.selectBubble(null) }) { Text("恢复默认颜色") }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (problem.isNotEmpty()) Text(problem, color = colors.error)
    }

    if (colorOpen) {
        BubbleColorDialog(bubble, { colorOpen = false }) {
            appearance.selectBubble(it)
            colorOpen = false
        }
    }
    if (fontList.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { fontChoice?.complete(null) },
            title = { Text("选择字体") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                    items(fontList) { name ->
                        TextButton(onClick = { fontChoice?.complete(name) }) { Text(name) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { fontChoice?.complete(null) }) { Text("取消") } },
        )
    }
}
