package app.chatme.core

import org.junit.Assert.*
import org.junit.Test

class CapabilityTest {
    private val safeTool = CapabilityDescriptor(
        id = "local.calc",
        kind = CapabilityKind.TOOL,
        riskLevel = RiskLevel.SAFE_LOCAL,
        defaultEnabled = true,
        source = CapabilitySource.FIRST_PARTY,
        label = "Calculator",
    )
    private val netTool = CapabilityDescriptor(
        id = "net.fetch",
        kind = CapabilityKind.TOOL,
        riskLevel = RiskLevel.READ_NETWORK,
        defaultEnabled = false,
        source = CapabilitySource.FIRST_PARTY,
        label = "Web Fetch",
        readOnly = true,
    )
    private val mutatingTool = CapabilityDescriptor(
        id = "ext.write",
        kind = CapabilityKind.TOOL,
        riskLevel = RiskLevel.MUTATING_EXTERNAL,
        defaultEnabled = false,
        source = CapabilitySource.USER,
        label = "External Write",
    )

    @Test fun riskPolicyEvaluatesDecisionFromRiskAndEnabledState() {
        assertEquals(ExecutionDecision.AUTO_ALLOW, RiskPolicy.evaluate(safeTool, enabled = true))
        assertTrue(RiskPolicy.canAutoExecute(safeTool, enabled = true))
        assertEquals(ExecutionDecision.DENY, RiskPolicy.evaluate(safeTool, enabled = false))

        assertEquals(ExecutionDecision.REQUIRE_CONFIRM, RiskPolicy.evaluate(netTool, enabled = true))
        assertFalse(RiskPolicy.canAutoExecute(netTool, enabled = true))
        assertEquals(ExecutionDecision.DENY, RiskPolicy.evaluate(netTool, enabled = false))

        assertEquals(ExecutionDecision.REQUIRE_CONFIRM, RiskPolicy.evaluate(mutatingTool, enabled = true))
        assertFalse(mutatingTool.readOnly)
    }

    @Test fun concurrencyAllowedOnlyForMultipleReadOnlyCapabilities() {
        assertFalse(RiskPolicy.canRunConcurrently(listOf(safeTool)))
        assertTrue(RiskPolicy.canRunConcurrently(listOf(safeTool, netTool)))
        assertFalse(RiskPolicy.canRunConcurrently(listOf(safeTool, mutatingTool)))
    }

    @Test fun budgetAndRegistryEnforceBoundsAndUniqueIds() {
        val budget = CapabilityBudget(softStepBudget = 2, maxSteps = 4, maxCallsPerRound = 3, maxConcurrentReadOnly = 2)
        assertFalse(budget.softBudgetReached(1))
        assertTrue(budget.softBudgetReached(2))
        assertFalse(budget.hardLimitReached(3))
        assertTrue(budget.hardLimitReached(4))
        assertTrue(runCatching { CapabilityBudget(softStepBudget = 5, maxSteps = 4) }.isFailure)

        val registry = CapabilityRegistry(listOf(safeTool, netTool, mutatingTool))
        assertEquals(setOf("local.calc"), registry.defaultEnabledIds())
        assertEquals(3, registry.byKind(CapabilityKind.TOOL).size)
        assertEquals(netTool, registry.get("net.fetch"))
        assertTrue(runCatching { CapabilityRegistry(listOf(safeTool, safeTool.copy(kind = CapabilityKind.SKILL))) }.isFailure)
    }

    @Test fun slice4BaselineReadNetworkAndMutatingRequireConfirmByDefault() {
        val webFetch = netTool.copy(id = "web.fetch", defaultEnabled = true, readOnly = true)
        val webSearch = netTool.copy(id = "web.search", defaultEnabled = true, readOnly = true)
        assertEquals(ExecutionDecision.REQUIRE_CONFIRM, RiskPolicy.evaluate(webFetch, enabled = true))
        assertEquals(ExecutionDecision.REQUIRE_CONFIRM, RiskPolicy.evaluate(webSearch, enabled = true))
        assertEquals(ExecutionDecision.REQUIRE_CONFIRM, RiskPolicy.evaluate(mutatingTool, enabled = true))
        assertEquals(ExecutionDecision.AUTO_ALLOW, RiskPolicy.evaluate(safeTool, enabled = true))
        assertEquals(ExecutionDecision.DENY, RiskPolicy.evaluate(webFetch, enabled = false))
    }

    private fun testUrl(host: String, path: String) = "https://$host$path"

    @Test fun executionContextAllowsExactExplicitUrlAndNeverMutating() {
        val webFetch = netTool.copy(id = "web.fetch", defaultEnabled = true, readOnly = true)
        val webSearch = netTool.copy(id = "web.search", defaultEnabled = true, readOnly = true)
        val exact = testUrl("example.com", "/guide?v=1")
        val ctx = ExecutionContext(explicitUrls = setOf("$exact#top"))

        assertEquals(
            ExecutionDecision.AUTO_ALLOW,
            RiskPolicy.evaluate(webFetch, enabled = true, context = ctx, targetUrl = exact),
        )
        assertEquals(
            ExecutionDecision.REQUIRE_CONFIRM,
            RiskPolicy.evaluate(webFetch, enabled = true, context = ctx, targetUrl = testUrl("example.com", "/other?v=1")),
        )
        assertEquals(
            ExecutionDecision.REQUIRE_CONFIRM,
            RiskPolicy.evaluate(webFetch, enabled = true, context = ctx, targetUrl = testUrl("example.com", "/guide?v=2")),
        )
        assertEquals(
            ExecutionDecision.REQUIRE_CONFIRM,
            RiskPolicy.evaluate(webFetch, enabled = true, context = ctx, targetUrl = testUrl("evil.example.com", "/guide?v=1")),
        )
        assertEquals(
            ExecutionDecision.REQUIRE_CONFIRM,
            RiskPolicy.evaluate(webSearch, enabled = true, context = ctx, targetUrl = exact),
        )

        val autoCtx = ExecutionContext(autoAllowReadNetwork = true)
        assertEquals(ExecutionDecision.AUTO_ALLOW, RiskPolicy.evaluate(webFetch, enabled = true, context = autoCtx))
        assertEquals(ExecutionDecision.AUTO_ALLOW, RiskPolicy.evaluate(webSearch, enabled = true, context = autoCtx))
        assertEquals(ExecutionDecision.REQUIRE_CONFIRM, RiskPolicy.evaluate(mutatingTool, enabled = true, context = autoCtx))
        assertEquals(ExecutionDecision.DENY, RiskPolicy.evaluate(webFetch, enabled = false, context = autoCtx))
    }
}
