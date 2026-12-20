package app.chatme.core

import org.junit.Assert.*
import org.junit.Test

class SharePayloadTest {
    @Test fun classifiesSupportedFallbackAndUnsupportedMimes() {
        assertEquals(SharedFileKind.IMAGE, classifySharedMime("image/png"))
        assertEquals(SharedFileKind.IMAGE, classifySharedMime("image/*"))
        assertEquals(SharedFileKind.PDF, classifySharedMime("application/pdf"))
        assertEquals(
            SharedFileKind.DOCX,
            classifySharedMime("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        )
        assertEquals(SharedFileKind.TEXT, classifySharedMime("text/plain; charset=utf-8"))
        assertEquals(SharedFileKind.UNKNOWN, classifySharedMime("application/octet-stream"))
        assertEquals(SharedFileKind.UNKNOWN, classifySharedMime("*/*"))
        assertEquals(SharedFileKind.UNSUPPORTED, classifySharedMime("video/mp4"))
        assertEquals(SharedFileKind.UNSUPPORTED, classifySharedMime("audio/mpeg"))
        assertEquals(SharedFileKind.UNSUPPORTED, classifySharedMime("application/vnd.android.package-archive"))
        assertEquals(SharedFileKind.UNSUPPORTED, classifySharedMime("application/msword"))
    }

    @Test fun normalizesTextSubjectAndMultipleContentUris() {
        val textShare = normalizeSharePayload(
            mode = ShareMode.SINGLE,
            declaredMime = "text/plain",
            subject = "会议通知",
            text = "明天下午三点开会",
            rawUris = emptyList(),
        )
        assertEquals("会议通知\n明天下午三点开会", textShare.text)
        assertTrue(textShare.uris.isEmpty())

        val dedupSubject = normalizeSharePayload(
            mode = ShareMode.SINGLE,
            declaredMime = "text/plain",
            subject = "会议通知",
            text = "会议通知：明天下午三点开会",
            rawUris = emptyList(),
        )
        assertEquals("会议通知：明天下午三点开会", dedupSubject.text)

        val multi = normalizeSharePayload(
            mode = ShareMode.MULTIPLE,
            declaredMime = "*/*",
            subject = null,
            text = "帮我总结这几份资料",
            rawUris = listOf(
                "content://media/external/images/1",
                "content://media/external/images/1",
                "content://com.example.files/report.pdf",
            ),
        )
        assertEquals("帮我总结这几份资料", multi.text)
        assertEquals(
            listOf("content://media/external/images/1", "content://com.example.files/report.pdf"),
            multi.uris,
        )
        assertTrue(multi.warnings.isEmpty())
    }

    @Test fun enforcesContentSchemeFileLimitsTextLimitsAndMimeChecks() {
        // Reject file:// only share
        val fileOnlyErr = assertThrows(IllegalArgumentException::class.java) {
            normalizeSharePayload(
                mode = ShareMode.SINGLE,
                declaredMime = "image/png",
                subject = null,
                text = null,
                rawUris = listOf("file:///data/local/tmp/secret.png"),
            )
        }
        assertTrue(fileOnlyErr.message!!.contains("content://"))

        // Mixed valid content:// + invalid file:// keeps valid content:// and warns
        val mixed = normalizeSharePayload(
            mode = ShareMode.MULTIPLE,
            declaredMime = "image/*",
            subject = null,
            text = null,
            rawUris = listOf("content://media/1", "file:///etc/hosts"),
        )
        assertEquals(listOf("content://media/1"), mixed.uris)
        assertTrue(mixed.warnings.single().contains("1 个非 content://"))

        // Single mode rejects > 1 URI
        val singleMultiErr = assertThrows(IllegalArgumentException::class.java) {
            normalizeSharePayload(
                mode = ShareMode.SINGLE,
                declaredMime = "image/*",
                subject = null,
                text = null,
                rawUris = listOf("content://media/1", "content://media/2"),
            )
        }
        assertTrue(singleMultiErr.message!!.contains("1"))

        // Over 4 files rejected in multiple mode
        val tooMany = assertThrows(IllegalArgumentException::class.java) {
            normalizeSharePayload(
                mode = ShareMode.MULTIPLE,
                declaredMime = "image/*",
                subject = null,
                text = null,
                rawUris = (1..5).map { "content://media/$it" },
            )
        }
        assertTrue(tooMany.message!!.contains("4"))

        // Unsupported MIME rejected
        val videoErr = assertThrows(IllegalArgumentException::class.java) {
            normalizeSharePayload(
                mode = ShareMode.SINGLE,
                declaredMime = "video/mp4",
                subject = null,
                text = null,
                rawUris = listOf("content://media/video/1"),
            )
        }
        assertTrue(videoErr.message!!.contains("不支持"))

        // Oversized text rejected
        val hugeTextErr = assertThrows(IllegalArgumentException::class.java) {
            normalizeSharePayload(
                mode = ShareMode.SINGLE,
                declaredMime = "text/plain",
                subject = null,
                text = "a".repeat(MAX_SHARED_TEXT_CHARS + 1),
                rawUris = emptyList(),
            )
        }
        assertTrue(hugeTextErr.message!!.contains("上限"))

        // Empty share rejected
        assertThrows(IllegalArgumentException::class.java) {
            normalizeSharePayload(ShareMode.SINGLE, "text/plain", "  ", "   ", emptyList())
        }
    }

    @Test fun mergesSharedTextIntoDraftCleanly() {
        assertEquals("新分享", mergeSharedDraft("", "  新分享  "))
        assertEquals("原有草稿\n\n新分享", mergeSharedDraft("原有草稿  ", "新分享"))
        assertEquals("原有草稿", mergeSharedDraft("原有草稿", "   "))
    }
}
