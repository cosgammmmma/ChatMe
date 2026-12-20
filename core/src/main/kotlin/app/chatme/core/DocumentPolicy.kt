package app.chatme.core

/** Automatic processing strategy chosen for a PDF when the user has not overridden mode/range. */
enum class AutoPdfStrategy {
    TEXT,
    OCR,
    IMAGES,
}

data class AutoPdfDecision(
    val strategy: AutoPdfStrategy,
    val pages: List<Int>,
    val remainingPages: List<Int> = emptyList(),
    val note: String = "",
)

data class DocumentUnit(
    val number: Int,
    val text: String,
)

data class ChunkedDocumentText(
    val text: String,
    val coveredUnits: List<Int>,
    val omittedUnits: List<Int>,
    val totalUnits: Int,
    val truncatedWithinUnit: Boolean,
    val originalChars: Int,
    val note: String = "",
) {
    val wasChunked: Boolean get() = omittedUnits.isNotEmpty() || truncatedWithinUnit
}

fun formatUnitRanges(items: List<Int>): String {
    if (items.isEmpty()) return ""
    val sorted = items.distinct().sorted()
    val parts = mutableListOf<String>()
    var start = sorted.first()
    var prev = start
    for (i in 1 until sorted.size) {
        val current = sorted[i]
        if (current == prev + 1) {
            prev = current
        } else {
            parts.add(if (start == prev) "$start" else "$start-$prev")
            start = current
            prev = current
        }
    }
    parts.add(if (start == prev) "$start" else "$start-$prev")
    return parts.joinToString(",")
}

/**
 * Picks a zero-prompt PDF extraction path:
 * - Any PDF with a text layer extracts text directly.
 * - Scanned/no-text-layer PDFs attach rendered page images when the active model is confirmed
 *   vision-capable ([Cap.YES]) and page count fits the image budget; otherwise run offline OCR.
 */
fun decideAutoPdf(
    totalPages: Int,
    textPages: List<Int>,
    scannedPages: List<Int>,
    modelVision: Cap = Cap.UNKNOWN,
    canRenderImages: Boolean = true,
    maxOcrPages: Int = 8,
    maxImagePages: Int = 4,
): AutoPdfDecision {
    require(totalPages > 0) { "PDF 页数必须大于 0" }
    require(maxOcrPages > 0 && maxImagePages > 0) { "页数上限必须大于 0" }
    require(textPages.isNotEmpty() || scannedPages.isNotEmpty()) { "PDF 未检测到可读文字或图像内容" }

    if (textPages.isNotEmpty()) {
        return AutoPdfDecision(
            strategy = AutoPdfStrategy.TEXT,
            pages = (1..totalPages).toList(),
        )
    }

    val orderedScanned = scannedPages.distinct().sorted()
    if (modelVision == Cap.YES && canRenderImages && orderedScanned.size <= maxImagePages) {
        val range = formatUnitRanges(orderedScanned)
        return AutoPdfDecision(
            strategy = AutoPdfStrategy.IMAGES,
            pages = orderedScanned,
            note = "检测到扫描/无文字层 PDF，当前模型支持看图，已自动转为第 $range 页共 ${orderedScanned.size} 张页面图片",
        )
    }

    val chosen = orderedScanned.take(maxOcrPages)
    val remaining = orderedScanned.drop(maxOcrPages)
    val chosenRange = formatUnitRanges(chosen)
    val note = if (remaining.isEmpty()) {
        "检测到扫描/无文字层 PDF，已自动对第 $chosenRange 页执行离线本地 OCR"
    } else {
        val remainRange = formatUnitRanges(remaining)
        "检测到扫描/无文字层 PDF（共 $totalPages 页），已自动对第 $chosenRange 页执行离线本地 OCR；剩余第 $remainRange 页未读取，可在附件预览中切换范围"
    }
    return AutoPdfDecision(
        strategy = AutoPdfStrategy.OCR,
        pages = chosen,
        remainingPages = remaining,
        note = note,
    )
}

/**
 * Fits extracted document units into [maxChars] without silently dropping content.
 * Oversized documents keep leading units (or a safe prefix of the first unit) and append
 * an explicit status notice naming covered and remaining ranges.
 */
fun chunkDocumentUnits(
    units: List<DocumentUnit>,
    totalUnits: Int,
    unitLabel: String,
    separator: String,
    maxChars: Int,
): ChunkedDocumentText {
    require(units.isNotEmpty()) { "文档没有可分块的内容" }
    require(totalUnits >= units.size) { "文档总单元数无效" }
    require(maxChars >= 256) { "文档字符预算过小" }

    val full = units.joinToString(separator) { it.text }
    if (full.length <= maxChars) {
        return ChunkedDocumentText(
            text = full,
            coveredUnits = units.map { it.number },
            omittedUnits = emptyList(),
            totalUnits = totalUnits,
            truncatedWithinUnit = false,
            originalChars = full.length,
        )
    }

    val markerReserve = 280
    val contentBudget = (maxChars - markerReserve).coerceAtLeast(64)
    val kept = mutableListOf<DocumentUnit>()
    val body = StringBuilder()
    for (unit in units) {
        val addition = (if (kept.isEmpty()) 0 else separator.length) + unit.text.length
        if (body.length + addition <= contentBudget) {
            if (kept.isNotEmpty()) body.append(separator)
            body.append(unit.text)
            kept.add(unit)
        } else {
            break
        }
    }

    val truncatedWithinUnit: Boolean
    val coveredUnits: List<Int>
    val omittedUnits: List<Int>
    if (kept.isEmpty()) {
        val first = units.first()
        body.append(safePrefix(first.text, contentBudget))
        coveredUnits = listOf(first.number)
        omittedUnits = units.drop(1).map { it.number }
        truncatedWithinUnit = true
    } else {
        coveredUnits = kept.map { it.number }
        omittedUnits = units.drop(kept.size).map { it.number }
        truncatedWithinUnit = false
    }

    val coveredRange = formatUnitRanges(coveredUnits)
    val omittedRange = formatUnitRanges(omittedUnits)
    val note = when {
        truncatedWithinUnit && omittedUnits.isEmpty() ->
            "文档超长（原文共 ${full.length} 字符，预算 $maxChars 字符），已自动截断并保留第 $coveredRange $unitLabel（共 $totalUnits $unitLabel）前段内容，当前${unitLabel}后段未包含"
        truncatedWithinUnit ->
            "文档超长（原文共 ${full.length} 字符，预算 $maxChars 字符），已自动截断并保留第 $coveredRange $unitLabel 前段内容，其余后段及第 $omittedRange $unitLabel（共 $totalUnits $unitLabel）未包含；可在附件预览中指定范围继续读取"
        else ->
            "文档超长（原文共 ${full.length} 字符，预算 $maxChars 字符），已自动分段加载第 $coveredRange $unitLabel（共 $totalUnits $unitLabel），剩余第 $omittedRange $unitLabel 未包含；可在附件预览中切换范围继续读取"
    }

    val marker = "\n\n[自动分段说明：$note]"
    val finalBody = if (body.length + marker.length <= maxChars) {
        body.toString() + marker
    } else {
        val allowed = (maxChars - marker.length).coerceAtLeast(0)
        safePrefix(body.toString(), allowed) + marker
    }

    return ChunkedDocumentText(
        text = finalBody,
        coveredUnits = coveredUnits,
        omittedUnits = omittedUnits,
        totalUnits = totalUnits,
        truncatedWithinUnit = truncatedWithinUnit,
        originalChars = full.length,
        note = note,
    )
}

private fun safePrefix(text: String, maxLength: Int): String {
    if (maxLength <= 0) return ""
    if (text.length <= maxLength) return text
    val end = if (maxLength > 0 && Character.isHighSurrogate(text[maxLength - 1])) maxLength - 1 else maxLength
    return text.substring(0, end)
}
