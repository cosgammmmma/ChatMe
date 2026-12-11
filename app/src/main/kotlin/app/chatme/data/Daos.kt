package app.chatme.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProviderDao {
    @Query("SELECT * FROM providers ORDER BY createdAt")
    fun observe(): Flow<List<ProviderEntity>>

    @Query("SELECT * FROM providers ORDER BY createdAt")
    suspend fun all(): List<ProviderEntity>

    @Query("SELECT * FROM providers WHERE id = :id")
    suspend fun get(id: String): ProviderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: ProviderEntity)

    @Query("DELETE FROM providers WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface ModelDao {
    @Query("SELECT * FROM models WHERE providerId = :providerId ORDER BY removed, displayName")
    fun observe(providerId: String): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models WHERE providerId = :providerId")
    suspend fun forProvider(providerId: String): List<ModelEntity>

    @Query("SELECT * FROM models WHERE id = :id")
    suspend fun get(id: String): ModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rows: List<ModelEntity>)

    @Query("UPDATE models SET removed = 1, updatedAt = :now WHERE providerId = :providerId AND remoteId NOT IN (:keep)")
    suspend fun markMissing(providerId: String, keep: List<String>, now: Long)
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC")
    fun observeConversations(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE title LIKE '%' || :q || '%' ORDER BY updatedAt DESC")
    fun search(q: String): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun conversation(id: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(row: ConversationEntity)

    @Query("UPDATE conversations SET providerId = :providerId, modelId = :modelId, effort = :effort, updatedAt = :now WHERE id = :id")
    suspend fun updateSelection(id: String, providerId: String?, modelId: String?, effort: String, now: Long)

    @Query("UPDATE conversations SET updatedAt = :now WHERE id = :id")
    suspend fun touch(id: String, now: Long)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteConversation(id: String)

    @Query("DELETE FROM messages WHERE conversationId = :id")
    suspend fun deleteMessages(id: String)

    @Query("SELECT * FROM messages WHERE conversationId = :id ORDER BY createdAt")
    fun observeMessages(id: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE conversationId = :id ORDER BY createdAt")
    suspend fun messages(id: String): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(row: MessageEntity)

    @Query("UPDATE messages SET active = 0 WHERE conversationId = :conversationId AND parentId IS :parentId AND role = :role")
    suspend fun deactivateSiblings(conversationId: String, parentId: String?, role: String)

    @Query("SELECT * FROM attachments WHERE conversationId = :id")
    suspend fun attachments(id: String): List<AttachmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAttachment(row: AttachmentEntity)
}
