package app.chatme

import android.app.Application
import app.chatme.data.AppDb
import app.chatme.net.Api
import app.chatme.secure.Keys

class ChatMeApp : Application() {
    lateinit var db: AppDb
    lateinit var keys: Keys
    val api = Api()

    override fun onCreate() {
        super.onCreate()
        db = AppDb.open(this)
        keys = Keys(this)
    }
}
