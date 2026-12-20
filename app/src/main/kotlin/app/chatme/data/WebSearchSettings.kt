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

const val KEY_WEB_NATIVE_SEARCH = "web_native_search"
const val KEY_WEB_SEARCH_BACKEND = "web_search_backend"
const val KEY_WEB_SEARCH_ENDPOINT = "web_search_endpoint"

/** Dedicated EncryptedSharedPreferences key slot; never written to Room or backups. */
internal const val WEB_SEARCH_SECRET_SLOT = "web_search:api_key"

internal suspend fun loadWebSearchConfig(db: AppDb): WebSearchConfig = withContext(Dispatchers.IO) {
    val settings = db.settings()
    val nativeEnabled = settings.get(KEY_WEB_NATIVE_SEARCH)?.let { it != "false" } ?: true
    val backend = WebSearchBackend.fromId(settings.get(KEY_WEB_SEARCH_BACKEND))
    val endpoint = settings.get(KEY_WEB_SEARCH_ENDPOINT).orEmpty()
    WebSearchConfig(
        nativeWebSearch = nativeEnabled,
        backend = backend,
        endpoint = endpoint,
    )
}

internal suspend fun saveWebSearchConfig(db: AppDb, config: WebSearchConfig) =
    db.admission.write {
        withContext(Dispatchers.IO + NonCancellable) {
            db.withTransaction {
                db.settings().upsert(AppSettingEntity(KEY_WEB_NATIVE_SEARCH, config.nativeWebSearch.toString()))
                db.settings().upsert(AppSettingEntity(KEY_WEB_SEARCH_BACKEND, config.backend.id))
                db.settings().upsert(AppSettingEntity(KEY_WEB_SEARCH_ENDPOINT, config.endpoint))
            }
        }
    }

internal fun hasWebSearchSecret(keys: Keys): Boolean =
    keys.get(WEB_SEARCH_SECRET_SLOT) != null

internal suspend fun isWebSearchApiReady(db: AppDb, keys: Keys): Boolean {
    val config = loadWebSearchConfig(db)
    val hasSecret = withContext(Dispatchers.IO) { hasWebSearchSecret(keys) }
    return config.isSearchApiReady(hasSecret)
}

internal suspend fun saveWebSearchSettings(
    db: AppDb,
    keys: Keys,
    epoch: Long,
    config: WebSearchConfig,
    newSecret: String?,
    clearSecret: Boolean = false,
) {
    val cleanedSecret = newSecret?.trim()?.takeIf { it.isNotEmpty() }
    if (clearSecret) {
        withContext(Dispatchers.IO + NonCancellable) { keys.delete(WEB_SEARCH_SECRET_SLOT) }
    } else if (cleanedSecret != null) {
        withContext(Dispatchers.IO + NonCancellable) { keys.put(WEB_SEARCH_SECRET_SLOT, cleanedSecret) }
    }
    db.admission.write(epoch) {
        saveWebSearchConfig(db, config)
    }
}

internal fun createWebSearchRunner(
    db: AppDb,
    keys: Keys,
    client: PublicWebSearchClient = PublicWebSearchClient(),
): WebSearchRunner = WebSearchRunner { query, maxResults ->
    val config = loadWebSearchConfig(db)
    client.search(config, query, maxResults) {
        withContext(Dispatchers.IO) { keys.get(WEB_SEARCH_SECRET_SLOT) }
    }
}
