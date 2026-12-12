package app.chatme.data

import org.junit.Assert.*
import org.junit.Test

class BackupIntegrityTest {
    private val first = ConversationEntity("a", "切换前", null, null, 1, 2, currentLeafId = "reply")
    private val second = ConversationEntity("b", "切换后", null, null, 1, 2)
    private val root = MessageEntity("root", "a", null, "user", "问题", 1, true)
    private val reply = MessageEntity("reply", "a", "root", "assistant", "回答", 2, true)
    private val alternate = reply.copy(id = "alternate", text = "另一分支", active = false)
    private val backup = KeylessBackup(
        2, emptyList(), emptyList(), listOf(first, second), listOf(root, reply, alternate),
        emptyList(), emptyList(), emptyList(),
    )

    @Test fun legacyV1WithoutOptionalFieldsStillLoads() {
        // Literal fixture, independent of the current serializer.
        val raw = """
            {"format":"chatme_backup_v1","version":1,"providers":[],"models":[],
             "conversations":[{"id":"a","title":"旧对话"}],
             "messages":[{"id":"u","conversationId":"a","role":"user","text":"旧文本"},
                         {"id":"r","parentId":"u","conversationId":"a","role":"assistant","status":"streaming"}]}
        """.trimIndent()
        val result = parseKeylessBackup(raw)
        assertEquals("旧对话", result.conversations.single().title)
        assertEquals("旧文本", result.messages.first().text)
        assertEquals("interrupted", result.messages.last().status)
        assertEquals("u", result.messages.last().parentId)
        assertTrue(result.prompts.isEmpty())
        assertTrue(result.routeCases.isEmpty())
    }

    @Test fun rejectsInvalidBranchesEvenWhenHidden() {
        val invalid = listOf(
            backup.copy(conversations = listOf(first, first)),
            backup.copy(conversations = listOf(first.copy(currentLeafId = "absent"))),
            backup.copy(messages = backup.messages + root),
            backup.copy(messages = backup.messages + alternate.copy(id = "ghost", conversationId = "missing")),
            backup.copy(messages = listOf(root, reply, alternate.copy(parentId = "absent"))),
            backup.copy(messages = listOf(root, reply, alternate.copy(conversationId = "b"))),
            backup.copy(messages = listOf(root, reply, alternate.copy(parentId = "cycle"), root.copy(id = "cycle", parentId = "alternate"))),
        )
        for (bad in invalid) {
            assertThrows(IllegalArgumentException::class.java) { parseKeylessBackup(serializeKeylessBackup(bad)) }
        }
        assertEquals(backup, parseKeylessBackup(serializeKeylessBackup(backup)))
    }

    @Test fun longReverseOrderedBranchesNeedNoRecursiveTraversal() {
        val chain = (1..5000).map { i ->
            root.copy(id = "m$i", parentId = if (i > 1) "m${i - 1}" else null, createdAt = i.toLong())
        }
        val long = backup.copy(
            conversations = listOf(first.copy(currentLeafId = chain.last().id)), messages = chain.reversed(),
        )
        val parsed = parseKeylessBackup(serializeKeylessBackup(long))
        assertEquals(chain, resolveBranchPath(parsed.messages, parsed.conversations.single().currentLeafId))
    }
}
