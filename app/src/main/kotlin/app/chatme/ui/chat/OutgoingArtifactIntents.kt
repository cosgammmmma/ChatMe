package app.chatme.ui.chat

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import android.provider.CalendarContract.Events
import android.widget.Toast
import app.chatme.core.CalendarEventArtifactPayload

internal fun buildShareTextIntent(title: String, body: String) = Intent(Intent.ACTION_SEND).apply {
    type = "text/plain"
    putExtra(Intent.EXTRA_SUBJECT, title)
    putExtra(Intent.EXTRA_TEXT, body)
}

internal fun buildCalendarInsertIntent(payload: CalendarEventArtifactPayload) =
    Intent(Intent.ACTION_INSERT, Events.CONTENT_URI).apply {
        putExtra(Events.TITLE, payload.title)
        putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, payload.startEpochMillis)
        putExtra(CalendarContract.EXTRA_EVENT_END_TIME, payload.endEpochMillis)
        putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, payload.allDay)
        putExtra(Events.DTSTART, payload.startEpochMillis)
        putExtra(Events.DTEND, payload.endEpochMillis)
        putExtra(Events.ALL_DAY, payload.allDay)
        payload.location?.let { putExtra(Events.EVENT_LOCATION, it) }
        payload.description?.let { putExtra(Events.DESCRIPTION, it) }
    }

internal fun Context.openArtifact(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, "未找到可处理此操作的应用", Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(this, "系统不允许打开目标应用", Toast.LENGTH_SHORT).show()
    }
}
