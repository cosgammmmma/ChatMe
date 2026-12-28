package app.chatme.ui.chat

import app.chatme.ui.theme.LocalRhine
import app.chatme.ui.theme.LocalTerminal
import app.chatme.ui.theme.LocalTravels
import app.chatme.ui.theme.terminalGrid
import app.chatme.ui.theme.travelPostmark
import app.chatme.runtime.*

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import app.chatme.data.MessageEntity
import app.chatme.documents.PdfMode
import app.chatme.capability.ToolCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface PendingVisionAction {
    data object Send : PendingVisionAction
    data object Steer : PendingVisionAction
    data class Edit(val messageId: String, val text: String) : PendingVisionAction
    data class Regenerate(val assistantMessageId: String) : PendingVisionAction
}

@Composable
internal fun ChatScreen(
    pendingExport: PendingExport,
    state: ChatState,
    modifier: Modifier = Modifier,
    onSend: () -> Unit,
    onDraft: (String) -> Unit,
    onStop: () -> Unit,
    onChooseSkills: (Any, List<app.chatme.skills.SkillEntry>, Boolean) -> Unit,
    onToolDecision: (ToolCall, Boolean) -> Unit,
    onPickModel: () -> Unit,
    onAttach: (String, Context, List<Uri>, Boolean) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onConfigureDocument: (String, PdfMode, String) -> Unit,
    onConfirmedSend: () -> Unit,
    onEditMessage: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onRegenerate: (String, Boolean) -> Unit = { _, _ -> },
    onSwitchBranch: (String) -> Unit = {},
    onDeleteMessage: (String) -> Unit = {},
    onUpdateSystemPrompt: (String) -> Unit = {},
    onCycleEffort: () -> Unit = {},
    onSteerInput: (String) -> Unit = {},
    onSteer: () -> Unit = {},
    onConfirmedSteer: () -> Unit = {},
    onSteerAttach: (String, Context, List<Uri>, Boolean) -> Unit = { _, _, _, _ -> },
    onRemoveSteerAttachment: (String) -> Unit = {},
    onToggleChecklistItem: (String, String) -> Unit = { _, _ -> },
    onboarding: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val terminal = LocalTerminal.current
    val travels = LocalTravels.current
    val rhine = LocalRhine.current
    val welcome = state.messages.isEmpty() && !state.loading
    var blueprint by rememberSaveable { mutableStateOf(false) }
    var pendingVisionAction by remember { mutableStateOf<PendingVisionAction?>(null) }
    var nonVisionImageAlert by remember { mutableStateOf(false) }
    var previewHistory by remember { mutableStateOf<PendingFile?>(null) }
    var editingMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var editText by remember { mutableStateOf("") }
    var deletingMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var editingPrompt by remember { mutableStateOf(false) }
    var promptDraft by remember { mutableStateOf("") }
    var exportingDialog by remember(state.sessionKey) { mutableStateOf(false) }

    var formatting by remember { mutableStateOf(false) }
    val saveDocument = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val document = pendingExport.take()
        if (result.resultCode != android.app.Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        if (document == null) {
            Toast.makeText(context, "导出已中断，请重新选择格式", Toast.LENGTH_SHORT).show()
        } else {
            scope.launch {
                val message = writeUtf8ToUri(context, uri, document.content) { true }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
    fun save(document: ExportDocument) {
        pendingExport.begin(document)
        saveDocument.launch(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
            type = document.mime
            putExtra(android.content.Intent.EXTRA_TITLE, document.fileName)
        })
    }

    val canMutateHistory = !state.sending && !state.loading && !state.recovering && !state.importing

    state.toolRequest?.let { call ->
        ToolApprovalDialog(call, onStop = onStop, onDecision = onToolDecision)
    }

    val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val compact = imeOpen && LocalConfiguration.current.screenHeightDp < 500
    Column(modifier.fillMaxSize().imePadding()) {
        ChatTopBar(
            state = state,
            welcome = welcome,
            compact = compact,
            imeOpen = imeOpen,
            travels = travels,
            rhine = rhine,
            blueprint = blueprint,
            onToggleBlueprint = { blueprint = !blueprint },
            canMutateHistory = canMutateHistory,
            formatting = formatting,
            pendingExportBusy = pendingExport.busy,
            onEditPrompt = {
                promptDraft = state.systemPrompt
                editingPrompt = true
            },
            onExport = { exportingDialog = true },
        )
        ChatMessageList(
            state = state,
            welcome = welcome,
            blueprint = blueprint,
            travels = travels,
            rhine = rhine,
            terminal = terminal,
            canMutateHistory = canMutateHistory,
            onboarding = onboarding,
            onPreview = { previewHistory = it },
            onRequestEdit = { message ->
                editingMessage = message
                editText = message.text
            },
            onRequestRegenerate = { message ->
                val userPrefix = state.messages.takeWhile { it.id != message.id }
                val ids = includedHistoryIdsForContext(userPrefix, state.contextMessages)
                val needsConfirm = state.model?.vision == "UNKNOWN" &&
                    state.attachments.any { it.messageId in ids && it.mime.startsWith("image/") }
                if (needsConfirm) {
                    pendingVisionAction = PendingVisionAction.Regenerate(message.id)
                } else {
                    onRegenerate(message.id, false)
                }
            },
            onRequestDelete = { deletingMessage = it },
            onSwitchBranch = onSwitchBranch,
            onToggleChecklistItem = onToggleChecklistItem,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(when {
                    terminal -> Modifier.terminalGrid(colors.outline.copy(alpha = .24f))
                    travels && !welcome -> Modifier.travelPostmark(colors)
                    else -> Modifier
                }),
        )
        ChatComposer(
            state = state,
            compact = compact,
            imeOpen = imeOpen,
            travels = travels,
            rhine = rhine,
            canMutateHistory = canMutateHistory,
            onDraft = onDraft,
            onSteerInput = onSteerInput,
            onSteer = {
                val needsConfirmation = state.model?.vision == "UNKNOWN" &&
                    state.steerPending.any { it.attachedImages().isNotEmpty() }
                if (needsConfirmation) pendingVisionAction = PendingVisionAction.Steer else onSteer()
            },
            onSend = {
                val ids = includedHistoryIdsForContext(
                    state.messages,
                    state.contextMessages,
                    reserveForNewUser = true,
                )
                val needsConfirmation = state.model?.vision == "UNKNOWN" &&
                    (state.pending.any { it.attachedImages().isNotEmpty() } || state.attachments.any { it.messageId in ids && it.mime.startsWith("image/") })
                if (needsConfirmation) pendingVisionAction = PendingVisionAction.Send else onSend()
            },
            onStop = onStop,
            onPickModel = onPickModel,
            onCycleEffort = onCycleEffort,
            onChooseSkills = onChooseSkills,
            onAttach = onAttach,
            onRemoveAttachment = onRemoveAttachment,
            onSteerAttach = onSteerAttach,
            onRemoveSteerAttachment = onRemoveSteerAttachment,
            onConfigureDocument = onConfigureDocument,
            onShowNonVisionAlert = { nonVisionImageAlert = true },
        )
    }

    if (nonVisionImageAlert) {
        NonVisionImageDialog(
            modelName = state.model?.displayName,
            onPickModel = onPickModel,
            onDismiss = { nonVisionImageAlert = false },
        )
    }

    pendingVisionAction?.let { action ->
        VisionConfirmDialog(
            onConfirm = {
                pendingVisionAction = null
                when (action) {
                    PendingVisionAction.Send -> onConfirmedSend()
                    PendingVisionAction.Steer -> onConfirmedSteer()
                    is PendingVisionAction.Edit -> onEditMessage(action.messageId, action.text, true)
                    is PendingVisionAction.Regenerate -> onRegenerate(action.assistantMessageId, true)
                }
            },
            onDismiss = { pendingVisionAction = null },
        )
    }
    editingMessage?.let { message ->
        EditMessageDialog(
            editText = editText,
            hasAttachments = state.attachments.any { it.messageId == message.id },
            onEditTextChange = { editText = it },
            onConfirm = {
                val submitted = editText
                editingMessage = null
                val ancestorPrefix = state.messages.takeWhile { it.id != message.id }
                val ids = includedHistoryIdsForContext(ancestorPrefix + message, state.contextMessages)
                val needsConfirm = state.model?.vision == "UNKNOWN" &&
                    state.attachments.any { it.messageId in ids && it.mime.startsWith("image/") }
                if (needsConfirm) {
                    pendingVisionAction = PendingVisionAction.Edit(message.id, submitted)
                } else {
                    onEditMessage(message.id, submitted, false)
                }
            },
            onDismiss = { editingMessage = null },
        )
    }
    deletingMessage?.let { message ->
        DeleteMessageDialog(
            onConfirm = {
                val targetId = message.id
                deletingMessage = null
                onDeleteMessage(targetId)
            },
            onDismiss = { deletingMessage = null },
        )
    }
    previewHistory?.let { AttachmentPreview(it) { previewHistory = null } }
    if (editingPrompt) {
        SystemPromptDialog(
            globalSystemPrompt = state.globalSystemPrompt,
            promptDraft = promptDraft,
            onPromptDraftChange = { promptDraft = it },
            onSave = {
                onUpdateSystemPrompt(promptDraft)
                editingPrompt = false
            },
            onDismiss = { editingPrompt = false },
        )
    }
    if (exportingDialog) {
        ExportConversationDialog(
            onExport = { format ->
                exportingDialog = false
                formatting = true
                scope.launch {
                    try {
                        val document = withContext(Dispatchers.Default) {
                            state.exportSnapshot().format(format)
                        }
                        save(document)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        pendingExport.clear()
                        Toast.makeText(context, "导出失败：${e.message}", Toast.LENGTH_SHORT).show()
                    } finally {
                        formatting = false
                    }
                }
            },
            onDismiss = { exportingDialog = false },
        )
    }
}
