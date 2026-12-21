package app.chatme.capability

import app.chatme.core.CapabilityDescriptor
import app.chatme.core.CapabilityKind
import app.chatme.core.CapabilityRegistry
import app.chatme.net.LocalTool
import app.chatme.net.ToolRegistry

internal class CapabilityPlugin(val id: String, tools: List<LocalTool>) {
    val tools = tools.toList()

    init {
        require(id.matches(Regex("[a-z][a-z0-9_]{0,63}"))) { "插件 ID 无效：$id" }
    }
}

internal class CapabilityHost(
    plugins: List<CapabilityPlugin>,
    nonToolDescriptors: List<CapabilityDescriptor> = emptyList(),
) {
    val tools: ToolRegistry
    val capabilities: CapabilityRegistry

    init {
        val pluginIds = mutableMapOf<String, String>()
        val capabilityIds = mutableMapOf<String, String>()
        val names = mutableMapOf<String, String>()
        val entries = mutableListOf<LocalTool>()

        plugins.forEachIndexed { index, plugin ->
            pluginIds.claim("插件 ID", plugin.id, "plugins[$index]")
            plugin.tools.forEachIndexed { position, tool ->
                val definition = tool.definition
                val owner = "${plugin.id}.tools[$position] (${definition.id})"
                require(!definition.id.startsWith("skill.")) { "工具不能使用 skill. 前缀：$owner" }
                capabilityIds.claim("能力 ID", definition.id, owner)
                names.claim("协议名", definition.name, owner)
                entries += tool
            }
        }
        nonToolDescriptors.forEachIndexed { index, descriptor ->
            require(descriptor.kind != CapabilityKind.TOOL) { "工具必须由插件提供：${descriptor.id}" }
            capabilityIds.claim("能力 ID", descriptor.id, "${descriptor.kind}[$index]")
        }
        tools = ToolRegistry(entries, catalog = true)
        capabilities = CapabilityRegistry(tools.definitions.map { it.descriptor } + nonToolDescriptors)
    }
}

private fun MutableMap<String, String>.claim(field: String, key: String, owner: String) {
    val previous = this[key]
    require(previous == null) { "$field 重复：$key（$previous 与 $owner）" }
    this[key] = owner
}
