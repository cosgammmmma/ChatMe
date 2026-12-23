package app.chatme.ui

import app.chatme.core.Json
import app.chatme.capability.LocalTool
import app.chatme.capability.PreparedTool
import app.chatme.capability.ToolDefinition
import app.chatme.capability.ToolRegistry
import app.chatme.builtInPlugins
import app.chatme.capability.CapabilityHost
import app.chatme.net.WebSearchRunner
import app.chatme.capability.string
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicInteger

internal fun testCapabilities(webSearchRunner: WebSearchRunner? = null) = CapabilityHost(builtInPlugins(webSearchRunner))

internal class TextToolFixture {
    val calculator = builtInPlugins(null).flatMap { it.tools }.single { it.definition.id == "calculator" }
    val input = "Hello \"雪\"\n🌙"
    val output = "转换：\nHELLO \"雪\"\n🌙\nHELLO \"雪\"\n🌙"
    val calls = AtomicInteger()
    val started = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val definition = ToolDefinition(
        "test.upper", "repeat_upper", "重复大写", "Repeat \"text\"\n大写",
        """{"type":"object","properties":{"text":{"type":"string"},"copies":{"type":"integer"}},"required":["text","copies"]}""",
        riskLevel = app.chatme.core.RiskLevel.READ_NETWORK,
        defaultEnabled = false,
    )
    val tool = LocalTool(definition) { args ->
        require(args.map.keys == setOf("text", "copies"))
        val text = args.string("text")
        val n = (args.map["copies"] as Json.Num).value
        require(text.isNotBlank() && n in 1.0..3.0 && n == n.toInt().toDouble())
        PreparedTool("大写 × ${n.toInt()}：$text") {
            calls.incrementAndGet()
            started.complete(Unit)
            when (text) {
                "pause" -> kotlinx.coroutines.awaitCancellation()
                "hold" -> { release.await(); "done" }
                "fail" -> error("测试执行失败")
                "large" -> "x".repeat(8193)
                else -> "转换：\n" + List(n.toInt()) { text.uppercase() }.joinToString("\n")
            }
        }
    }
    val registry = ToolRegistry(listOf(calculator, tool))
}
