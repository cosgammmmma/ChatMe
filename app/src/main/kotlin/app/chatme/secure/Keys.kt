package app.chatme.secure

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.File
import java.security.KeyStore

/** Open lazily: an unreadable key store must not prevent opening local chats. */
class Keys(private val context: Context) {
    private var store: SharedPreferences? = null

    @Synchronized
    private fun prefs(): SharedPreferences {
        store?.let { return it }
        val master = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        return EncryptedSharedPreferences.create(context, "chatme.keys", master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM).also { store = it }
    }

    @Synchronized
    fun put(providerId: String, apiKey: String) {
        check(prefs().edit().putString(providerId, apiKey).commit()) { "密钥未能写入磁盘" }
    }

    @Synchronized
    fun get(providerId: String): String? = prefs().getString(providerId, null)?.takeIf { it.isNotBlank() }

    @Synchronized
    internal fun replaceSearch(slot: String, secret: String?, target: String?) {
        check(prefs().edit().putString(slot, secret).putString("$slot:target", target).commit()) { "搜索密钥保存失败" }
    }

    @Synchronized
    fun delete(providerId: String) {
        check(prefs().edit().remove(providerId).commit()) { "密钥未能删除" }
    }

    /** Explicit user recovery only. Never clears the chat database. */
    @Synchronized
    fun reset() {
        val prefsFile = File(context.applicationInfo.dataDir, "shared_prefs/chatme.keys.xml")
        val deleted = context.deleteSharedPreferences("chatme.keys")
        // deleteSharedPreferences returns false when the file never existed; only fail if it remains on disk.
        check(deleted || !prefsFile.exists()) { "无法删除损坏的密钥存储" }
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS)
        store = null
    }
}
