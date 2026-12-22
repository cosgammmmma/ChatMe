package app.chatme.core

import org.junit.Assert.*
import org.junit.Test

class ArtifactContractTest {
    @Test fun mergeIncrementsVersionAndPreservesUserCheckedItems() {
        val v1 = ChecklistArtifactMerge.merge(
            existing = null,
            request = ChecklistArtifactUpsertRequest(
                artifactId = "trip-prep",
                title = "明天活动准备",
                items = listOf(
                    ChecklistArtifactItem("i1", "带水杯", done = false, category = ChecklistArtifactItem.CATEGORY_REQUIRED),
                    ChecklistArtifactItem("i2", "带防晒帽", done = false, category = ChecklistArtifactItem.CATEGORY_EXTRA),
                ),
            ),
        )
        assertEquals(1, v1.version)
        assertEquals(2, v1.payload.items.size)

        val checked = ChecklistArtifactMerge.toggleItem(v1, "i1")
        assertEquals(2, checked.version)
        assertTrue(checked.payload.items.first { it.id == "i1" }.done)

        val v3 = ChecklistArtifactMerge.merge(
            existing = checked,
            request = ChecklistArtifactUpsertRequest(
                artifactId = "trip-prep",
                title = "明天活动准备（已补充）",
                items = listOf(
                    ChecklistArtifactItem("n1", "带水杯", done = false, category = ChecklistArtifactItem.CATEGORY_REQUIRED, due = "明早8点"),
                    ChecklistArtifactItem("n2", "交回执", done = false, category = ChecklistArtifactItem.CATEGORY_REQUIRED, priority = "high"),
                ),
            ),
        )
        assertEquals(3, v3.version)
        assertEquals(3, v3.payload.items.size)
        val cup = v3.payload.items.single { it.text == "带水杯" }
        assertTrue(cup.done)
        assertEquals("明早8点", cup.due)
        assertEquals(1, v3.payload.doneCount)

        val parsed = ChecklistArtifactPayload.parse(v3.payload.toJson())
        assertEquals(v3.payload, parsed)
        val md = parsed.toMarkdown()
        assertTrue(md.contains("**通知要求**"))
        assertTrue(md.contains("**额外建议**"))
        assertTrue(md.contains("- [x] 带水杯（截止：明早8点）"))
    }
}
