package app.chatme.capability

import app.chatme.core.CapabilityDescriptor
import app.chatme.core.CapabilityKind
import app.chatme.core.CapabilityRegistry
import app.chatme.core.ArtifactStore
import app.chatme.core.ChecklistArtifactUpsertRequest
import app.chatme.core.CalendarEventArtifactUpsertRequest
import app.chatme.core.DraftArtifactUpsertRequest
import app.chatme.core.SkillActivator

internal data class BuiltInSkillSpec(val id: String, val keywords: Set<String>, val attachmentTypes: Set<String> = emptySet()) {
    init { require(id.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*")) && id.length <= 64) { "技能名无效：$id" } }
}

internal class ArtifactToolBinding(
    val capabilityId: String,
    val artifactLabel: String,
    val factoryName: String,
    val factory: (ArtifactStore) -> LocalTool?,
)

private object ProbeStore : ArtifactStore {
    override suspend fun upsertChecklist(request: ChecklistArtifactUpsertRequest): Nothing = error("probe only")
    override suspend fun upsertDraft(request: DraftArtifactUpsertRequest): Nothing = error("probe only")
    override suspend fun upsertCalendarEvent(request: CalendarEventArtifactUpsertRequest): Nothing = error("probe only")
}

internal class CapabilityPlugin(
    val id: String,
    tools: List<LocalTool>,
    val skills: List<BuiltInSkillSpec> = emptyList(),
    val activateSkillFactory: ((SkillActivator) -> LocalTool)? = null,
    artifactToolBindings: List<ArtifactToolBinding> = emptyList(),
) {
    val tools = tools.toList()
    val artifactToolBindings = artifactToolBindings.toList()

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
    private val activateSkillFactory: ((SkillActivator) -> LocalTool)?
    val artifactToolBindings: List<ArtifactToolBinding>
    val capabilities get() = CapabilityRegistry(staticDescriptors + skillDescriptors())

    init {
        val pluginIds = mutableMapOf<String, String>()
        val capabilityIds = mutableMapOf<String, String>()
        val names = mutableMapOf<String, String>()
        val entries = mutableListOf<LocalTool>()
        var skillFactory: ((SkillActivator) -> LocalTool)? = null
        var skillFactoryOwner: String? = null
        val artifactFactoryOwners = mutableMapOf<String, String>()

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
            plugin.activateSkillFactory?.let { factory ->
                require(skillFactory == null) { "按需技能工具工厂重复：$skillFactoryOwner 与 ${plugin.id}" }
                val probe = factory(SkillActivator { error("probe only") })
                val def = probe.definition
                val owner = "${plugin.id}.activateSkillFactory (${def.id})"
                require(!def.id.startsWith("skill.")) { "工具不能使用 skill. 前缀：$owner" }
                capabilityIds.claim("能力 ID", def.id, owner)
                names.claim("协议名", def.name, owner)
                skillFactory = factory
                skillFactoryOwner = plugin.id
            }
            for (binding in plugin.artifactToolBindings) {
                val previous = artifactFactoryOwners.put(binding.capabilityId, plugin.id)
                require(previous == null) { "${binding.artifactLabel}产物工具工厂重复：$previous 与 ${plugin.id}" }
                require(plugin.tools.any { it.definition.id == binding.capabilityId }) {
                    val source = plugins.firstOrNull { candidate -> candidate.tools.any { it.definition.id == binding.capabilityId } }
                    "${plugin.id}.${binding.factoryName} 绑定目标 ${binding.capabilityId} 不是本插件静态工具，来源：${source?.id ?: "未声明"}"
                }
                val probe = requireNotNull(binding.factory(ProbeStore))
                val def = probe.definition
                val owner = "${plugin.id}.${binding.factoryName} (${def.id})"
                require(!def.id.startsWith("skill.")) { "工具不能使用 skill. 前缀：$owner" }
                capabilityIds.claim("能力 ID", def.id, owner)
                names.claim("协议名", def.name, owner)
            }
        }
        nonToolDescriptors.forEachIndexed { index, descriptor ->
            require(descriptor.kind != CapabilityKind.TOOL) { "工具必须由插件提供：${descriptor.id}" }
            capabilityIds.claim("能力 ID", descriptor.id, "${descriptor.kind}[$index]")
        }
        tools = ToolRegistry(entries, catalog = true)
        fields = tools.definitions.map { ToolSettingField(it.id, it.label, it.description) }
        staticDescriptors = tools.definitions.map { it.descriptor } + nonToolDescriptors
        activateSkillFactory = skillFactory
        artifactToolBindings = plugins.flatMap { it.artifactToolBindings }
    }

    fun createActivateSkillTool(activator: SkillActivator): LocalTool? = activateSkillFactory?.invoke(activator)
}

private fun MutableMap<String, String>.claim(field: String, key: String, owner: String) {
    val previous = this[key]
    require(previous == null) { "$field 重复：$key（$previous 与 $owner）" }
    this[key] = owner
}
