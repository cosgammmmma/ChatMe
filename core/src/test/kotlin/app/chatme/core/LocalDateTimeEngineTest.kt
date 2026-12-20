package app.chatme.core

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LocalDateTimeEngineTest {
    private val fixedClock: Clock = Clock.fixed(
        Instant.parse("2026-12-20T07:30:45Z"), // 2026-12-20 15:30:45 +08:00 (Sunday)
        ZoneId.of("Asia/Shanghai"),
    )

    private fun run(json: String): Json.Obj {
        val prepared = LocalDateTimeEngine.prepare(Json.parse(json) as Json.Obj, fixedClock)
        assertTrue(prepared.preview.isNotBlank())
        return Json.parse(prepared.execute()) as Json.Obj
    }

    @Test fun nowAndWeekdayReturnExpectedFields() {
        val now = run("""{"action":"now","timezone":"Asia/Shanghai"}""")
        assertEquals(Json.Str("2026-12-20"), now.map["date"])
        assertEquals(Json.Str("15:30:45"), now.map["time"])
        assertEquals(Json.Str("星期日"), now.map["weekday_zh"])
        assertEquals(Json.Str("Sunday"), now.map["weekday_en"])
        assertEquals(Json.Bool(true), now.map["is_weekend"])

        val weekday = run("""{"action":"weekday","date":"2026-12-21"}""")
        assertEquals(Json.Str("星期一"), weekday.map["weekday_zh"])
        assertEquals(Json.Bool(false), weekday.map["is_weekend"])
    }

    @Test fun addSupportsPositiveAndNegativeOffsets() {
        val plus = run("""{"action":"add","date":"2026-01-31","months":1,"days":3}""")
        assertEquals(Json.Str("2026-03-03"), plus.map["result_date"])
        assertEquals(Json.Str("星期二"), plus.map["weekday_zh"])
        assertEquals(Json.Num(31.0), plus.map["delta_days"])

        val minus = run("""{"action":"add","days":-5,"timezone":"Asia/Shanghai"}""")
        assertEquals(Json.Str("2026-12-15"), minus.map["result_date"])
        assertEquals(Json.Num(-5.0), minus.map["delta_days"])
    }

    @Test fun diffAndCountdownCalculateWorkdaysAndWeekendsInO1() {
        // 2026-12-21 (Mon) to 2026-12-28 (Mon): 7 days, 5 workdays between, 6 inclusive, 2 weekend days
        val diff = run("""{"action":"diff","start_date":"2026-12-21","end_date":"2026-12-28"}""")
        assertEquals(Json.Num(7.0), diff.map["days"])
        assertEquals(Json.Num(1.0), diff.map["weeks"])
        assertEquals(Json.Num(0.0), diff.map["remaining_days"])
        assertEquals(Json.Num(5.0), diff.map["workdays_between"])
        assertEquals(Json.Num(6.0), diff.map["workdays_inclusive"])
        assertEquals(Json.Num(2.0), diff.map["weekend_days_between"])

        // Reverse order gives negative signed days but positive abs_days
        val rev = run("""{"action":"diff","start_date":"2026-12-28","end_date":"2026-12-21"}""")
        assertEquals(Json.Num(-7.0), rev.map["days"])
        assertEquals(Json.Num(7.0), rev.map["abs_days"])
        assertEquals(Json.Num(5.0), rev.map["workdays_between"])

        // Countdown from Sunday 2026-12-20 to Friday 2026-12-25 -> 5 days, 5 workdays
        val cd = run("""{"action":"countdown","target_date":"2026-12-25","timezone":"Asia/Shanghai"}""")
        assertEquals(Json.Str("future"), cd.map["status"])
        assertEquals(Json.Num(5.0), cd.map["days_remaining"])
        assertEquals(Json.Num(5.0), cd.map["workdays_between"])

        val today = run("""{"action":"countdown","target_date":"2026-12-20","timezone":"Asia/Shanghai"}""")
        assertEquals(Json.Str("today"), today.map["status"])
        assertEquals(Json.Num(0.0), today.map["days_remaining"])

        // Verify O(1) workday counter matches brute-force over a multi-week span
        val start = LocalDate.of(2026, 2, 1)
        val end = LocalDate.of(2026, 4, 15)
        var brute = 0L
        var cur = start.plusDays(1)
        while (!cur.isAfter(end)) {
            if (cur.dayOfWeek.value <= 5) brute++
            cur = cur.plusDays(1)
        }
        assertEquals(brute, LocalDateTimeEngine.countWorkdaysExclusiveStart(start, end))
    }

    @Test fun rejectsInvalidActionsDatesTimezonesAndUnknownArgs() {
        val badCases = listOf(
            """{"action":"unknown"}""",
            """{"action":"now","timezone":"Mars/Olympus"}""",
            """{"action":"weekday","date":"2026-02-30"}""",
            """{"action":"weekday","date":"2026/12/20"}""",
            """{"action":"add","date":"2026-12-20"}""",
            """{"action":"add","date":"2026-12-20","days":999999}""",
            """{"action":"diff","start_date":"2026-12-20"}""",
            """{"action":"now","extra":"x"}""",
        )
        for (json in badCases) {
            assertFailsWith<IllegalArgumentException>("Expected failure for: $json") {
                LocalDateTimeEngine.prepare(Json.parse(json) as Json.Obj, fixedClock)
            }
        }
    }
}
