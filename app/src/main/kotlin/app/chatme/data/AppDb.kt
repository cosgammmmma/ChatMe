package app.chatme.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ProviderEntity::class,
        ModelEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        AttachmentEntity::class,
        PromptEntity::class,
    ],
    version = 9,
    exportSchema = true,
)
@androidx.room.TypeConverters(TierConverter::class)
abstract class AppDb : RoomDatabase() {
    abstract fun providers(): ProviderDao
    abstract fun models(): ModelDao
    abstract fun chat(): ChatDao

    abstract fun prompts(): PromptDao

    companion object {
        private fun insertSystemPrompt(db: SupportSQLiteDatabase) {
            db.execSQL("INSERT INTO prompts (id, name, body, enabled) VALUES (?, ?, ?, 1)",
                arrayOf(SYSTEM_PROMPT_ID, "系统提示词", DEFAULT_SYSTEM_TEXT))
        }

        val DEFAULT_PROMPTS = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) = insertSystemPrompt(db)
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE models ADD COLUMN visionModelId TEXT")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE models ADD COLUMN isProfile INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE models ADD COLUMN manualBase INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE models ADD COLUMN avatar TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE models ADD COLUMN tiers TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE models ADD COLUMN defaultTierId TEXT")
                db.execSQL("ALTER TABLE conversations ADD COLUMN tierId TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN actualModelId TEXT")
                db.execSQL("CREATE TABLE prompts (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, body TEXT NOT NULL, enabled INTEGER NOT NULL)")
                insertSystemPrompt(db)
                // Keep existing conversation model IDs on the new profiles; refresh operates on separate catalog rows.
                db.execSQL("""
                    INSERT INTO models (id, providerId, remoteId, displayName, vision, visionSource,
                        contextWindow, maxOutput, efforts, removed, updatedAt, isProfile, manualBase)
                    SELECT lower(hex(randomblob(16))), m.providerId, m.remoteId, m.displayName, m.vision, m.visionSource,
                        m.contextWindow, m.maxOutput, m.efforts, m.removed, m.updatedAt, 0, 0
                    FROM models m
                    WHERE EXISTS (SELECT 1 FROM conversations c WHERE c.modelId = m.id AND c.providerId = m.providerId)
                """.trimIndent())
                db.execSQL("""
                    UPDATE models SET isProfile = 1, removed = 0
                    WHERE EXISTS (SELECT 1 FROM conversations c WHERE c.modelId = models.id AND c.providerId = models.providerId)
                """.trimIndent())
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN currentLeafId TEXT")
                db.execSQL(
                    """
                    UPDATE conversations
                    SET currentLeafId = (
                        SELECT m.id FROM messages m
                        WHERE m.conversationId = conversations.id AND m.active = 1
                        ORDER BY m.createdAt DESC, m.rowid DESC
                        LIMIT 1
                    )
                    WHERE currentLeafId IS NULL
                    """.trimIndent(),
                )
            }
        }
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN reasoning TEXT NOT NULL DEFAULT ''")
            }
        }
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN draftText TEXT NOT NULL DEFAULT ''")
            }
        }
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN status TEXT NOT NULL DEFAULT 'complete'")
                db.execSQL("ALTER TABLE providers ADD COLUMN revision INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE messages SET status = 'interrupted' WHERE role = 'assistant' AND text = ''")
            }
        }
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN effort TEXT NOT NULL DEFAULT 'default'")
            }
        }

        fun open(context: Context): AppDb = Room.databaseBuilder(
            context.applicationContext,
            AppDb::class.java,
            "chatme.db",
        ).addCallback(DEFAULT_PROMPTS).addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9).build()
    }
}
