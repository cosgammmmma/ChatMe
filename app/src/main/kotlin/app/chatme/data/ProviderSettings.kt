package app.chatme.data

import androidx.room.withTransaction
import app.chatme.net.PROVIDER_OPENAI
import app.chatme.net.isLocalHttpUrl
import app.chatme.net.modelsUrl
import app.chatme.net.normalizeProviderKind
import app.chatme.secure.Keys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

class ProviderInput private constructor(
    val name: String,
    val url: String,
    val key: String,
    val kind: String = PROVIDER_OPENAI,
) {
    companion object {
        fun parse(name: String, url: String, key: String, kind: String = PROVIDER_OPENAI): ProviderInput {
            val label = name.trim()
            require(label.isNotEmpty() && label.length <= 80 && label.none { it.code < 32 }) { "供应商名称需要 1—80 个可见字符" }
            val protocol = normalizeProviderKind(kind)
            val base = url.trim().trimEnd('/')
            modelsUrl(base, protocol)
            val isLocalHttp = isLocalHttpUrl(base)
            val secret = key.trim()
            if (secret.isEmpty()) {
                require(isLocalHttp) { "密钥必须是不含空白的可见 ASCII 字符" }
            } else {
                require(secret.length <= 4096 && secret.all { it.code in 33..126 }) { "密钥必须是不含空白的可见 ASCII 字符" }
            }
            return ProviderInput(label, base, secret, protocol)
        }
    }
}

private val providerWrites = Mutex()

internal suspend fun providerCredentials(db: AppDb, id: String, keyFor: (String) -> String?): Pair<ProviderEntity, String> =
    providerWrites.withLock {
        withContext(Dispatchers.IO) {
            val provider = db.providers().get(id) ?: error("供应商已不存在")
            val secret = keyFor(id)
            if (secret != null) return@withContext provider to secret
            if (isLocalHttpUrl(provider.baseUrl)) return@withContext provider to ""
            error("这个服务还没有密钥")
        }
    }

internal suspend fun resetKeys(keys: Keys) = providerWrites.withLock {
    withContext(Dispatchers.IO + NonCancellable) { keys.reset() }
}

internal suspend fun saveProvider(db: AppDb, keys: Keys, id: String?, input: ProviderInput): ProviderEntity =
    providerWrites.withLock {
        withContext(Dispatchers.IO + NonCancellable) {
            val old = id?.let { db.providers().get(it) ?: error("供应商已删除") }
            val providerId = old?.id ?: UUID.randomUUID().toString()
            val oldKey = keys.get(providerId)
            val now = System.currentTimeMillis()
            val row = ProviderEntity(providerId, input.name, input.url, input.kind, old?.createdAt ?: now, now, (old?.revision ?: 0) + 1)
            // Keystore and Room cannot share a transaction; restore the key if the DB write fails.
            try {
                if (input.key.isEmpty()) keys.delete(providerId) else keys.put(providerId, input.key)
                db.withTransaction {
                    db.providers().upsert(row)
                    if (old != null && (old.baseUrl != row.baseUrl || old.kind != row.kind)) {
                        db.models().markAllMissing(providerId, now)
                    }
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
