package app.chatme.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class UiStyle(val label: String) {
    DEFAULT("默认风格"), TERMINAL("赛博终端")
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

    fun selectStyle(value: UiStyle) {
        preferences.edit().putString("style", value.name).apply()
        style = value
    }

    fun selectMode(value: DisplayMode) {
        preferences.edit().putString("mode", value.name).apply()
        mode = value
    }
}
