package app.chatme.plugins

import app.chatme.core.BuiltInExtensions
import app.chatme.core.PluginApiV1
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32

/** App-private, outside Room and chat backups. Frames separate plugin state from JSON.
 * Never derive a path from an untrusted manifest ID. A change is one same-directory rename.
 */
internal class PluginStore(private val directory: File) {
    private val catalog = File(directory, "catalog.v1")
    private val loading = File(directory, "loading")
    private val magic = 0x434d5001

    fun load(forceSafe: Boolean): Pair<PluginRegistry, String> {
        if (Files.notExists(catalog.toPath())) {
            val interrupted = Files.deleteIfExists(loading.toPath())
            return PluginRegistry(safe = forceSafe || interrupted) to ""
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
        DataInputStream(catalog.inputStream().buffered()).use { input ->
            require(input.readInt() == magic)
            val safe = input.readBoolean()
            val flags = input.readInt()
            val count = input.readInt()
            require(count in 0..PluginRegistry.MAX_EXTERNAL)
            var registry = PluginRegistry(BuiltInExtensions.entries.mapIndexed { index, item ->
                Record(InstalledPlugin(item, true, flags and (1 shl index) == 0))
            })
            var invalid = 0
            repeat(count) {
                val enabled = input.readBoolean()
                val size = input.readInt()
                require(size in 1..65536)
                val bytes = ByteArray(size)
                input.readFully(bytes)
                val checksum = input.readLong()
                try {
                    require(CRC32().apply { update(bytes) }.value == checksum)
                    val raw = bytes.decodeToString(throwOnInvalidSequence = true)
                    val manifest = PluginApiV1.parse(raw)
                    require(registry.records.none { it.plugin.manifest.id == manifest.id })
                    registry = registry.copy(records = registry.records + Record(InstalledPlugin(manifest, false, enabled), raw))
                } catch (_: Exception) {
                    invalid++
                }
            }
            require(input.read() == -1)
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
                val data = DataOutputStream(stream.buffered())
                data.writeInt(magic)
                data.writeBoolean(registry.safe)
                var disabled = 0
                BuiltInExtensions.entries.forEachIndexed { index, item ->
                    if (!registry.records.single { it.plugin.manifest.id == item.id }.plugin.enabled) {
                        disabled = disabled or (1 shl index)
                    }
                }
                data.writeInt(disabled)
                val external = registry.records.filterNot { it.plugin.builtIn }
                data.writeInt(external.size)
                external.forEach {
                    val bytes = requireNotNull(it.raw).encodeToByteArray()
                    data.writeBoolean(it.plugin.enabled)
                    data.writeInt(bytes.size)
                    data.write(bytes)
                    data.writeLong(CRC32().apply { update(bytes) }.value)
                }
                data.flush()
                stream.fd.sync()
            }
            Files.move(pending.toPath(), catalog.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    private fun quarantine(): Pair<PluginRegistry, String> {
        Files.move(catalog.toPath(), File(directory, "invalid-${System.currentTimeMillis()}").toPath())
        return PluginRegistry(safe = true) to "插件目录已损坏并隔离，请从原文件重新导入。"
    }
}
