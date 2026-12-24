package app.chatme.runtime

import app.chatme.core.SkillFormat
import app.chatme.data.AppDb
import app.chatme.data.BackupSkill
import app.chatme.data.BackupSummary
import app.chatme.data.ConflictChoice
import app.chatme.data.RestorePreview
import app.chatme.data.applyRestore
import app.chatme.data.previewRestore
import app.chatme.skills.SkillManager
import app.chatme.skills.SkillEntry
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
    private data class Retry(val epoch: Long, val skills: List<BackupSkill>, val choice: ConflictChoice?,
                             val expected: Map<String, BackupSkill>)
    private val pending = MutableStateFlow<Retry?>(null)
    val retryEpoch = kotlinx.coroutines.flow.combine(pending, db.admission.restored) { retry, epoch ->
        retry?.epoch?.takeIf { it == epoch }
    }

    fun dismissRetry(epoch: Long) = pending.update { it?.takeUnless { item -> item.epoch == epoch } }

    suspend fun retrySkills(epoch: Long) {
        val retry = pending.value?.takeIf { it.epoch == epoch } ?: return
        db.admission.write(epoch) {
            mergeSkills(retry.skills, retry.choice, retry.expected)
            pending.compareAndSet(retry, null)
        }
    }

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
                    applyRestore(db, preview, choice) { skills, selection ->
                        mergeSkills(skills, selection, preview.localSkills)
                    }.also { result ->
                        pending.value = if (result.skillMergeFailed) {
                            Retry(preview.epoch + 1, preview.incoming.userSkills, choice, preview.localSkills)
                        } else null
                    }
                }
            } finally {
                state.update { it.copy(recovering = false) }
            }
        }

    private suspend fun mergeSkills(incoming: List<BackupSkill>, choice: ConflictChoice?, expected: Map<String, BackupSkill>): Int {
        val manager = checkNotNull(skillManager) { "技能库不可用" }
        manager.start()
        val parsed = incoming.map { SkillFormat.parse(it.source) to it.enabled }
        return manager.mergeRestored(parsed, choice != ConflictChoice.LOCAL, expected.mapValues { (_, item) ->
            SkillEntry(SkillFormat.parse(item.source), enabled = item.enabled)
        })
    }
}
