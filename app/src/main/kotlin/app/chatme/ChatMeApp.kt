package app.chatme

import android.app.Application
import app.chatme.data.AppDb
import app.chatme.net.Api
import app.chatme.secure.Keys
import app.chatme.data.recoverStorage
import app.chatme.ui.Appearance
import app.chatme.ui.ensurePdfBoxInit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.Deferred
import java.io.File
import kotlinx.coroutines.CancellationException

class ChatMeApp : Application() {
    lateinit var db: AppDb
    lateinit var keys: Keys
    lateinit var appearance: Appearance
    val api = Api()
    val extensions by lazy { ExtensionHost() }
    val plugins by lazy { app.chatme.plugins.PluginManager(File(filesDir, "plugins"), extensions) }
    internal val skills by lazy { app.chatme.skills.SkillManager(File(noBackupFilesDir, "skills")) }
    lateinit var storageReady: Deferred<String>

    override fun onCreate() {
        super.onCreate()
        ensurePdfBoxInit(this)
        appearance = Appearance(this)
        db = AppDb.open(this)
        db.admission.ready = false
        keys = Keys(this)
        storageReady = CoroutineScope(SupervisorJob() + Dispatchers.IO).async {
            try {
                recoverStorage(db, File(filesDir, "picked"))
                db.admission.ready = true
                ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "本地恢复失败，请重启重试：${e.message}"
            }
        }
    }
}
