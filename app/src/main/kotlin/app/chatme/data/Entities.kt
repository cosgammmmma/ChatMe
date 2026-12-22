package app.chatme.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.ColumnInfo

/** Stable string ids so a later sync can address the same row. No cloud code here. */
@Entity(tableName = "providers")
data class ProviderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val baseUrl: String,
    val kind: String,
    val createdAt: Long,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "0") val revision: Long = 0,
)

@Entity(
    tableName = "models",
    indices = [Index("providerId")],
)
data class ModelEntity(
    @PrimaryKey val id: String,
    val providerId: String,
    val remoteId: String,
    val displayName: String,
    /** YES / NO / UNKNOWN. A manual override is not replaced by a later refresh. */
    val vision: String,
    val visionSource: String,
    val contextWindow: Int?,
    val maxOutput: Int?,
    /** Comma-separated reasoning efforts the API listed. Empty means unknown. */
    val efforts: String = "",
    val removed: Boolean,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "0") val manual: Boolean = false,
    @ColumnInfo(defaultValue = "0") val hidden: Boolean = false,
)

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val providerId: String?,
    val modelId: String?,
    val createdAt: Long,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "'default'") val effort: String = "default",
    @ColumnInfo(defaultValue = "''") val draftText: String = "",
    val currentLeafId: String? = null,
    @ColumnInfo(defaultValue = "''") val systemPrompt: String = "",
    val routeModeId: String? = null,
    val routeCaseId: String? = null,
)

@Entity(
    tableName = "messages",
    indices = [Index("conversationId"), Index("parentId")],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val parentId: String?,
    val role: String,
    val text: String,
    val createdAt: Long,
    val active: Boolean,
    @ColumnInfo(defaultValue = "'complete'") val status: String = "complete",
    @ColumnInfo(defaultValue = "''") val reasoning: String = "",
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val actualModelId: String? = null,
    @ColumnInfo(defaultValue = "'[]'") val toolTrace: String = "[]",
    val failureSummary: String? = null,
)

@Entity(tableName = "attachments")
data class AttachmentEntity(
    @PrimaryKey val id: String,
    val messageId: String?,
    val conversationId: String,
    val name: String,
    val mime: String,
    val localPath: String,
    val createdAt: Long,
    val draftDocument: String? = null,
)

@Entity(tableName = "app_settings")
data class AppSettingEntity(
    @PrimaryKey val key: String,
    val value: String,
)

@Entity(tableName = "route_modes")
data class RouteModeEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "route_cases",
    indices = [Index("modeId")],
)
data class RouteCaseEntity(
    @PrimaryKey val id: String,
    val modeId: String,
    val position: Int,
    val caseName: String,
    val providerId: String,
    val modelId: String,
    val effort: String,
)

@Entity(
    tableName = "artifacts",
    primaryKeys = ["conversationId", "artifactId"],
    indices = [Index("conversationId")],
)
data class ArtifactEntity(
    val conversationId: String,
    val artifactId: String,
    val type: String,
    val title: String,
    val version: Int,
    val payloadJson: String,
    val sourceReplyId: String? = null,
    val updatedAt: Long,
)
