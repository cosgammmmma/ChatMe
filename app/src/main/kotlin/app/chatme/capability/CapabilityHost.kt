package app.chatme.capability

import app.chatme.core.CapabilityDescriptor
import app.chatme.core.CapabilityKind
import app.chatme.core.CapabilityRegistry
import app.chatme.net.LocalTool
import app.chatme.net.ToolRegistry

internal data class BuiltInSkillSpec(val id: String, val keywords: Set<String>, val attachmentTypes: Set<String> = emptySet()) {
    init { require(id.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*")) && id.length <= 64) { "技能名无效：$id" } }
}

internal class CapabilityPlugin(val id: String, tools: List<LocalTool>, val skills: List<BuiltInSkillSpec> = emptyList()) {
    val tools = tools.toList()

    init {
        require(id.matches(Regex("[a-z][a-z0-9_]{0,63}"))) { "插件 ID 无效：$id" }
    }
}

internal data class ToolSettingField(val id: String, val label: String, val description: String)

internal class CapabilityHost(
    plugins: List<CapabilityPlugin>,
    nonToolDescriptors: List<CapabilityDescriptor> = emptyList(),
    private val skillDescriptors: () -> List<CapabilityDescriptor> = { emptyList() },
) {
    val tools: ToolRegistry
    val fields: List<ToolSettingField>
    val specs = plugins.flatMap { it.skills }
    private val staticDescriptors: List<CapabilityDescriptor>
    val capabilities get() = CapabilityRegistry(staticDescriptors + skillDescriptors())

    init {
        val pluginIds = mutableMapOf<String, String>()
        val capabilityIds = mutableMapOf<String, String>()
        val names = mutableMapOf<String, String>()
        val entries = mutableListOf<LocalTool>()

        plugins.forEachIndexed { index, plugin ->
            pluginIds.claim("插件 ID", plugin.id, "plugins[$index]")
            plugin.skills.forEachIndexed { position, spec ->
                capabilityIds.claim("能力 ID", "skill.${spec.id}", "${plugin.id}.skills[$position]")
            }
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
        fields = tools.definitions.map { ToolSettingField(it.id, it.label, it.description) }
        staticDescriptors = tools.definitions.map { it.descriptor } + nonToolDescriptors
    }
}

private fun MutableMap<String, String>.claim(field: String, key: String, owner: String) {
    val previous = this[key]
    require(previous == null) { "$field 重复：$key（$previous 与 $owner）" }
    this[key] = owner
}
