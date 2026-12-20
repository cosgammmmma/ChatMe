package app.chatme.core

import org.junit.Assert.*
import org.junit.Test

class DocumentPolicyTest {
    @Test fun textPdfAndHybridPdfExtractTextDirectly() {
        val textOnly = decideAutoPdf(totalPages = 3, textPages = listOf(1, 2, 3), scannedPages = emptyList(), modelVision = Cap.YES)
        assertEquals(AutoPdfStrategy.TEXT, textOnly.strategy)
        assertEquals(listOf(1, 2, 3), textOnly.pages)
        assertTrue(textOnly.remainingPages.isEmpty())

        val hybrid = decideAutoPdf(totalPages = 2, textPages = listOf(1), scannedPages = listOf(2), modelVision = Cap.YES)
        assertEquals(AutoPdfStrategy.TEXT, hybrid.strategy)
        assertEquals(listOf(1, 2), hybrid.pages)
    }

    @Test fun scannedPdfChoosesVisionImagesOrOfflineOcrAutomatically() {
        val shortVision = decideAutoPdf(
            totalPages = 3,
            textPages = emptyList(),
            scannedPages = listOf(1, 2, 3),
            modelVision = Cap.YES,
            canRenderImages = true,
        )
        assertEquals(AutoPdfStrategy.IMAGES, shortVision.strategy)
        assertEquals(listOf(1, 2, 3), shortVision.pages)
        assertTrue(shortVision.note.contains("看图"))

        val longVision = decideAutoPdf(
            totalPages = 10,
            textPages = emptyList(),
            scannedPages = (1..10).toList(),
            modelVision = Cap.YES,
            canRenderImages = true,
            maxOcrPages = 8,
            maxImagePages = 4,
        )
        assertEquals(AutoPdfStrategy.OCR, longVision.strategy)
        assertEquals((1..8).toList(), longVision.pages)
        assertEquals(listOf(9, 10), longVision.remainingPages)
        assertTrue(longVision.note.contains("剩余第 9-10 页"))

        val nonVision = decideAutoPdf(
            totalPages = 2,
            textPages = emptyList(),
            scannedPages = listOf(1, 2),
            modelVision = Cap.NO,
            canRenderImages = true,
        )
        assertEquals(AutoPdfStrategy.OCR, nonVision.strategy)
        assertEquals(listOf(1, 2), nonVision.pages)
        assertTrue(nonVision.remainingPages.isEmpty())

        val noDirVision = decideAutoPdf(
            totalPages = 2,
            textPages = emptyList(),
            scannedPages = listOf(1, 2),
            modelVision = Cap.YES,
            canRenderImages = false,
        )
        assertEquals(AutoPdfStrategy.OCR, noDirVision.strategy)
    }

    @Test fun rejectsEmptyPdfDecisionInputs() {
        assertThrows(IllegalArgumentException::class.java) {
            decideAutoPdf(totalPages = 0, textPages = emptyList(), scannedPages = emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            decideAutoPdf(totalPages = 2, textPages = emptyList(), scannedPages = emptyList())
        }
    }

    @Test fun chunksOversizedUnitsWithinBudgetAndLabelsCoveredAndRemaining() {
        val units = listOf(
            DocumentUnit(1, "甲".repeat(400)),
            DocumentUnit(2, "乙".repeat(400)),
            DocumentUnit(3, "丙".repeat(400)),
        )
        val fits = chunkDocumentUnits(units, totalUnits = 3, unitLabel = "段", separator = "\n", maxChars = 2000)
        assertFalse(fits.wasChunked)
        assertEquals(listOf(1, 2, 3), fits.coveredUnits)
        assertTrue(fits.omittedUnits.isEmpty())
        assertEquals("", fits.note)

        val chunked = chunkDocumentUnits(units, totalUnits = 3, unitLabel = "段", separator = "\n", maxChars = 1100)
        assertTrue(chunked.wasChunked)
        assertFalse(chunked.truncatedWithinUnit)
        assertEquals(listOf(1, 2), chunked.coveredUnits)
        assertEquals(listOf(3), chunked.omittedUnits)
        assertTrue(chunked.text.length <= 1100)
        assertTrue(chunked.note.contains("第 1-2 段"))
        assertTrue(chunked.note.contains("剩余第 3 段"))
        assertTrue(chunked.text.contains("[自动分段说明："))
    }

    @Test fun truncatesSingleOversizedUnitSafelyWithoutSplittingSurrogates() {
        val emojiUnit = DocumentUnit(1, "\uD83D\uDE00".repeat(300))
        val result = chunkDocumentUnits(
            units = listOf(emojiUnit, DocumentUnit(2, "后文")),
            totalUnits = 2,
            unitLabel = "页",
            separator = "\n\n",
            maxChars = 500,
        )
        assertTrue(result.wasChunked)
        assertTrue(result.truncatedWithinUnit)
        assertEquals(listOf(1), result.coveredUnits)
        assertEquals(listOf(2), result.omittedUnits)
        assertTrue(result.text.length <= 500)
        assertTrue(result.note.contains("第 1 页"))
        assertTrue(result.note.contains("第 2 页"))
        assertFalse(result.text.indices.any { i ->
            Character.isHighSurrogate(result.text[i]) &&
                (i + 1 >= result.text.length || !Character.isLowSurrogate(result.text[i + 1]))
        })
    }
}
