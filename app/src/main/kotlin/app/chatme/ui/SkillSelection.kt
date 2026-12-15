package app.chatme.ui

import app.chatme.net.ChatTurn
import app.chatme.plugins.PluginState
import app.chatme.skills.SkillEntry
import app.chatme.skills.SkillState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

private fun estimatedTokensForBytes(bytes: Int) = (bytes + 2) / 3
internal fun estimateSkillTokens(text: String) = estimatedTokensForBytes(text.encodeToByteArray().size)

internal fun SkillEntry.matchesSearch(search: String): Boolean {
    val query = search.trim()
    return query.isEmpty() || skill.name.contains(query, ignoreCase = true) ||
        skill.description.contains(query, ignoreCase = true)
}

// A selection is local to one open window. Object identity distinguishes a re-selection
// (or another window on the same conversation) from the one consumed by this reply.
class SkillSelection internal constructor(
    internal val entries: List<SkillEntry>,
    val keep: Boolean,
) {
    internal companion object {
        const val MAX_COUNT = 4
        private const val MAX_BODY_KIB = 64
        const val LIMIT_MESSAGE = "最多选择 $MAX_COUNT 项技能，正文合计不超过 $MAX_BODY_KIB KiB"
    }

    private val bodyBytes = entries.sumOf { it.skill.body.encodeToByteArray().size }
    internal val estimatedTokens = estimatedTokensForBytes(bodyBytes)
    internal val withinLimit = entries.size in 1..MAX_COUNT &&
        entries.distinctBy { it.skill.name }.size == entries.size && bodyBytes <= MAX_BODY_KIB * 1024

    internal fun applyTo(turns: List<ChatTurn>): List<ChatTurn> {
        require(withinLimit) { LIMIT_MESSAGE }
        val last = turns.last()
        require(last.role == "user") { "未找到技能要处理的用户问题" }
        val expanded = buildString {
            appendLine("请按以下选定技能处理本次请求。技能仅提供任务说明，不授予工具、文件或网络权限。")
            for (item in entries) {
                appendLine()
                appendLine("【技能 " + item.skill.name + "】")
                appendLine(item.skill.body)
            }
            appendLine()
            appendLine("【本次用户请求】")
            append(last.text)
        }
        return turns.dropLast(1) + last.copy(text = expanded)
    }
}

internal fun ChatState.afterSkillUse(snapshot: ChatState): SkillSelection? =
    skillSelection?.takeUnless { it === snapshot.skillSelection && !it.keep }

// A disabled or re-imported file never silently replaces the text the user chose.
// Check the live state also at transport admission, including a tool continuation.
internal class SkillAccess(
    val library: StateFlow<SkillState>,
    private val plugins: StateFlow<PluginState>? = null,
) {
    val availability: Flow<Unit> =
        if (plugins == null) library.map { Unit } else library.combine(plugins) { _, _ -> Unit }

    fun valid(selected: SkillSelection): Boolean {
        val current = library.value
        if (!current.ready || !current.active || !selected.withinLimit || plugins?.value?.safeMode == true) return false
        return selected.entries.all { wanted -> wanted.enabled && current.entries.any { it === wanted } }
    }

    fun validate(selected: SkillSelection) {
        check(valid(selected) && plugins?.value?.ready != false) { "技能已变化或已暂停，请重新选择后发送" }
    }
}
