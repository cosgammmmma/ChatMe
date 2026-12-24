package app.chatme.markdown

import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxThemes

internal data class HighlightSpan(
    val start: Int,
    val end: Int,
    val rgb: Int?,
    val bold: Boolean,
)

internal const val MAX_HIGHLIGHT_CHARS = 20_000
internal const val MAX_HIGHLIGHT_LINES = 400

internal fun resolveSyntaxLanguage(tag: String): SyntaxLanguage = when (tag.trim().lowercase()) {
    "kt", "kotlin", "kts" -> SyntaxLanguage.KOTLIN
    "java" -> SyntaxLanguage.JAVA
    "py", "python", "python3" -> SyntaxLanguage.PYTHON
    "js", "javascript", "jsx", "mjs", "cjs" -> SyntaxLanguage.JAVASCRIPT
    "ts", "typescript", "tsx" -> SyntaxLanguage.TYPESCRIPT
    "c", "h" -> SyntaxLanguage.C
    "cpp", "c++", "cxx", "cc", "hpp" -> SyntaxLanguage.CPP
    "cs", "csharp", "c#" -> SyntaxLanguage.CSHARP
    "rs", "rust" -> SyntaxLanguage.RUST
    "go", "golang" -> SyntaxLanguage.GO
    "sh", "bash", "zsh", "shell" -> SyntaxLanguage.SHELL
    "swift" -> SyntaxLanguage.SWIFT
    "dart" -> SyntaxLanguage.DART
    "rb", "ruby" -> SyntaxLanguage.RUBY
    "php" -> SyntaxLanguage.PHP
    "pl", "perl" -> SyntaxLanguage.PERL
    "coffee", "coffeescript" -> SyntaxLanguage.COFFEESCRIPT
    else -> SyntaxLanguage.DEFAULT
}

internal fun highlightCodeSpans(code: String, language: String, darkTheme: Boolean): List<HighlightSpan> {
    if (code.isEmpty() || code.length > MAX_HIGHLIGHT_CHARS) return emptyList()
    // shortcut: skip syntax highlighting above 20k chars or 400 lines to keep long code smooth, upgrade to viewport-only tokenizer if huge files need color
    if (code.count { it == '\n' } > MAX_HIGHLIGHT_LINES) return emptyList()
    val highlights = Highlights.Builder()
        .code(code)
        .language(resolveSyntaxLanguage(language))
        .theme(SyntaxThemes.atom(darkTheme))
        .build()
        .getHighlights()
    val len = code.length
    return highlights.mapNotNull { item ->
        val start = item.location.start
        val end = item.location.end
        if (start < 0 || end > len || start >= end) return@mapNotNull null
        when (item) {
            is ColorHighlight -> HighlightSpan(start, end, item.rgb, bold = false)
            is BoldHighlight -> HighlightSpan(start, end, rgb = null, bold = true)
            else -> null
        }
    }
}
