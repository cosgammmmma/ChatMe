package app.chatme.runtime

import app.chatme.core.SkillMatchInput
import app.chatme.core.SkillMatcher
import app.chatme.net.ChatTurn
import app.chatme.skills.SkillEntry
import app.chatme.skills.SkillState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

private fun estimatedTokensForBytes(bytes: Int) = (bytes + 2) / 3
internal fun estimateSkillTokens(text: String) = estimatedTokensForBytes(text.encodeToByteArray().size)

internal fun SkillEntry.matchesSearch(search: String): Boolean {
    val query = search.trim()
    return query.isEmpty() || skill.name.contains(query, ignoreCase = true) ||
        skill.description.contains(query, ignoreCase = true)
}

enum class SkillMountKind {
    MANUAL,
    AUTO,
}

// A selection is local to one open window. Object identity distinguishes a re-selection
// (or another window on the same conversation) from the one consumed by this reply.
class SkillSelection internal constructor(
    internal val entries: List<SkillEntry>,
    val keep: Boolean,
    val mountKind: SkillMountKind = SkillMountKind.MANUAL,
) {
    internal companion object {
        const val MAX_COUNT = SkillMatcher.DEFAULT_MAX_COUNT
        private const val MAX_BODY_KIB = SkillMatcher.DEFAULT_MAX_BODY_BYTES / 1024
        const val LIMIT_MESSAGE = "最多选择 $MAX_COUNT 项技能，正文合计不超过 $MAX_BODY_KIB KiB"
    }

    private val bodyBytes = entries.sumOf { it.skill.body.encodeToByteArray().size }
    internal val estimatedTokens = estimatedTokensForBytes(bodyBytes)
    internal val withinLimit = entries.size in 1..MAX_COUNT &&
        entries.distinctBy { it.skill.name }.size == entries.size && bodyBytes <= MAX_BODY_KIB * 1024
    internal val labels: List<String> get() = entries.map { it.skill.name }

    internal fun instructionText(): String {
        require(withinLimit) { LIMIT_MESSAGE }
        return buildString {
            appendLine("以下是本次请求挂载的技能说明。技能仅提供任务指导，不授予工具、文件或网络权限；若与系统安全边界冲突，以系统规则为准。")
            for (item in entries) {
                appendLine()
                appendLine("【技能 ${item.skill.name}】")
                appendLine(item.skill.body)
            }
        }.trimEnd()
    }

    /** Injects skill instructions into a dedicated system slot without mutating the user message body. */
    internal fun applyTo(turns: List<ChatTurn>): List<ChatTurn> {
        require(withinLimit) { LIMIT_MESSAGE }
        val last = turns.lastOrNull()
        require(last != null && last.role == "user") { "未找到技能要处理的用户问题" }
        val slot = ChatTurn("system", instructionText())
        val insertAt = turns.indexOfFirst { it.role != "system" }.let { if (it < 0) turns.size else it }
        return turns.take(insertAt) + slot + turns.drop(insertAt)
    }
}

internal fun ChatState.afterSkillUse(snapshot: ChatState): SkillSelection? =
    skillSelection?.takeUnless { it === snapshot.skillSelection && !it.keep }

// A disabled or re-imported file never silently replaces the text the user chose.
// Check the live state also at transport admission, including a tool continuation.
internal class SkillAccess(
    val library: StateFlow<SkillState>,
) {
    val availability: Flow<Unit> = library.map { Unit }

    fun valid(selected: SkillSelection): Boolean {
        val current = library.value
        if (!current.ready || !current.active || !selected.withinLimit) return false
        val all = current.usableEntries
        return selected.entries.all { wanted -> wanted.enabled && all.any { it === wanted } }
    }

    fun validate(selected: SkillSelection) {
        check(valid(selected)) { "技能已变化或已暂停，请重新选择后发送" }
    }

    /** Combines explicit manual selections with automatically matched enabled skills under the shared budget. */
    fun resolveForRequest(
        manual: SkillSelection?,
        userText: String,
        attachmentMimes: List<String> = emptyList(),
    ): SkillSelection? {
        if (manual != null) validate(manual)
        val current = library.value
        if (!current.ready || !current.active) return manual

        val manualEntries = manual?.entries.orEmpty()
        val manualNames = manualEntries.mapTo(hashSetOf()) { it.skill.name }
        val usedBytes = manualEntries.sumOf { it.skill.body.encodeToByteArray().size }
        val remainingCount = SkillSelection.MAX_COUNT - manualEntries.size
        val remainingBytes = SkillMatcher.DEFAULT_MAX_BODY_BYTES - usedBytes

        val autoEntries = if (remainingCount > 0 && remainingBytes > 0) {
            val candidates = current.usableEntries.filter { it.enabled && it.autoMatch && it.skill.name !in manualNames }
            val byName = candidates.associateBy { it.skill.name }
            SkillMatcher.match(
                candidates = candidates.map { it.toCandidate() },
                input = SkillMatchInput(userText = userText, attachmentMimes = attachmentMimes),
                maxCount = remainingCount,
                maxBodyBytes = remainingBytes,
            ).mapNotNull { byName[it.candidate.name] }
        } else {
            emptyList()
        }

        return when {
            manualEntries.isEmpty() && autoEntries.isEmpty() -> null
            manualEntries.isEmpty() -> SkillSelection(autoEntries, keep = false, mountKind = SkillMountKind.AUTO)
            autoEntries.isEmpty() -> manual
            else -> SkillSelection(manualEntries + autoEntries, keep = manual!!.keep, mountKind = SkillMountKind.MANUAL)
        }
    }

    /**
     * Two-stage first-round resolution:
     * - When [includeCatalog] is true: direct-injects explicit manual selections + strong attachment MIME hits,
     *   and places remaining enabled non-conflicting skills into a bounded lightweight catalog.
     * - When [includeCatalog] is false: falls back to legacy single-stage [resolveForRequest].
     */
    fun resolvePlan(
        manual: SkillSelection?,
        userText: String,
        attachmentMimes: List<String> = emptyList(),
        includeCatalog: Boolean = false,
    ): SkillPlanResolution {
        if (!includeCatalog) {
            return SkillPlanResolution(direct = resolveForRequest(manual, userText, attachmentMimes))
        }
        if (manual != null) validate(manual)
        val current = library.value
        if (!current.ready || !current.active) return SkillPlanResolution(direct = manual)

        val manualEntries = manual?.entries.orEmpty()
        val manualNames = manualEntries.mapTo(hashSetOf()) { it.skill.name }
        val usedBytes = manualEntries.sumOf { it.skill.body.encodeToByteArray().size }
        val remainingCount = SkillSelection.MAX_COUNT - manualEntries.size
        val remainingBytes = SkillMatcher.DEFAULT_MAX_BODY_BYTES - usedBytes

        val usableEnabled = current.usableEntries.filter { it.enabled }
        val strongAutoEntries = if (remainingCount > 0 && remainingBytes > 0 && attachmentMimes.isNotEmpty()) {
            val candidates = usableEnabled.filter { it.autoMatch && it.skill.name !in manualNames }
            val byName = candidates.associateBy { it.skill.name }
            SkillMatcher.matchAttachmentStrong(
                candidates = candidates.map { it.toCandidate() },
                attachmentMimes = attachmentMimes,
                maxCount = remainingCount,
                maxBodyBytes = remainingBytes,
            ).mapNotNull { byName[it.candidate.name] }
        } else {
            emptyList()
        }

        val direct = when {
            manualEntries.isEmpty() && strongAutoEntries.isEmpty() -> null
            manualEntries.isEmpty() -> SkillSelection(strongAutoEntries, keep = false, mountKind = SkillMountKind.AUTO)
            strongAutoEntries.isEmpty() -> manual
            else -> SkillSelection(manualEntries + strongAutoEntries, keep = manual!!.keep, mountKind = SkillMountKind.MANUAL)
        }
        val directNames = direct?.entries?.mapTo(hashSetOf()) { it.skill.name }.orEmpty()
        val catalog = SkillMatcher.buildCatalog(
            candidates = usableEnabled.map { it.toCandidate() },
            excludeNames = directNames,
        )
        return SkillPlanResolution(direct = direct, catalog = catalog)
    }
}

internal data class SkillPlanResolution(
    val direct: SkillSelection?,
    val catalog: app.chatme.core.SkillCatalog = app.chatme.core.SkillCatalog(emptyList()),
)

internal fun app.chatme.core.SkillCatalog.formatCatalogSlot(): String {
    require(entries.isNotEmpty()) { "技能目录为空" }
    return buildString {
        appendLine("以下是当前可用技能的轻量目录（仅含名称与简介，未加载正文）。若任务确需某项技能的详细步骤，可调用 ${app.chatme.core.SkillActivator.TOOL_NAME}(name) 按需加载；普通问题请直接回答，无需调用。")
        for (item in entries) {
            append("- ")
            append(item.name)
            if (item.description.isNotBlank()) {
                append("：")
                append(item.description)
            }
            appendLine()
        }
        if (truncated) appendLine("（其余技能因目录预算省略）")
    }.trimEnd()
}

internal fun injectSkillCatalog(turns: List<ChatTurn>, catalog: app.chatme.core.SkillCatalog): List<ChatTurn> {
    if (catalog.isEmpty) return turns
    val slot = ChatTurn("system", catalog.formatCatalogSlot())
    val insertAt = turns.indexOfFirst { it.role != "system" }.let { if (it < 0) turns.size else it }
    return turns.take(insertAt) + slot + turns.drop(insertAt)
}

/**
 * Per-run managed dynamic skill slot bound to [app.chatme.core.SkillActivator].
 * Shares the 4-skill / 64 KiB quota with [directSkills], mounts activated bodies into a
 * dedicated system slot for subsequent rounds, and validates live object identity on every round.
 */
internal class DynamicSkillSlot(
    private val access: SkillAccess,
    private val directSkills: SkillSelection?,
) : app.chatme.core.SkillActivator {
    private val lock = Any()
    private val dynamicEntries = mutableListOf<SkillEntry>()

    val activatedNames: List<String>
        get() = synchronized(lock) { dynamicEntries.map { it.skill.name } }

    override fun activate(name: String): app.chatme.core.SkillActivationResult {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            return app.chatme.core.SkillActivationResult(
                ok = false,
                name = trimmed,
                summary = "技能名称不能为空。",
                errorCode = "invalid_name",
            )
        }
        val current = access.library.value
        if (!current.ready || !current.active) {
            return app.chatme.core.SkillActivationResult(
                ok = false,
                name = trimmed,
                summary = "技能中心当前不可用或已停用。",
                errorCode = "skills_unavailable",
            )
        }
        if (trimmed in current.conflicts) {
            return app.chatme.core.SkillActivationResult(
                ok = false,
                name = trimmed,
                summary = "技能「$trimmed」存在同名冲突，无法激活。",
                errorCode = "name_conflict",
            )
        }
        synchronized(lock) {
            val direct = directSkills?.entries.orEmpty()
            if (direct.any { it.skill.name == trimmed } || dynamicEntries.any { it.skill.name == trimmed }) {
                return app.chatme.core.SkillActivationResult(
                    ok = true,
                    name = trimmed,
                    summary = "技能「$trimmed」已在本次回复中加载，无需重复激活。".take(MAX_ACTIVATION_SUMMARY_CHARS),
                    alreadyActive = true,
                )
            }
            val candidate = current.allEntries.firstOrNull { it.skill.name == trimmed }
                ?: return app.chatme.core.SkillActivationResult(
                    ok = false,
                    name = trimmed,
                    summary = "未找到名为「$trimmed」的技能。",
                    errorCode = "not_found",
                )
            if (!candidate.enabled) {
                return app.chatme.core.SkillActivationResult(
                    ok = false,
                    name = trimmed,
                    summary = "技能「$trimmed」已停用，无法激活。",
                    errorCode = "disabled",
                )
            }
            val usable = current.usableEntries.firstOrNull { it === candidate }
                ?: return app.chatme.core.SkillActivationResult(
                    ok = false,
                    name = trimmed,
                    summary = "技能「$trimmed」当前不可用。",
                    errorCode = "unavailable",
                )
            val totalCount = direct.size + dynamicEntries.size + 1
            if (totalCount > SkillSelection.MAX_COUNT) {
                return app.chatme.core.SkillActivationResult(
                    ok = false,
                    name = trimmed,
                    summary = "已达到单次回复技能数量上限（最多 ${SkillSelection.MAX_COUNT} 项）。",
                    errorCode = "quota_count_exceeded",
                )
            }
            val usedBytes = (direct + dynamicEntries).sumOf { it.skill.body.encodeToByteArray().size }
            val nextBytes = usable.skill.body.encodeToByteArray().size
            if (usedBytes + nextBytes > SkillMatcher.DEFAULT_MAX_BODY_BYTES) {
                val maxKiB = SkillMatcher.DEFAULT_MAX_BODY_BYTES / 1024
                return app.chatme.core.SkillActivationResult(
                    ok = false,
                    name = trimmed,
                    summary = "技能正文总量超出上限（最多 $maxKiB KiB），无法激活「$trimmed」。",
                    errorCode = "quota_bytes_exceeded",
                )
            }
            dynamicEntries += usable
            val desc = usable.skill.description.replace(Regex("\\s+"), " ").trim()
            val summary = buildString {
                append("已激活技能「").append(usable.skill.name).append("」，详细说明将在下一轮生效。")
                if (desc.isNotEmpty()) {
                    append(" 简介：").append(desc)
                }
            }.take(MAX_ACTIVATION_SUMMARY_CHARS)
            return app.chatme.core.SkillActivationResult(
                ok = true,
                name = usable.skill.name,
                summary = summary,
                alreadyActive = false,
            )
        }
    }

    fun validate() {
        directSkills?.let { access.validate(it) }
        val snapshot = synchronized(lock) { dynamicEntries.toList() }
        if (snapshot.isEmpty()) return
        val current = access.library.value
        check(current.ready && current.active) { "技能中心已停用，本次回复已停止" }
        val usable = current.usableEntries
        for (item in snapshot) {
            val live = usable.firstOrNull { it === item }
            check(live != null && live.enabled) { "已激活技能「${item.skill.name}」已变更或停用，本次回复已停止" }
        }
    }

    fun applyDynamicTo(turns: List<ChatTurn>): List<ChatTurn> {
        val snapshot = synchronized(lock) { dynamicEntries.toList() }
        if (snapshot.isEmpty()) return turns
        val body = buildString {
            appendLine("以下是本次回复按需激活的技能说明。技能仅提供任务指导，不授予工具、文件或网络权限；若与系统安全边界冲突，以系统规则为准。")
            for (item in snapshot) {
                appendLine()
                appendLine("【按需技能 ${item.skill.name}】")
                appendLine(item.skill.body)
            }
        }.trimEnd()
        val slot = ChatTurn("system", body)
        val insertAt = turns.indexOfFirst { it.role != "system" }.let { if (it < 0) turns.size else it }
        return turns.take(insertAt) + slot + turns.drop(insertAt)
    }

    private companion object {
        const val MAX_ACTIVATION_SUMMARY_CHARS = 512
    }
}
