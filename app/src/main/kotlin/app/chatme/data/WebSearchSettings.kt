package app.chatme.data

import androidx.room.withTransaction
import app.chatme.core.WebSearchBackend
import app.chatme.core.WebSearchConfig
import app.chatme.net.PublicWebSearchClient
import app.chatme.net.WebSearchRunner
import app.chatme.secure.Keys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock

const val KEY_WEB_NATIVE_SEARCH = "web_native_search"
const val KEY_WEB_SEARCH_BACKEND = "web_search_backend"
const val KEY_WEB_SEARCH_ENDPOINT = "web_search_endpoint"
const val KEY_WEB_AUTO_ALLOW_READ_NETWORK = "web_auto_allow_read_network"

/** Dedicated EncryptedSharedPreferences key slot; never written to Room or backups. */
internal const val WEB_SEARCH_SECRET_SLOT = "web_search:api_key"

internal val webKeys = setOf(KEY_WEB_NATIVE_SEARCH, KEY_WEB_SEARCH_BACKEND, KEY_WEB_SEARCH_ENDPOINT, KEY_WEB_AUTO_ALLOW_READ_NETWORK)

internal fun validateWebField(key: String, value: String) {
    when (key) {
        KEY_WEB_NATIVE_SEARCH -> require(value == "true" || value == "false") { "原生联网开关无效" }
        KEY_WEB_AUTO_ALLOW_READ_NETWORK -> require(value == "true" || value == "false") { "联网只读自动放行开关无效" }
        KEY_WEB_SEARCH_BACKEND -> require(WebSearchBackend.entries.any { it.id == value }) { "搜索后端无效" }
        KEY_WEB_SEARCH_ENDPOINT -> if (value.isNotEmpty()) app.chatme.core.validatePublicHttpsUrl(value)
    }
}

internal fun webConfig(values: Map<String, String>): WebSearchConfig {
    values.forEach { (key, value) -> validateWebField(key, value) }
    return WebSearchConfig.parse(
        values[KEY_WEB_NATIVE_SEARCH] != "false",
        values[KEY_WEB_SEARCH_BACKEND] ?: "none",
        values[KEY_WEB_SEARCH_ENDPOINT].orEmpty(),
        values[KEY_WEB_AUTO_ALLOW_READ_NETWORK] == "true",
    )
}

internal val WebSearchConfig.target get() = "${backend.id}:$resolvedEndpoint"

// Missing keys have documented defaults. Invalid stored values disable both search paths until repaired.
internal fun storedWebConfig(values: Map<String, String>): WebSearchConfig? = try {
    webConfig(values)
} catch (_: IllegalArgumentException) {
    null
}

internal suspend fun loadWebSearchConfig(db: AppDb): WebSearchConfig? =
    storedWebConfig(db.settings().all().associate { it.key to it.value })

private fun searchSecret(db: AppDb, keys: Keys, config: WebSearchConfig): String? {
    val bound = keys.get("$WEB_SEARCH_SECRET_SLOT:target")
    check(!db.admission.searchBlocked && (bound == null || bound == config.target)) { "搜索密钥与目标不一致，请清除或重新填写" }
    return keys.get(WEB_SEARCH_SECRET_SLOT)
}

internal fun hasWebSearchSecret(keys: Keys): Boolean =
    keys.get(WEB_SEARCH_SECRET_SLOT) != null

internal suspend fun saveWebSearchSettings(
    db: AppDb,
    keys: Keys,
    epoch: Long,
    config: WebSearchConfig,
    newSecret: String?,
    clearSecret: Boolean = false,
) {
    val cleanedSecret = newSecret?.trim()?.takeIf { it.isNotEmpty() }
    require(cleanedSecret == null || (cleanedSecret.length <= 4096 && cleanedSecret.all { it.code in 33..126 } &&
        config.backend != WebSearchBackend.NONE)) { "请选择搜索服务并填写有效密钥" }
    db.admission.write(epoch) {
        withContext(Dispatchers.IO + NonCancellable) { providerWrites.withLock {
            require(config == WebSearchConfig.parse(config.nativeWebSearch, config.backend.id, config.endpoint, config.autoAllowReadNetwork))
            val previous = keys.get(WEB_SEARCH_SECRET_SLOT)
            val binding = keys.get("$WEB_SEARCH_SECRET_SLOT:target")
            val replacing = clearSecret || cleanedSecret != null
            val old = loadWebSearchConfig(db)
            if (!replacing && previous != null) {
                require(old?.target == config.target) { "更换目标须重新填写密钥或先清除旧密钥" }
                searchSecret(db, keys, config)
            }
            if (replacing || old != config) db.admission.invalidateWeb()
            try {
                if (replacing) keys.replaceSearch(WEB_SEARCH_SECRET_SLOT, if (clearSecret) null else cleanedSecret,
                    if (clearSecret) null else config.target)
                db.withTransaction {
                    db.settings().upsert(AppSettingEntity(KEY_WEB_NATIVE_SEARCH, config.nativeWebSearch.toString()))
                    db.settings().upsert(AppSettingEntity(KEY_WEB_SEARCH_BACKEND, config.backend.id))
                    db.settings().upsert(AppSettingEntity(KEY_WEB_SEARCH_ENDPOINT, config.endpoint))
                    db.settings().upsert(AppSettingEntity(KEY_WEB_AUTO_ALLOW_READ_NETWORK, config.autoAllowReadNetwork.toString()))
                }
            } catch (failure: Exception) {
                if (replacing) try {
                    keys.replaceSearch(WEB_SEARCH_SECRET_SLOT, previous, binding)
                } catch (rollback: Exception) {
                    db.admission.searchBlocked = true
                    throw IllegalStateException("密钥回滚失败，已禁用搜索，请清除或重新填写", rollback)
                }
                throw failure
            }
            if (replacing) db.admission.searchBlocked = false
        } }
    }
}

internal fun createWebSearchRunner(
    db: AppDb,
    keys: Keys,
    client: PublicWebSearchClient = PublicWebSearchClient(),
): WebSearchRunner = object : WebSearchRunner {
    override suspend fun search(query: String, maxResults: Int) = error("搜索尚未绑定")

    override suspend fun bind(): WebSearchRunner? = withContext(Dispatchers.IO) {
        val ticket = db.admission.ticket()
        db.admission.write(ticket) { providerWrites.withLock {
            val generation = db.admission.webGeneration
            val config = loadWebSearchConfig(db) ?: return@withLock null
            if (config.backend == WebSearchBackend.NONE) return@withLock null
            if (!config.isSearchApiReady(searchSecret(db, keys, config) != null)) return@withLock null
            WebSearchRunner { query, maxResults ->
                val hits = client.search(config, query, maxResults) { enqueue ->
                    db.admission.write(ticket) { providerWrites.withLock {
                        check(generation == db.admission.webGeneration && loadWebSearchConfig(db) == config) { "搜索授权已变化" }
                        enqueue(searchSecret(db, keys, config))
                    } }
                }
                check(generation == db.admission.webGeneration && db.admission.ticket() == ticket) { "搜索授权已变化" }
                hits
            }
        } }
    }
}
