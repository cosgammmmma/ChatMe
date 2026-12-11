package app.chatme.ui

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class CustomStyleTest {
    @Test fun importedFilesSurviveReopenAndInvalidReplacementsKeepTheLastStyle() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val dir = File(base.cacheDir, "style-test-$id").apply { check(mkdirs()) }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = dir
            override fun getCacheDir() = dir
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences(id, mode)
        }
        try {
            val appearance = Appearance(context)
            val original = File(dir, "wall.png")
            val bitmap = Bitmap.createBitmap(30, 50, Bitmap.Config.ARGB_8888)
            original.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            importWallpaper(context, Uri.fromFile(original), appearance)
            assertTrue(original.delete())
            val localFont = File("/system/fonts").listFiles()!!.first { it.extension == "ttf" }
            val archive = File(dir, "fonts.zip")
            ZipOutputStream(archive.outputStream()).use { zip ->
                for (name in listOf("Regular.ttf", "folder/Chosen.ttf")) {
                    zip.putNextEntry(ZipEntry(name))
                    localFont.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            importChatFont(context, Uri.fromFile(archive), appearance) { names ->
                assertEquals(listOf("Regular.ttf", "folder/Chosen.ttf"), names)
                names.last()
            }
            assertTrue(archive.delete())
            appearance.selectStyle(UiStyle.CUSTOM)
            appearance.setTransparencyPercent(68)
            appearance.selectBubble(parseBubbleColor("#BBDDEE"))
            val reopened = Appearance(context)
            assertEquals(UiStyle.CUSTOM, reopened.style)
            assertEquals(68, reopened.transparency)
            assertEquals(0xbbddee, reopened.bubbleRgb)
            assertTrue(reopened.wallpaper!!.isFile)
            assertTrue(reopened.font!!.isFile)
            assertEquals("Chosen.ttf", reopened.fontName)
            val invalid = File(dir, "invalid.bin").apply { writeText("invalid data") }
            assertTrue(runCatching { importWallpaper(context, Uri.fromFile(invalid), reopened) }.isFailure)
            assertTrue(runCatching { importChatFont(context, Uri.fromFile(invalid), reopened) { null } }.isFailure)
            assertEquals(appearance.font, reopened.font)
            assertEquals(appearance.wallpaper, reopened.wallpaper)
            reopened.setFontFile(null)
            reopened.setWallpaperFile(null)
            assertFalse(appearance.font!!.exists())
            assertFalse(appearance.wallpaper!!.exists())
            val reset = Appearance(context)
            assertNull(reset.wallpaper)
            assertNull(reset.font)
        } finally {
            base.deleteSharedPreferences(id)
            dir.deleteRecursively()
        }
        Unit
    }
}
