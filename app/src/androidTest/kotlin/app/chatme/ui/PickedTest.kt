package app.chatme.ui

import app.chatme.runtime.*

import app.chatme.data.MAX_FILE_BYTES
import app.chatme.data.copyLimited

import android.graphics.Bitmap
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.io.InputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch

@RunWith(AndroidJUnit4::class)
class PickedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun detectsRealImageMimeIgnoresNameAndCopiesOffMainThread() = runBlocking {
        val source = File(context.cacheDir, "${UUID.randomUUID()}.jpg")
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        try {
            source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", source)
            val copied = withContext(Dispatchers.IO) { copyPicked(context, uri, true) }
            try {
                assertEquals("image/png", copied.mime)
                assertEquals(source.length(), File(copied.path).length())
                assertFalse(File(copied.path).name.contains(source.name))
            } finally { assertTrue(File(copied.path).delete()) }
        } finally { bitmap.recycle(); assertTrue(source.delete()) }
    }

    @Test fun oversizedAndBrokenFilesLeaveNoCopies() = runBlocking {
        val picked = File(context.filesDir, "picked").apply { mkdirs() }
        val before = picked.listFiles()!!.map { it.name }.toSet()
        val source = File(context.cacheDir, "${UUID.randomUUID()}.png")
        try {
            RandomAccessFile(source, "rw").use { it.setLength(MAX_FILE_BYTES + 1) }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", source)
            try { withContext(Dispatchers.IO) { copyPicked(context, uri, true) }; fail("oversized file accepted")
            } catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("5 MiB")) }
            source.writeText("not an image")
            try { withContext(Dispatchers.IO) { copyPicked(context, uri, true) }; fail("broken image accepted")
            } catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("图片格式")) }
            assertEquals(before, picked.listFiles()!!.map { it.name }.toSet())
        } finally { assertTrue(source.delete()) }
    }

    @Test fun slowReadCanBeCancelledWithoutBlockingMainDispatcher() = runBlocking {
        val file = File(context.cacheDir, UUID.randomUUID().toString())
        val started = CompletableDeferred<Unit>()
        val blocking = object : InputStream() {
            override fun read(): Int = error("bulk read only")
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                started.complete(Unit)
                CountDownLatch(1).await()
                return -1
            }
        }
        try {
            val job = async(Dispatchers.IO) { copyLimited(blocking, file) }
            withTimeout(3000) { started.await() }
            withContext(Dispatchers.Main) { assertFalse(job.isCompleted) }
            withTimeout(2000) { job.cancelAndJoin() }
            assertTrue(job.isCancelled)
        } finally { if (file.exists()) assertTrue(file.delete()) }
    }

    @Test fun limitsRejectTotalSizeCountAndMissingFiles() {
        val files = (1..4).map { File(context.cacheDir, UUID.randomUUID().toString()) }
        try {
            files.forEach { RandomAccessFile(it, "rw").use { out -> out.setLength(4L * 1024 * 1024) } }
            val pending = files.map { PendingFile(it.name, "text/plain", it.path) }
            try { validateFiles(pending); fail("total size accepted")
            } catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("总量")) }
            files.forEach { it.writeText("x") }
            try { validateFiles(pending + pending.first()); fail("count accepted")
            } catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("4")) }
            assertTrue(files.first().delete())
            try { validateFiles(pending); fail("missing file accepted")
            } catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("缺失")) }
        } finally { files.filter { it.exists() }.forEach { assertTrue(it.delete()) } }
    }

    @Test fun streamReadFailureIsNotReportedAsCompleteCopy() = runBlocking {
        val file = File(context.cacheDir, UUID.randomUUID().toString())
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("content source failed")
        }
        try {
            try {
                withContext(Dispatchers.IO) { copyLimited(broken, file) }
                fail("read failure accepted")
            } catch (e: IOException) { assertEquals("content source failed", e.message) }
        } finally { if (file.exists()) assertTrue(file.delete()) }
    }
}
