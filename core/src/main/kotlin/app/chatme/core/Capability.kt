package app.chatme.core

/** Category of a pluggable capability managed by the unified kernel. */
enum class CapabilityKind {
    TOOL,
    SKILL,
    INPUT_PROCESSOR,
    OPTIONAL_EXTENSION,
}

/** Side-effect and network risk classification used by [RiskPolicy]. */
enum class RiskLevel {
    SAFE_LOCAL,
    READ_NETWORK,
    MUTATING_EXTERNAL,
}

/** Provenance of a capability declaration. */
enum class CapabilitySource {
    FIRST_PARTY,
    USER,
}

/** Host decision for invoking a capability under the current policy and configuration. */
enum class ExecutionDecision {
    AUTO_ALLOW,
    REQUIRE_CONFIRM,
    DENY,
}

/** Static metadata declared by every tool, skill, input processor, or optional extension. */
data class CapabilityDescriptor(
    val id: String,
    val kind: CapabilityKind,
    val riskLevel: RiskLevel,
    val defaultEnabled: Boolean,
    val source: CapabilitySource,
    val label: String = id,
    val description: String = "",
    val readOnly: Boolean = riskLevel != RiskLevel.MUTATING_EXTERNAL,
) {
    init {
        require(ID_PATTERN.matches(id)) { "能力 ID 无效：$id" }
        require(label.isNotBlank()) { "能力名称不能为空：$id" }
    }

    private companion object {
        val ID_PATTERN = Regex("[a-zA-Z0-9_.:-]{1,128}")
    }
}

/** Common contract implemented by capabilities registered with the host. */
interface Capability {
    val descriptor: CapabilityDescriptor
}

/** Immutable per-request authorization context evaluated by [RiskPolicy]. */
data class ExecutionContext(
    val explicitUrls: Set<String> = emptySet(),
    val autoAllowReadNetwork: Boolean = false,
) {
    val normalizedExplicitUrls: Set<String> by lazy {
        explicitUrls.mapNotNullTo(linkedSetOf()) { raw ->
            runCatching { validatePublicHttpsUrl(raw) }.getOrNull()
        }
    }

    companion object {
        val EMPTY = ExecutionContext()
    }
}

/** Central authorization policy: plugins never call each other; the host decides from risk and state. */
object RiskPolicy {
    fun evaluate(descriptor: CapabilityDescriptor, enabled: Boolean): ExecutionDecision =
        evaluate(descriptor, enabled, ExecutionContext.EMPTY, null)

    fun evaluate(
        descriptor: CapabilityDescriptor,
        enabled: Boolean,
        context: ExecutionContext,
        targetUrl: String? = null,
    ): ExecutionDecision = when {
        !enabled -> ExecutionDecision.DENY
        descriptor.riskLevel == RiskLevel.SAFE_LOCAL -> ExecutionDecision.AUTO_ALLOW
        descriptor.riskLevel == RiskLevel.READ_NETWORK -> {
            if (context.autoAllowReadNetwork) {
                ExecutionDecision.AUTO_ALLOW
            } else if (descriptor.id == "web.fetch" && targetUrl != null) {
                val normalizedTarget = runCatching { validatePublicHttpsUrl(targetUrl) }.getOrNull()
                if (normalizedTarget != null && normalizedTarget in context.normalizedExplicitUrls) {
                    ExecutionDecision.AUTO_ALLOW
                } else {
                    ExecutionDecision.REQUIRE_CONFIRM
                }
            } else {
                ExecutionDecision.REQUIRE_CONFIRM
            }
        }
        else -> ExecutionDecision.REQUIRE_CONFIRM
    }

    fun canAutoExecute(
        descriptor: CapabilityDescriptor,
        enabled: Boolean,
        context: ExecutionContext = ExecutionContext.EMPTY,
        targetUrl: String? = null,
    ): Boolean = evaluate(descriptor, enabled, context, targetUrl) == ExecutionDecision.AUTO_ALLOW

    fun canRunConcurrently(descriptors: List<CapabilityDescriptor>): Boolean =
        descriptors.size > 1 && descriptors.all { it.readOnly && it.riskLevel != RiskLevel.MUTATING_EXTERNAL }
}

/** Soft and hard step budgets controlling multi-step and concurrent tool execution per reply. */
data class CapabilityBudget(
    val softStepBudget: Int = DEFAULT_SOFT_STEPS,
    val maxSteps: Int = DEFAULT_MAX_STEPS,
    val maxCallsPerRound: Int = DEFAULT_MAX_CALLS_PER_ROUND,
    val maxConcurrentReadOnly: Int = DEFAULT_MAX_CONCURRENT_READ_ONLY,
) {
    init {
        require(softStepBudget >= 1) { "软预算必须至少为 1" }
        require(maxSteps >= softStepBudget) { "总步数上限不能小于软预算" }
        require(maxCallsPerRound >= 1) { "单轮调用上限必须至少为 1" }
        require(maxConcurrentReadOnly >= 1) { "并发只读上限必须至少为 1" }
    }

    fun softBudgetReached(completedSteps: Int): Boolean = completedSteps >= softStepBudget

    fun hardLimitReached(completedSteps: Int): Boolean = completedSteps >= maxSteps

    companion object {
        const val DEFAULT_SOFT_STEPS = 6
        const val DEFAULT_MAX_STEPS = 12
        const val DEFAULT_MAX_CALLS_PER_ROUND = 4
        const val DEFAULT_MAX_CONCURRENT_READ_ONLY = 4
    }
}

/** Immutable descriptor catalog preventing duplicate IDs across capability kinds. */
class CapabilityRegistry(entries: List<CapabilityDescriptor>) {
    private val byId = entries.associateBy { it.id }

    init {
        require(entries.size == byId.size) { "能力 ID 重复" }
    }

    fun all(): List<CapabilityDescriptor> = byId.values.toList()

    fun get(id: String): CapabilityDescriptor? = byId[id]

    fun byKind(kind: CapabilityKind): List<CapabilityDescriptor> = byId.values.filter { it.kind == kind }

    fun defaultEnabledIds(): Set<String> = byId.values.filter { it.defaultEnabled }.mapTo(linkedSetOf()) { it.id }
}
