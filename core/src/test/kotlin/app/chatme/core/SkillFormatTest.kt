package app.chatme.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SkillFormatTest {
    private fun file(name: String = "idea-2", description: String = "整理建议", body: String = "提取观点") =
        "---\nname: $name\ndescription: $description\n---\n$body"

    @Test fun downloadableExampleIsAnImportableSkill() {
        val examples = listOf(File("../examples"), File("examples")).first { it.isDirectory }
        val file = examples.resolve("skills/academic-reader/SKILL.md")
        val skill = SkillFormat.decode(file.readBytes())
        assertEquals("academic-reader", skill.name)
        assertEquals(skill.body, SkillFormat.parse(SkillFormat.copySource(skill)).body)
    }

    @Test fun sourceSurvivesImportWhileOnlyInstructionsBecomeBody() {
        val raw = "\uFEFF" + """
            ---
            # Author header
            name: 'paper-2' # id
            description: >-
              论文精读
              分析设计
            metadata:
              name: other
              description: hidden
              author: BaiYe
            allowed-tools: Bash
            ---

            # 阅读文章
            ---
            不虚构引用。
        """.trimIndent().replace("\n", "\r\n")
        val skill = SkillFormat.decode(raw.encodeToByteArray())
        assertEquals("paper-2", skill.name)
        assertEquals("论文精读 分析设计", skill.description)
        assertEquals("# 阅读文章\n---\n不虚构引用。", skill.body)
        assertEquals(raw, skill.source)
    }

    @Test fun readerAcceptsLiteralFoldedInlineAndQuotedScalars() {
        fun summary(value: String) = SkillFormat.parse(file(description = value)).description
        assertEquals("前言\n\n步骤", summary("|-\n  前言\n\n  步骤"))
        assertEquals("一 二 三", summary("一\n  二\n  三"))
        assertEquals("C# 代码", summary("C# 代码 # summary"))
        assertEquals("it's fine #1", summary("'it''s fine #1' # text"))
        assertEquals("C#: \"雪\" #2", summary("\"C#: \\\"\\u96ea\\\" #2\" # comment"))
        val description = "输入路径 C:\\Docs，保留\"双引号\"和 #1\n写出摘要。"
        val skill = SkillFormat.create("note-2", description, "📝 提炼")
        assertEquals(description, skill.description)
        assertEquals(skill, SkillFormat.decode(skill.source.encodeToByteArray()))
    }

    @Test fun copyChangesOnlyTheTopLevelNameIncludingIndentedAndMultilineValues() {
        val prefix = "\uFEFF---\r\nmetadata:\r\n  name: paper\r\nname:"
        val suffix = "\r\ndescription: 论文精读\n---\r\nname: paper\r\n"
        for (field in listOf(
            " paper # original", " 'paper' # quoted", " \"paper\"\t# quoted",
            " |- # literal\r\n  paper", " >\n\n  paper", "\r\n  # note\r\n  paper",
        )) {
            val original = SkillFormat.parse(prefix + field + suffix)
            val copy = SkillFormat.copySource(original)
            assertEquals(prefix + field.replace("paper", "paper-copy") + suffix, copy)
            assertEquals("paper-copy", SkillFormat.parse(copy).name)
        }
    }

    @Test fun copyTruncatesLongNamesWithoutLeavingDoubleHyphensOrReusingTheOriginalName() {
        fun copyName(name: String) = SkillFormat.parse(SkillFormat.copySource(SkillFormat.parse(file(name)))).name
        assertEquals("a".repeat(59) + "-copy", copyName("a".repeat(64)))
        assertEquals("a".repeat(58) + "-copy", copyName("a".repeat(58) + "-paper"))
        assertEquals("a".repeat(57) + "-copy-2", copyName("a".repeat(59) + "-copy"))
    }

    @Test fun malformedOrAmbiguousFilesCannotBecomeSkills() {
        val badFormats = listOf(
            "", "无头信息", file().substringBeforeLast("---"),
            file().replace("name:", "name: duplicate\nname:"),
            file().replace("name:", "metadata:\n  name:"),
            file().replace("description:", "description: a\ndescription:"),
            file(description = "   "), file(description = "\"unterminated"), file(description = "'x' suffix"),
            file(description = "&alias value"), file(description = "!!tag value"),
            file(description = "\"\\uD800\""), file(description = "\"\\u0000\""),
            file(description = "字".repeat(1025)), file(body = " \n\t "), file(body = "test\u202e"),
            file(body = "\uD800"), file(body = "雪".repeat(22_000)),
        )
        for (text in badFormats) assertFailsWith<IllegalArgumentException> { SkillFormat.parse(text) }
        for (name in listOf("-test", "test-", "one--two", "a_b", "A", "../other", "a".repeat(65))) {
            assertFailsWith<IllegalArgumentException> { SkillFormat.parse(file(name)) }
        }
        assertFailsWith<IllegalArgumentException> { SkillFormat.decode(byteArrayOf(0xc1.toByte(), 0x80.toByte())) }
        assertFailsWith<IllegalArgumentException> { SkillFormat.create("ok\nmetadata: fake", "x", "y") }
    }

    @Test fun sizeIsBoundedInUtf8IncludingHeaderAndBom() {
        val template = "\uFEFF" + file(name = "s".repeat(64), description = "字".repeat(1024))
        val full = template + "a".repeat(SkillFormat.MAX_BYTES - template.encodeToByteArray().size)
        val bytes = full.encodeToByteArray()
        assertEquals(full, SkillFormat.decode(bytes).source)
        assertFailsWith<IllegalArgumentException> { SkillFormat.decode(bytes + 1.toByte()) }
        assertFailsWith<IllegalArgumentException> { SkillFormat.parse(full + "1") }
    }
}
