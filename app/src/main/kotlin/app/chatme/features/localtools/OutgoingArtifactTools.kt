package app.chatme.features.localtools

import app.chatme.capability.LocalTool
import app.chatme.capability.PreparedTool
import app.chatme.capability.ToolDefinition
import app.chatme.core.ArtifactStore
import app.chatme.core.CalendarEventArtifactPayload
import app.chatme.core.CalendarEventArtifactUpsertRequest
import app.chatme.core.DraftArtifactPayload
import app.chatme.core.DraftArtifactUpsertRequest
import app.chatme.core.Json
import app.chatme.core.RiskLevel

internal val draftTool = LocalTool(ToolDefinition(
    "local.draft", "prepare_draft", "草稿卡片",
    "在当前会话创建或更新草稿，只有用户点击后才能分享。不同草稿请用不同 artifact_id。",
    """{"type":"object","properties":{"artifact_id":{"type":"string"},"title":{"type":"string","maxLength":120},"body":{"type":"string","maxLength":${DraftArtifactPayload.MAX_BODY_CHARS}}},"required":["title","body"],"additionalProperties":false}""",
    riskLevel = RiskLevel.SAFE_LOCAL,
)) { error("草稿工具未绑定会话") }

internal val calendarEventTool = LocalTool(ToolDefinition(
    "local.calendar_event", "prepare_calendar_event", "日历事件卡片",
    "在会话创建或更新事件，用户点击后自行加入日历。时间用 Unix 毫秒；全天事件用 UTC 零点，结束日不含。不同事件请用不同 artifact_id。",
    """{"type":"object","properties":{"artifact_id":{"type":"string"},"title":{"type":"string","maxLength":120},"startEpochMillis":{"type":"integer"},"endEpochMillis":{"type":"integer"},"allDay":{"type":"boolean"},"location":{"type":"string","maxLength":500},"description":{"type":"string","maxLength":8000}},"required":["title","startEpochMillis","endEpochMillis"],"additionalProperties":false}""",
    riskLevel = RiskLevel.SAFE_LOCAL,
)) { error("日历工具未绑定会话") }

private fun Json.Obj.artifactId(): String? = map["artifact_id"]?.let {
    require(it is Json.Str) { "artifact_id 必须是字符串" }
    it.value
}

private fun save(id: String, write: suspend () -> Int) = PreparedTool(id) {
    """{"artifact_id":"$id","version":${write()}}"""
}

internal fun upsertDraftTool(store: ArtifactStore) = LocalTool(
    draftTool.definition.copy(id = "local.draft.upsert", name = "upsert_draft", readOnly = false),
) { args ->
    require(args.map.keys.all { it in setOf("artifact_id", "title", "body") }) { "草稿包含未知参数" }
    val payload = DraftArtifactPayload.parse(args)
    val request = args.artifactId()?.let { DraftArtifactUpsertRequest(payload, it) } ?: DraftArtifactUpsertRequest(payload)
    save(request.artifactId) { store.upsertDraft(request) }
}

internal fun upsertCalendarEventTool(store: ArtifactStore) = LocalTool(
    calendarEventTool.definition.copy(id = "local.calendar_event.upsert", name = "upsert_calendar_event", readOnly = false),
) { args ->
    val allowed = setOf("artifact_id", "title", "startEpochMillis", "endEpochMillis", "allDay", "location", "description")
    require(args.map.keys.all { it in allowed }) { "日历事件包含未知参数" }
    val payload = CalendarEventArtifactPayload.parse(args)
    val request = args.artifactId()?.let { CalendarEventArtifactUpsertRequest(payload, it) }
        ?: CalendarEventArtifactUpsertRequest(payload)
    save(request.artifactId) { store.upsertCalendarEvent(request) }
}
