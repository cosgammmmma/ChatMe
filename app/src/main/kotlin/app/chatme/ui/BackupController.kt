package app.chatme.ui

import app.chatme.core.SkillFormat
import app.chatme.data.AppDb
import app.chatme.data.BackupSkill
import app.chatme.data.BackupSummary
import app.chatme.data.ConflictChoice
import app.chatme.data.RestorePreview
import app.chatme.data.applyRestore
import app.chatme.data.previewRestore
import app.chatme.skills.SkillManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

internal class BackupController(
    private val db: AppDb,
    private val state: MutableStateFlow<ChatState>,
    private val skillManager: SkillManager?,
) {
    suspend fun restore(raw: String): BackupSummary = restore(previewRestore(db, raw), null)

    suspend fun restore(preview: RestorePreview, choice: ConflictChoice?): BackupSummary =
        withContext(Dispatchers.Main.immediate) {
            val current = state.value
            require(!current.loading && !current.sending && !current.importing && !current.recovering) {
                "请等待当前操作完成再恢复"
            }
            state.update { it.copy(recovering = true) }
            try {
                withContext(NonCancellable) {
                    applyRestore(db, preview, choice) { incomingSkills, conflictChoice ->
                        mergeSkills(incomingSkills, conflictChoice)
                    }
                }
            } finally {
                state.update { it.copy(recovering = false) }
            }
        }

    private suspend fun mergeSkills(incoming: List<BackupSkill>, choice: ConflictChoice?): Int {
        val manager = skillManager ?: return 0
        manager.start()
        val parsed = incoming.map { SkillFormat.parse(it.source) to it.enabled }
        return manager.mergeRestored(parsed, overwriteConflicts = choice != ConflictChoice.LOCAL)
    }
}
