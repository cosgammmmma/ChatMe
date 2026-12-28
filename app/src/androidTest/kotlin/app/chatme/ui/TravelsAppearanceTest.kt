package app.chatme.ui

import app.chatme.ui.theme.Appearance
import app.chatme.ui.theme.DisplayMode
import app.chatme.ui.theme.UiStyle
import app.chatme.ui.theme.palette
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TravelsAppearanceTest {
    @Test
    fun switchingStylesRestoresBothPresetsAndPreservesCustomSettings() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val id = "appearance-test-${UUID.randomUUID()}"
        val prefs = app.getSharedPreferences(id, Context.MODE_PRIVATE)
        val root = File(app.cacheDir, id)
        val context = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs
            override fun getFilesDir(): File = root
        }
        try {
            val assets = File(root, "appearance").apply { check(mkdirs()) }
            val wallpaper = File(assets, "paper.png").apply { check(createNewFile()) }
            val font = File(assets, "font.ttf").apply { check(createNewFile()) }
            val appearance = Appearance(context)
            appearance.selectStyle(UiStyle.CUSTOM)
            appearance.setWallpaperFile(wallpaper)
            appearance.setFontFile(font, "自选字体")
            appearance.selectBubble(0xABCDEF)
            appearance.setTransparencyPercent(32)
            appearance.selectMode(DisplayMode.DARK)
            for (style in listOf(UiStyle.TRAVELS, UiStyle.RHINE)) {
                appearance.selectStyle(style)
                val restored = Appearance(context)
                assertEquals(style, restored.style)
                assertEquals(DisplayMode.DARK, restored.mode)
            }
            appearance.selectStyle(UiStyle.CUSTOM)
            val custom = Appearance(context)
            assertEquals(UiStyle.CUSTOM, custom.style)
            assertEquals(wallpaper, custom.wallpaper)
            assertEquals(font, custom.font)
            assertEquals("自选字体", custom.fontName)
            assertEquals(0xABCDEF, custom.bubbleRgb)
            assertEquals(32, custom.transparency)

            check(prefs.edit().putString("style", "UNKNOWN").putString("mode", "UNKNOWN").commit())
            val fallback = Appearance(context)
            assertEquals(UiStyle.DEFAULT, fallback.style)
            assertEquals(DisplayMode.SYSTEM, fallback.mode)
        } finally {
            app.deleteSharedPreferences(id)
            root.deleteRecursively()
        }
    }

    @Test
    fun travelsTextHasReadableContrastInBothModes() = checkContrast(UiStyle.TRAVELS)

    @Test
    fun rhineTextHasReadableContrastInBothModes() = checkContrast(UiStyle.RHINE)

    private fun checkContrast(style: UiStyle) {
        for (dark in listOf(false, true)) {
            val colors = palette(style, dark)
            val pairs = with(colors) {
                listOf(
                    onBackground to background,
                    onSurface to surface,
                    onSurfaceVariant to surfaceVariant,
                    primary to surface,
                    primary to background,
                    primary to surfaceContainer,
                    onPrimary to primary,
                    onPrimaryContainer to primaryContainer,
                    onSecondaryContainer to secondaryContainer,
                    onTertiaryContainer to tertiaryContainer,
                )
            }
            for ((ink, paper) in pairs) {
                val ratio = ColorUtils.calculateContrast(ink.toArgb(), paper.toArgb())
                assertTrue("$style dark=$dark, $ink on $paper contrast $ratio", ratio >= 4.5)
            }
        }
    }
}
