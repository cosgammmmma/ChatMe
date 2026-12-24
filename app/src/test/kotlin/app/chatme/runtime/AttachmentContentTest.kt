package app.chatme.runtime

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException

class AttachmentContentTest {
    @Test fun readsUtf8CodeAndBomWithoutLosingContent() {
        val file = File.createTempFile("chatme-text-", ".txt")
        try {
            file.writeText("\uFEFFval 问候 = \"你好\"\n")
            val text = readAttachmentText("sample.kt", file)
            assertEquals("val 问候 = \"你好\"\n", text)
            assertEquals("val 问候 = \"你好\"\n", readAttachmentText("未命名", file, allowByMime = true))
            assertTrue(PendingFile("sample.kt", "text/plain", file.path, file.length(), text).requestText().contains(text))
        } finally { check(file.delete()) }
    }

    @Test fun rejectsOtherEncodingsBinaryUnsupportedTypesAndOversize() {
        val file = File.createTempFile("chatme-invalid-", ".txt")
        try {
            file.writeBytes(byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0, 1))
            val error = assertThrows(IOException::class.java) { readAttachmentText("a.txt", file) }
            assertTrue(error.message!!.contains("UTF-8"))
            file.writeBytes(byteArrayOf(65, 0, 66))
            assertThrows(IllegalArgumentException::class.java) { readAttachmentText("a.py", file) }
            file.writeText("not a PDF parser")
            assertThrows(IllegalArgumentException::class.java) { readAttachmentText("a.pdf", file) }
            file.writeText("a".repeat(MAX_TEXT_BYTES + 1))
            assertThrows(IllegalArgumentException::class.java) { readAttachmentText("a.txt", file) }
            file.writeText("  \n")
            assertThrows(IllegalArgumentException::class.java) { readAttachmentText("a.txt", file) }
        } finally { check(file.delete()) }
    }

    @Test fun longHistoryLimitsNeverSilentlyTruncate() {
        val turns = (1..MAX_REQUEST_TURNS + 1).map { app.chatme.net.ChatTurn("user", "x") }
        assertThrows(IllegalArgumentException::class.java) { validateRequest(turns, File("unused")) }
        assertThrows(IllegalArgumentException::class.java) {
            validateRequest(listOf(app.chatme.net.ChatTurn("user", "x".repeat(MAX_REQUEST_CHARS + 1))), File("unused"))
        }
    }
}
