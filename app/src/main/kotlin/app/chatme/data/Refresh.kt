package app.chatme.data

import app.chatme.core.Cap
import app.chatme.core.ListedModel
import app.chatme.net.Api
import app.chatme.secure.Keys
import java.util.UUID
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException

data class RefreshResult(val providerName: String, val ok: Boolean, val detail: String)

/**
 * One refresh per saved provider when the app opens. A failed provider keeps its last list.
 * Manual vision marks (source=manual) are not overwritten.
 */
suspend fun refreshProviders(db: AppDb, keys: Keys, api: Api): List<RefreshResult> {
    val epoch = db.admission.restored.value
    return db.providers().all().map { refreshOne(db, keys, api, it, epoch) }
}

suspend fun refreshOne(db: AppDb, keys: Keys, api: Api, provider: ProviderEntity,
    epoch: Long = db.admission.restored.value): RefreshResult {
    return try {
        check(epoch == db.admission.ticket()) { "恢复后请重新刷新" }
        val binding = providerCredentials(db, provider.id, keys::get)
        val (current, key) = binding
        require(current == provider) { "供应商已变更，请重新刷新" }
        val listed = api.listModels(provider.baseUrl, key, provider.kind)
        db.admission.write(epoch) {
            binding.checkCurrent(db)
            db.withTransaction {
                if (db.providers().get(provider.id) != provider) error("供应商已变更，请重新刷新")
                mergeRows(db, provider.id, listed, System.currentTimeMillis())
            }
        }
        RefreshResult(provider.name, true, "已更新 ${listed.size} 个模型")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        RefreshResult(provider.name, false, e.message ?: "更新失败")
    }
}

suspend fun mergeModels(db: AppDb, providerId: String, listed: List<ListedModel>, now: Long) = db.admission.write {
    db.withTransaction { mergeRows(db, providerId, listed, now) }
}

private suspend fun mergeRows(db: AppDb, providerId: String, listed: List<ListedModel>, now: Long) {
    val existing = db.models().forProvider(providerId).associateBy { it.remoteId }
    val rows = listed.map { remote ->
        val old = existing[remote.id]
        val keepManual = old?.manual == true || old?.visionSource == "manual"
        ModelEntity(
            id = old?.id ?: UUID.randomUUID().toString(),
            providerId = providerId,
            remoteId = remote.id,
            displayName = if (keepManual) old.displayName else remote.displayName,
            vision = if (keepManual) old.vision else remote.vision.name,
            visionSource = if (keepManual) "manual" else if (remote.vision == Cap.UNKNOWN) "unknown" else "remote",
            contextWindow = remote.contextWindow ?: old?.contextWindow,
            maxOutput = remote.maxOutput ?: old?.maxOutput,
            efforts = if (keepManual) old.efforts else (remote.efforts?.let { if (it.isEmpty()) "default" else it.joinToString(",") } ?: old?.efforts.orEmpty()),
            removed = false,
            updatedAt = now,
            manual = old?.manual == true,
            hidden = old?.hidden == true,
        )
    }
    db.models().upsert(rows)
    val keep = listed.mapTo(HashSet(listed.size)) { it.id }
    val missing = existing.values.filter { !it.manual && it.remoteId !in keep }.map { it.remoteId }
    missing.chunked(500).forEach { chunk -> db.models().markMissingByRemoteIds(providerId, chunk, now) }
}
