package app.chatme.ui

import app.chatme.ui.theme.Appearance
import app.chatme.runtime.IncomingShare

import app.chatme.capability.CapabilityHost
import app.chatme.data.AppDb
import app.chatme.net.Api
import app.chatme.secure.Keys
import app.chatme.skills.SkillManager
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

internal interface UiAppHost {
    val db: AppDb
    val keys: Keys
    val api: Api
    val appearance: Appearance
    val capabilities: CapabilityHost
    val pendingShare: MutableStateFlow<IncomingShare?>
    val skills: SkillManager
    val storageReady: Deferred<String>
    val pickedDir: File
}
