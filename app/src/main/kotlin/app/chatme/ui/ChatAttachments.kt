package app.chatme.ui

import app.chatme.runtime.*

import app.chatme.core.Cap
import app.chatme.core.MAX_SHARED_FILES
import app.chatme.core.mergeSharedDraft
import app.chatme.core.normalizeSharePayload
import app.chatme.documents.*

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
import kotlinx.coroutines.withContext
import java.io.File

internal class AttachmentController(
    private val db: AppDb,
    private val pickedDir: File,
    private val ocr: suspend (Bitmap) -> String,
    private val afterDocxScan: suspend () -> Unit,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<ChatState>,
    private val inputs: Map<String, SessionInput>,
    private val isSendingSession: (String) -> Boolean,
    private val openBlankDraft: (resume: () -> Unit) -> Boolean,
    private val editDraft: (String) -> Unit,
    private val updateSession: (String, (ChatState) -> ChatState) -> Unit,
    private val notice: (String, String) -> Unit,
    private val saveInput: suspend (String, ChatState, SessionInput) -> Unit,
) {
    private val writes = db.admission.writes
    private val deletedSessions = db.admission.deleted
    private var imports = 0

    fun receiveShare(context: Context, share: IncomingShare) {
        val snapshot = state.value
        if (!db.admission.ready || db.admission.restoring || snapshot.recovering || snapshot.loading) return
        val normalized = try {
            normalizeSharePayload(
                mode = share.mode,
                declaredMime = share.declaredMime,
                subject = share.subject,
                text = share.text,
                rawUris = share.uris,
            )
        } catch (e: IllegalArgumentException) {
            notice(snapshot.sessionKey, "无法导入分享内容：${e.message}")
            return
        }

        val needsNewSession = isSendingSession(snapshot.sessionKey) ||
            snapshot.messages.isNotEmpty() ||
            snapshot.pending.size + normalized.uris.size > MAX_SHARED_FILES
        if (needsNewSession && !openBlankDraft { receiveShare(context, share) }) return

        val target = state.value
        if (normalized.text.isNotEmpty()) {
            editDraft(mergeSharedDraft(target.draft, normalized.text))
        }
        if (normalized.uris.isNotEmpty()) {
            importFiles(target.sessionKey, context, normalized.uris.map(Uri::parse), image = false, fallbackMime = normalized.declaredMime)
        }
        if (normalized.warnings.isNotEmpty()) {
            notice(target.sessionKey, normalized.warnings.joinToString("；"))
        }
    }

    private fun currentVision(): Cap = when (state.value.model?.vision) {
        "YES" -> Cap.YES
        "NO" -> Cap.NO
        else -> Cap.UNKNOWN
    }

    fun importFiles(session: String, context: Context, uris: List<Uri>, image: Boolean, fallbackMime: String? = null) {
        if (!db.admission.ready || db.admission.restoring || state.value.recovering) return
        if (imports != 0) {
            notice(session, "请等待当前附件读取完成")
            return
        }
        if (uris.size > MAX_FILES) {
            notice(session, "每次最多选择 4 个附件，未导入任何文件")
            return
        }
        val vision = currentVision()
        uris.forEach { uri -> importFile(session, context, uri, image, fallbackMime, vision) }
    }

    private fun importFile(
        session: String,
        context: Context,
        uri: Uri,
        image: Boolean,
        fallbackMime: String?,
        modelVision: Cap,
    ) {
        val epoch = db.admission.restored.value
        imports++
        state.update { it.copy(importing = true) }
        scope.launch {
            var copied: PendingFile? = null
            var transferred = false
            try {
                withContext(Dispatchers.IO) {
                    copied = copyPicked(context, uri, image, fallbackMime, modelVision, ocr, pickedDir)
                }
                check(db.admission.ticket() == epoch) { "数据已恢复，请重新选择附件" }
                transferred = true
                storeAttachment(session, checkNotNull(copied), epoch)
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
                    copied?.allLocalPaths()?.forEach { deletePickedFile(pickedDir, it) }
                }
            }
        }
    }

    fun attach(session: String, file: PendingFile) {
        val epoch = db.admission.restored.value
        scope.launch { storeAttachment(session, file, epoch) }
    }

    private suspend fun storeAttachment(session: String, file: PendingFile, epoch: Long) {
        var kept = false
        var localPaths = file.allLocalPaths()
        try {
            check(db.admission.ticket() == epoch) { "数据已恢复，请重新选择附件" }
            app.chatme.data.readingFiles(file.allLocalPaths()) {
                val vision = currentVision()
                val inspected = withContext(Dispatchers.IO) {
                    require(File(file.path).canonicalFile.parentFile == pickedDir.canonicalFile) { "附件路径无效" }
                    (if (file.doc != null) file else inspectPicked(file, pickedDir, vision, ocr)).freezeDocument()
                }
                localPaths = inspected.allLocalPaths()
                while (!kept) {
                    val existing = if (state.value.sessionKey == session) state.value.pending else inputs[session]?.files.orEmpty()
                    withContext(Dispatchers.IO) {
                        app.chatme.data.readingFiles(existing.map { it.path }) {
                            validateFiles(existing + inspected)
                            val digest = fileDigest(inspected.path)
                            require(existing.none { fileDigest(it.path) == digest }) { "同一内容的附件已添加，请勿重复选择" }
                        }
                    }
                    writes.withLock {
                        check(db.admission.ticket() == epoch) { "数据已恢复，请重新选择附件" }
                        require(!state.value.recovering) { "本地数据尚未恢复" }
                        require(session !in deletedSessions) { "原对话已删除或已放弃" }
                        val currentInput = if (state.value.sessionKey == session && !state.value.loading)
                            SessionInput(state.value.draft, state.value.pending)
                        else requireNotNull(inputs[session]) { "请等待对话加载完成" }
                        if (currentInput.files != existing) return@withLock
                        withContext(NonCancellable) {
                            saveInput(session, state.value, currentInput.copy(files = currentInput.files + inspected))
                            db.admission.edited(session)
                            updateSession(session) {
                                it.copy(
                                    pending = it.pending + inspected,
                                    notice = if (inspected.doc?.ready == false) inspected.doc.blockingReason else it.notice,
                                )
                            }
                            kept = true
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notice(session, "附件未添加：${e.message}")
        } finally {
            if (!kept) withContext(Dispatchers.IO + NonCancellable) {
                try {
                    writes.withLock { cleanupUnusedFiles(db, pickedDir, localPaths) }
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
                val updated = withContext(Dispatchers.IO) { app.chatme.data.readingFiles(listOf(path)) {
                    val before = fileDigest(path)
                    val result = if (meta.kind == "pdf") {
                        inspectPdf(File(target.path), pageSpec = rangeSpec, mode = mode, pickedDir = pickedDir, ocr = ocr)
                    } else {
                        inspectDocx(File(target.path), rangeSpec, afterDocxScan)
                    }
                    // Dispatch back to the UI can be cancelled after the renderer returns.
                    createdImages = result.meta.renderedImages
                    val frozen = target.copy(bytes = File(path).length(), text = result.text, doc = result.meta).freezeDocument()
                    check(before.joinToString(",") == frozen.doc!!.digests.first()) { "文档已变化，请重新确认" }
                    frozen
                } }
                withContext(NonCancellable) {
                    writes.withLock {
                        val currentList = if (state.value.sessionKey == session) state.value.pending else inputs[session]?.files.orEmpty()
                        check(epoch == db.admission.ticket()) { "数据已恢复，请重新配置文档" }
                        if (session in deletedSessions || currentList.none { it === target }) return@withLock
                        val oldImages = currentList.first { it.path == path }.doc?.renderedImages.orEmpty()
                        val replaced = currentList.map { if (it.path == path) updated else it }
                        val text = if (state.value.sessionKey == session) state.value.draft else inputs.getValue(session).text
                        saveInput(session, snapshot, SessionInput(text, replaced))
                        db.admission.edited(session)
                        updateSession(session) {
                            it.copy(
                                pending = replaced,
                                notice = updated.doc?.takeUnless { doc -> doc.ready }?.blockingReason.orEmpty(),
                            )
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

    fun importSteerFiles(session: String, context: Context, uris: List<Uri>, image: Boolean, fallbackMime: String? = null) {
        if (!db.admission.ready || db.admission.restoring || state.value.recovering) return
        val run = db.admission.active.value
        if (run == null || run.session != session) {
            notice(session, "当前会话未在生成，无法添加插话附件")
            return
        }
        if (imports != 0) {
            notice(session, "请等待当前附件读取完成")
            return
        }
        if (uris.size > MAX_FILES) {
            notice(session, "每次最多选择 4 个附件，未导入任何文件")
            return
        }
        val vision = currentVision()
        uris.forEach { uri -> importSteerFile(session, run, context, uri, image, fallbackMime, vision) }
    }

    private fun importSteerFile(
        session: String,
        run: app.chatme.data.ReplyRun,
        context: Context,
        uri: Uri,
        image: Boolean,
        fallbackMime: String?,
        modelVision: Cap,
    ) {
        val epoch = db.admission.restored.value
        imports++
        state.update { it.copy(importing = true) }
        scope.launch {
            var copied: PendingFile? = null
            var transferred = false
            try {
                withContext(Dispatchers.IO) {
                    copied = copyPicked(context, uri, image, fallbackMime, modelVision, ocr, pickedDir)
                }
                check(db.admission.ticket() == epoch) { "数据已恢复，请重新选择附件" }
                transferred = true
                storeSteerAttachment(session, run, checkNotNull(copied), epoch)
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
                    copied?.allLocalPaths()?.forEach { deletePickedFile(pickedDir, it) }
                }
            }
        }
    }

    internal fun attachSteer(session: String, file: PendingFile) {
        val run = db.admission.active.value ?: return
        if (run.session != session) return
        val epoch = db.admission.restored.value
        scope.launch { storeSteerAttachment(session, run, file, epoch) }
    }

    private suspend fun storeSteerAttachment(
        session: String,
        run: app.chatme.data.ReplyRun,
        file: PendingFile,
        epoch: Long,
    ) {
        var kept = false
        var localPaths = file.allLocalPaths()
        try {
            check(db.admission.ticket() == epoch) { "数据已恢复，请重新选择附件" }
            check(db.admission.active.value === run && !run.steers.isClosed) { "当前回复已结束，请直接添加到草稿" }
            app.chatme.data.readingFiles(file.allLocalPaths()) {
                val vision = currentVision()
                val inspected = withContext(Dispatchers.IO) {
                    require(File(file.path).canonicalFile.parentFile == pickedDir.canonicalFile) { "附件路径无效" }
                    (if (file.doc != null) file else inspectPicked(file, pickedDir, vision, ocr)).freezeDocument()
                }
                localPaths = inspected.allLocalPaths()
                val existing = if (state.value.sessionKey == session) state.value.steerPending else emptyList()
                withContext(Dispatchers.IO) {
                    app.chatme.data.readingFiles(existing.map { it.path }) {
                        validateFiles(existing + inspected)
                        val digest = fileDigest(inspected.path)
                        require(existing.none { fileDigest(it.path) == digest }) { "同一内容的附件已添加，请勿重复选择" }
                    }
                }
                check(db.admission.ticket() == epoch) { "数据已恢复，请重新选择附件" }
                require(session !in deletedSessions) { "原对话已删除或已放弃" }
                check(db.admission.active.value === run && !run.steers.isClosed) { "当前回复已结束，请直接添加到草稿" }
                run.retainSteerPaths(localPaths)
                updateSession(session) {
                    it.copy(
                        steerPending = it.steerPending + inspected,
                        notice = if (inspected.doc?.ready == false) inspected.doc.blockingReason else it.notice,
                    )
                }
                kept = true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notice(session, "插话附件未添加：${e.message}")
        } finally {
            if (!kept) withContext(Dispatchers.IO + NonCancellable) {
                try {
                    writes.withLock { cleanupUnusedFiles(db, pickedDir, localPaths) }
                } catch (e: Exception) {
                    state.update { it.copy(notice = "附件清理失败，请重启重试：${e.message}") }
                }
            }
        }
    }

    fun removeSteerAttachment(path: String) {
        val snapshot = state.value
        val session = snapshot.sessionKey
        val run = db.admission.active.value
        if (run == null || run.session != session) return
        val target = snapshot.steerPending.firstOrNull { it.path == path } ?: return
        val remaining = snapshot.steerPending.filterNot { it.path == path }
        run.releaseSteerPaths(target.allLocalPaths())
        updateSession(session) { it.copy(steerPending = remaining) }
        scope.launch {
            withContext(Dispatchers.IO + NonCancellable) {
                try {
                    writes.withLock { cleanupUnusedFiles(db, pickedDir, target.allLocalPaths()) }
                } catch (e: Exception) {
                    notice(session, "移除插话附件失败：${e.message}")
                }
            }
        }
    }
}
