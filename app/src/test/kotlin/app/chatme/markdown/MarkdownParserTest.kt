package app.chatme.markdown

import app.chatme.data.escapeLikeQuery
import app.chatme.data.normalizeSearchQuery
import app.chatme.ui.chat.suggestedExportName
import org.junit.Assert.*
import org.junit.Test

class MarkdownParserTest {

    @Test
    fun parsesMarkdownHeadingsListsTablesAndFencedCode() {
        val md = """
            # 标题一

            正文包含 **粗体**、*斜体*、~~删除线~~、`inline()` 与 [链接](https://example.com)。

            > 引用段落

            - 列表项 A
            - 列表项 B

            1. 第一项
            2. 第二项

            | 列1 | 列2 |
            | --- | --- |
            | A | B |

            ```kotlin
            fun add(a: Int, b: Int): Int {
                return a + b
            }
            ```
        """.trimIndent()

        val blocks = parseMarkdown(md)
        assertTrue(blocks[0] is MdBlock.Heading)
        assertEquals(1, (blocks[0] as MdBlock.Heading).level)
        assertTrue(blocks.any { it is MdBlock.BlockQuote })
        assertTrue(blocks.any { it is MdBlock.BulletList && it.items.size == 2 })
        assertTrue(blocks.any { it is MdBlock.OrderedList && it.start == 1 && it.items.size == 2 })
        val table = blocks.filterIsInstance<MdBlock.Table>().single()
        assertEquals(2, table.headers.size)
        assertEquals(1, table.rows.size)
        val code = blocks.filterIsInstance<MdBlock.CodeBlock>().single()
        assertEquals("kotlin", code.language)
        assertEquals("fun add(a: Int, b: Int): Int {\n    return a + b\n}", code.code)
    }

    @Test
    fun backslashMathPreservesCodeAndEscapes() {
        val blocks = parseMarkdown("""当 \(\overline{CS}\) 为低，`\(code\)` 和 \\(literal\\)

\[
\boxed{A_0=0,\ A_1\text{任意}}
\]

```
\[code\]
```""")
        val paragraph = blocks.filterIsInstance<MdBlock.Paragraph>().single()
        assertEquals(listOf("""\overline{CS}"""), paragraph.inlines.filterIsInstance<MdInline.Math>().map { it.latex })
        assertEquals("""\(code\)""", paragraph.inlines.filterIsInstance<MdInline.Code>().single().value)
        assertEquals("""\boxed{A_0=0,\ A_1\text{任意}}""", blocks.filterIsInstance<MdBlock.MathBlock>().single().latex)
    }

    @Test
    fun extractsInlineAndBlockMathOutsideCodeWithoutManglingSubscripts() {
        val md = """
            价格是 $5 和 $10，转义 \${'$'}x\${'$'} 不是公式，行内公式是 ${'$'}a_1 + b_1 = c_2${'$'}，代码里的 `${'$'}not_math${'$'}` 也不解析。

            $$
            \int_0^1 x_i^2 \, dx = \frac{1}{3}
            $$

            ```bash
            echo "$$"
            echo "${'$'}a_1${'$'}"
            ```
        """.trimIndent()

        val blocks = parseMarkdown(md)
        val para = blocks.filterIsInstance<MdBlock.Paragraph>().first()
        val inlineMath = para.inlines.filterIsInstance<MdInline.Math>()
        assertEquals(listOf("a_1 + b_1 = c_2"), inlineMath.map { it.latex })
        val inlineCode = para.inlines.filterIsInstance<MdInline.Code>().single()
        assertEquals("\$not_math\$", inlineCode.value)
        val plainText = para.inlines.filterIsInstance<MdInline.Text>().joinToString("") { it.value }
        assertTrue(plainText.contains("$5"))
        assertTrue(plainText.contains("$10"))
        assertTrue(plainText.contains("\$x\$"))

        val mathBlock = blocks.filterIsInstance<MdBlock.MathBlock>().single()
        assertEquals("\\int_0^1 x_i^2 \\, dx = \\frac{1}{3}", mathBlock.latex)

        val codeBlock = blocks.filterIsInstance<MdBlock.CodeBlock>().single()
        assertEquals("bash", codeBlock.language)
        assertTrue(codeBlock.code.contains("echo \"$$\""))
        assertTrue(codeBlock.code.contains("echo \"\$a_1\$\""))
    }

    @Test
    fun rawHtmlAndScriptsAreKeptAsLiteralTextNeverExecuted() {
        val md = """
            <script>alert("xss")</script>

            行内 <img src=x onerror=alert(1)> 与 <b>标签</b> 仅按文本展示。
        """.trimIndent()

        val blocks = parseMarkdown(md)
        val allText = blocks.filterIsInstance<MdBlock.Paragraph>()
            .flatMap { it.inlines }
            .filterIsInstance<MdInline.Text>()
            .joinToString("\n") { it.value }
        assertTrue(allText.contains("<script>alert(\"xss\")</script>"))
        assertTrue(allText.contains("<img src=x onerror=alert(1)>"))
        assertTrue(allText.contains("<b>"))
    }

    @Test
    fun malformedAndAbnormalInputsDegradeSafelyWithoutThrowing() {
        // Unclosed code fence, unclosed block math, sentinel word, deeply nested quotes
        val deepQuotes = "> ".repeat(60) + "深层引用"
        val nasty = """
            CHTMEMTH B0E I0E
            未闭合块公式：
            $$
            \frac{1}{2

            ```kotlin
            val x = 1
            // unclosed fence
        """.trimIndent() + "\n\n" + deepQuotes

        val blocks = parseMarkdown(nasty)
        assertTrue(blocks.isNotEmpty())
        // No leaked internal math sentinel markers beyond original user literal
        val serialized = blocks.toString()
        assertTrue(serialized.contains("CHTMEMTH"))
        assertTrue(serialized.contains("val x = 1"))

        // Block math inside heading and table cell does not leak sentinels
        val nestedMath = "# 标题 \$\$x^2\$\$\n\n| 列 |\n| --- |\n| \$\$y^2\$\$ |"
        val nestedBlocks = parseMarkdown(nestedMath)
        val heading = nestedBlocks.filterIsInstance<MdBlock.Heading>().single()
        assertTrue(heading.inlines.any { it is MdInline.Math && it.latex == "x^2" })
        val table = nestedBlocks.filterIsInstance<MdBlock.Table>().single()
        assertTrue(table.rows.single().single().any { it is MdInline.Math && it.latex == "y^2" })
    }

    @Test
    fun highlightsSupportedLanguagesAndGuardsLongCodeBlocks() {
        val kotlinCode = "fun main() {\n    val x = 42\n    println(\"hello\")\n}"
        val spans = highlightCodeSpans(kotlinCode, "kt", darkTheme = false)
        assertTrue("expected syntax highlight spans for Kotlin", spans.isNotEmpty())
        assertTrue(spans.all { it.start >= 0 && it.end <= kotlinCode.length && it.start < it.end })

        val longCode = (1..500).joinToString("\n") { "val line$it = $it" }
        assertEquals(emptyList<HighlightSpan>(), highlightCodeSpans(longCode, "kotlin", darkTheme = true))

        val wideCode = "val s = \"" + "a".repeat(MAX_HIGHLIGHT_CHARS + 100) + "\""
        assertEquals(emptyList<HighlightSpan>(), highlightCodeSpans(wideCode, "kotlin", darkTheme = false))
    }

    @Test
    fun searchNormalizationEscapingSnippetAndExportNameHandleAbnormalInput() {
        assertEquals("hello", normalizeSearchQuery("  \u0000hello\u0007  "))
        assertEquals(200, normalizeSearchQuery("a".repeat(500)).length)
        assertEquals("""100\% \_test\\path""", escapeLikeQuery("""100% _test\path"""))

        val snippet = extractSearchSnippet("前面是一段很长的无关背景内容，中间出现了关键字 KotlinCoroutines 用于测试摘要截断，后面还有更多文本。", "kotlincoroutines", radius = 10)
        assertTrue(snippet.contains("KotlinCoroutines"))
        assertTrue(snippet.startsWith("…"))
        assertTrue(snippet.endsWith("…"))

        assertEquals("photo.png", suggestedExportName("photo.jpg", "image/png"))
        assertEquals("photo.jpeg", suggestedExportName("photo.jpeg", "image/jpeg"))
        assertEquals("_a_b.webp", suggestedExportName("../a:b", "image/webp"))
        assertEquals("chatme-image.png", suggestedExportName("   ", "image/png"))
    }

    @Test
    fun parsesAutoLinksAndValidatesSafeExternalUrls() {
        val md = """
            访问 https://example.com/docs(v1)，或者 [官网](https://openai.com/api)。
            恶意链接：[点我](javascript:alert(1)) 和 [文件](file:///etc/passwd)。
            `https://in-code.example.com` 不应变成链接。
        """.trimIndent()
        val blocks = parseMarkdown(md)
        val links = blocks.filterIsInstance<MdBlock.Paragraph>()
            .flatMap { it.inlines }
            .filterIsInstance<MdInline.Link>()
        assertTrue(links.any { it.destination == "https://example.com/docs(v1)" })
        assertTrue(links.any { it.destination == "https://openai.com/api" })
        assertFalse(links.any { it.destination.contains("in-code.example.com") })

        assertEquals("https://example.com/path?a=1", safeExternalLinkUrl("https://example.com/path?a=1"))
        assertEquals("http://localhost:8080/test", safeExternalLinkUrl("http://localhost:8080/test"))
        assertEquals("mailto:hi@example.com", safeExternalLinkUrl("mailto:hi@example.com"))
        assertNull(safeExternalLinkUrl("javascript:alert(1)"))
        assertNull(safeExternalLinkUrl("file:///data/data/app.chatme"))
        assertNull(safeExternalLinkUrl("content://app.chatme.files/a"))
        assertNull(safeExternalLinkUrl("intent://scan/#Intent;end"))
        assertNull(safeExternalLinkUrl("https://user:pass@evil.com"))
        assertNull(safeExternalLinkUrl("https://example.com\nfoo"))
    }
}
