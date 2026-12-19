package app.chatme

import android.app.Application
import app.chatme.data.AppDb
import app.chatme.data.recoverStorage
import app.chatme.documents.ensurePdfBoxInit
import app.chatme.net.Api
import app.chatme.secure.Keys
import app.chatme.ui.Appearance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import java.io.File

class ChatMeApp : Application() {
    lateinit var db: AppDb
    lateinit var keys: Keys
    lateinit var appearance: Appearance
    val api = Api()
    internal val skills by lazy {
        app.chatme.skills.SkillManager(File(noBackupFilesDir, "skills"), loadBuiltInSkills())
    }

    private fun loadBuiltInSkills(): List<app.chatme.skills.SkillEntry> {
        val specs = listOf(
            "travels-design" to setOf("众生行迹", "纸飞机", "星轨", "航空信笺", "票根", "travels-design"),
            "rhine-design" to setOf("莱茵生命", "科研终端", "奶油白", "石墨黑", "rhine-design"),
        )
        return specs.map { (id, keywords) ->
            val bytes = assets.open("skills/$id/SKILL.md").use { it.readBytes() }
            app.chatme.skills.SkillEntry(
                skill = app.chatme.core.SkillFormat.decode(bytes),
                enabled = true,
                source = app.chatme.core.CapabilitySource.FIRST_PARTY,
                autoMatch = true,
                keywords = keywords,
            )
        }
    }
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
