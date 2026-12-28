package app.chatme.ui

import app.chatme.ui.chat.formatCollapsedStepLabel
import app.chatme.data.MessageEntity
import app.chatme.data.STEP_KIND_DOCUMENT
import app.chatme.data.STEP_KIND_SKILL
import app.chatme.data.STEP_KIND_TOOL
import app.chatme.data.STEP_STATUS_COMPLETED
import app.chatme.data.STEP_STATUS_FAILED
import app.chatme.data.STEP_STATUS_RUNNING
import app.chatme.data.STEP_STATUS_STOPPED
import app.chatme.data.ToolRecord
import app.chatme.data.history
import app.chatme.data.normalizeInterruptedTrace
import app.chatme.data.summarizeSteps
import app.chatme.data.traceJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StepTraceCardTest {
    @Test
    fun formatsCollapsedLabelsForRunningCompletedFailedStoppedAndSkills() {
        val running = listOf(
            ToolRecord("chatme", "calculator", "c1", "计算器 · 1+1", "2", STEP_STATUS_COMPLETED, STEP_KIND_TOOL),
            ToolRecord("chatme", "fetch_webpage", "w1", "网页抓取 · https://example.com", "", STEP_STATUS_RUNNING, STEP_KIND_TOOL),
        )
        assertTrue(formatCollapsedStepLabel(running).startsWith("正在执行：网页抓取"))

        val skillsOnly = listOf(
            ToolRecord("chatme", "skill:doc-summary", "skill:doc-summary", "自动挂载技能 · doc-summary", "摘要", STEP_STATUS_COMPLETED, STEP_KIND_SKILL),
        )
        assertEquals("已自动挂载 1 项技能", formatCollapsedStepLabel(skillsOnly))

        val mixed = listOf(
            ToolRecord("chatme", "document:pdf", "doc:0:pdf", "文档处理 · report.pdf", "已提取 3 页", STEP_STATUS_COMPLETED, STEP_KIND_DOCUMENT),
            ToolRecord("chatme", "calculator", "c1", "计算器 · 6 * 7", "42", STEP_STATUS_COMPLETED, STEP_KIND_TOOL),
        )
        assertEquals("已完成 2 步（文档 1 · 工具 1）", formatCollapsedStepLabel(mixed))

        val partialFail = listOf(
            ToolRecord("chatme", "calculator", "c1", "计算器 · 6 * 7", "42", STEP_STATUS_COMPLETED, STEP_KIND_TOOL),
            ToolRecord("chatme", "fetch_webpage", "w1", "网页抓取 · https://bad.invalid", "", STEP_STATUS_FAILED, STEP_KIND_TOOL, "DNS 解析失败"),
        )
        assertEquals("已完成 1 步，1 步失败", formatCollapsedStepLabel(partialFail))

        val stopped = listOf(
            ToolRecord("chatme", "calculator", "c1", "计算器 · 6 * 7", "42", STEP_STATUS_COMPLETED, STEP_KIND_TOOL),
            ToolRecord("chatme", "fetch_webpage", "w1", "网页抓取 · https://example.com", "", STEP_STATUS_STOPPED, STEP_KIND_TOOL, "已手动停止"),
        )
        assertEquals("已停止 · 已完成 1 步，1 步未完成", formatCollapsedStepLabel(stopped))
    }

    @Test
    fun normalizesRunningStepsOnInterruptWhileKeepingCompletedSteps() {
        val trace = listOf(
            ToolRecord("chatme", "document:pdf", "doc:0:pdf", "文档处理 · report.pdf", "已提取正文", STEP_STATUS_COMPLETED, STEP_KIND_DOCUMENT),
            ToolRecord("chatme", "fetch_webpage", "w1", "网页抓取 · https://example.com", "", STEP_STATUS_RUNNING, STEP_KIND_TOOL),
        ).traceJson()
        val msg = MessageEntity("a1", "c1", "u1", "assistant", "已提取部分内容", 10L, true, "streaming", toolTrace = trace)

        val normalized = msg.normalizeInterruptedTrace("进程重启或中断，未自动重发")
        val records = msg.copy(status = "interrupted", toolTrace = normalized).history()
        val summary = records.summarizeSteps()

        assertEquals(2, summary.total)
        assertEquals(1, summary.completed)
        assertEquals(1, summary.stopped)
        assertEquals(0, summary.running)
        assertEquals("进程重启或中断，未自动重发", records[1].error)
        assertEquals("已提取正文", records[0].result)
    }

    @Test
    fun keepsLegacyV1TraceFormatCompatible() {
        val legacy = listOf(ToolRecord("chatme", "calculator", "calc1", "计算器 · 6 * 7", "42")).traceJson()
        assertEquals("""[{"version":1,"source":"chatme","tool":"calculator","id":"calc1","summary":"计算器 · 6 * 7","result":"42"}]""", legacy)
    }
}
