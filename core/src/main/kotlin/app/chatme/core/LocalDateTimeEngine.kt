package app.chatme.core

import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields
import kotlin.math.abs

/** Pure JVM local date/time/weekday/interval/countdown calculator for SAFE_LOCAL date_time tool. */
object LocalDateTimeEngine {
    private val DATE_FORMAT = DateTimeFormatter.ISO_LOCAL_DATE
    private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss")
    private const val MAX_DAY_OFFSET = 100_000L
    private const val MAX_MONTH_YEAR_OFFSET = 10_000L

    data class PreparedDateTime(
        val preview: String,
        val execute: () -> String,
    )

    fun prepare(args: Json.Obj, clock: Clock = Clock.systemDefaultZone()): PreparedDateTime {
        val allowed = setOf("action", "date", "start_date", "end_date", "target_date", "days", "weeks", "months", "years", "timezone")
        require(args.map.keys.all { it in allowed }) { "日期时间工具包含未知参数" }
        val action = (args.map["action"] as? Json.Str)?.value?.trim()?.lowercase()
            ?: throw IllegalArgumentException("缺少 action 参数")
        val zone = parseZone(args.map["timezone"])

        return when (action) {
            "now" -> {
                require(args.map.keys.all { it in setOf("action", "timezone") }) { "now 模式仅接受 timezone 参数" }
                PreparedDateTime("当前日期时间 (${zone.id})") { executeNow(clock, zone) }
            }
            "weekday" -> {
                require(args.map.keys.all { it in setOf("action", "date") }) { "weekday 模式仅接受 date 参数" }
                val date = parseRequiredDate(args.map["date"], "date")
                PreparedDateTime("查询星期 $date") { executeWeekday(date) }
            }
            "add" -> {
                require(args.map.keys.all { it in setOf("action", "date", "days", "weeks", "months", "years", "timezone") }) {
                    "add 模式包含无效参数"
                }
                val baseDate = args.map["date"]?.let { parseRequiredDate(it, "date") }
                    ?: ZonedDateTime.now(clock.withZone(zone)).toLocalDate()
                val days = parseOptionalLong(args.map["days"], "days", MAX_DAY_OFFSET)
                val weeks = parseOptionalLong(args.map["weeks"], "weeks", MAX_DAY_OFFSET / 7)
                val months = parseOptionalLong(args.map["months"], "months", MAX_MONTH_YEAR_OFFSET)
                val years = parseOptionalLong(args.map["years"], "years", MAX_MONTH_YEAR_OFFSET / 12)
                require(days != null || weeks != null || months != null || years != null) {
                    "add 模式至少需要 days、weeks、months 或 years 之一"
                }
                val deltaSummary = buildList {
                    if (years != null && years != 0L) add("${signed(years)}年")
                    if (months != null && months != 0L) add("${signed(months)}月")
                    if (weeks != null && weeks != 0L) add("${signed(weeks)}周")
                    if (days != null && days != 0L) add("${signed(days)}天")
                }.ifEmpty { listOf("+0天") }.joinToString(" ")
                PreparedDateTime("$baseDate $deltaSummary") {
                    executeAdd(baseDate, years ?: 0L, months ?: 0L, weeks ?: 0L, days ?: 0L)
                }
            }
            "diff" -> {
                require(args.map.keys.all { it in setOf("action", "start_date", "end_date") }) {
                    "diff 模式仅接受 start_date 和 end_date"
                }
                val start = parseRequiredDate(args.map["start_date"], "start_date")
                val end = parseRequiredDate(args.map["end_date"], "end_date")
                PreparedDateTime("日期间隔 $start → $end") { executeDiff(start, end) }
            }
            "countdown" -> {
                require(args.map.keys.all { it in setOf("action", "target_date", "timezone") }) {
                    "countdown 模式仅接受 target_date 和 timezone"
                }
                val target = parseRequiredDate(args.map["target_date"], "target_date")
                PreparedDateTime("倒计时 → $target") { executeCountdown(target, clock, zone) }
            }
            else -> throw IllegalArgumentException("不支持的日期时间操作：$action")
        }
    }

    private fun executeNow(clock: Clock, zone: ZoneId): String {
        val now = ZonedDateTime.now(clock.withZone(zone))
        val date = now.toLocalDate()
        return Json.Obj(
            linkedMapOf(
                "action" to Json.Str("now"),
                "date" to Json.Str(date.format(DATE_FORMAT)),
                "time" to Json.Str(now.toLocalTime().format(TIME_FORMAT)),
                "weekday_zh" to Json.Str(weekdayZh(date.dayOfWeek)),
                "weekday_en" to Json.Str(weekdayEn(date.dayOfWeek)),
                "is_weekend" to Json.Bool(isWeekend(date.dayOfWeek)),
                "timezone" to Json.Str(zone.id),
                "utc_offset" to Json.Str(now.offset.id),
                "iso_week" to Json.Num(date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR).toDouble()),
                "day_of_year" to Json.Num(date.dayOfYear.toDouble()),
            ),
        ).encodeCompact()
    }

    private fun executeWeekday(date: LocalDate): String = Json.Obj(
        linkedMapOf(
            "action" to Json.Str("weekday"),
            "date" to Json.Str(date.format(DATE_FORMAT)),
            "weekday_zh" to Json.Str(weekdayZh(date.dayOfWeek)),
            "weekday_en" to Json.Str(weekdayEn(date.dayOfWeek)),
            "is_weekend" to Json.Bool(isWeekend(date.dayOfWeek)),
            "iso_week" to Json.Num(date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR).toDouble()),
            "day_of_year" to Json.Num(date.dayOfYear.toDouble()),
        ),
    ).encodeCompact()

    private fun executeAdd(base: LocalDate, years: Long, months: Long, weeks: Long, days: Long): String {
        val result = base.plusYears(years).plusMonths(months).plusWeeks(weeks).plusDays(days)
        val totalDays = ChronoUnit.DAYS.between(base, result)
        return Json.Obj(
            linkedMapOf(
                "action" to Json.Str("add"),
                "base_date" to Json.Str(base.format(DATE_FORMAT)),
                "result_date" to Json.Str(result.format(DATE_FORMAT)),
                "weekday_zh" to Json.Str(weekdayZh(result.dayOfWeek)),
                "weekday_en" to Json.Str(weekdayEn(result.dayOfWeek)),
                "is_weekend" to Json.Bool(isWeekend(result.dayOfWeek)),
                "delta_days" to Json.Num(totalDays.toDouble()),
            ),
        ).encodeCompact()
    }

    private fun executeDiff(start: LocalDate, end: LocalDate): String {
        val signedDays = ChronoUnit.DAYS.between(start, end)
        val absDays = abs(signedDays)
        val earlier = if (signedDays >= 0) start else end
        val later = if (signedDays >= 0) end else start
        val workdaysBetween = countWorkdaysExclusiveStart(earlier, later)
        val workdaysInclusive = countWorkdaysInclusive(earlier, later)
        val weekendDaysBetween = absDays - workdaysBetween
        return Json.Obj(
            linkedMapOf(
                "action" to Json.Str("diff"),
                "start_date" to Json.Str(start.format(DATE_FORMAT)),
                "start_weekday_zh" to Json.Str(weekdayZh(start.dayOfWeek)),
                "end_date" to Json.Str(end.format(DATE_FORMAT)),
                "end_weekday_zh" to Json.Str(weekdayZh(end.dayOfWeek)),
                "days" to Json.Num(signedDays.toDouble()),
                "abs_days" to Json.Num(absDays.toDouble()),
                "weeks" to Json.Num((absDays / 7).toDouble()),
                "remaining_days" to Json.Num((absDays % 7).toDouble()),
                "workdays_between" to Json.Num(workdaysBetween.toDouble()),
                "workdays_inclusive" to Json.Num(workdaysInclusive.toDouble()),
                "weekend_days_between" to Json.Num(weekendDaysBetween.toDouble()),
            ),
        ).encodeCompact()
    }

    private fun executeCountdown(target: LocalDate, clock: Clock, zone: ZoneId): String {
        val today = ZonedDateTime.now(clock.withZone(zone)).toLocalDate()
        val signedDays = ChronoUnit.DAYS.between(today, target)
        val status = when {
            signedDays > 0 -> "future"
            signedDays == 0L -> "today"
            else -> "past"
        }
        val earlier = if (signedDays >= 0) today else target
        val later = if (signedDays >= 0) target else today
        val workdays = countWorkdaysExclusiveStart(earlier, later)
        return Json.Obj(
            linkedMapOf(
                "action" to Json.Str("countdown"),
                "today" to Json.Str(today.format(DATE_FORMAT)),
                "target_date" to Json.Str(target.format(DATE_FORMAT)),
                "target_weekday_zh" to Json.Str(weekdayZh(target.dayOfWeek)),
                "status" to Json.Str(status),
                "days_remaining" to Json.Num(signedDays.toDouble()),
                "workdays_between" to Json.Num(workdays.toDouble()),
            ),
        ).encodeCompact()
    }

    /** Counts Monday..Friday in (start, end] in O(1) time. Assumes start <= end. */
    internal fun countWorkdaysExclusiveStart(start: LocalDate, end: LocalDate): Long {
        val total = ChronoUnit.DAYS.between(start, end)
        if (total <= 0) return 0L
        val fullWeeks = total / 7L
        val remainder = (total % 7L).toInt()
        var workdays = fullWeeks * 5L
        var dow = start.dayOfWeek.value // 1=Mon .. 7=Sun
        repeat(remainder) {
            dow = if (dow == 7) 1 else dow + 1
            if (dow <= 5) workdays++
        }
        return workdays
    }

    /** Counts Monday..Friday in [start, end] in O(1) time. Assumes start <= end. */
    internal fun countWorkdaysInclusive(start: LocalDate, end: LocalDate): Long {
        val startIsWorkday = if (!isWeekend(start.dayOfWeek)) 1L else 0L
        return startIsWorkday + countWorkdaysExclusiveStart(start, end)
    }

    private fun parseZone(raw: Json?): ZoneId {
        if (raw == null) return ZoneId.systemDefault()
        val value = (raw as? Json.Str)?.value?.trim()
            ?: throw IllegalArgumentException("timezone 必须为字符串")
        if (value.isEmpty()) return ZoneId.systemDefault()
        return runCatching { ZoneId.of(value) }.getOrElse {
            throw IllegalArgumentException("不支持的时区：$value")
        }
    }

    private fun parseRequiredDate(raw: Json?, field: String): LocalDate {
        val text = (raw as? Json.Str)?.value?.trim()
            ?: throw IllegalArgumentException("缺少或无效的 $field（需 YYYY-MM-DD 格式）")
        require(Regex("\\d{4}-\\d{2}-\\d{2}").matches(text)) { "$field 必须为 YYYY-MM-DD 格式" }
        return runCatching { LocalDate.parse(text, DATE_FORMAT) }.getOrElse {
            throw IllegalArgumentException("$field 日期无效：$text")
        }
    }

    private fun parseOptionalLong(raw: Json?, field: String, maxAbs: Long): Long? {
        if (raw == null) return null
        val value = when (raw) {
            is Json.Num -> {
                require(raw.value.isFinite() && raw.value % 1.0 == 0.0) { "$field 必须为整数" }
                raw.value.toLong()
            }
            is Json.Str -> {
                val text = raw.value.trim()
                require(Regex("-?\\d{1,7}").matches(text)) { "$field 必须为有效整数" }
                text.toLongOrNull() ?: throw IllegalArgumentException("$field 超出整数范围")
            }
            else -> throw IllegalArgumentException("$field 必须为整数")
        }
        require(abs(value) <= maxAbs) { "$field 超出允许范围（±$maxAbs）" }
        return value
    }

    private fun signed(value: Long): String = if (value >= 0) "+$value" else value.toString()

    private fun isWeekend(day: DayOfWeek): Boolean = day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY

    private fun weekdayZh(day: DayOfWeek): String = when (day) {
        DayOfWeek.MONDAY -> "星期一"
        DayOfWeek.TUESDAY -> "星期二"
        DayOfWeek.WEDNESDAY -> "星期三"
        DayOfWeek.THURSDAY -> "星期四"
        DayOfWeek.FRIDAY -> "星期五"
        DayOfWeek.SATURDAY -> "星期六"
        DayOfWeek.SUNDAY -> "星期日"
    }

    private fun weekdayEn(day: DayOfWeek): String = when (day) {
        DayOfWeek.MONDAY -> "Monday"
        DayOfWeek.TUESDAY -> "Tuesday"
        DayOfWeek.WEDNESDAY -> "Wednesday"
        DayOfWeek.THURSDAY -> "Thursday"
        DayOfWeek.FRIDAY -> "Friday"
        DayOfWeek.SATURDAY -> "Saturday"
        DayOfWeek.SUNDAY -> "Sunday"
    }
}

internal fun Json.encodeCompact(): String = buildString { appendJson(this@encodeCompact) }

private fun StringBuilder.appendJson(node: Json) {
    when (node) {
        Json.Null -> append("null")
        is Json.Bool -> append(if (node.value) "true" else "false")
        is Json.Num -> {
            val v = node.value
            if (v.isFinite() && v % 1.0 == 0.0 && abs(v) <= 9_007_199_254_740_991.0) {
                append(v.toLong())
            } else {
                append(v)
            }
        }
        is Json.Str -> appendEscaped(node.value)
        is Json.Arr -> {
            append('[')
            node.items.forEachIndexed { idx, item ->
                if (idx > 0) append(',')
                appendJson(item)
            }
            append(']')
        }
        is Json.Obj -> {
            append('{')
            var first = true
            for ((k, v) in node.map) {
                if (!first) append(',')
                first = false
                appendEscaped(k)
                append(':')
                appendJson(v)
            }
            append('}')
        }
    }
}

private fun StringBuilder.appendEscaped(text: String) {
    append('"')
    for (ch in text) {
        when (ch) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch.code < 0x20) {
                append("\\u").append(ch.code.toString(16).padStart(4, '0'))
            } else {
                append(ch)
            }
        }
    }
    append('"')
}
