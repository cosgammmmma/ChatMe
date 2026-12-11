package app.chatme.ui

import java.text.BreakIterator
import java.util.Locale

internal fun firstSentenceTitle(text: String): String {
    val line = text.trim().lineSequence().first()
    if (line.isEmpty()) return ""
    val sentences = BreakIterator.getSentenceInstance(Locale.CHINESE)
    sentences.setText(line)
    return line.substring(0, sentences.next()).trimEnd()
}
