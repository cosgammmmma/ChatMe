package app.chatme.skills

import app.chatme.core.CapabilityDescriptor
import app.chatme.core.CapabilityKind
import app.chatme.core.CapabilitySource
import app.chatme.core.RiskLevel
import app.chatme.core.Skill
import app.chatme.core.SkillCandidate
import app.chatme.core.SkillFormat
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Collections
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class SkillEntry(
    val skill: Skill,
    val enabled: Boolean,
    val source: CapabilitySource = CapabilitySource.USER,
    val autoMatch: Boolean = source == CapabilitySource.FIRST_PARTY,
    val attachmentTypes: Set<String> = emptySet(),
    val keywords: Set<String> = emptySet(),
) {
    val defaultEnabled: Boolean get() = source == CapabilitySource.FIRST_PARTY

    val descriptor: CapabilityDescriptor
        get() = CapabilityDescriptor(
            id = "skill.${skill.name}",
            kind = CapabilityKind.SKILL,
            riskLevel = RiskLevel.SAFE_LOCAL,
            defaultEnabled = defaultEnabled,
            source = source,
            label = skill.name,
            description = skill.description,
            readOnly = true,
        )

    fun toCandidate(): SkillCandidate = SkillCandidate(
        name = skill.name,
        description = skill.description,
        bodyBytes = skill.body.encodeToByteArray().size,
        source = source,
        enabled = enabled,
        autoMatch = autoMatch,
        attachmentTypes = attachmentTypes,
        keywords = keywords,
    )
}

internal fun loadBuiltInSkills(specs: List<app.chatme.capability.BuiltInSkillSpec>, readAsset: (String) -> ByteArray) =
    specs.map { spec ->
        val skill = SkillFormat.decode(readAsset("skills/${spec.id}/SKILL.md"))
        require(skill.name == spec.id) { "技能资产名与声明不同：${spec.id}" }
        SkillEntry(skill, true, CapabilitySource.FIRST_PARTY, true, spec.attachmentTypes, spec.keywords)
    }

internal data class SkillState(
    val ready: Boolean = false,
    val active: Boolean = true,
    val entries: List<SkillEntry> = emptyList(),
    val error: String? = null,
    val builtInEntries: List<SkillEntry> = emptyList(),
) {
    val conflicts = builtInEntries.map { it.skill.name }.intersect(entries.map { it.skill.name }.toSet())
    val allEntries get() = builtInEntries.filterNot { it.skill.name in conflicts } + entries
    val usableEntries get() = allEntries.filterNot { it.skill.name in conflicts }
}

/** One app-private catalog per application. Changes become visible only after the atomic rename. */
internal class SkillManager(
    private val root: File,
    builtIn: List<SkillEntry> = emptyList(),
    private val load: () -> List<SkillEntry> = { builtIn },
) {
    private val gate = Mutex()
    private val catalog = File(root, "catalog")
    private val builtInDisabledFile = File(root, "builtin-disabled.txt")
    private val current = MutableStateFlow(SkillState(builtInEntries = Collections.unmodifiableList(builtIn)))
    val state: StateFlow<SkillState> = current.asStateFlow()

    suspend fun start() = withContext(Dispatchers.IO + NonCancellable) {
        gate.withLock {
            if (current.value.ready) return@withLock
            current.value = try {
                val disabled = readDisabledBuiltIns()
                val initializedBuiltIns = Collections.unmodifiableList(load().map { it.copy(enabled = it.skill.name !in disabled) })
                read().copy(builtInEntries = initializedBuiltIns)
            } catch (_: Exception) {
                // Never overwrite or discard a damaged or temporarily unreadable catalog.
                SkillState(
                    active = false,
                    error = "无法读取技能库，已暂停使用。请检查存储空间或文件完整性后重试。",
                )
            }
        }
    }

    suspend fun setBuiltInEnabled(name: String, enabled: Boolean) = withContext(Dispatchers.IO + NonCancellable) {
        gate.withLock {
            val old = current.value
            val index = old.builtInEntries.indexOfFirst { it.skill.name == name }
            check(index >= 0) { "内置技能不存在：$name" }
            val updated = old.builtInEntries.toMutableList().apply {
                set(index, old.builtInEntries[index].copy(enabled = enabled))
            }
            val disabledNames = updated.filterNot { it.enabled }.map { it.skill.name }.sorted()
            writeDisabledBuiltIns(disabledNames)
            current.value = old.copy(builtInEntries = Collections.unmodifiableList(updated))
        }
    }

    suspend fun save(skill: Skill, previous: SkillEntry? = null) = change { old ->
        val index = if (previous == null) -1 else old.indexOf(previous)
        require(SkillFormat.parse(skill.source) == skill) { "技能内容和原文不一致，请重新预览" }
        require(old.builtInEntries.none { it.skill.name == skill.name }) { "与内置技能重名，请修改 name" }
        require(old.entries.getOrNull(index)?.skill?.name == skill.name || old.entries.none { it.skill.name == skill.name }) {
            "已有同名技能，请修改 name 或从列表编辑原技能"
        }
        require(index >= 0 || old.entries.size < MAX_ENTRIES) { "最多可保存 $MAX_ENTRIES 个技能" }
        val entry = SkillEntry(skill, enabled = false)
        old.copy(entries = old.entries.toMutableList().apply {
            if (index < 0) add(entry) else set(index, entry)
        })
    }

    suspend fun setActive(active: Boolean) = change { it.copy(active = active) }

    suspend fun setEnabled(entry: SkillEntry, enabled: Boolean) {
        if (entry.source == CapabilitySource.FIRST_PARTY) {
            setBuiltInEnabled(entry.skill.name, enabled)
            return
        }
        change { old ->
            val index = old.indexOf(entry)
            old.copy(entries = old.entries.toMutableList().apply { set(index, entry.copy(enabled = enabled)) })
        }
    }

    suspend fun delete(entry: SkillEntry) = change { old ->
        val index = old.indexOf(entry)
        old.copy(entries = old.entries.toMutableList().apply { removeAt(index) })
    }

    /** Atomically merges restored custom skills without overwriting built-in skills or exceeding [MAX_ENTRIES]. */
    suspend fun mergeRestored(
        incoming: List<Pair<Skill, Boolean>>,
        overwriteConflicts: Boolean,
        expected: Map<String, SkillEntry>,
    ): Int {
        if (incoming.isEmpty()) return 0
        var applied = 0
        change { old ->
            val builtInNames = old.builtInEntries.mapTo(hashSetOf()) { it.skill.name }
            val merged = old.entries.toMutableList()
            for ((skill, enabled) in incoming) {
                if (skill.name in builtInNames) continue
                require(SkillFormat.parse(skill.source) == skill) { "恢复的技能内容无效：${skill.name}" }
                val existingIndex = merged.indexOfFirst { it.skill.name == skill.name }
                check(merged.getOrNull(existingIndex) == expected[skill.name]) { "同名技能已变化，请重新导入并确认冲突" }
                if (existingIndex >= 0) {
                    if (overwriteConflicts) {
                        merged[existingIndex] = SkillEntry(skill, enabled = enabled)
                        applied++
                    }
                } else {
                    require(merged.size < MAX_ENTRIES) { "恢复后自定义技能数量超过上限（$MAX_ENTRIES）" }
                    merged += SkillEntry(skill, enabled = enabled)
                    applied++
                }
            }
            old.copy(entries = merged)
        }
        return applied
    }

    private fun SkillState.indexOf(entry: SkillEntry): Int =
        entries.indexOf(entry).also { check(it >= 0) { "技能已更改或删除，请重新打开" } }

    private suspend fun change(edit: (SkillState) -> SkillState) = withContext(Dispatchers.IO + NonCancellable) {
        gate.withLock {
            val old = current.value
            check(old.ready) { "技能库尚未就绪，请稍后重试" }
            val next = edit(old)
            if (next == old) return@withLock
            try {
                write(next)
            } catch (e: IOException) {
                throw IOException("未能保存技能库，请检查存储空间后重试", e)
            } catch (e: SecurityException) {
                throw IOException("无法写入技能目录，请稍后重试", e)
            }
            current.value = next.copy(entries = Collections.unmodifiableList(next.entries))
        }
    }

    private fun read(): SkillState {
        if (Files.notExists(root.toPath(), NOFOLLOW_LINKS)) return SkillState(ready = true)
        require(Files.isDirectory(root.toPath(), NOFOLLOW_LINKS))
        if (Files.notExists(catalog.toPath(), NOFOLLOW_LINKS)) return SkillState(ready = true)
        require(Files.isRegularFile(catalog.toPath(), NOFOLLOW_LINKS))
        return CheckedInputStream(catalog.inputStream().buffered(), CRC32()).use { checked ->
            val input = DataInputStream(checked)
            require(input.readInt() == MAGIC)
            val active = input.readBoolean()
            val count = input.readInt()
            require(count in 0..MAX_ENTRIES)
            val names = mutableSetOf<String>()
            val entries = List(count) {
                val enabled = input.readBoolean()
                val size = input.readInt()
                require(size in 1..SkillFormat.MAX_BYTES)
                val skill = SkillFormat.decode(ByteArray(size).also(input::readFully))
                require(names.add(skill.name))
                SkillEntry(skill, enabled)
            }
            val checksum = checked.checksum.value
            require(input.readLong() == checksum && input.read() == -1)
            SkillState(ready = true, active = active, entries = Collections.unmodifiableList(entries))
        }
    }

    private fun write(next: SkillState) {
        val directory = root.toPath()
        Files.createDirectories(directory)
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) throw IOException()
        val pending = Files.createTempFile(directory, "skills-", ".tmp")
        try {
            pending.toFile().outputStream().use { stream ->
                val checked = CheckedOutputStream(stream.buffered(), CRC32())
                val data = DataOutputStream(checked)
                data.writeInt(MAGIC)
                data.writeBoolean(next.active)
                data.writeInt(next.entries.size)
                next.entries.forEach {
                    val bytes = it.skill.source.encodeToByteArray()
                    data.writeBoolean(it.enabled)
                    data.writeInt(bytes.size)
                    data.write(bytes)
                }
                data.writeLong(checked.checksum.value)
                data.flush()
                stream.fd.sync()
            }
            Files.move(pending, catalog.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            pending.toFile().delete()
        }
    }

    private fun readDisabledBuiltIns(): Set<String> {
        if (Files.notExists(builtInDisabledFile.toPath(), NOFOLLOW_LINKS)) return emptySet()
        require(Files.isRegularFile(builtInDisabledFile.toPath(), NOFOLLOW_LINKS))
        return builtInDisabledFile.readLines(Charsets.UTF_8).map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    private fun writeDisabledBuiltIns(names: List<String>) {
        val directory = root.toPath()
        Files.createDirectories(directory)
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) throw IOException()
        if (names.isEmpty()) {
            Files.deleteIfExists(builtInDisabledFile.toPath())
            return
        }
        val pending = Files.createTempFile(directory, "builtin-skills-", ".tmp")
        try {
            pending.toFile().writeText(names.joinToString("\n"), Charsets.UTF_8)
            Files.move(pending, builtInDisabledFile.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            pending.toFile().delete()
        }
    }

    private companion object {
        const val MAGIC = 0x534b4c01 // SKL v1
        const val MAX_ENTRIES = 100
    }
}
