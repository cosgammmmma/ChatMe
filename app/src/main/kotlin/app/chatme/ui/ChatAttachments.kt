package app.chatme.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import app.chatme.data.AppDb
import app.chatme.data.cleanupUnusedFiles
import app.chatme.data.deletePickedFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

internal class ChatAttachmentManager(
    private val db: AppDb,
    private val pickedDir: File,
    private val ocr: suspend (Bitmap) -> String,
    private val scope: CoroutineScope,
    private val writes: app.chatme.data.SessionWrites,
    private val state: MutableStateFlow<ChatState>,
    private val inputs: MutableMap<String, SessionInput>,
    private val deletedSessions: Set<String>,
    private val updateSession: (String, (ChatState) -> ChatState) -> Unit,
    private val notice: (String, String) -> Unit,
    private val saveInput: suspend (String, ChatState, SessionInput?) -> Unit,
) {
    private var imports = 0

    fun importFiles(session: String, context: Context, uris: List<Uri>, image: Boolean) {
        if (!db.admission.ready || db.admission.restoring || state.value.recovering) return
        if (imports != 0) {
            notice(session, "请等待当前附件读取完成")
            return
        }
        if (uris.size > MAX_FILES) {
            notice(session, "每次最多选择 4 个附件，未导入任何文件")
            return
        }
        uris.forEach { uri -> importFile(session, context, uri, image) }
    }

    private fun importFile(session: String, context: Context, uri: Uri, image: Boolean) {
        val epoch = db.admission.restored.value
        imports++
        state.update { it.copy(importing = true) }
        scope.launch {
            var copied: PendingFile? = null
            var transferred = false
            try {
                withContext(Dispatchers.IO) { copied = copyPicked(context, uri, image) }
                check(db.admission.ticket() == epoch) { "数据已恢复，请重新选择附件" }
                transferred = true
                storeAttachment(session, checkNotNull(copied))
            } catch (e: TimeoutCancellationException) {
                notice(session, "附件读取超过 30 秒，未添加此文件")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(session, "附件读取失败：${e.message}")
            } finally {
                imports--
                state.update { it.copy(importing = imports != 0) }
                if (!transferred) withContext(Dispatchers.IO + NonCancellable) {
                    copied?.let { deletePickedFile(pickedDir, it.path) }
                }
            }
        }
    }

    fun attach(session: String, file: PendingFile) {
        scope.launch { storeAttachment(session, file) }
    }

    private suspend fun storeAttachment(session: String, file: PendingFile) {
        var kept = false
        try {
            val epoch = db.admission.ticket()
            val inspected = withContext(Dispatchers.IO) {
                require(File(file.path).canonicalFile.parentFile == pickedDir.canonicalFile) { "附件路径无效" }
                (if (file.doc != null) file else inspectPicked(file)).freezeDocument()
            }
            writes.withLock {
                check(db.admission.ticket() == epoch) { "数据已恢复，请重新选择附件" }
                require(!state.value.recovering) { "本地数据尚未恢复" }
                require(session !in deletedSessions) { "原对话已删除或已放弃" }
                val existing = if (state.value.sessionKey == session) state.value.pending else inputs[session]?.files.orEmpty()
                withContext(Dispatchers.IO) {
                    validateFiles(existing + file)
                    val digest = fileDigest(file.path)
                    require(existing.none { fileDigest(it.path) == digest }) { "同一内容的附件已添加，请勿重复选择" }
                }
                require(session !in deletedSessions) { "原对话已删除或已放弃" }
                withContext(NonCancellable) {
                    val currentInput = if (state.value.sessionKey == session) SessionInput(state.value.draft, state.value.pending)
                        else inputs[session] ?: SessionInput("", emptyList())
                    saveInput(session, state.value, currentInput.copy(files = currentInput.files + inspected))
                    db.admission.edited(session)
                    if (state.value.sessionKey == session) {
                        updateSession(session) {
                            it.copy(
                                pending = it.pending + inspected,
                                notice = if (inspected.doc?.ready == false) inspected.doc.blockingReason else it.notice,
                            )
                        }
                    } else {
                        val input = inputs[session] ?: SessionInput("", emptyList())
                        inputs[session] = input.copy(files = input.files + inspected)
                    }
                    kept = true
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notice(session, "附件未添加：${e.message}")
        } finally {
            if (!kept) withContext(Dispatchers.IO + NonCancellable) {
                try {
                    writes.withLock { cleanupUnusedFiles(db, pickedDir, file.allLocalPaths()) }
                } catch (e: Exception) {
                    state.update { it.copy(notice = "附件清理失败，请重启重试：${e.message}") }
                }
            }
        }
    }

    fun configureDocument(path: String, mode: PdfMode, rangeSpec: String) {
        val snapshot = state.value
        if (snapshot.recovering || snapshot.loading || snapshot.sending || imports != 0) return
        val session = snapshot.sessionKey
        val target = snapshot.pending.firstOrNull { it.path == path } ?: return
        val epoch = db.admission.restored.value
        val meta = target.doc ?: return
        imports++
        state.update { it.copy(importing = true, notice = "") }
        scope.launch {
            var createdImages = emptyList<String>()
            var applied = false
            try {
                val parsed = withContext(Dispatchers.IO) { app.chatme.data.readingFiles(listOf(path)) {
                    val before = fileDigest(path)
                    val result = if (meta.kind == "pdf") {
                        inspectPdf(File(target.path), pageSpec = rangeSpec, mode = mode, pickedDir = pickedDir, ocr = ocr)
                    } else {
                        inspectDocx(File(target.path), rangeSpec = rangeSpec)
                    }
                    // Dispatch back to the UI can be cancelled after the renderer returns.
                    createdImages = result.meta.renderedImages
                    check(before == fileDigest(path)) { "文档已变化，请重新确认" }
                    result
                } }
                val updated = withContext(Dispatchers.IO) {
                    target.copy(bytes = File(target.path).length(), text = parsed.text, doc = parsed.meta).freezeDocument()
                }
                withContext(NonCancellable) {
                    writes.withLock {
                        val currentList = if (state.value.sessionKey == session) state.value.pending else inputs[session]?.files.orEmpty()
                        check(epoch == db.admission.ticket()) { "数据已恢复，请重新配置文档" }
                        if (session in deletedSessions || currentList.none { it.path == path }) return@withLock
                        val oldImages = currentList.first { it.path == path }.doc?.renderedImages.orEmpty()
                        val replaced = currentList.map { if (it.path == path) updated else it }
                        val text = if (state.value.sessionKey == session) state.value.draft else inputs.getValue(session).text
                        saveInput(session, snapshot, SessionInput(text, replaced))
                        db.admission.edited(session)
                        if (state.value.sessionKey == session) {
                            updateSession(session) {
                                it.copy(
                                    pending = replaced,
                                    notice = if (!parsed.meta.ready) parsed.meta.blockingReason else "",
                                )
                            }
                        } else {
                            val input = inputs[session] ?: SessionInput("", emptyList())
                            inputs[session] = input.copy(files = replaced)
                        }
                        applied = true
                        cleanupUnusedFiles(db, pickedDir, oldImages, extraRetained = createdImages.toSet())
                    }
                }
            } catch (e: TimeoutCancellationException) {
                notice(session, "文档处理超过 30 秒，请缩小页码范围后重试")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(session, "文档处理失败：${e.message}")
            } finally {
                imports--
                state.update { it.copy(importing = imports != 0) }
                if (!applied && createdImages.isNotEmpty()) withContext(Dispatchers.IO + NonCancellable) {
                    createdImages.forEach { runCatching { deletePickedFile(pickedDir, it) } }
                }
            }
        }
    }

    fun removeAttachment(path: String) {
        val session = state.value.sessionKey
        if (state.value.sending || state.value.loading || state.value.recovering) return
        scope.launch {
            try {
                writes.withLock {
                    if (session in deletedSessions) return@withLock
                    val snapshot = state.value
                    val input = if (snapshot.sessionKey == session) SessionInput(snapshot.draft, snapshot.pending)
                        else inputs[session] ?: return@withLock
                    val target = input.files.firstOrNull { it.path == path } ?: return@withLock
                    val remaining = input.files.filterNot { it.path == path }
                    withContext(NonCancellable) {
                        // Commit first. A failed Room write must leave both the draft and its files intact.
                        saveInput(session, snapshot, input.copy(files = remaining))
                        db.admission.edited(session)
                        updateSession(session) { it.copy(pending = remaining) }
                        inputs[session]?.let { inputs[session] = it.copy(files = remaining) }
                        cleanupUnusedFiles(db, pickedDir, target.allLocalPaths())
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(session, "移除附件失败：${e.message}")
            }
        }
    }
}
