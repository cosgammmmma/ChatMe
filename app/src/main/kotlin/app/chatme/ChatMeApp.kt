package app.chatme

import android.app.Application
import app.chatme.data.AppDb
import app.chatme.net.Api
import app.chatme.ui.Appearance
import app.chatme.secure.Keys
import app.chatme.data.recoverStorage
import app.chatme.ui.ensurePdfBoxInit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.Deferred
import java.io.File
import kotlinx.coroutines.CancellationException

class ChatMeApp : Application() {
    internal val appearance by lazy { Appearance(this) }
    lateinit var db: AppDb
    lateinit var keys: Keys
    val api = Api()
    lateinit var storageReady: Deferred<String>

    override fun onCreate() {
        super.onCreate()
        ensurePdfBoxInit(this)
        db = AppDb.open(this)
        keys = Keys(this)
        storageReady = CoroutineScope(SupervisorJob() + Dispatchers.IO).async {
            try {
                recoverStorage(db, File(filesDir, "picked"))
                ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "本地恢复失败，请重启重试：${e.message}"
            }
        }
    }
}
