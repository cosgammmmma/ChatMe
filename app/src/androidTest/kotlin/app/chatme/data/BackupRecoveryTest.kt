package app.chatme.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BackupRecoveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun newDb() = Room.inMemoryDatabaseBuilder(context, AppDb::class.java).build()
    private val conversation = ConversationEntity(
        "c", "附件讨论", "p", "m", 1, 3, draftText = "本机未发草稿", currentLeafId = "reply",
        routeModeId = "mode", routeCaseId = "case",
    )
    private val question = MessageEntity("question", "c", null, "user", "分析附件", 1, true)
    private val reply = MessageEntity("reply", "c", "question", "assistant", "结论", 2, true)
    private val provider = ProviderEntity("p", "测试", "https://example.org/v1", "openai", 1, 1)

    @Test fun restoreRetainsLocalDraftAndFilesButNeverCreatesCrossDeviceReferences() = runBlocking {
        val src = newDb()
        val dst = newDb()
        val file = File.createTempFile("chatme", ".txt", context.cacheDir).apply { writeText("原件") }
        try {
            src.providers().upsert(provider)
            src.models().upsert(listOf(ModelEntity("m", "p", "test", "测试", "NO", "manual", null, null, "", false, 1)))
            src.routes().upsertMode(RouteModeEntity("mode", "工作", 1, 1))
            src.routes().upsertCases(listOf(RouteCaseEntity("case", "mode", 0, "阅读", "p", "m", "default")))
            src.prompts().upsert(PromptEntity(2L, "审阅", "列出要点"))
            src.chat().upsertConversation(conversation)
            src.chat().upsertMessage(question)
            src.chat().upsertMessage(reply)
            src.chat().upsertMessage(reply.copy(id = "other", text = "历史回答", createdAt = 3, active = false))
            val attachment = AttachmentEntity("saved", question.id, "c", file.name, "text/plain", file.path, 1)
            src.chat().upsertAttachment(attachment)
            src.chat().upsertAttachment(attachment.copy(id = "draft", messageId = null))
            src.chat().upsertConversation(conversation.copy(id = "skip", title = "未选择的会话", currentLeafId = "skip-q"))
            src.chat().upsertMessage(question.copy(id = "skip-q", conversationId = "skip", text = "未选择的正文"))
            val raw = serializeKeylessBackup(exportKeylessBackup(src, conversationIds = setOf("c")))
            assertFalse(raw.contains("未选择的"))
            assertEquals(2, exportKeylessBackup(src).conversations.size)
            assertTrue(runCatching { exportKeylessBackup(src, conversationIds = setOf("missing")) }.isFailure)
            assertFalse(raw.contains(file.path))
            assertFalse(raw.contains("原件"))
            assertFalse(raw.contains(conversation.draftText))
            val before = snapshot(src)
            val unsupported = org.json.JSONObject(raw).put("version", 999).toString()
            assertTrue(runCatching { importKeylessBackup(src, unsupported) }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(before, snapshot(src))
            assertEquals("原件", file.readText())
            importKeylessBackup(dst, raw)
            assertEquals(listOf("c"), dst.chat().allConversations().map { it.id })
            assertTrue(dst.chat().allAttachments().isEmpty())
            assertEquals("", dst.chat().conversation("c")!!.draftText)
            assertEquals(src.chat().messages("c"), dst.chat().messages("c"))
            assertEquals(src.prompts().all(), dst.prompts().all())
            assertEquals(src.routes().allCases(), dst.routes().allCases())

            src.chat().upsertMessage(reply.copy(id = "later", text = "后续回答", createdAt = 4))
            src.chat().updateCurrentLeaf("c", "later", 4)
            importKeylessBackup(src, raw)
            assertEquals(conversation, src.chat().conversation("c"))
            assertEquals(4, src.chat().messages("c").size)
            assertEquals(listOf(question, reply), src.chat().messages("c").filter { it.active })
            assertEquals(2, src.chat().attachments("c").size)
            assertEquals("原件", file.readText())
        } finally {
            file.delete()
            src.close()
            dst.close()
        }
    }

    @Test fun restoreStaticHistoryWithoutOptionalFieldsIntoRoom() = runBlocking {
        val db = newDb()
        try {
            val raw = """{"format":"chatme_backup_v2","version":2,"providers":[],"models":[],
                "conversations":[{"id":"c","title":"旧对话"}],
                "messages":[{"id":"q","conversationId":"c","role":"user","text":"旧问题","createdAt":1},
                {"id":"r","conversationId":"c","parentId":"q","role":"assistant","status":"streaming","createdAt":2,
                "toolTrace":[{"version":1,"source":"gone","tool":"text","id":"a","summary":"文本","result":"雪\n\"🌍\""}]}]}"""
            importKeylessBackup(db, raw)
            assertEquals("文本 = 雪\n\"🌍\"", db.chat().messages("c").last().toolLabels())
            val before = snapshot(db)
            assertTrue(runCatching { importKeylessBackup(db, raw.replace("\"version\":1", "\"version\":3")) }.isFailure)
            assertEquals(before, snapshot(db))
            assertEquals("r", db.chat().conversation("c")!!.currentLeafId)
            assertEquals("旧问题", db.chat().messages("c").first().text)
            assertEquals("interrupted", db.chat().messages("c").last().status)
        } finally {
            db.close()
        }
    }

    // Query Room directly: a backup projection would hide drafts, files and local settings.
    private suspend fun snapshot(db: AppDb) = mapOf(
        "providers" to db.providers().all(), "models" to db.models().all(),
        "conversations" to db.chat().allConversations(), "messages" to db.chat().allMessages(),
        "attachments" to db.chat().allAttachments(), "settings" to db.settings().all(),
        "modes" to db.routes().allModes(), "cases" to db.routes().allCases(), "prompts" to db.prompts().all(),
    )

    private suspend fun assertRejectedWithoutChanges(db: AppDb, backup: KeylessBackup) {
        val raw = serializeKeylessBackup(backup)
        parseKeylessBackup(raw) // A malformed input would never reach the transaction.
        val before = snapshot(db)
        val result = runCatching { importKeylessBackup(db, raw) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertEquals(before, snapshot(db))
    }

    @Test fun messageOwnerConflictRollsBackEntireTransaction() = runBlocking {
        val db = newDb()
        try {
            val local = conversation.copy(id = "local", currentLeafId = question.id)
            db.chat().upsertConversation(local)
            db.chat().upsertMessage(question.copy(conversationId = local.id))
            db.chat().upsertAttachment(AttachmentEntity("d", null, local.id, "draft.txt", "text/plain", "/test/d", 1))
            db.settings().upsert(AppSettingEntity(KEY_TEMPERATURE, "0.2"))
            val earlier = conversation.copy(id = "earlier", currentLeafId = "other")
            val backup = KeylessBackup(
                3, listOf(provider), emptyList(), listOf(earlier, conversation),
                listOf(question.copy(id = "other", conversationId = earlier.id), question, reply),
                listOf(AppSettingEntity(KEY_TEMPERATURE, "0.8")), emptyList(), emptyList(),
            )
            assertRejectedWithoutChanges(db, backup)
        } finally {
            db.close()
        }
    }

    @Test fun providerAddressOrProtocolConflictRollsBackEarlierProvider() = runBlocking {
        val db = newDb()
        try {
            db.providers().upsert(provider)
            for (conflict in listOf(provider.copy(baseUrl = "https://other.example/v1"), provider.copy(kind = "anthropic"))) {
                assertRejectedWithoutChanges(db, KeylessBackup(
                    3, listOf(provider.copy(id = "new"), conflict), emptyList(), listOf(conversation),
                    listOf(question, reply), emptyList(), emptyList(), emptyList(),
                ))
            }
        } finally {
            db.close()
        }
    }

    @Test fun explicitBackupChoiceReplacesTerminalButKeepsLocalDescendantAndDraft() = runBlocking {
        val db = newDb()
        try {
            val child = question.copy(id = "child", parentId = reply.id, createdAt = 5)
            db.chat().upsertConversation(conversation.copy(currentLeafId = child.id, updatedAt = 5))
            db.chat().upsertMessage(question)
            db.chat().upsertMessage(reply.copy(text = "本机较新终态", createdAt = 4, failureSummary = "本机摘要"))
            db.chat().upsertMessage(child)
            val backup = KeylessBackup(3, listOf(provider), emptyList(), listOf(conversation),
                listOf(question, reply), emptyList(), emptyList(), emptyList())
            val before = snapshot(db)
            val plan = previewRestore(db, serializeKeylessBackup(backup))
            assertEquals(1, plan.differences.size)
            assertEquals(before, snapshot(db))
            assertTrue(runCatching { applyRestore(db, plan, null) }.isFailure)
            assertEquals(before, snapshot(db))
            applyRestore(db, plan, ConflictChoice.BACKUP)
            assertEquals(conversation, db.chat().conversation("c"))
            assertEquals(listOf(question, reply, child.copy(active = false)), db.chat().messages("c"))
        } finally {
            db.close()
        }
    }

    @Test fun adoptingChangedQuestionForksItsChildrenWithoutRebindingLocalFiles() = runBlocking {
        val db = newDb()
        try {
            db.chat().upsertConversation(conversation)
            db.chat().upsertMessage(question)
            db.chat().upsertMessage(reply)
            val file = AttachmentEntity("saved", question.id, "c", "original.txt", "text/plain", "/test/original", 1)
            db.chat().upsertAttachment(file)
            val raw = serializeKeylessBackup(KeylessBackup(3, listOf(provider), emptyList(), listOf(conversation),
                listOf(question.copy(text = "不同问题"), reply.copy(text = "不同回答")), emptyList(), emptyList(), emptyList()))
            val plan = previewRestore(db, raw)
            assertTrue(plan.differences.first().contains(file.name))
            applyRestore(db, plan, ConflictChoice.BACKUP)
            val all = db.chat().messages("c")
            val branch = resolveBranchPath(all, db.chat().conversation("c")!!.currentLeafId)
            assertEquals(listOf("不同问题", "不同回答"), branch.map { it.text })
            assertTrue(branch.all { it.active })
            assertEquals(setOf(question.copy(active = false), reply.copy(active = false)), all.filterNot { it.active }.toSet())
            assertEquals(file, db.chat().allAttachments().single())
        } finally { db.close() }
    }

    @Test fun promptAndMessagePreviewRechecksLocalDataAndRollsBackFailedBatch() = runBlocking {
        val db = newDb()
        try {
            db.chat().upsertConversation(conversation)
            db.chat().upsertMessage(question)
            db.chat().upsertMessage(reply)
            val prompt = PromptEntity(8, "标题", "本机")
            db.prompts().upsert(prompt)
            val raw = serializeKeylessBackup(KeylessBackup(3, listOf(provider), emptyList(), listOf(conversation),
                listOf(question, reply.copy(status = "interrupted")), emptyList(), emptyList(), emptyList(), listOf(prompt.copy(body = "备份"))))
            val plan = previewRestore(db, raw)
            assertEquals(2, plan.differences.size)
            db.chat().updateDraft("c", "changed", 6)
            assertTrue(runCatching { applyRestore(db, plan, ConflictChoice.BACKUP) }.isFailure)
            val fresh = previewRestore(db, raw)
            val before = snapshot(db)
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_prompt BEFORE INSERT ON prompts BEGIN SELECT RAISE(ABORT,'prompt'); END")
            assertTrue(runCatching { applyRestore(db, fresh, ConflictChoice.BACKUP) }.isFailure)
            assertEquals(before, snapshot(db))
            applyRestore(db, fresh, ConflictChoice.LOCAL)
            assertEquals(reply, db.chat().messages("c").last())
            assertEquals(prompt, db.prompts().all().single())
            assertEquals("changed", db.chat().conversation("c")!!.draftText)
        } finally { db.close() }
    }

    @Test fun skillFailureAfterCommitInvalidatesOldTicketsExactlyOnce() = runBlocking {
        val db = newDb()
        try {
            val skill = app.chatme.core.SkillFormat.create("sample", "说明", "正文")
            val incoming = exportKeylessBackup(db).copy(providers = listOf(provider),
                userSkills = listOf(BackupSkill(skill.name, true, skill.source)))
            val plan = previewRestore(db, serializeKeylessBackup(incoming))
            val epoch = db.admission.ticket()
            val result = applyRestore(db, plan, null) { _, _ -> throw java.io.IOException("disk full") }
            assertTrue(result.skillMergeFailed)
            assertEquals(provider, db.providers().get(provider.id))
            assertEquals(epoch + 1, db.admission.ticket())
            db.admission.dispatch(epoch) { fail("旧批准不能跨越恢复") }
            assertThrows(IllegalStateException::class.java) { runBlocking { db.admission.write(epoch) { fail() } } }
        } finally { db.close() }
        Unit
    }

    @Test fun restoreRejectsLiveWritersAndStaleCommits() = runBlocking {
        val db = newDb()
        try {
            val gate = db.admission
            val epoch = gate.ticket()
            gate.write { assertTrue(runCatching { gate.restore { error("must not enter") } }.exceptionOrNull()?.message?.contains("正在写入") == true) }
            gate.restore { committed ->
                assertTrue(runCatching { saveGlobalSystemPrompt(db, "late") }.isFailure)
                assertFalse(gate.claim(ReplyRun("c", null, kotlinx.coroutines.Job())))
                committed()
            }
            assertTrue(runCatching { gate.write(epoch) { saveGlobalSystemPrompt(db, "late") } }.isFailure)
            assertNull(db.settings().get(KEY_GLOBAL_SYSTEM_PROMPT))
        } finally { db.close() }
    }

    @Test fun draftFileLivesUntilLastOwnerReleasesIt() = runBlocking {
        val db = newDb()
        val dir = File(context.cacheDir, UUID.randomUUID().toString()).apply { check(mkdir()) }
        val file = File(dir, "shared.txt").apply { writeText("共享") }
        val orphan = File(dir, "orphan.txt").apply { writeText("已删对话") }
        try {
            val draft = AttachmentEntity("d1", null, "c", "shared.txt", "text/plain", file.path, 1)
            db.chat().upsertConversation(conversation)
            db.chat().upsertConversation(conversation.copy(id = "other"))
            db.chat().upsertAttachment(draft)
            db.chat().upsertAttachment(draft.copy(id = "d2", conversationId = "other"))
            db.chat().upsertAttachment(draft.copy(id = "d3", conversationId = "gone", messageId = "old", localPath = orphan.path))
            recoverStorage(db, dir)
            assertFalse(orphan.exists())
            db.chat().deleteDraftAttachment("c", file.path)
            cleanupUnusedFiles(db, dir, listOf(File(dir, "./shared.txt").path))
            assertTrue(file.exists())
            assertEquals("other", db.chat().allAttachments().single().conversationId)
            db.chat().deleteDraftAttachment("other", file.path)
            readingFiles(listOf(file.path)) {
                cleanupUnusedFiles(db, dir, listOf(file.path))
                assertTrue(file.exists())
            }
            cleanupUnusedFiles(db, dir, listOf(file.path), setOf(File(dir, "./shared.txt").path))
            assertTrue(file.exists())
            val outside = File.createTempFile("outside", null, context.cacheDir)
            try {
                assertTrue(runCatching { cleanupUnusedFiles(db, dir, listOf(outside.path)) }.exceptionOrNull() is IllegalArgumentException)
                assertTrue(outside.exists())
            } finally {
                outside.delete()
            }
            cleanupUnusedFiles(db, dir, listOf(file.path))
            assertFalse(file.exists())
        } finally {
            db.close()
            file.delete()
            orphan.delete()
            dir.delete()
        }
    }
}
