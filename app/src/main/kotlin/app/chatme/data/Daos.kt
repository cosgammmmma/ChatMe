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
    @Query("SELECT * FROM models ORDER BY removed, displayName")
    fun observeAll(): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models ORDER BY providerId, id")
    suspend fun all(): List<ModelEntity>

    @Query("DELETE FROM models WHERE providerId = :providerId")
    suspend fun deleteForProvider(providerId: String)

    @Query("SELECT * FROM models WHERE providerId = :providerId")
    suspend fun forProvider(providerId: String): List<ModelEntity>

    @Query("SELECT * FROM models WHERE id = :id")
    suspend fun get(id: String): ModelEntity?

    @Query("SELECT * FROM models WHERE providerId = :providerId AND remoteId = :remoteId LIMIT 1")
    suspend fun byRemoteId(providerId: String, remoteId: String): ModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rows: List<ModelEntity>)

    @Query("UPDATE models SET hidden = :hidden, updatedAt = :now WHERE id = :id")
    suspend fun setHidden(id: String, hidden: Boolean, now: Long)

    @Query("DELETE FROM models WHERE id = :id")
    suspend fun deleteModel(id: String)

    @Query("UPDATE models SET removed = 1, updatedAt = :now WHERE providerId = :providerId AND manual = 0")
    suspend fun markAllMissing(providerId: String, now: Long)

    @Query("UPDATE models SET removed = 1, updatedAt = :now WHERE providerId = :providerId AND manual = 0 AND remoteId IN (:remoteIds)")
    suspend fun markMissingByRemoteIds(providerId: String, remoteIds: List<String>, now: Long)
}

@Dao
interface ChatDao {
    @Query("UPDATE conversations SET draftText = :text, updatedAt = :now WHERE id = :id")
    suspend fun updateDraft(id: String, text: String, now: Long)

    @Query("UPDATE conversations SET draftText = '' WHERE id = :id AND draftText = :sentText")
    suspend fun consumeDraft(id: String, sentText: String)

    @Query("SELECT * FROM conversations WHERE draftText != '' OR id IN (SELECT conversationId FROM attachments WHERE messageId IS NULL) ORDER BY updatedAt DESC LIMIT 1")
    suspend fun latestDraft(): ConversationEntity?

    @Query("SELECT id FROM conversations ORDER BY (id = :lastId) DESC, updatedAt DESC, id DESC LIMIT 1")
    suspend fun lastConversationId(lastId: String?): String?

    @Query("DELETE FROM attachments WHERE conversationId NOT IN (SELECT id FROM conversations)")
    suspend fun deleteOrphanAttachments()

    @Query("DELETE FROM attachments WHERE conversationId = :id AND messageId IS NULL")
    suspend fun clearDraftAttachments(id: String)

    @Insert
    suspend fun insertMessage(row: MessageEntity)

    @Query("UPDATE messages SET text = :text, reasoning = :reasoning, toolTrace = :trace WHERE conversationId = :session AND id = :id AND role = 'assistant' AND status = 'streaming'")
    suspend fun checkpoint(session: String, id: String, text: String, reasoning: String = "", trace: String = "[]"): Int

    @Query("""UPDATE messages SET text=:text, reasoning=:reasoning, toolTrace=:trace, status=:status,
        promptTokens=:prompt, completionTokens=:completion, failureSummary=:failure
        WHERE conversationId=:session AND id=:id AND role='assistant' AND status='streaming' AND :status IN ('complete','failed','stopped')""")
    suspend fun finish(session: String, id: String, text: String, reasoning: String, trace: String,
        status: String, prompt: Int?, completion: Int?, failure: String?): Int

    @Query("SELECT * FROM messages WHERE status = 'streaming'")
    suspend fun streamingMessages(): List<MessageEntity>

    @Query("UPDATE messages SET status = 'interrupted', toolTrace = :trace WHERE id = :id AND status = 'streaming'")
    suspend fun interruptMessage(id: String, trace: String)

    @Query("UPDATE messages SET status = 'interrupted' WHERE status = 'streaming'")
    suspend fun interruptUnfinished()

    @Query("SELECT * FROM attachments")
    suspend fun allAttachments(): List<AttachmentEntity>

    @Query("SELECT DISTINCT localPath FROM attachments")
    suspend fun attachmentPaths(): List<String>

    @Query("DELETE FROM attachments WHERE conversationId = :id")
    suspend fun deleteAttachments(id: String)

    @Query("DELETE FROM attachments WHERE conversationId = :conversationId AND localPath = :path AND messageId IS NULL")
    suspend fun deleteDraftAttachment(conversationId: String, path: String)

    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC")
    fun observeConversations(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC")
    suspend fun allConversations(): List<ConversationEntity>

    @Query("SELECT * FROM messages ORDER BY conversationId, createdAt")
    suspend fun allMessages(): List<MessageEntity>

    @Query(
        """
        SELECT c.id, c.title, c.updatedAt,
               (SELECT m.text FROM messages m
                WHERE m.conversationId = c.id
                  AND m.text LIKE '%' || :escaped || '%' ESCAPE '\'
                ORDER BY m.active DESC, m.createdAt DESC LIMIT 1) AS matchedText,
               (SELECT m.id FROM messages m
                WHERE m.conversationId = c.id
                  AND m.text LIKE '%' || :escaped || '%' ESCAPE '\'
                ORDER BY m.active DESC, m.createdAt DESC LIMIT 1) AS matchedMessageId,
               COALESCE((SELECT m.active FROM messages m
                WHERE m.conversationId = c.id
                  AND m.text LIKE '%' || :escaped || '%' ESCAPE '\'
                ORDER BY m.active DESC, m.createdAt DESC LIMIT 1), 1) AS matchedActive
        FROM conversations c
        WHERE c.title LIKE '%' || :escaped || '%' ESCAPE '\'
           OR EXISTS (
               SELECT 1 FROM messages m
               WHERE m.conversationId = c.id
                 AND m.text LIKE '%' || :escaped || '%' ESCAPE '\'
           )
        ORDER BY c.updatedAt DESC
        """
    )
    fun searchConversations(escaped: String): Flow<List<ConversationSearchHit>>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun conversation(id: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(row: ConversationEntity)

    @Query("UPDATE conversations SET providerId = :providerId, modelId = :modelId, effort = :effort, routeModeId = :routeModeId, routeCaseId = :routeCaseId, updatedAt = :now WHERE id = :id")
    suspend fun updateSelectionWithRoute(
        id: String,
        providerId: String?,
        modelId: String?,
        effort: String,
        routeModeId: String?,
        routeCaseId: String?,
        now: Long,
    )

    @Query("UPDATE conversations SET title = :title, updatedAt = :now WHERE id = :id")
    suspend fun updateTitle(id: String, title: String, now: Long)

    @Query("UPDATE conversations SET systemPrompt = :systemPrompt, updatedAt = :now WHERE id = :id")
    suspend fun updateSystemPrompt(id: String, systemPrompt: String, now: Long)

    @Query("UPDATE conversations SET currentLeafId = :leafId, updatedAt = :now WHERE id = :id")
    suspend fun updateCurrentLeaf(id: String, leafId: String?, now: Long)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteConversation(id: String)

    @Query("DELETE FROM messages WHERE conversationId = :id")
    suspend fun deleteMessages(id: String)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId AND id IN (:ids)")
    suspend fun deleteMessagesByIds(conversationId: String, ids: List<String>)

    @Query("DELETE FROM attachments WHERE conversationId = :conversationId AND messageId IN (:messageIds)")
    suspend fun deleteAttachmentsForMessages(conversationId: String, messageIds: List<String>)

    @Query("SELECT * FROM messages WHERE conversationId = :id ORDER BY createdAt")
    suspend fun messages(id: String): List<MessageEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE id IN (:ids) AND conversationId != :conversationId)")
    suspend fun hasMessageConflict(conversationId: String, ids: List<String>): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE status = 'streaming')")
    suspend fun hasStreamingMessages(): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(row: MessageEntity)

    @Query("UPDATE messages SET active = 0 WHERE conversationId = :conversationId")
    suspend fun deactivateAllMessages(conversationId: String)

    @Query("UPDATE messages SET active = 1 WHERE conversationId = :conversationId AND id IN (:ids)")
    suspend fun activateMessages(conversationId: String, ids: List<String>)

    @Query("SELECT * FROM attachments WHERE conversationId = :id")
    suspend fun attachments(id: String): List<AttachmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAttachment(row: AttachmentEntity)
}

@Dao
interface SettingsDao {
    @Query("SELECT * FROM app_settings WHERE `key` IN ('$KEY_DEFAULT_MODEL', '$KEY_DEFAULT_EFFORT', '$KEY_DEFAULT_CASE')")
    fun observeDefaults(): Flow<List<AppSettingEntity>>

    @Query("SELECT value FROM app_settings WHERE `key` = :key")
    fun observe(key: String): Flow<String?>

    @Query("SELECT value FROM app_settings WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Query("SELECT * FROM app_settings ORDER BY `key`")
    suspend fun all(): List<AppSettingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: AppSettingEntity)
}

@Dao
interface RouteDao {
    @Query("SELECT * FROM route_modes ORDER BY createdAt")
    fun observeModes(): Flow<List<RouteModeEntity>>

    @Query("SELECT * FROM route_modes ORDER BY createdAt")
    suspend fun allModes(): List<RouteModeEntity>

    @Query("SELECT * FROM route_modes WHERE id = :id")
    suspend fun getMode(id: String): RouteModeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMode(row: RouteModeEntity)

    @Query("DELETE FROM route_modes WHERE id = :id")
    suspend fun deleteMode(id: String)

    @Query("SELECT * FROM route_cases ORDER BY modeId, position")
    fun observeAllCases(): Flow<List<RouteCaseEntity>>

    @Query("SELECT * FROM route_cases ORDER BY modeId, position")
    suspend fun allCases(): List<RouteCaseEntity>

    @Query("SELECT * FROM route_cases WHERE modeId = :modeId ORDER BY position")
    suspend fun casesForMode(modeId: String): List<RouteCaseEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCases(rows: List<RouteCaseEntity>)

    @Query("DELETE FROM route_cases WHERE modeId = :modeId")
    suspend fun deleteCasesForMode(modeId: String)
}

@Dao
interface ArtifactDao {
    @Query("SELECT * FROM artifacts WHERE conversationId = :conversationId ORDER BY updatedAt DESC, artifactId ASC")
    fun observeForConversation(conversationId: String): Flow<List<ArtifactEntity>>

    @Query("SELECT * FROM artifacts WHERE conversationId = :conversationId ORDER BY updatedAt DESC, artifactId ASC")
    suspend fun forConversation(conversationId: String): List<ArtifactEntity>

    @Query("SELECT * FROM artifacts WHERE conversationId = :conversationId AND artifactId = :artifactId")
    suspend fun get(conversationId: String, artifactId: String): ArtifactEntity?

    @Query("SELECT * FROM artifacts ORDER BY conversationId, artifactId")
    suspend fun all(): List<ArtifactEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: ArtifactEntity)

    @Query("DELETE FROM artifacts WHERE conversationId = :conversationId")
    suspend fun deleteForConversation(conversationId: String)
}

data class ConversationSearchHit(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val matchedText: String?,
    val matchedMessageId: String? = null,
    val matchedActive: Boolean = true,
)

private const val MAX_SEARCH_QUERY_CHARS = 200

internal fun normalizeSearchQuery(raw: String): String =
    raw.filter { it >= ' ' || it == '\t' }.trim().take(MAX_SEARCH_QUERY_CHARS)

internal fun escapeLikeQuery(normalized: String): String = buildString(normalized.length) {
    normalized.forEach { ch ->
        when (ch) {
            '\\', '%', '_' -> append('\\').append(ch)
            else -> append(ch)
        }
    }
}
