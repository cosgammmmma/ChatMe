package app.chatme.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

@Database(
    entities = [
        ProviderEntity::class,
        ModelEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        AttachmentEntity::class,
        AppSettingEntity::class,
        RouteModeEntity::class,
        RouteCaseEntity::class,
        PromptEntity::class,
        ArtifactEntity::class,
    ],
    version = 14,
    exportSchema = true,
)
abstract class AppDb : RoomDatabase() {
    internal val admission = Admission()
    internal val draftWrites = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun close() {
        draftWrites.cancel()
        super.close()
    }
    abstract fun providers(): ProviderDao
    abstract fun models(): ModelDao
    abstract fun chat(): ChatDao
    abstract fun settings(): SettingsDao
    abstract fun routes(): RouteDao
    abstract fun prompts(): PromptDao
    abstract fun artifacts(): ArtifactDao

    companion object {
        private fun insertSystemPrompt(db: SupportSQLiteDatabase) {
            db.execSQL(
                "INSERT OR IGNORE INTO prompts (id, name, body, enabled) VALUES (?, ?, ?, 1)",
                arrayOf(SYSTEM_PROMPT_ID, "系统提示词", DEFAULT_SYSTEM_TEXT),
            )
        }

        val DEFAULT_PROMPTS = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) = insertSystemPrompt(db)
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `artifacts` (`conversationId` TEXT NOT NULL, `artifactId` TEXT NOT NULL, `type` TEXT NOT NULL, `title` TEXT NOT NULL, `version` INTEGER NOT NULL, `payloadJson` TEXT NOT NULL, `sourceReplyId` TEXT, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`conversationId`, `artifactId`))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_artifacts_conversationId` ON `artifacts` (`conversationId`)")
            }
        }
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE attachments ADD COLUMN draftDocument TEXT")
            }
        }
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN failureSummary TEXT")
            }
        }
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN toolTrace TEXT NOT NULL DEFAULT '[]'")
            }
        }
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN actualModelId TEXT")
                db.execSQL("CREATE TABLE IF NOT EXISTS `prompts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `body` TEXT NOT NULL, `enabled` INTEGER NOT NULL)")
                insertSystemPrompt(db)
            }
        }
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN promptTokens INTEGER")
                db.execSQL("ALTER TABLE messages ADD COLUMN completionTokens INTEGER")
            }
        }
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE models ADD COLUMN manual INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE models ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE conversations ADD COLUMN systemPrompt TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE conversations ADD COLUMN routeModeId TEXT")
                db.execSQL("ALTER TABLE conversations ADD COLUMN routeCaseId TEXT")
                db.execSQL("CREATE TABLE IF NOT EXISTS `app_settings` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `route_modes` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `route_cases` (`id` TEXT NOT NULL, `modeId` TEXT NOT NULL, `position` INTEGER NOT NULL, `caseName` TEXT NOT NULL, `providerId` TEXT NOT NULL, `modelId` TEXT NOT NULL, `effort` TEXT NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_route_cases_modeId` ON `route_cases` (`modeId`)")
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
        ).addCallback(DEFAULT_PROMPTS)
            .addMigrations(
                MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6,
                MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11,
                MIGRATION_11_12,
                MIGRATION_12_13,
                MIGRATION_13_14,
            ).build()
    }
}
