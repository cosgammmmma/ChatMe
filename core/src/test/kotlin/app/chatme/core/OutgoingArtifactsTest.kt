package app.chatme.core

import org.junit.Assert.*
import org.junit.Test

class OutgoingArtifactsTest {
    @Test fun draftPreservesBodyAndRejectsBadInput() {
        val draft = DraftArtifactPayload("回信", "  你好\n\"明天见\"\\\t ")
        assertEquals(draft, DraftArtifactPayload.parse(draft.toJson()))
        assertEquals("### 回信\n\n${draft.body}", draft.toMarkdown())
        assertThrows(IllegalArgumentException::class.java) { DraftArtifactPayload.parse("""{"title":"t","body":"  "}""") }
        assertThrows(IllegalArgumentException::class.java) { draft.copy(body = "x".repeat(DraftArtifactPayload.MAX_BODY_CHARS + 1)) }
        assertThrows(IllegalArgumentException::class.java) { DraftArtifactUpsertRequest(draft, "../d") }
    }

    @Test fun calendarRoundTripAndExclusiveEndDate() {
        val day = CalendarEventArtifactPayload("元旦", 1735689600000L, 1735776000000L, true, "家", "晚餐\n准备")
        assertEquals(day, CalendarEventArtifactPayload.parse(day.toJson()))
        assertEquals("### 元旦\n\n2025-01-01 全天\n\n地点：家\n\n晚餐\n准备", day.toMarkdown())
        val meeting = day.copy(allDay = false, location = null, description = null)
        assertEquals(meeting, CalendarEventArtifactPayload.parse(meeting.toJson()))
        assertThrows(IllegalArgumentException::class.java) { day.copy(title = " ") }
        assertThrows(IllegalArgumentException::class.java) { day.copy(startEpochMillis = 1) }
        assertThrows(IllegalArgumentException::class.java) { day.copy(endEpochMillis = Long.MAX_VALUE) }
        assertThrows(IllegalArgumentException::class.java) { day.copy(endEpochMillis = day.startEpochMillis) }
        assertThrows(IllegalArgumentException::class.java) { CalendarEventArtifactPayload.parse(day.toJson().replace("1735689600000", "1735689600000.5")) }
        assertThrows(IllegalArgumentException::class.java) { CalendarEventArtifactPayload.parse(day.toJson().replace("true", "1")) }
    }
}
