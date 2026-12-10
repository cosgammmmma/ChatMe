package app.chatme.data

import app.chatme.core.Cap
import app.chatme.core.ListedModel
import app.chatme.net.Api
import app.chatme.secure.Keys
import java.util.UUID

data class RefreshResult(val providerName: String, val ok: Boolean, val detail: String)

/**
 * One refresh per saved provider when the app opens. A failed provider keeps its last list.
 * Manual vision marks (source=manual) are not overwritten.
 */
suspend fun refreshProviders(db: AppDb, keys: Keys, api: Api): List<RefreshResult> =
    db.providers().all().map { refreshOne(db, keys, api, it) }

suspend fun refreshOne(db: AppDb, keys: Keys, api: Api, provider: ProviderEntity): RefreshResult {
    val key = keys.get(provider.id)
    if (key == null) return RefreshResult(provider.name, false, "还没有填写密钥")
    return try {
        val listed = api.listModels(provider.baseUrl, key)
        mergeModels(db, provider.id, listed, System.currentTimeMillis())
        RefreshResult(provider.name, true, "已更新 ${listed.size} 个模型")
    } catch (e: Exception) {
        RefreshResult(provider.name, false, e.message ?: "更新失败")
    }
}

suspend fun mergeModels(db: AppDb, providerId: String, listed: List<ListedModel>, now: Long) {
    val existing = db.models().forProvider(providerId).associateBy { it.remoteId }
    val rows = listed.map { remote ->
        val old = existing[remote.id]
        val keepManual = old?.visionSource == "manual"
        ModelEntity(
            id = old?.id ?: UUID.randomUUID().toString(),
            providerId = providerId,
            remoteId = remote.id,
            displayName = remote.displayName,
            vision = if (keepManual) old.vision else remote.vision.name,
            visionSource = if (keepManual) "manual" else if (remote.vision == Cap.UNKNOWN) "unknown" else "remote",
            contextWindow = remote.contextWindow ?: old?.contextWindow,
            maxOutput = remote.maxOutput ?: old?.maxOutput,
            efforts = if (remote.efforts.isEmpty()) old?.efforts.orEmpty() else remote.efforts.joinToString(","),
            removed = false,
            updatedAt = now,
        )
    }
    if (listed.isEmpty()) return
    db.models().upsert(rows)
    db.models().markMissing(providerId, listed.map { it.id }, now)
}
