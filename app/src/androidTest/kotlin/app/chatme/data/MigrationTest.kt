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
            helper.runMigrationsAndValidate(name, 3, true, AppDb.MIGRATION_2_3).close()
            val db = Room.databaseBuilder(context, AppDb::class.java, name)
                .addMigrations(AppDb.MIGRATION_2_3).build()
            try {
                assertEquals("default", db.chat().conversation("c")!!.effort)
                assertEquals("m", db.chat().conversation("c")!!.modelId)
                assertEquals("保留正文", db.chat().messages("c").single().text)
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
}
