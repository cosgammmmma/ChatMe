package app.chatme.secure

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** API keys stay here. Backups never read this store. */
class Keys(context: Context) {
    private val master = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "chatme.keys",
        master,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    fun put(providerId: String, apiKey: String) {
        prefs.edit().putString(providerId, apiKey.trim()).apply()
    }

    fun get(providerId: String): String? = prefs.getString(providerId, null)?.takeIf { it.isNotBlank() }

    fun delete(providerId: String) {
        prefs.edit().remove(providerId).apply()
    }
}
