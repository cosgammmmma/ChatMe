package app.chatme.runtime

import app.chatme.data.Admission
import app.chatme.data.ArtifactEntity
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.data.RouteCaseEntity
import app.chatme.data.RouteModeEntity
import app.chatme.data.AttachmentEntity
import app.chatme.data.ConversationEntity
import app.chatme.data.ConversationSearchHit
import app.chatme.data.escapeLikeQuery
import app.chatme.data.normalizeSearchQuery
import app.chatme.documents.*
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class SessionQuery(
    private val admission: Admission,
    private val scope: CoroutineScope,
    private val pickedDir: File,
    private val branches: BranchController,
    private val conversations: () -> Flow<List<ConversationEntity>>,
    private val search: (String) -> Flow<List<ConversationSearchHit>>,
    private val attachmentsFor: suspend (String) -> List<AttachmentEntity>,
    private val conversationFor: suspend (String) -> ConversationEntity?,
    private val modeFor: suspend (String) -> RouteModeEntity?,
    private val casesFor: suspend (String) -> List<RouteCaseEntity>,
    private val providerFor: suspend (String) -> ProviderEntity?,
    private val modelsFor: suspend (String) -> List<ModelEntity>,
    private val artifactsFor: suspend (String) -> List<ArtifactEntity>,
    private val rememberLastChat: suspend (String) -> Unit,
) {
    fun subscribe(
        sessions: Flow<String>, observeArtifacts: (String) -> Flow<List<ArtifactEntity>>,
        onConversations: (List<ConversationEntity>) -> Unit, onArtifacts: (String, List<ArtifactEntity>) -> Unit,
    ) {
        scope.launch { conversations().collect { onConversations(it) } }
        scope.launch {
            sessions.distinctUntilChanged().collectLatest { id ->
                observeArtifacts(id).collect { onArtifacts(id, it) }
            }
        }
    }

    suspend fun restoreLast(
        catalogState: StateFlow<CatalogSnapshot?>, lastConversation: suspend () -> String?,
        canRestore: () -> Boolean, open: (String) -> Unit, defaults: (CatalogSnapshot) -> Unit,
    ) {
        val last = admission.pendingQuick() ?: lastConversation()
        val catalog = catalogState.filterNotNull().first()
        if (canRestore()) {
            if (last != null) open(last) else defaults(catalog)
        }
    }

    fun searchHistory(query: String): Flow<List<ConversationSearchHit>> {
        val normalized = normalizeSearchQuery(query)
        return if (normalized.isEmpty()) {
            conversations().map { rows ->
                rows.map { ConversationSearchHit(it.id, it.title, it.updatedAt, null) }
            }
        } else {
            search(escapeLikeQuery(normalized))
        }
    }

    class Projection(
        val conversation: ConversationEntity, val savedId: String?, val branch: BranchController.Projection,
        val providerId: String?, val providerName: String, val model: ModelEntity?, val models: List<ModelEntity>,
        val effort: String, val notice: String, val input: SessionInput, val artifacts: List<ArtifactEntity>,
    )

    fun loadConversation(
        id: String, targetMessageId: String?, publish: (Projection) -> Unit, onFailure: (String) -> Unit,
    ): Job = scope.launch {
        try {
            val epoch = admission.ticket()
            while (true) {
                val draftRows = admission.pendingDraft(id)?.files ?: attachmentsFor(id).filter { it.messageId == null }
                var attachmentError = ""
                val files = withContext(Dispatchers.IO) {
                    app.chatme.data.readingFiles(draftRows.map { it.localPath }) {
                        draftRows.filterNot { it.id.startsWith("page:") }.map { attachment ->
                            val file = PendingFile(attachment.name, attachment.mime, attachment.localPath)
                            try {
                                file.restoreDocument(attachment.draftDocument, pickedDir)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                attachmentError = "草稿附件不可读，请移除后重选：${e.message}"
                                if (file.mime == PDF_MIME || file.mime == DOCX_MIME || attachment.draftDocument != null)
                                    file.copy(doc = DocMeta(if (file.mime == PDF_MIME) "pdf" else "docx", 0, ready = false, blockingReason = attachmentError))
                                else file
                            }
                        }
                    }
                }
                if (publishConversation(id, targetMessageId, epoch, draftRows, files, attachmentError, publish)) break
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onFailure("读取对话失败：${e.message}")
        }
    }

    private suspend fun publishConversation(
        id: String, targetMessageId: String?, epoch: Long, draftRows: List<AttachmentEntity>,
        files: List<PendingFile>, attachmentError: String,
        publish: (Projection) -> Unit,
    ) = admission.writes.withLock {
        check(admission.ticket() == epoch) { "数据已恢复，请重新打开" }
        val attachments = attachmentsFor(id)
        val pending = admission.pendingDraft(id)
        if ((pending?.files ?: attachments.filter { it.messageId == null }) != draftRows) return@withLock false
        val saved = conversationFor(id)
        val conversation = saved ?: pending?.takeIf { it.quick }?.row ?: error("对话已不存在")
        val branch = branches.resolveTarget(id, targetMessageId, conversation, attachments)
        val routeMode = conversation.routeModeId?.let { modeFor(it) }
        val modeCases = conversation.routeModeId?.let { casesFor(it) }.orEmpty()
        val routeCase = conversation.routeCaseId?.let { cid -> modeCases.firstOrNull { it.id == cid } }
        val effectiveProviderId = if (conversation.routeModeId != null) routeCase?.providerId else conversation.providerId
        val effectiveModelId = if (conversation.routeModeId != null) routeCase?.modelId else conversation.modelId
        val effectiveEffort = if (conversation.routeModeId != null) (routeCase?.effort ?: conversation.effort) else conversation.effort
        val provider = effectiveProviderId?.let { providerFor(it) }
        val models = effectiveProviderId?.let { modelsFor(it) }.orEmpty()
        val model = models.firstOrNull { it.id == effectiveModelId }
        val issue = if (conversation.routeModeId != null) {
            resolveSelectionIssue(conversation.routeModeId, conversation.routeCaseId, routeMode, routeCase, provider, model, effectiveEffort)
        } else selectionIssue(model, effectiveEffort)
        if (saved != null) rememberLastChat(id)
        val unsavedDraft = admission.pendingDraft(id)
        val restored = SessionInput(unsavedDraft?.row?.draftText ?: conversation.draftText, files)
        val artifacts = artifactsFor(id)
        publish(Projection(
            conversation, saved?.id, branch, effectiveProviderId, provider?.name.orEmpty(), model, models, effectiveEffort,
            attachmentError.ifEmpty { if (unsavedDraft != null) "草稿尚未保存，请重新编辑保存" else issue },
            restored, artifacts,
        ))
        true
    }
}
