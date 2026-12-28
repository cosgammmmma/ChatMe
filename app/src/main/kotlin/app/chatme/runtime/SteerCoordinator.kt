package app.chatme.runtime

import app.chatme.core.extractPublicHttpsUrls
import app.chatme.data.Admission
import app.chatme.data.ReplyRun
import app.chatme.data.STEP_STATUS_COMPLETED
import app.chatme.data.SteerInput
import app.chatme.data.ToolRecord
import app.chatme.net.ChatImage
import app.chatme.net.ToolCallEntry
import app.chatme.net.ToolRound

internal class SteerCoordinator(
    latestUserText: String,
    private val onUnconsumedSteers: (String, List<SteerInput>) -> Unit,
) {
    private val explicitUrls = linkedSetOf<String>().apply {
        addAll(extractPublicHttpsUrls(latestUserText, limit = 16))
    }
    val rounds = mutableListOf<ToolRound>()
    private val roundSteerTraces = mutableListOf<List<Pair<String, String>>>()

    fun explicitUrls() = explicitUrls.toSet()

    fun drain(run: ReplyRun, blocked: Boolean): List<SteerInput> {
        val items = run.steers.drain()
        if (blocked && items.isNotEmpty()) {
            run.loopStatus.value = run.loopStatus.value.copy(queuedSteers = 0, queuedSteerAttachments = 0)
            onUnconsumedSteers(run.session, items)
        }
        return items
    }

    fun absorb(entries: List<ToolCallEntry>, text: String, items: List<SteerInput>) {
        val (texts, images, traces) = prepareSteers(items)
        rounds += ToolRound(entries, text, texts, images)
        roundSteerTraces += traces
    }

    fun markSteered(run: ReplyRun, roundIndex: Int, completedSteps: Int, maxSteps: Int) {
        run.loopStatus.value = run.loopStatus.value.copy(
            phase = app.chatme.data.LoopPhase.STEERED,
            roundIndex = roundIndex,
            completedSteps = completedSteps,
            maxSteps = maxSteps,
            queuedSteers = run.steers.queuedCount,
            queuedSteerAttachments = run.steers.queuedAttachmentCount,
        )
    }

    fun appendTrace(records: MutableList<ToolRecord>, roundIdx: Int) {
        roundSteerTraces.getOrNull(roundIdx).orEmpty().forEachIndexed { steerIdx, (summary, resultText) ->
            records += ToolRecord(
                source = "chatme",
                tool = "steer",
                id = "steer:$roundIdx:$steerIdx",
                summary = summary,
                result = resultText,
                status = STEP_STATUS_COMPLETED,
                kind = app.chatme.data.STEP_KIND_STEER,
            )
        }
    }

    private fun prepareSteers(steers: List<SteerInput>): Triple<List<String>, List<ChatImage>, List<Pair<String, String>>> {
        val texts = mutableListOf<String>()
        val images = mutableListOf<ChatImage>()
        val traces = mutableListOf<Pair<String, String>>()
        steers.forEach { steer ->
            val textParts = mutableListOf<String>()
            if (steer.text.isNotBlank()) {
                textParts += steer.text
                explicitUrls.addAll(extractPublicHttpsUrls(steer.text, limit = 16))
            }
            steer.attachments.forEach { attachment ->
                if (attachment.mime.startsWith("image/")) {
                    images += ChatImage(attachment.localPath, attachment.mime)
                }
                attachment.renderedImages.forEach { pagePath ->
                    images += ChatImage(pagePath, "image/png")
                }
                if (attachment.documentText.isNotBlank()) {
                    explicitUrls.addAll(extractPublicHttpsUrls(attachment.documentText, limit = 16))
                    textParts += "[附件：${attachment.name}]\n${attachment.documentText}"
                }
            }
            val mergedText = textParts.joinToString("\n\n").trim()
            if (mergedText.isNotEmpty()) texts += mergedText
            val names = steer.attachments.joinToString("、") { it.name }
            val singleLine = steer.text.replace(Regex("\\s+"), " ").trim()
            val summary = when {
                singleLine.isNotEmpty() && steer.attachments.isNotEmpty() ->
                    "补充指令 · $singleLine（附 ${steer.attachments.size} 个附件：$names）"
                steer.attachments.isNotEmpty() ->
                    "补充指令 · 附 ${steer.attachments.size} 个附件：$names"
                else -> "补充指令 · $singleLine"
            }.take(512)
            val resultSummary = when {
                steer.text.isNotBlank() && steer.attachments.isNotEmpty() ->
                    "${steer.text}\n[附件：${steer.attachments.size} 个（$names）]"
                steer.attachments.isNotEmpty() ->
                    "[附件：${steer.attachments.size} 个（$names）]"
                else -> steer.text
            }.take(1024)
            traces += summary to resultSummary
        }
        return Triple(texts, images, traces)
    }

    companion object {
        fun steer(admission: Admission, session: String, text: String): app.chatme.data.SteerEnqueueResult =
            steer(admission, session, app.chatme.data.SteerInput(text = text))

        fun steer(admission: Admission, session: String, input: app.chatme.data.SteerInput): app.chatme.data.SteerEnqueueResult {
            val run = admission.active.value ?: return app.chatme.data.SteerEnqueueResult(app.chatme.data.SteerEnqueueStatus.CLOSED)
            if (run.session != session) {
                return app.chatme.data.SteerEnqueueResult(app.chatme.data.SteerEnqueueStatus.SESSION_MISMATCH)
            }
            return run.enqueueSteer(session, input)
        }
    }
}
