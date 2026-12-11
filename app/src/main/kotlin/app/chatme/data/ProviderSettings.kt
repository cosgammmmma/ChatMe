package app.chatme.data

import androidx.room.withTransaction
import app.chatme.net.modelsUrl
import app.chatme.secure.Keys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.UUID

class ProviderInput private constructor(val name: String, val url: String, val key: String) {
    companion object {
        fun parse(name: String, url: String, key: String): ProviderInput {
            val label = name.trim()
            require(label.isNotEmpty() && label.length <= 80 && label.none { it.code < 32 }) { "供应商名称需要 1—80 个可见字符" }
            val base = url.trim().trimEnd('/')
            modelsUrl(base)
            require(base.toHttpUrl().isHttps) { "接口地址必须使用 HTTPS" }
            val secret = key.trim()
            require(secret.isNotEmpty() && secret.length <= 4096 && secret.all { it.code in 33..126 }) { "密钥必须是不含空白的可见 ASCII 字符" }
            return ProviderInput(label, base, secret)
        }
    }
}

private val providerWrites = Mutex()

internal suspend fun providerCredentials(db: AppDb, id: String, keyFor: (String) -> String?): Pair<ProviderEntity, String> =
    providerWrites.withLock {
        withContext(Dispatchers.IO) {
            val provider = db.providers().get(id) ?: error("供应商已不存在")
            provider to (keyFor(id) ?: error("这个服务还没有密钥"))
        }
    }

internal suspend fun resetKeys(keys: Keys) = providerWrites.withLock {
    withContext(Dispatchers.IO + NonCancellable) { keys.reset() }
}

internal suspend fun saveProvider(db: AppDb, keys: Keys, id: String?, input: ProviderInput,
    saveModels: suspend (ProviderEntity) -> Unit = {},
): ProviderEntity =
    providerWrites.withLock {
        withContext(Dispatchers.IO + NonCancellable) {
            val old = id?.let { db.providers().get(it) ?: error("供应商已删除") }
            val providerId = old?.id ?: UUID.randomUUID().toString()
            val oldKey = keys.get(providerId)
            val now = System.currentTimeMillis()
            val row = ProviderEntity(providerId, input.name, input.url, "openai", old?.createdAt ?: now, now, (old?.revision ?: 0) + 1)
            // Keystore and Room cannot share a transaction; restore the key if the DB write fails.
            try {
                keys.put(providerId, input.key)
                db.withTransaction {
                    db.providers().upsert(row)
                    if (old != null && old.baseUrl != row.baseUrl) db.models().markMissing(providerId, emptyList(), now)
                    saveModels(row)
                }
            } catch (e: Exception) {
                try {
                    if (oldKey == null) keys.delete(providerId) else keys.put(providerId, oldKey)
                } catch (rollback: Exception) {
                    e.addSuppressed(rollback)
                    throw IllegalStateException("保存失败且密钥回滚失败，请重新配置此供应商", e)
                }
                throw e
            }
            row
        }
    }

internal suspend fun saveModelProfile(db: AppDb, profile: ModelEntity, editing: Boolean) = db.withTransaction {
    val models = db.models().forProvider(profile.providerId)
    val original = models.find { it.id == profile.id }
    if (editing) requireNotNull(original) { "模型已不存在，请返回列表" }
    val catalog = models.filterNot { it.isProfile }
    val base = catalog.find { it.remoteId == profile.remoteId }
    require(base?.removed != true) { "基础模型已不可用，请重新获取模型或选择其他模型" }
    val available = catalog.filterNot { it.removed }.map { it.remoteId }.toSet() + profile.remoteId
    require(profile.tiers.all { it.remoteId in available }) { "绑定的模型已不可用，请重新获取并选择" }
    // Older chats can point directly to a catalog row. Keep its ID for the editable
    // profile and retain an independent catalog row for refresh and routing.
    if (original != null && !original.isProfile) {
        db.models().upsert(listOf(original.copy(id = UUID.randomUUID().toString())))
    }
    db.models().upsert(listOf(profile.copy(isProfile = true, manualBase = base == null)))
}

internal suspend fun deleteProvider(db: AppDb, keys: Keys, id: String) = providerWrites.withLock {
    withContext(Dispatchers.IO + NonCancellable) {
        val oldKey = keys.get(id)
        try {
            keys.delete(id)
            db.withTransaction {
                db.models().deleteForProvider(id)
                db.providers().delete(id)
            }
        } catch (e: Exception) {
            if (oldKey != null) {
                try { keys.put(id, oldKey) } catch (rollback: Exception) {
                    e.addSuppressed(rollback)
                    throw IllegalStateException("删除失败且密钥回滚失败，请重新配置此供应商", e)
                }
            }
            throw e
        }
    }
}
