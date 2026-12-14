package app.chatme.plugins

import app.chatme.core.BuiltInExtensions
import app.chatme.core.ExtensionManifest
import app.chatme.core.PluginApiV1
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream

/** App-private, outside Room and chat backups. Frames separate plugin state from JSON.
 * Never derive a path from an untrusted manifest ID. A change is one same-directory rename.
 */
internal class PluginStore(private val directory: File, private val builtIns: List<ExtensionManifest> = BuiltInExtensions.entries) {
    private val catalog = File(directory, "catalog")
    private val loading = File(directory, "loading")
    private val magic = 0x434d5002

    private fun defaults(safe: Boolean) = PluginRegistry(builtIns.map { Record(InstalledPlugin(it, true, true)) }, safe)

    fun load(forceSafe: Boolean): Pair<PluginRegistry, String> {
        if (Files.notExists(catalog.toPath())) {
            if (File(directory, "catalog.v1").exists()) throw IOException("不支持旧插件目录")
            val initial = defaults(forceSafe || loading.exists())
            if (initial.safe) save(initial)
            Files.deleteIfExists(loading.toPath())
            return initial to ""
        }
        val interrupted = !loading.createNewFile()
        val result = try {
            readCatalog(forceSafe, interrupted)
        } catch (_: EOFException) {
            quarantine()
        } catch (_: IllegalArgumentException) {
            quarantine()
        }
        if (result.second.isNotEmpty() || forceSafe) save(result.first)
        Files.delete(loading.toPath())
        return result
    }

    private fun readCatalog(forceSafe: Boolean, interrupted: Boolean): Pair<PluginRegistry, String> =
        CheckedInputStream(catalog.inputStream().buffered(), CRC32()).use { checked ->
            val input = DataInputStream(checked)
            val version = input.readInt()
            if (version ushr 8 == magic ushr 8 && version != magic) throw IOException("不支持的插件目录版本")
            require(version == magic)
            val safe = input.readBoolean()
            val states = mutableMapOf<String, Boolean>()
            val builtInCount = input.readInt()
            require(builtInCount in 0..1024)
            repeat(builtInCount) {
                val length = input.readUnsignedByte()
                require(length in 1..96)
                val id = ByteArray(length).also(input::readFully).toString(Charsets.US_ASCII)
                require(id.matches(Regex("chatme(\\.[a-z][a-z0-9]*)+")))
                require(states.put(id, input.readBoolean()) == null)
            }
            val count = input.readInt()
            require(count in 0..PluginRegistry.MAX_EXTERNAL)
            require(checked.checksum.value == input.readLong())
            var registry = PluginRegistry(builtIns.map { item ->
                Record(InstalledPlugin(item, true, states[item.id] ?: true))
            })
            var invalid = 0
            repeat(count) {
                checked.checksum.reset()
                val enabled = input.readBoolean()
                val size = input.readInt()
                require(size in 1..65536)
                val bytes = ByteArray(size)
                input.readFully(bytes)
                val checksum = checked.checksum.value
                val expected = input.readLong()
                try {
                    require(expected == checksum)
                    val raw = bytes.decodeToString(throwOnInvalidSequence = true)
                    val manifest = PluginApiV1.parse(raw)
                    require(registry.records.none { it.plugin.manifest.id == manifest.id })
                    registry = registry.copy(records = registry.records + Record(InstalledPlugin(manifest, false, enabled), raw))
                } catch (_: Exception) {
                    invalid++
                }
            }
            require(input.read() == -1)
            if (invalid > 0) preserveDamaged()
            val warning = when {
                invalid > 0 -> "已隔离 $invalid 个损坏的插件，外部插件已暂停。可从原文件重新导入。"
                interrupted -> "上次插件加载中断，已进入安全模式。"
                else -> ""
            }
            registry.copy(safe = forceSafe || safe || interrupted || invalid > 0) to warning
        }

    fun save(registry: PluginRegistry) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("无法创建插件目录")
        val pending = File(directory, "pending")
        try {
            pending.outputStream().use { stream ->
                val checked = CheckedOutputStream(stream.buffered(), CRC32())
                val data = DataOutputStream(checked)
                data.writeInt(magic)
                data.writeBoolean(registry.safe)
                val (internal, external) = registry.records.partition { it.plugin.builtIn }
                require(internal.size <= 1024)
                data.writeInt(internal.size)
                internal.forEach {
                    val id = it.plugin.manifest.id
                    data.writeByte(id.length)
                    data.writeBytes(id)
                    data.writeBoolean(it.plugin.enabled)
                }
                data.writeInt(external.size)
                data.writeLong(checked.checksum.value)
                external.forEach {
                    checked.checksum.reset()
                    val bytes = requireNotNull(it.raw).encodeToByteArray()
                    data.writeBoolean(it.plugin.enabled)
                    data.writeInt(bytes.size)
                    data.write(bytes)
                    data.writeLong(checked.checksum.value)
                }
                data.flush()
                stream.fd.sync()
            }
            Files.move(pending.toPath(), catalog.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    private fun preserveDamaged() {
        Files.copy(catalog.toPath(), Files.createTempFile(directory.toPath(), "damaged-", null), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun quarantine(): Pair<PluginRegistry, String> {
        Files.copy(catalog.toPath(), File(directory, "invalid-${System.currentTimeMillis()}").toPath())
        return defaults(true) to "插件目录已损坏并隔离，请从原文件重新导入。"
    }
}
