package app.chatme.runtime

import java.text.BreakIterator
import java.util.Locale

internal fun firstSentenceTitle(text: String, maxChars: Int = 48): String {
    val line = text.trim().lineSequence().firstOrNull()?.trim().orEmpty()
    if (line.isEmpty()) return ""
    val sentences = BreakIterator.getSentenceInstance(Locale.CHINESE)
    sentences.setText(line)
    val end = sentences.next()
    val sentence = if (end == BreakIterator.DONE) line else line.substring(0, end).trimEnd()
    return sentence.take(maxChars).trimEnd()
}
