package app.chatme.runtime

import android.content.Intent
import android.net.Uri
import android.os.Build
import app.chatme.core.ShareMode
import java.util.UUID

/** Raw share payload captured from an incoming Android ACTION_SEND / ACTION_SEND_MULTIPLE intent. */
internal data class IncomingShare(
    val id: String = UUID.randomUUID().toString(),
    val mode: ShareMode,
    val declaredMime: String?,
    val subject: String?,
    val text: String?,
    val uris: List<String>,
)

internal fun extractShareIntent(intent: Intent?): IncomingShare? {
    if (intent == null) return null
    if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null
    val mode = when (intent.action) {
        Intent.ACTION_SEND -> ShareMode.SINGLE
        Intent.ACTION_SEND_MULTIPLE -> ShareMode.MULTIPLE
        else -> return null
    }

    val subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString()
    var text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    val uris = linkedSetOf<String>()

    when (mode) {
        ShareMode.SINGLE -> getSingleStreamUri(intent)?.let { uris += it.toString() }
        ShareMode.MULTIPLE -> getMultipleStreamUris(intent).forEach { uri -> uris += uri.toString() }
    }

    intent.clipData?.let { clip ->
        for (i in 0 until clip.itemCount) {
            val item = clip.getItemAt(i)
            item.uri?.let { uris += it.toString() }
            if (text == null && item.text != null) {
                text = item.text.toString()
            }
        }
    }

    return IncomingShare(
        mode = mode,
        declaredMime = intent.type,
        subject = subject,
        text = text,
        uris = uris.toList(),
    )
}

@Suppress("DEPRECATION")
private fun getSingleStreamUri(intent: Intent): Uri? = if (Build.VERSION.SDK_INT >= 33) {
    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
} else {
    intent.getParcelableExtra(Intent.EXTRA_STREAM)
}

@Suppress("DEPRECATION")
private fun getMultipleStreamUris(intent: Intent): List<Uri> = if (Build.VERSION.SDK_INT >= 33) {
    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
} else {
    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
}
