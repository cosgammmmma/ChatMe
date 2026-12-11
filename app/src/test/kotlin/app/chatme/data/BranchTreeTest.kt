package app.chatme.data

import app.chatme.ui.ChatViewModel
import org.junit.Assert.*
import org.junit.Test

class BranchTreeTest {
    private val model = ModelEntity(
        "m", "p", "model", "Model", "YES", "manual",
        null, null, "default", false, 1,
    )

    private fun msg(
        id: String,
        parentId: String?,
        role: String,
        text: String,
        createdAt: Long,
        active: Boolean = true,
        status: String = "complete",
    ) = MessageEntity(id, "c1", parentId, role, text, createdAt, active, status)

    @Test
    fun resolveBranchPathFollowsParentIdAndIgnoresStaleActiveFlags() {
        val u1 = msg("u1", null, "user", "问题1", 1, active = false)
        val r1a = msg("r1a", "u1", "assistant", "回答1A", 2, active = true)
        val r1b = msg("r1b", "u1", "assistant", "回答1B", 3, active = false)
        val u2b = msg("u2b", "r1b", "user", "追问B", 4, active = false)
        val r2b = msg("r2b", "u2b", "assistant", "回答2B", 5, active = false)
        val all = listOf(u1, r1a, r1b, u2b, r2b)

        val pathB = resolveBranchPath(all, "r2b")
        assertEquals(listOf("u1", "r1b", "u2b", "r2b"), pathB.map { it.id })

        // Even with stale active=false on pathB and active=true on r1a, requestHistoryForPath uses pathB strictly
        val turns = ChatViewModel.requestHistoryForPath(model.displayName, pathB)
        assertEquals(listOf("system", "user", "assistant", "user", "assistant"), turns.map { it.role })
        assertTrue(turns.none { it.text.contains("回答1A") })
        assertEquals("回答2B", turns.last().text)
    }

    @Test
    fun resolveBranchPathHandlesCyclesAndMissingParentsSafely() {
        val a = msg("a", "b", "user", "loopA", 1)
        val b = msg("b", "a", "assistant", "loopB", 2)
        val cyclic = resolveBranchPath(listOf(a, b), "b")
        assertEquals(listOf("a", "b"), cyclic.map { it.id })

        val orphan = msg("o", "missing-parent", "user", "孤立节点", 3)
        val orphanPath = resolveBranchPath(listOf(orphan), "o")
        assertEquals(listOf("o"), orphanPath.map { it.id })
    }

    @Test
    fun computeBranchInfosAndDescendToLeafTrackSiblingBranches() {
        val u1 = msg("u1", null, "user", "Q1", 1)
        val r1a = msg("r1a", "u1", "assistant", "R1A", 2)
        val u2a = msg("u2a", "r1a", "user", "Q2A", 3)
        val r2a = msg("r2a", "u2a", "assistant", "R2A", 4)
        val r1b = msg("r1b", "u1", "assistant", "R1B", 5)
        val u1Edit = msg("u1e", null, "user", "Q1编辑版", 6)
        val r1e = msg("r1e", "u1e", "assistant", "R1E", 7)
        val all = listOf(u1, r1a, u2a, r2a, r1b, u1Edit, r1e)

        val pathA = resolveBranchPath(all, "r2a")
        val infosA = computeBranchInfos(all, pathA)
        assertEquals(BranchInfo(listOf("u1", "u1e"), 0), infosA["u1"])
        assertEquals(BranchInfo(listOf("r1a", "r1b"), 0), infosA["r1a"])
        assertNull(infosA["u2a"])
        assertNull(infosA["r2a"])

        // Switching from u1e back to u1 descends to u1's latest child (r1b)
        assertEquals("r1b", descendToLeaf(all, "u1"))
        // Switching from r1b back to r1a descends to r2a
        assertEquals("r2a", descendToLeaf(all, "r1a"))
    }

    @Test
    fun branchAttachmentsAndExportIsolateOffBranchAndDraftFiles() {
        val u1 = msg("u1", null, "user", "Q1", 1)
        val r1 = msg("r1", "u1", "assistant", "R1", 2)
        val u2a = msg("u2a", "r1", "user", "Q2A", 3)
        val u2b = msg("u2b", "r1", "user", "Q2B", 4)
        val all = listOf(u1, r1, u2a, u2b)
        val atts = listOf(
            AttachmentEntity("a1", "u1", "c1", "root.png", "image/png", "/p/root.png", 1),
            AttachmentEntity("a2", "u2a", "c1", "branchA.png", "image/png", "/p/a.png", 3),
            AttachmentEntity("a3", "u2b", "c1", "branchB.png", "image/png", "/p/b.png", 4),
            AttachmentEntity("draft", null, "c1", "draft.png", "image/png", "/p/draft.png", 5),
        )

        val exportA = branchForExport(all, atts, "u2a")
        assertEquals(listOf("u1", "r1", "u2a"), exportA.messages.map { it.id })
        assertEquals(listOf("a1", "a2"), exportA.attachments.map { it.id })

        val exportB = branchForExport(all, atts, "u2b")
        assertEquals(listOf("u1", "r1", "u2b"), exportB.messages.map { it.id })
        assertEquals(listOf("a1", "a3"), exportB.attachments.map { it.id })
    }

    @Test
    fun deleteSubtreeAndNextLeafAfterDeleteFollowDeterministicRules() {
        val u1 = msg("u1", null, "user", "Q1", 1)
        val r1 = msg("r1", "u1", "assistant", "R1", 2)
        val u2a = msg("u2a", "r1", "user", "Q2A", 3)
        val r2a = msg("r2a", "u2a", "assistant", "R2A", 4)
        val u2b = msg("u2b", "r1", "user", "Q2B", 5)
        val r2b = msg("r2b", "u2b", "assistant", "R2B", 6)
        val all = listOf(u1, r1, u2a, r2a, u2b, r2b)

        // 1. Delete second sibling u2b -> removes u2b + r2b, switches to previous sibling's leaf r2a
        val delB = subtreeIds(all, "u2b")
        assertEquals(setOf("u2b", "r2b"), delB)
        assertEquals("r2a", nextLeafAfterDelete(all, "u2b", delB))

        // 2. Delete first sibling u2a -> switches to next sibling's leaf r2b
        val delA = subtreeIds(all, "u2a")
        assertEquals(setOf("u2a", "r2a"), delA)
        assertEquals("r2b", nextLeafAfterDelete(all, "u2a", delA))

        // 3. Delete ancestor r1 -> removes r1 and both child branches, falls back to parent u1
        val delR1 = subtreeIds(all, "r1")
        assertEquals(setOf("r1", "u2a", "r2a", "u2b", "r2b"), delR1)
        assertEquals("u1", nextLeafAfterDelete(all, "r1", delR1))

        // 4. Delete root u1 -> conversation becomes empty (null)
        val delRoot = subtreeIds(all, "u1")
        assertEquals(all.map { it.id }.toSet(), delRoot)
        assertNull(nextLeafAfterDelete(all, "u1", delRoot))
    }
}
