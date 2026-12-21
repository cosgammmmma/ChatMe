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

    @Test fun currentBackupWithoutOptionalFieldsLoadsButLegacyIsRejected() {
        // Literal fixture, independent of the current serializer.
        val raw = """
            {"format":"chatme_backup_v2","version":2,"providers":[],"models":[],
             "conversations":[{"id":"a","title":"旧对话"}],
             "messages":[{"id":"u","conversationId":"a","role":"user","text":"旧文本"},
                         {"id":"r","parentId":"u","conversationId":"a","role":"assistant","status":"streaming"}]}
        """.trimIndent()
        val result = parseKeylessBackup(raw)
        assertThrows(IllegalArgumentException::class.java) {
            parseKeylessBackup(raw.replace("backup_v2", "backup_v1").replace("\"version\":2", "\"version\":1"))
        }
        assertEquals("旧对话", result.conversations.single().title)
        assertEquals("旧文本", result.messages.first().text)
        assertEquals("interrupted", result.messages.last().status)
        assertEquals("u", result.messages.last().parentId)
        assertTrue(result.prompts.isEmpty())
        assertTrue(result.routeCases.isEmpty())
    }

    @Test fun unregisteredTextToolRoundTripsWithoutArguments() {
        val record = ToolRecord("gone.plugin", "translate", "call:1", "译文", "\"引号\"\n雪🌍\\end")
        val saved = reply.copy(toolTrace = listOf(record).traceJson(), status = "failed", failureSummary = "HTTP 401")
        val raw = serializeKeylessBackup(backup.copy(messages = listOf(root, saved)))
        val restored = parseKeylessBackup(raw).messages.last()
        assertEquals(saved, restored)
        assertEquals(listOf(record), restored.history())
        assertEquals("译文 = ${record.result}", restored.toolLabels())
        val branch = BranchExport(listOf(root, saved), emptyList())
        assertTrue(exportConversationMarkdown("标题", "", branch).contains("雪🌍\\end"))
        assertTrue(exportConversationJson("a", "标题", "", branch, 1).contains(saved.toolTrace))
        val secret = serializeKeylessBackup(backup.copy(messages = listOf(root, saved.copy(failureSummary = "mock-key"))))
        assertFalse(secret.contains("mock-key"))
        assertEquals("请求失败", parseKeylessBackup(secret).messages.last().failureSummary)
        assertThrows(IllegalArgumentException::class.java) { parseKeylessBackup(raw.replace("HTTP 401", "mock-key")) }
        assertThrows(IllegalArgumentException::class.java) { parseKeylessBackup(raw.replace("\"assistant\"", "\"user\"")) }
        for (invalid in listOf(listOf(record, record), listOf(record.copy(result = "x".repeat(8193))),
            List(MAX_TRACE_RECORDS + 1) { record.copy(id = "$it") }, List(4) { record.copy(id = "$it", result = "雪".repeat(8192)) })) {
            assertThrows(IllegalArgumentException::class.java) { invalid.traceJson() }
        }
    }

    @Test fun corruptOrMisplacedLocalHistoryStopsEveryRichOutput() {
        for (bad in listOf(reply.copy(toolTrace = "[{}]"), reply.copy(toolTrace = "[1"),
            root.copy(toolTrace = ExportFork.first.toolTrace))) {
            val branch = BranchExport(listOf(root, bad), emptyList())
            assertThrows(RuntimeException::class.java) { exportConversationMarkdown("标题", "", branch) }
            assertThrows(RuntimeException::class.java) { exportConversationJson("a", "标题", "", branch, 1) }
            assertThrows(RuntimeException::class.java) { serializeKeylessBackup(backup.copy(messages = listOf(root, bad))) }
        }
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
