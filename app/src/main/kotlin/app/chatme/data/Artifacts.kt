package app.chatme.data

import app.chatme.core.ArtifactStore
import app.chatme.core.CalendarEventArtifactUpsertRequest
import app.chatme.core.DraftArtifactUpsertRequest
import app.chatme.core.ChecklistArtifactMerge
import app.chatme.core.ChecklistArtifactPayload
import app.chatme.core.ChecklistArtifactSnapshot
import app.chatme.core.ChecklistArtifactUpsertRequest
import app.chatme.core.Json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal const val MAX_ARTIFACT_PAYLOAD_BYTES = 64 * 1024
internal const val ARTIFACT_TYPE_CHECKLIST = "checklist"
internal const val ARTIFACT_TYPE_DRAFT = "draft"
internal const val ARTIFACT_TYPE_CALENDAR_EVENT = "calendar_event"

private val ARTIFACT_ID_REGEX = Regex("[a-zA-Z0-9_.:-]{1,64}")
private val ARTIFACT_TYPE_REGEX = Regex("[a-z0-9_.-]{1,32}")

internal fun validateArtifactEntity(row: ArtifactEntity) {
    require(row.conversationId.isNotBlank()) { "产物缺少所属会话 ID" }
    require(ARTIFACT_ID_REGEX.matches(row.artifactId)) { "产物 ID 无效：${row.artifactId}" }
    require(ARTIFACT_TYPE_REGEX.matches(row.type)) { "产物类型无效：${row.type}" }
    require(row.title.isNotBlank() && row.title.length <= 120) { "产物标题无效" }
    require(row.version >= 1) { "产物版本号必须大于等于 1" }
    val bytes = row.payloadJson.encodeToByteArray(throwOnInvalidSequence = true)
    require(bytes.size in 2..MAX_ARTIFACT_PAYLOAD_BYTES) { "产物内容超出 64 KiB 限制" }
    require(Json.parse(row.payloadJson) is Json.Obj) { "产物 payloadJson 必须是 JSON 对象" }
}

internal suspend fun upsertArtifact(db: AppDb, epoch: Long, row: ArtifactEntity): ArtifactEntity {
    validateArtifactEntity(row)
    return db.admission.write(epoch) {
        withContext(Dispatchers.IO + NonCancellable) {
            db.admission.writes.withLock {
                check(db.chat().conversation(row.conversationId) != null) { "会话已不存在，无法保存产物" }
                db.artifacts().upsert(row)
                row
            }
        }
    }
}

internal fun artifactStore(db: AppDb, epoch: Long, conversationId: String, replyId: String?): ArtifactStore =
    object : ArtifactStore {
        override suspend fun upsertChecklist(request: ChecklistArtifactUpsertRequest) =
            upsertChecklistArtifact(db, epoch, conversationId, replyId, request)
        override suspend fun upsertDraft(request: DraftArtifactUpsertRequest) =
            upsertDraftArtifact(db, epoch, conversationId, replyId, request)
        override suspend fun upsertCalendarEvent(request: CalendarEventArtifactUpsertRequest) =
            upsertCalendarEventArtifact(db, epoch, conversationId, replyId, request)
    }

internal suspend fun upsertDraftArtifact(
    db: AppDb, epoch: Long, conversationId: String, replyId: String?, request: DraftArtifactUpsertRequest,
    now: Long = System.currentTimeMillis(),
) = replaceArtifact(db, epoch, ArtifactEntity(conversationId, request.artifactId, ARTIFACT_TYPE_DRAFT,
    request.payload.title, 1, request.payload.toJson(), replyId, now))

internal suspend fun upsertCalendarEventArtifact(
    db: AppDb, epoch: Long, conversationId: String, replyId: String?, request: CalendarEventArtifactUpsertRequest,
    now: Long = System.currentTimeMillis(),
) = replaceArtifact(db, epoch, ArtifactEntity(conversationId, request.artifactId, ARTIFACT_TYPE_CALENDAR_EVENT,
    request.payload.title, 1, request.payload.toJson(), replyId, now))

private suspend fun replaceArtifact(db: AppDb, epoch: Long, row: ArtifactEntity): Int = db.admission.write(epoch) {
    withContext(Dispatchers.IO + NonCancellable) {
        db.admission.writes.withLock {
            check(db.chat().conversation(row.conversationId) != null) { "会话已不存在，无法保存产物" }
            val current = db.artifacts().get(row.conversationId, row.artifactId)
            check(current == null || current.type == row.type) { "产物 ID 已被其他类型占用" }
            val next = row.copy(version = (current?.version ?: 0) + 1,
                sourceReplyId = row.sourceReplyId ?: current?.sourceReplyId)
            validateArtifactEntity(next)
            db.artifacts().upsert(next)
            next.version
        }
    }
}

internal suspend fun upsertChecklistArtifact(
    db: AppDb,
    epoch: Long,
    conversationId: String,
    replyId: String?,
    request: ChecklistArtifactUpsertRequest,
    now: Long = System.currentTimeMillis(),
): ChecklistArtifactSnapshot = db.admission.write(epoch) {
    withContext(Dispatchers.IO + NonCancellable) {
        db.admission.writes.withLock {
            check(db.chat().conversation(conversationId) != null) { "会话已不存在，无法更新清单" }
            val currentRow = db.artifacts().get(conversationId, request.artifactId)
            check(currentRow == null || currentRow.type == ARTIFACT_TYPE_CHECKLIST) { "产物 ID 已被其他类型占用" }
            val existing = currentRow?.let { row ->
                runCatching {
                    ChecklistArtifactSnapshot(
                        artifactId = row.artifactId,
                        title = row.title,
                        version = row.version,
                        payload = ChecklistArtifactPayload.parse(row.payloadJson),
                    )
                }.getOrNull()
            }
            val merged = ChecklistArtifactMerge.merge(existing, request)
            val nextRow = ArtifactEntity(
                conversationId = conversationId,
                artifactId = merged.artifactId,
                type = ARTIFACT_TYPE_CHECKLIST,
                title = merged.title,
                version = merged.version,
                payloadJson = merged.payload.toJson(),
                sourceReplyId = replyId ?: currentRow?.sourceReplyId,
                updatedAt = now,
            )
            validateArtifactEntity(nextRow)
            db.artifacts().upsert(nextRow)
            merged
        }
    }
}

internal suspend fun toggleChecklistArtifactItem(
    db: AppDb,
    epoch: Long,
    conversationId: String,
    artifactId: String,
    itemId: String,
    now: Long = System.currentTimeMillis(),
): ChecklistArtifactSnapshot = db.admission.write(epoch) {
    withContext(Dispatchers.IO + NonCancellable) {
        db.admission.writes.withLock {
            check(db.chat().conversation(conversationId) != null) { "会话已不存在" }
            val currentRow = checkNotNull(db.artifacts().get(conversationId, artifactId)) { "清单卡片已不存在" }
            check(currentRow.type == ARTIFACT_TYPE_CHECKLIST) { "目标产物不是清单类型" }
            val existing = ChecklistArtifactSnapshot(
                artifactId = currentRow.artifactId,
                title = currentRow.title,
                version = currentRow.version,
                payload = ChecklistArtifactPayload.parse(currentRow.payloadJson),
            )
            val toggled = ChecklistArtifactMerge.toggleItem(existing, itemId)
            val nextRow = currentRow.copy(
                version = toggled.version,
                payloadJson = toggled.payload.toJson(),
                updatedAt = now,
            )
            validateArtifactEntity(nextRow)
            db.artifacts().upsert(nextRow)
            toggled
        }
    }
}
