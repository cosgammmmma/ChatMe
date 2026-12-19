package app.chatme.core

/** Context passed to [SkillMatcher] for lightweight automatic skill mounting. */
data class SkillMatchInput(
    val userText: String,
    val attachmentMimes: List<String> = emptyList(),
    val explicitNames: List<String> = emptyList(),
)

/** Metadata-only candidate evaluated by [SkillMatcher]. */
data class SkillCandidate(
    val name: String,
    val description: String,
    val bodyBytes: Int,
    val source: CapabilitySource,
    val enabled: Boolean,
    val autoMatch: Boolean,
    val attachmentTypes: Set<String> = emptySet(),
    val keywords: Set<String> = emptySet(),
)

/** Result of matching one candidate, carrying a deterministic score and reason tags. */
data class SkillMatchResult(
    val candidate: SkillCandidate,
    val score: Int,
    val explicit: Boolean,
    val reasons: List<String>,
)

/**
 * Lightweight deterministic matcher using skill name, description, keywords, attachment types,
 * and user intent. Never reads or grants tool/file/network permissions.
 */
object SkillMatcher {
    const val DEFAULT_MAX_COUNT = 4
    const val DEFAULT_MAX_BODY_BYTES = 64 * 1024

    private val asciiToken = Regex("[a-z0-9]{2,}")
    private val cjkRun = Regex("[\\u4e00-\\u9fff]{2,}")
    private val stopWords = setOf(
        "the", "and", "for", "with", "that", "this", "from", "into", "your", "have", "will", "about",
        "use", "used", "using", "when", "what", "how", "can", "you", "help", "please",
        "一个", "一下", "这个", "那个", "请帮", "帮我", "可以", "进行", "用于", "以及", "或者", "什么", "怎么",
    )

    fun match(
        candidates: List<SkillCandidate>,
        input: SkillMatchInput,
        maxCount: Int = DEFAULT_MAX_COUNT,
        maxBodyBytes: Int = DEFAULT_MAX_BODY_BYTES,
    ): List<SkillMatchResult> {
        if (candidates.isEmpty() || maxCount <= 0 || maxBodyBytes <= 0) return emptyList()
        val query = input.userText.trim().lowercase()
        val queryTokens = tokenize(query)
        val mimeSet = input.attachmentMimes.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val explicitSet = input.explicitNames.map { it.trim() }.filter { it.isNotEmpty() }.toSet()

        val scored = candidates.mapNotNull { candidate ->
            if (!candidate.enabled) return@mapNotNull null
            val isExplicit = candidate.name in explicitSet
            if (!isExplicit && !candidate.autoMatch) return@mapNotNull null

            val reasons = mutableListOf<String>()
            var score = 0
            if (isExplicit) {
                score += 1000
                reasons += "explicit"
            }

            if (query.isNotEmpty()) {
                val lowerName = candidate.name.lowercase()
                val nameParts = lowerName.split('-').filter { it.length >= 2 }
                if (query.contains(lowerName)) {
                    score += 50
                    reasons += "name"
                } else if (nameParts.any { it in queryTokens }) {
                    score += 20
                    reasons += "name"
                }

                val matchedKeywords = candidate.keywords.count { raw ->
                    val kw = raw.trim().lowercase()
                    kw.isNotEmpty() && query.contains(kw)
                }
                if (matchedKeywords > 0) {
                    score += matchedKeywords * 30
                    reasons += "keyword"
                }

                val descTokens = tokenize(candidate.description.lowercase())
                val overlap = queryTokens.intersect(descTokens).size
                if (overlap >= 2) {
                    score += minOf(overlap * 10, 40)
                    reasons += "description"
                } else if (overlap == 1 && candidate.source == CapabilitySource.FIRST_PARTY && matchedKeywords > 0) {
                    score += 5
                    reasons += "description"
                }
            }

            if (mimeSet.isNotEmpty() && candidate.attachmentTypes.isNotEmpty()) {
                val matchedMime = mimeSet.any { mime ->
                    candidate.attachmentTypes.any { pattern -> matchesAttachmentType(mime, pattern) }
                }
                if (matchedMime) {
                    score += 40
                    reasons += "attachment"
                }
            }

            if (!isExplicit && score < MIN_AUTO_SCORE) return@mapNotNull null
            SkillMatchResult(candidate, score, isExplicit, reasons.distinct())
        }.sortedWith(
            compareByDescending<SkillMatchResult> { it.explicit }
                .thenByDescending { it.score }
                .thenBy { it.candidate.name },
        )

        val selected = mutableListOf<SkillMatchResult>()
        val seenNames = mutableSetOf<String>()
        var usedBytes = 0
        for (result in scored) {
            if (selected.size >= maxCount) break
            if (!seenNames.add(result.candidate.name)) continue
            if (result.candidate.bodyBytes < 0 || usedBytes + result.candidate.bodyBytes > maxBodyBytes) continue
            selected += result
            usedBytes += result.candidate.bodyBytes
        }
        return selected
    }

    private fun matchesAttachmentType(mime: String, rawPattern: String): Boolean {
        val pattern = rawPattern.trim().lowercase()
        if (pattern.isEmpty()) return false
        return when {
            pattern == mime -> true
            pattern.endsWith("/*") -> mime.startsWith(pattern.removeSuffix("*"))
            pattern == "image" -> mime.startsWith("image/")
            pattern == "pdf" -> mime == "application/pdf"
            pattern == "docx" -> mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            pattern == "text" -> mime.startsWith("text/")
            else -> false
        }
    }

    private fun tokenize(text: String): Set<String> {
        if (text.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>()
        asciiToken.findAll(text).forEach { match ->
            val word = match.value
            if (word !in stopWords) out += word
        }
        cjkRun.findAll(text).forEach { match ->
            val run = match.value
            if (run.length == 2) {
                if (run !in stopWords) out += run
            } else {
                for (i in 0..run.length - 2) {
                    val bigram = run.substring(i, i + 2)
                    if (bigram !in stopWords) out += bigram
                }
            }
        }
        return out
    }

    private const val MIN_AUTO_SCORE = 20
}
