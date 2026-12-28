package app.chatme.runtime

import app.chatme.core.CapabilityBudget
import app.chatme.core.ExecutionContext
import app.chatme.core.ExecutionDecision
import app.chatme.core.RiskPolicy
import app.chatme.capability.ToolCall
import app.chatme.net.ToolCallEntry
import app.chatme.capability.ToolRegistry
import app.chatme.capability.ToolResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal data class ToolBatchOutcome(
    val entries: List<ToolCallEntry>,
    val allBudgetBlocked: Boolean,
    val softBudgetReached: Boolean,
)

/**
 * Evaluates risk policy per call, enforces soft/hard step budgets, runs read-only batches
 * concurrently up to [CapabilityBudget.maxConcurrentReadOnly], and converts denials or
 * tool runtime failures into structured error results so the model can finish with text.
 */
internal suspend fun executeToolBatch(
    calls: List<Pair<ToolCall, String?>>,
    tools: ToolRegistry,
    completedSteps: Int,
    budget: CapabilityBudget = tools.budget,
    requestApproval: suspend (ToolCall) -> Boolean,
    beforeExecute: suspend () -> Unit = {},
    onExecuteStart: suspend (List<ToolCall>) -> Unit = {},
    executionContext: () -> ExecutionContext = { ExecutionContext.EMPTY },
): ToolBatchOutcome {
    val results = arrayOfNulls<ToolResult>(calls.size)
    val toExecute = mutableListOf<Pair<Int, ToolCall>>()
    var plannedSteps = 0
    var budgetBlockedCount = 0

    for ((index, pair) in calls.withIndex()) {
        val (call, _) = pair
        check(call.registry === tools)
        tools.checkActive()
        if (budget.hardLimitReached(completedSteps + plannedSteps)) {
            results[index] = ToolResult.failure(
                call,
                ToolResult.STATUS_BUDGET_REACHED,
                "max_steps_reached",
                "已达到本次回复总步数上限（${budget.maxSteps}），请直接用已有结果回答用户。",
            )
            budgetBlockedCount++
            continue
        }
        plannedSteps++
        when (RiskPolicy.evaluate(call.definition.descriptor, enabled = true, context = executionContext(), targetUrl = call.targetUrl)) {
            ExecutionDecision.AUTO_ALLOW -> toExecute += index to call
            ExecutionDecision.REQUIRE_CONFIRM -> {
                val approved = requestApproval(call)
                if (approved) {
                    toExecute += index to call
                } else {
                    results[index] = ToolResult.failure(
                        call,
                        ToolResult.STATUS_DENIED,
                        "user_denied",
                        "用户拒绝了本次工具调用，请勿重复请求该工具，请直接用已有信息回答。",
                    )
                }
            }
            ExecutionDecision.DENY -> {
                results[index] = ToolResult.failure(
                    call,
                    ToolResult.STATUS_DENIED,
                    "policy_denied",
                    "当前策略不允许执行该工具。",
                )
            }
        }
    }

    if (toExecute.isNotEmpty()) {
        beforeExecute()
        onExecuteStart(toExecute.map { it.second })
        if (RiskPolicy.canRunConcurrently(toExecute.map { it.second.definition.descriptor })) {
            val semaphore = Semaphore(budget.maxConcurrentReadOnly)
            coroutineScope {
                toExecute.map { (idx, call) ->
                    async { semaphore.withPermit { idx to call.executeOrError(approved = true) } }
                }.awaitAll()
            }.forEach { (idx, res) -> results[idx] = res }
        } else {
            for ((idx, call) in toExecute) {
                results[idx] = call.executeOrError(approved = true)
            }
        }
    }

    val entries = calls.mapIndexed { idx, (_, sig) -> ToolCallEntry(checkNotNull(results[idx]), sig) }
    val nextCompleted = completedSteps + plannedSteps
    return ToolBatchOutcome(
        entries = entries,
        allBudgetBlocked = calls.isNotEmpty() && budgetBlockedCount == calls.size,
        softBudgetReached = budget.softBudgetReached(nextCompleted),
    )
}
