package app.chatme.data

import app.chatme.core.Cap
import app.chatme.core.ListedModel
import app.chatme.core.ProviderPresets
import app.chatme.net.Api
import app.chatme.secure.Keys
import java.util.UUID
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException

data class RefreshResult(
    val providerName: String,
    val ok: Boolean,
    val detail: String,
    val autoSelectedModelName: String? = null,
)

/**
 * One refresh per saved provider when the app opens. A failed provider keeps its last list.
 * Manual vision marks (source=manual) are not overwritten.
 */
suspend fun refreshProviders(db: AppDb, keys: Keys, api: Api): List<RefreshResult> {
    val epoch = db.admission.restored.value
    return db.providers().all().map { refreshOne(db, keys, api, it, epoch) }
}

suspend fun refreshOne(
    db: AppDb,
    keys: Keys,
    api: Api,
    provider: ProviderEntity,
    epoch: Long = db.admission.restored.value,
    autoSelectDefault: Boolean = false,
): RefreshResult {
    return try {
        check(epoch == db.admission.ticket()) { "恢复后请重新刷新" }
        val binding = providerBinding(db, provider.id, epoch, keys::get)
        require(binding.provider == provider) { "供应商已变更，请重新刷新" }
        val listed = api.listModels(provider.baseUrl, { enqueue ->
            binding.admit(db, null) { enqueue(provider.credential(keys::get)) }
        }, provider.kind)
        val autoSelected = binding.admit(db, null) {
            val merged = mergeRows(db, provider.id, listed, System.currentTimeMillis())
            if (autoSelectDefault) autoSelectDefaultIfNeeded(db, provider, merged) else null
        }
        val detail = if (autoSelected != null) {
            "已更新 ${listed.size} 个模型，已自动选定默认模型：${autoSelected.displayName}"
        } else {
            "已更新 ${listed.size} 个模型"
        }
        RefreshResult(provider.name, true, detail, autoSelected?.displayName)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        RefreshResult(provider.name, false, e.message ?: "更新失败")
    }
}

suspend fun mergeModels(db: AppDb, providerId: String, listed: List<ListedModel>, now: Long) = db.admission.write {
    db.withTransaction { mergeRows(db, providerId, listed, now) }
}

private suspend fun mergeRows(db: AppDb, providerId: String, listed: List<ListedModel>, now: Long): List<ModelEntity> {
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
    return rows
}

internal fun hasValidDefaultSelection(
    defaults: ChatDefaults,
    providers: List<ProviderEntity>,
    models: List<ModelEntity>,
    modes: List<RouteModeEntity>,
    cases: List<RouteCaseEntity>,
): Boolean {
    if (defaults.inherit) return false
    val route = defaults.caseId.takeIf { it.isNotEmpty() }?.let { cid -> cases.firstOrNull { it.id == cid } }
    if (defaults.caseId.isNotEmpty() && route == null) return false
    val modelId = route?.modelId ?: defaults.modelId
    val model = models.firstOrNull { it.id == modelId && !it.removed && !it.hidden } ?: return false
    val provider = providers.firstOrNull { it.id == model.providerId } ?: return false
    if (route != null && (route.providerId != provider.id || modes.none { it.id == route.modeId })) return false
    val effort = route?.effort ?: defaults.effort
    return effort in gearsOf(model)
}

internal fun resolveAutoDefaultSelection(
    provider: ProviderEntity,
    providerModels: List<ModelEntity>,
    currentDefaults: ChatDefaults,
    allProviders: List<ProviderEntity>,
    allModels: List<ModelEntity>,
    modes: List<RouteModeEntity>,
    cases: List<RouteCaseEntity>,
): Pair<ModelEntity, ChatDefaults>? {
    if (hasValidDefaultSelection(currentDefaults, allProviders, allModels, modes, cases)) return null
    val eligible = providerModels.filter { !it.removed && !it.hidden }
    val picked = ProviderPresets.selectRecommended(eligible, provider.baseUrl, provider.kind) { it.remoteId }
        ?: return null
    val effort = gearsOf(picked).first()
    return picked to ChatDefaults(modelId = picked.id, effort = effort, caseId = "")
}

private suspend fun autoSelectDefaultIfNeeded(
    db: AppDb,
    provider: ProviderEntity,
    merged: List<ModelEntity>,
): ModelEntity? {
    val currentDefaults = db.settings().all().chatDefaults()
    val allProviders = db.providers().all()
    val allModels = db.models().all()
    val mergedIds = merged.mapTo(HashSet(merged.size)) { it.id }
    val providerModels = merged + allModels.filter { it.providerId == provider.id && it.manual && it.id !in mergedIds }
    val modes = db.routes().allModes()
    val cases = db.routes().allCases()
    val chosen = resolveAutoDefaultSelection(
        provider = provider,
        providerModels = providerModels,
        currentDefaults = currentDefaults,
        allProviders = allProviders,
        allModels = allModels,
        modes = modes,
        cases = cases,
    ) ?: return null
    val (model, defaults) = chosen
    db.settings().upsert(AppSettingEntity(KEY_DEFAULT_MODEL, defaults.modelId))
    db.settings().upsert(AppSettingEntity(KEY_DEFAULT_EFFORT, defaults.effort))
    db.settings().upsert(AppSettingEntity(KEY_DEFAULT_CASE, defaults.caseId))
    return model
}
