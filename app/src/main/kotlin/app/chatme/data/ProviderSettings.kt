package app.chatme.data

import androidx.room.withTransaction
import app.chatme.net.PROVIDER_OPENAI
import app.chatme.net.isLocalHttpUrl
import app.chatme.net.modelsUrl
import app.chatme.net.normalizeProviderKind
import app.chatme.secure.Keys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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

internal val providerWrites = Mutex()

internal class Binding(val provider: ProviderEntity, val epoch: Long, val generation: Long, val ticket: Long) {

    private suspend fun verify(db: AppDb) {
        check(epoch == db.admission.keyEpoch && generation == (db.admission.bindings[provider.id] ?: 0L) &&
            db.providers().get(provider.id) == provider) { "服务配置已变化，请重新发送" }
    }

    // Serialize only admission (enqueue or local commit), never the network wait.
    suspend fun <T> admit(db: AppDb, model: ModelEntity?, action: suspend () -> T): T =
        db.admission.write(ticket) {
            providerWrites.withLock {
                db.withTransaction {
                    verify(db)
                    if (model != null) check(model.providerId == provider.id && !model.removed && db.models().get(model.id) == model) {
                        "模型配置已变化，请重新选择"
                    }
                    currentCoroutineContext().ensureActive()
                    action()
                }
            }
        }
}

internal suspend fun providerBinding(db: AppDb, id: String, ticket: Long, keyFor: (String) -> String?): Binding =
    db.admission.write(ticket) {
        providerWrites.withLock {
            val provider = db.providers().get(id) ?: error("供应商已不存在")
            // Fail before creating a streaming row, but never retain the credential in the plan.
            withContext(Dispatchers.IO) { provider.credential(keyFor); Unit }
            Binding(provider, db.admission.keyEpoch, db.admission.bindings[id] ?: 0L, ticket)
        }
    }

internal fun ProviderEntity.credential(keyFor: (String) -> String?): String =
    keyFor(id) ?: if (isLocalHttpUrl(baseUrl)) "" else error("这个服务还没有密钥")

private suspend fun <T> AppDb.changeProvider(action: suspend () -> T) = admission.write {
    providerWrites.withLock { action() }
}

internal suspend fun resetKeys(db: AppDb, keys: Keys) = db.changeProvider {
    db.admission.invalidateWeb()
    db.admission.keyEpoch++
    withContext(Dispatchers.IO + NonCancellable) { keys.reset() }
    db.admission.searchBlocked = false
}

internal suspend fun saveProvider(db: AppDb, keys: Keys, id: String?, name: String, url: String, key: String, kind: String) =
    db.changeProvider {
        withContext(Dispatchers.IO + NonCancellable) {
            val old = id?.let { db.providers().get(it) ?: error("供应商已删除") }
            val providerId = old?.id ?: UUID.randomUUID().toString()
            val oldKey = keys.get(providerId)
            val secret = if (key.isBlank() && id != null) {
                oldKey ?: if (isLocalHttpUrl(url)) "" else error("原密钥不可用，请重新填写")
            } else key
            val input = ProviderInput.parse(name, url, secret, kind)
            db.admission.bindings[providerId] = (db.admission.bindings[providerId] ?: 0L) + 1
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

internal suspend fun deleteProvider(db: AppDb, keys: Keys, id: String) = db.changeProvider {
    withContext(Dispatchers.IO + NonCancellable) {
        val oldKey = keys.get(id)
        db.admission.bindings[id] = (db.admission.bindings[id] ?: 0L) + 1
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
