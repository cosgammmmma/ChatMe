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
    ],
    version = 3,
    exportSchema = true,
)
abstract class AppDb : RoomDatabase() {
    abstract fun providers(): ProviderDao
    abstract fun models(): ModelDao
    abstract fun chat(): ChatDao

    companion object {
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN effort TEXT NOT NULL DEFAULT 'default'")
            }
        }

        fun open(context: Context): AppDb = Room.databaseBuilder(
            context.applicationContext,
            AppDb::class.java,
            "chatme.db",
        ).addMigrations(MIGRATION_2_3).build()
    }
}
