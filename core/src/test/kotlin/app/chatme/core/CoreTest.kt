package app.chatme.core

import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CoreTest {
    @Test
    fun deepseekListKeepsVisionAndPlainListDoesNotGuess() {
        val deepseek = """
            {"object":"list","data":[
              {"id":"deepseek-flash","name":"Flash","input_modalities":["text","image"],"context_window":1000,"max_output_tokens":200},
              {"id":"deepseek-v4-pro","input_modalities":["text"]}
            ]}
        """.trimIndent()
        val models = parseModelList(deepseek)
        assertEquals(Cap.YES, models[0].vision)
        assertEquals(1000, models[0].contextWindow)
        assertEquals(Cap.NO, models[1].vision)
        assertEquals("deepseek-v4-pro", models[1].displayName)

        val plain = """{"object":"list","data":[{"id":"gpt-x","object":"model"}]}"""
        assertEquals(Cap.UNKNOWN, parseModelList(plain).single().vision)
    }

    @Test
    fun modelListRejectsMalformedEntriesAndKeepsEmptyEffortsDistinct() {
        assertEquals(null, parseModelList("""{"data":[{"id":"a"}]}""").single().efforts)
        assertEquals(emptyList(), parseModelList("""{"data":[{"id":"a","reasoning_efforts":[]}]}""").single().efforts)
        assertEquals(emptyList(), parseModelList("""{"data":[]}"""))
        for (input in listOf(
            """{"data":[{}]}""", """{"data":[null]}""", """{"data":[{"id":"a"},{"id":"a"}]}""",
            """{"data":[{"id":"a","reasoning_efforts":[2]}]}""", """{"data":[{"id":"a","context_window":-2}]}""",
        )) assertFailsWith<RuntimeException> { parseModelList(input) }
    }

    @Test
    fun modelListToleratesExplicitJsonNullOptionalFields() {
        val json = """
            {"object":"list","data":[
              {"id":"gpt-4o","name":null,"input_modalities":null,"context_window":null,"max_output_tokens":null,"reasoning_efforts":null}
            ]}
        """.trimIndent()
        val model = parseModelList(json).single()
        assertEquals("gpt-4o", model.id)
        assertEquals("gpt-4o", model.displayName)
        assertEquals(Cap.UNKNOWN, model.vision)
        assertEquals(null, model.contextWindow)
        assertEquals(null, model.maxOutput)
        assertEquals(null, model.efforts)
    }

    @Test
    fun deeplyNestedJsonIsRejectedBeforeStackOverflow() {
        assertFailsWith<IllegalArgumentException> { Json.parse("[".repeat(70) + "0" + "]".repeat(70)) }
        assertFailsWith<IllegalArgumentException> { Json.parse("\"raw\nnewline\"") }
    }

    @Test
    fun zipFlattensPathAndDocxContainsChinese() {
        val zip = zipOf(listOf(ZipItem("../a.txt", "hi".toByteArray()), ZipItem("a.txt", "b".toByteArray())))
        val names = ZipInputStream(zip.inputStream()).use { input ->
            generateSequence { input.nextEntry }.map { it.name }.toList()
        }
        assertEquals(listOf("a.txt", "a-2.txt"), names)
        assertEquals("word/document.xml", safeZipPath("word/document.xml", "x"))

        val docx = docxOf(listOf(DocBlock("中文 & <ok>", heading = true)))
        val xml = ZipInputStream(docx.inputStream()).use { input ->
            generateSequence { input.nextEntry }
                .first { it.name == "word/document.xml" }
                .let { input.readBytes().toString(Charsets.UTF_8) }
        }
        assertTrue(xml.contains("中文 &amp; &lt;ok&gt;"))
        assertFailsWith<IllegalArgumentException> { zipOf(emptyList()) }
    }
}
