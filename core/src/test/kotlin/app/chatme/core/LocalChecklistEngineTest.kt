package app.chatme.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LocalChecklistEngineTest {
    private fun run(json: String): Json.Obj {
        val prepared = LocalChecklistEngine.prepare(Json.parse(json) as Json.Obj)
        assertTrue(prepared.preview.isNotBlank())
        return Json.parse(prepared.execute()) as Json.Obj
    }

    @Test fun deduplicatesDetectsDonePriorityDueAndRendersMarkdown() {
        val out = run(
            """{"title":"周五上线准备","raw_text":"- 买咖啡（有空）\n1. [x] 核对测试账号\n2. 今天紧急提交发布单\n- 买咖啡（有空）\n3. 明天整理更新日志"}""",
        )
        assertEquals(Json.Str("周五上线准备"), out.map["title"])
        assertEquals(Json.Num(4.0), out.map["total"])
        assertEquals(Json.Num(3.0), out.map["open_count"])
        assertEquals(Json.Num(1.0), out.map["done_count"])
        assertEquals(Json.Num(1.0), out.map["duplicates_removed"])

        val items = (out.map["items"] as Json.Arr).items.map { it as Json.Obj }
        // High priority open item first
        assertEquals(Json.Str("今天紧急提交发布单"), items[0].map["text"])
        assertEquals(Json.Str("high"), items[0].map["priority"])
        assertEquals(Json.Str("今天"), items[0].map["due"])
        // Normal priority open item with due date second
        assertEquals(Json.Str("明天整理更新日志"), items[1].map["text"])
        assertEquals(Json.Str("明天"), items[1].map["due"])
        // Low priority open item third
        assertEquals(Json.Str("low"), items[2].map["priority"])
        // Completed item last
        assertEquals(Json.Bool(true), items[3].map["done"])

        val markdown = (out.map["markdown"] as Json.Str).value
        assertTrue(markdown.contains("### 周五上线准备"))
        assertTrue(markdown.contains("- [ ] 今天紧急提交发布单（高优先）"))
        assertTrue(markdown.contains("- [x] 核对测试账号"))
    }

    @Test fun acceptsItemsArrayAndOriginalOrder() {
        val out = run("""{"items":["第二件事","紧急第一件事"],"sort_by":"original"}""")
        val items = (out.map["items"] as Json.Arr).items.map { it as Json.Obj }
        assertEquals(Json.Str("第二件事"), items[0].map["text"])
        assertEquals(Json.Str("紧急第一件事"), items[1].map["text"])
    }

    @Test fun rejectsEmptyUnknownOrMalformedInputs() {
        val invalid = listOf(
            """{}""",
            """{"items":[]}""",
            """{"raw_text":"   \n  "}""",
            """{"items":["a"],"sort_by":"random"}""",
            """{"items":["a"],"unknown":1}""",
            """{"items":[123]}""",
        )
        for (json in invalid) {
            assertFailsWith<IllegalArgumentException>("Expected failure for: $json") {
                LocalChecklistEngine.prepare(Json.parse(json) as Json.Obj)
            }
        }
    }
}
