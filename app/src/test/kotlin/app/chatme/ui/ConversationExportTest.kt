package app.chatme.ui

import app.chatme.ui.chat.BuiltInFormat
import app.chatme.ui.chat.ExportSnapshot
import app.chatme.ui.chat.exportSnapshot
import app.chatme.runtime.*

import app.chatme.core.Json
import app.chatme.data.ExportFork
import app.chatme.data.MessageEntity
import org.junit.Assert.*
import org.junit.Test

class ConversationExportTest {
    private fun message(id: Int, parent: Int?) =
        MessageEntity("$id", "chat", parent?.toString(), if (parent == null) "user" else "assistant", "正文$id", id.toLong(), true)

    private val state = ExportFork.state

    @Test fun markdownKeepsCalculationsAndAttachmentsInTheSelectedReply() {
        val old = state.exportSnapshot()
        checkMarkdown(old, ExportFork.first)
        val current = state.copy(currentLeafId = ExportFork.second.id).exportSnapshot()
        checkMarkdown(current, ExportFork.second)
        checkMarkdown(old, ExportFork.first)
    }

    private fun checkMarkdown(snapshot: ExportSnapshot, reply: MessageEntity) {
        val md = snapshot.format(BuiltInFormat.MARKDOWN)
        assertEquals("标题.md", md.fileName)
        assertEquals("text/markdown", md.mime)
        checkScope(md.content, reply)
        val calculation = if (reply == ExportFork.first) "6 * 7 = 42" else "13 + 18 = 31"
        val sections = md.content.split("## ")
        assertEquals(3, sections.size)
        assertTrue(sections[0].contains("> 系统提示词：prompt"))
        assertTrue(sections[1].startsWith("我"))
        assertTrue(sections[1].contains(ExportFork.question.text))
        assertTrue(sections[1].contains("题目.txt (text/plain)"))
        val file = state.attachments.single { it.messageId == reply.id }
        assertTrue(sections[2].startsWith("meme"))
        assertFalse(sections[2].contains("题目.txt"))
        assertFalse(sections[2].contains(ExportFork.question.text))
        assertTrue(sections[2].contains("输出 ${reply.completionTokens} tokens"))
        for (value in listOf(reply.text, reply.reasoning, calculation, "${file.name} (${file.mime})")) {
            assertTrue("缺少 $value", sections[2].contains(value))
            assertFalse(sections[0].contains(value) || sections[1].contains(value))
        }
    }

    @Test fun jsonKeepsTheOriginalPathAfterSwitchingLeaves() {
        val old = state.exportSnapshot()
        checkJson(old, ExportFork.first)
        val current = state.copy(currentLeafId = ExportFork.second.id).exportSnapshot()
        checkJson(current, ExportFork.second)
        checkJson(old, ExportFork.first)
    }

    private fun checkJson(snapshot: ExportSnapshot, reply: MessageEntity) {
        val json = snapshot.format(BuiltInFormat.JSON, 123)
        assertEquals("标题.json", json.fileName)
        assertEquals("application/json", json.mime)
        checkScope(json.content, reply)
        val root = (Json.parse(json.content) as Json.Obj).map
        assertEquals(Json.Str("chat"), root["conversationId"])
        assertEquals(Json.Str("标题"), root["title"])
        assertEquals(Json.Str("prompt"), root["systemPrompt"])
        assertEquals(Json.Num(123.0), root["exportedAt"])
        val messages = (root["messages"] as Json.Arr).items
        assertEquals(2, messages.size)
        listOf(ExportFork.question, reply).forEachIndexed { index, expected ->
            val row = (messages[index] as Json.Obj).map
            assertEquals(Json.Str(expected.id), row["id"])
            assertEquals(if (index == 0) Json.Null else Json.Str("q"), row["parentId"])
            assertEquals(Json.Str(expected.role), row["role"])
            assertEquals(Json.Str(expected.text), row["text"])
            assertEquals(Json.Str(expected.reasoning), row["reasoning"])
            assertEquals(if (index == 0) null else Json.parse(reply.toolTrace), row["toolTrace"])
            val file = state.attachments.single { it.messageId == expected.id }
            val attachment = (row["attachments"] as Json.Arr).items.single() as Json.Obj
            assertEquals(mapOf("name" to Json.Str(file.name), "mime" to Json.Str(file.mime)), attachment.map)
        }
    }

    private fun checkScope(raw: String, reply: MessageEntity) {
        ExportFork.assertPrivateDataAbsent(raw)
        val other = state.messages.single { it.role == "assistant" && it.id != reply.id }
        val file = state.attachments.single { it.messageId == other.id }
        val traceMarkers = if (other == ExportFork.first) listOf("calcA", "6 * 7") else listOf("calcB", "13 + 18")
        for (marker in listOf(other.text, other.reasoning, file.name, file.mime) + traceMarkers) {
            assertFalse("混入旁支 $marker", raw.contains(marker))
        }
    }

    @Test fun rejectsMismatchedSession() {
        assertThrows(IllegalArgumentException::class.java) { state.copy(sessionKey = "other").exportSnapshot() }
    }

    @Test fun longBranchUsesIterativeTraversal() {
        val chain = (1..10000).map { message(it, if (it > 1) it - 1 else null) }
        val state = ChatState(sessionKey = "chat", conversationId = "chat", messages = chain, currentLeafId = "10000")
        val md = state.exportSnapshot().format(BuiltInFormat.MARKDOWN)
        assertEquals(10000, md.content.lineSequence().count { it.startsWith("正文") })
    }
}
