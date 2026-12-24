package app.chatme.runtime

import app.chatme.documents.*

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal fun PendingFile.fingerprints() = allLocalPaths().map { fileDigest(it).joinToString(",") }

internal fun PendingFile.freezeDocument(): PendingFile = doc?.let {
    copy(doc = it.copy(digests = fingerprints()))
} ?: this

internal fun PendingFile.documentJson(): String? = doc?.let {
    JSONObject().put("v", 1).put("kind", it.kind).put("total", it.totalUnits)
        .put("range", it.rangeSpec).put("units", JSONArray(it.selectedUnits)).put("mode", it.pdfMode.name)
        .put("textPages", JSONArray(it.textPages)).put("scanned", JSONArray(it.scannedPages))
        .put("notes", JSONArray(it.notes)).put("images", JSONArray(it.renderedImages))
        .put("digests", JSONArray(it.digests)).put("ready", it.ready).put("reason", it.blockingReason)
        .put("text", text).toString()
}

internal suspend fun PendingFile.restoreDocument(raw: String?, dir: File): PendingFile {
    val source = File(path)
    require(source.canonicalFile.parentFile == dir.canonicalFile) { "附件路径无效" }
    if (raw == null) {
        val inspected = inspectPicked(this)
        return inspected.copy(doc = inspected.doc?.copy(ready = false, blockingReason = "旧草稿没有选区记录，请重新确认范围"))
    }
    val json = JSONObject(raw)
    require(json.getInt("v") == 1)
    fun strings(key: String) = json.getJSONArray(key).let { a -> List(a.length()) { a.getString(it) } }
    fun numbers(key: String) = json.getJSONArray(key).let { a -> List(a.length()) { a.getInt(it) } }
    val meta = DocMeta(json.getString("kind"), json.getInt("total"), numbers("textPages"), numbers("scanned"),
        json.getString("range"), numbers("units"), PdfMode.valueOf(json.getString("mode")), strings("notes"),
        strings("images"), json.getBoolean("ready"), json.getString("reason"), strings("digests"))
    val restored = copy(bytes = source.length(), text = json.optString("text").ifEmpty { null }, doc = meta)
    require(meta.renderedImages.all { File(it).canonicalFile.parentFile == dir.canonicalFile })
    if (meta.ready && (meta.selectedUnits != parseRangeSpec(meta.rangeSpec, meta.totalUnits, "项") ||
            meta.pdfMode == PdfMode.IMAGES && meta.selectedUnits.size != meta.renderedImages.size ||
            restored.fingerprints() != meta.digests)) {
        return restored.copy(text = null, doc = meta.copy(ready = false, blockingReason = "文档或选区已变化，请重新确认"))
    }
    return restored
}
