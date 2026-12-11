package app.chatme.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.chatme.secure.Keys
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDb::class.java)

    @Test
    fun upgradeKeepsChatsAttachmentsProvidersAndEncryptedKeys() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-phase-one"
        context.deleteDatabase(name)
        val keys = Keys(context)
        keys.put("migration-provider", "test-migration-key")
        try {
            helper.createDatabase(name, 2).use { db ->
                db.execSQL("INSERT INTO providers VALUES ('migration-provider','供应商','https://example.com/v1','openai',1,1)")
                db.execSQL("INSERT INTO models VALUES ('m','migration-provider','model','模型','UNKNOWN','unknown',NULL,NULL,'low,high',0,1)")
                db.execSQL("INSERT INTO conversations VALUES ('c','旧对话','migration-provider','m',1,1)")
                db.execSQL("INSERT INTO messages VALUES ('msg','c',NULL,'user','保留正文',1,1)")
                db.execSQL("INSERT INTO attachments VALUES ('a','msg','c','附件.txt','text/plain','/test',1)")
            }
            helper.runMigrationsAndValidate(
                name, 9, true,
                AppDb.MIGRATION_2_3, AppDb.MIGRATION_3_4, AppDb.MIGRATION_4_5, AppDb.MIGRATION_5_6, AppDb.MIGRATION_6_7, AppDb.MIGRATION_7_8, AppDb.MIGRATION_8_9,
            ).close()
            val db = Room.databaseBuilder(context, AppDb::class.java, name)
                .addMigrations(AppDb.MIGRATION_2_3, AppDb.MIGRATION_3_4, AppDb.MIGRATION_4_5, AppDb.MIGRATION_5_6, AppDb.MIGRATION_6_7, AppDb.MIGRATION_7_8, AppDb.MIGRATION_8_9).build()
            try {
                assertEquals("default", db.chat().conversation("c")!!.effort)
                assertEquals("m", db.chat().conversation("c")!!.modelId)
                val profile = db.models().get("m")!!
                assertTrue(profile.isProfile)
                assertNull(profile.visionModelId)
                val target = profile.resolveTarget(null, db.models().forProvider("migration-provider"))!!
                assertFalse(target.isProfile)
                assertEquals("model", target.remoteId)
                assertEquals(DEFAULT_SYSTEM_TEXT, db.prompts().all().single().body)
                assertEquals("msg", db.chat().conversation("c")!!.currentLeafId)
                assertEquals("保留正文", db.chat().messages("c").single().text)
                assertEquals("complete", db.chat().messages("c").single().status)
                assertEquals("", db.chat().messages("c").single().reasoning)
                assertEquals(0L, db.providers().get("migration-provider")!!.revision)
                assertEquals("附件.txt", db.chat().attachments("c").single().name)
                assertEquals("供应商", db.providers().get("migration-provider")!!.name)
                assertEquals("test-migration-key", Keys(context).get("migration-provider"))
            } finally {
                db.close()
            }
        } finally {
            keys.delete("migration-provider")
            context.deleteDatabase(name)
        }
    }

    @Test
    fun v3MigrationPreservesTextAndMarksEmptyAssistantInterrupted() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-phase-two"
        context.deleteDatabase(name)
        try {
            helper.createDatabase(name, 3).use { db ->
                db.execSQL("INSERT INTO providers VALUES ('p','供应商','https://example.com/v1','openai',1,1)")
                db.execSQL("INSERT INTO conversations VALUES ('c','保留对话','p',NULL,1,1,'high')")
                db.execSQL("INSERT INTO messages VALUES ('u','c',NULL,'user','提问',1,1)")
                db.execSQL("INSERT INTO messages VALUES ('r','c','u','assistant','',2,1)")
            }
            helper.runMigrationsAndValidate(name, 4, true, AppDb.MIGRATION_3_4).use { db ->
                db.query("SELECT status FROM messages WHERE id='r'").use { assertTrue(it.moveToFirst()); assertEquals("interrupted", it.getString(0)) }
                db.query("SELECT effort FROM conversations WHERE id='c'").use { assertTrue(it.moveToFirst()); assertEquals("high", it.getString(0)) }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test
    fun v4MigrationKeepsAttachmentsAndCheckpointAndStartsWithEmptyDraft() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-phase-two-b"
        context.deleteDatabase(name)
        try {
            helper.createDatabase(name, 4).use { db ->
                db.execSQL("INSERT INTO conversations VALUES ('c','旧对话',NULL,NULL,1,1,'default')")
                db.execSQL("INSERT INTO messages VALUES ('r','c',NULL,'assistant','已落盘片段',1,1,'streaming')")
                db.execSQL("INSERT INTO attachments VALUES ('a',NULL,'c','a.txt','text/plain','/private',1)")
            }
            helper.runMigrationsAndValidate(name, 5, true, AppDb.MIGRATION_4_5).use { db ->
                db.query("SELECT draftText FROM conversations WHERE id='c'").use { assertTrue(it.moveToFirst()); assertEquals("", it.getString(0)) }
                db.query("SELECT text FROM messages WHERE id='r'").use { assertTrue(it.moveToFirst()); assertEquals("已落盘片段", it.getString(0)) }
                db.query("SELECT localPath FROM attachments WHERE id='a'").use { assertTrue(it.moveToFirst()); assertEquals("/private", it.getString(0)) }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test
    fun v5MigrationAddsEmptyReasoningWithoutLosingExistingMessages() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-phase-four"
        context.deleteDatabase(name)
        try {
            helper.createDatabase(name, 5).use { db ->
                db.execSQL("INSERT INTO conversations VALUES ('c','历史对话',NULL,NULL,1,1,'default','草稿内容')")
                db.execSQL("INSERT INTO messages VALUES ('m1','c',NULL,'assistant','已有回答',1,1,'complete')")
            }
            helper.runMigrationsAndValidate(name, 6, true, AppDb.MIGRATION_5_6).use { db ->
                db.query("SELECT text, reasoning, status FROM messages WHERE id='m1'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("已有回答", it.getString(0))
                    assertEquals("", it.getString(1))
                    assertEquals("complete", it.getString(2))
                }
                db.query("SELECT draftText FROM conversations WHERE id='c'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("草稿内容", it.getString(0))
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test
    fun officialV7UpgradeKeepsSelectedBranchAndDraft() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-v15-profiles"
        try {
            helper.createDatabase(name, 7).use { db ->
                db.execSQL("INSERT INTO conversations VALUES ('c','自定义标题',NULL,NULL,1,3,'high','草稿','chosen')")
                db.execSQL("INSERT INTO messages VALUES ('u','c',NULL,'user','问题',1,1,'complete','')")
                db.execSQL("INSERT INTO messages VALUES ('chosen','c','u','assistant','选中的回答',2,1,'complete','摘要')")
                db.execSQL("INSERT INTO messages VALUES ('other','c','u','assistant','较新的回答',3,0,'complete','')")
            }
            helper.runMigrationsAndValidate(name, 8, true, AppDb.MIGRATION_7_8).use { db ->
                db.query("SELECT currentLeafId, draftText, title, effort FROM conversations").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(listOf("chosen", "草稿", "自定义标题", "high"), (0..3).map(it::getString))
                }
                db.query("SELECT reasoning, actualModelId FROM messages WHERE id='chosen'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("摘要", it.getString(0))
                    assertTrue(it.isNull(1))
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test
    fun v6MigrationBackfillsCurrentLeafIdFromLatestActiveMessage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-phase-five"
        context.deleteDatabase(name)
        try {
            helper.createDatabase(name, 6).use { db ->
                db.execSQL("INSERT INTO conversations VALUES ('c1','多轮对话',NULL,NULL,1,10,'default','')")
                db.execSQL("INSERT INTO conversations VALUES ('c2','空对话',NULL,NULL,2,2,'default','')")
                db.execSQL("INSERT INTO messages VALUES ('u1','c1',NULL,'user','Q1',1,1,'complete','')")
                db.execSQL("INSERT INTO messages VALUES ('r1','c1','u1','assistant','R1',2,1,'complete','思考1')")
                db.execSQL("INSERT INTO messages VALUES ('r1_old','c1','u1','assistant','R1旧',9,0,'complete','')")
                db.execSQL("INSERT INTO messages VALUES ('u2','c1','r1','user','Q2',3,1,'complete','')")
                db.execSQL("INSERT INTO messages VALUES ('r2','c1','u2','assistant','R2',4,1,'complete','')")
            }
            helper.runMigrationsAndValidate(name, 7, true, AppDb.MIGRATION_6_7).use { db ->
                db.query("SELECT currentLeafId FROM conversations WHERE id='c1'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("r2", it.getString(0))
                }
                db.query("SELECT currentLeafId FROM conversations WHERE id='c2'").use {
                    assertTrue(it.moveToFirst())
                    assertTrue(it.isNull(0))
                }
                db.query("SELECT reasoning FROM messages WHERE id='r1'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("思考1", it.getString(0))
                }
            }
        } finally { context.deleteDatabase(name) }
    }
}
