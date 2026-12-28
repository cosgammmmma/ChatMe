package app.chatme.core

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

data class DraftArtifactPayload(val title: String, val body: String) {
    init {
        require(title.isNotBlank() && title.length <= 120) { "草稿标题无效" }
        require(body.isNotBlank() && body.length <= MAX_BODY_CHARS) { "草稿正文为空或过长" }
    }

    fun toJson() = buildString {
        append("{\"title\":").appendEscapedJson(title)
        append(",\"body\":").appendEscapedJson(body).append('}')
    }

    fun toMarkdown() = "### $title\n\n$body"

    companion object {
        const val MAX_BODY_CHARS = 16_000
        fun parse(raw: String) = parse(artifactObject(raw))
        fun parse(obj: Json.Obj) = DraftArtifactPayload(obj.text("title"), obj.text("body"))
    }
}

data class DraftArtifactUpsertRequest(val payload: DraftArtifactPayload, val artifactId: String = "draft-main") {
    init { require(ARTIFACT_ID_PATTERN.matches(artifactId)) { "草稿 artifact_id 无效" } }
}

data class CalendarEventArtifactPayload(
    val title: String,
    val startEpochMillis: Long,
    val endEpochMillis: Long,
    val allDay: Boolean = false,
    val location: String? = null,
    val description: String? = null,
) {
    init {
        require(title.isNotBlank() && title.length <= 120) { "日历事件标题无效" }
        require(startEpochMillis in 946684800000L until endEpochMillis && endEpochMillis <= 4133980800000L) {
            "事件须在 2000 至 2100 年内，且结束时间晚于开始时间"
        }
        require((location?.length ?: 0) <= 500 && (description?.length ?: 0) <= 8000) { "事件地点或描述过长" }
    }

    fun toJson() = buildString {
        append("{\"title\":").appendEscapedJson(title)
        append(",\"startEpochMillis\":").append(startEpochMillis)
        append(",\"endEpochMillis\":").append(endEpochMillis)
        append(",\"allDay\":").append(allDay)
        if (location != null) append(",\"location\":").appendEscapedJson(location)
        if (description != null) append(",\"description\":").appendEscapedJson(description)
        append('}')
    }

    fun timeRange(zone: ZoneId = ZoneId.systemDefault()): String {
        val format = DateTimeFormatter.ofPattern(if (allDay) "yyyy-MM-dd" else "yyyy-MM-dd HH:mm:ss")
            .withZone(if (allDay) ZoneOffset.UTC else zone)
        val start = format.format(Instant.ofEpochMilli(startEpochMillis))
        val end = format.format(Instant.ofEpochMilli(if (allDay) endEpochMillis - 1 else endEpochMillis))
        return if (allDay && start == end) "$start 全天" else "$start – $end" + if (allDay) " 全天" else ""
    }

    fun toMarkdown() = buildString {
        append("### $title\n\n${timeRange()}")
        if (!location.isNullOrBlank()) append("\n\n地点：$location")
        if (!description.isNullOrBlank()) append("\n\n$description")
    }

    companion object {
        fun parse(raw: String) = parse(artifactObject(raw))
        fun parse(obj: Json.Obj) = CalendarEventArtifactPayload(
            obj.text("title"), obj.millis("startEpochMillis"), obj.millis("endEpochMillis"),
            when (val value = obj.map["allDay"]) {
                null -> false
                is Json.Bool -> value.value
                else -> throw IllegalArgumentException("allDay 必须是布尔值")
            },
            obj.optionalText("location"), obj.optionalText("description"),
        )
    }
}

data class CalendarEventArtifactUpsertRequest(
    val payload: CalendarEventArtifactPayload,
    val artifactId: String = "calendar-event-main",
) {
    init { require(ARTIFACT_ID_PATTERN.matches(artifactId)) { "日历事件 artifact_id 无效" } }
}

private fun artifactObject(raw: String) = Json.parse(raw, uniqueKeys = true) as? Json.Obj
    ?: throw IllegalArgumentException("产物必须是对象")

private fun Json.Obj.text(key: String) = (map[key] as? Json.Str)?.value
    ?: throw IllegalArgumentException("$key 必须是字符串")

private fun Json.Obj.optionalText(key: String) = if (map[key] == null || map[key] == Json.Null) null else text(key)

private fun Json.Obj.millis(key: String): Long {
    val value = (map[key] as? Json.Num)?.value
    require(value != null && value == value.toLong().toDouble()) { "$key 必须为整数毫秒" }
    return value.toLong()
}
