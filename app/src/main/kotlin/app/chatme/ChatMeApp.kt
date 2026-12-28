package app.chatme

import android.app.Application
import app.chatme.data.AppDb
import app.chatme.data.createWebSearchRunner
import app.chatme.data.recoverStorage
import app.chatme.documents.ensurePdfBoxInit
import app.chatme.net.Api
import app.chatme.secure.Keys
import app.chatme.ui.theme.Appearance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

class ChatMeApp : Application() {
    lateinit var db: AppDb
    lateinit var keys: Keys
    lateinit var appearance: Appearance
    val api = Api()
    internal val capabilities: app.chatme.capability.CapabilityHost by lazy {
        builtInCapabilities({ skills.state.value.allEntries.map { it.descriptor } }, createWebSearchRunner(db, keys))
    }
    internal val pendingShare = MutableStateFlow<app.chatme.runtime.IncomingShare?>(null)
    internal val pendingReplyId = MutableStateFlow<String?>(null)
    internal val skills by lazy {
        app.chatme.skills.SkillManager(File(noBackupFilesDir, "skills")) {
            app.chatme.skills.loadBuiltInSkills(capabilities.specs) { path -> assets.open(path).use { it.readBytes() } }
        }
    }

    lateinit var storageReady: Deferred<String>

    internal val uiHost: app.chatme.ui.UiAppHost = object : app.chatme.ui.UiAppHost {
        override val db get() = this@ChatMeApp.db
        override val keys get() = this@ChatMeApp.keys
        override val api get() = this@ChatMeApp.api
        override val appearance get() = this@ChatMeApp.appearance
        override val capabilities get() = this@ChatMeApp.capabilities
        override val pendingShare get() = this@ChatMeApp.pendingShare
        override val skills get() = this@ChatMeApp.skills
        override val storageReady get() = this@ChatMeApp.storageReady
        override val pickedDir get() = File(this@ChatMeApp.filesDir, "picked")
    }

    override fun onCreate() {
        super.onCreate()
        ensurePdfBoxInit(this)
        appearance = Appearance(this)
        db = AppDb.open(this)
        db.admission.ready = false
        keys = Keys(this)
        db.admission.hasSearchSecret = { app.chatme.data.hasWebSearchSecret(keys) }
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
