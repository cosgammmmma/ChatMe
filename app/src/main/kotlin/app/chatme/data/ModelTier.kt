package app.chatme.data

import androidx.room.TypeConverter
import org.json.JSONArray

data class ModelTier(val id: String, val name: String, val remoteId: String)

class TierConverter {
    @TypeConverter
    fun encode(tiers: List<ModelTier>): String = JSONArray().apply {
        tiers.forEach { put(JSONArray().put(it.id).put(it.name).put(it.remoteId)) }
    }.toString()

    @TypeConverter
    fun decode(value: String): List<ModelTier> {
        val rows = JSONArray(value)
        return List(rows.length()) { index ->
            val row = rows.getJSONArray(index)
            ModelTier(row.getString(0), row.getString(1), row.getString(2))
        }
    }
}

internal fun ModelEntity.activeTier(id: String?) = tiers.firstOrNull { it.id == (id ?: defaultTierId) }

/** Resolve only against the selected provider's catalog. A removed tier never falls through to a different model. */
internal fun ModelEntity.resolveTarget(tierId: String?, catalog: List<ModelEntity>, hasImages: Boolean = false): ModelEntity? {
    if (removed) return null
    if (!isProfile) return this
    val target = when {
        hasImages && visionModelId != null -> visionModelId
        tiers.isEmpty() -> remoteId
        else -> activeTier(tierId)?.remoteId ?: return null
    }
    val entry = catalog.firstOrNull { !it.isProfile && it.providerId == providerId && it.remoteId == target }
    if (entry != null) return entry.takeUnless { it.removed }
    return takeIf { manualBase && target == remoteId }
}
