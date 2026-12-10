package app.chatme.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ProviderEntity::class,
        ModelEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        AttachmentEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class AppDb : RoomDatabase() {
    abstract fun providers(): ProviderDao
    abstract fun models(): ModelDao
    abstract fun chat(): ChatDao

    companion object {
        fun open(context: Context): AppDb = Room.databaseBuilder(
            context.applicationContext,
            AppDb::class.java,
            "chatme.db",
        ).fallbackToDestructiveMigration().build()
    }
}
