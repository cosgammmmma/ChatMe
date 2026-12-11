package app.chatme.ui

import android.content.Context
import java.io.File
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class UiStyle(val label: String) {
    DEFAULT("默认风格"), TERMINAL("赛博终端"), CUSTOM("自定义")
}

internal enum class DisplayMode(val label: String) {
    SYSTEM("跟随系统"), LIGHT("白天"), DARK("黑夜");

    fun isDark(systemDark: Boolean) = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }
}

internal class Appearance(context: Context) {
    private val preferences = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)

    var style by mutableStateOf(UiStyle.entries.find { it.name == preferences.getString("style", null) } ?: UiStyle.DEFAULT)
        private set
    var mode by mutableStateOf(DisplayMode.entries.find { it.name == preferences.getString("mode", null) } ?: DisplayMode.SYSTEM)
        private set

    private val files = File(context.filesDir, "appearance")

    private fun savedFile(key: String) = preferences.getString(key, null)?.let { File(files, it) }?.takeIf { it.isFile }

    var wallpaper by mutableStateOf(savedFile("wallpaper"))
        private set
    var font by mutableStateOf(savedFile("font"))
        private set
    var fontName by mutableStateOf(preferences.getString("fontLabel", "").orEmpty())
        private set
    var bubbleRgb by mutableStateOf(if (preferences.contains("bubbleRgb")) preferences.getInt("bubbleRgb", 0) else null)
        private set
    var transparency by mutableStateOf(preferences.getInt("transparency", 45).coerceIn(0, 100))
        private set

    fun setWallpaperFile(file: File?) {
        val old = wallpaper
        preferences.edit().putString("wallpaper", file?.name).apply()
        wallpaper = file
        if (old != file) old?.delete()
    }

    fun setFontFile(file: File?, label: String = "") {
        val old = font
        preferences.edit().putString("font", file?.name).putString("fontLabel", label).apply()
        font = file
        fontName = label
        if (old != file) old?.delete()
    }

    fun selectBubble(rgb: Int?) {
        val editor = preferences.edit()
        if (rgb == null) editor.remove("bubbleRgb") else editor.putInt("bubbleRgb", rgb)
        editor.apply()
        bubbleRgb = rgb
    }

    fun setTransparencyPercent(percent: Int) {
        transparency = percent.coerceIn(0, 100)
        preferences.edit().putInt("transparency", transparency).apply()
    }

    fun selectStyle(value: UiStyle) {
        preferences.edit().putString("style", value.name).apply()
        style = value
    }

    fun selectMode(value: DisplayMode) {
        preferences.edit().putString("mode", value.name).apply()
        mode = value
    }
}
