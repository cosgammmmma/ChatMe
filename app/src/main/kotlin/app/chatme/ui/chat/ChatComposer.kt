package app.chatme.ui.chat

import app.chatme.ui.skills.SelectedSkillsBar
import app.chatme.ui.theme.LocalTerminal
import app.chatme.ui.theme.TravelsRule
import app.chatme.runtime.*

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chatme.documents.PdfMode

private val imageExtensions = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "avif")

private fun isImageUri(context: Context, uri: Uri): Boolean {
    val mime = context.contentResolver.getType(uri)
    if (mime != null && mime.startsWith("image/", ignoreCase = true)) return true
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment.orEmpty()
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext in imageExtensions
}

@Composable
internal fun ChatComposer(
    state: ChatState,
    compact: Boolean,
    imeOpen: Boolean,
    travels: Boolean,
    rhine: Boolean,
    canMutateHistory: Boolean,
    onDraft: (String) -> Unit,
    onSteerInput: (String) -> Unit = {},
    onSteer: () -> Unit = {},
    onSend: () -> Unit,
    onStop: () -> Unit,
    onPickModel: () -> Unit,
    onCycleEffort: () -> Unit,
    onChooseSkills: (Any, List<app.chatme.skills.SkillEntry>, Boolean) -> Unit,
    onAttach: (String, Context, List<Uri>, Boolean) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSteerAttach: (String, Context, List<Uri>, Boolean) -> Unit = { _, _, _, _ -> },
    onRemoveSteerAttachment: (String) -> Unit = {},
    onConfigureDocument: (String, PdfMode, String) -> Unit,
    onShowNonVisionAlert: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val terminal = LocalTerminal.current
    val steerMode = state.sending && state.activeRunSession == state.sessionKey
    val otherSessionBusy = state.sending && state.activeRunSession != null && state.activeRunSession != state.sessionKey
    var imageSession by rememberSaveable { mutableStateOf<String?>(null) }
    var fileSession by rememberSaveable { mutableStateOf<String?>(null) }
    var imageForSteer by rememberSaveable { mutableStateOf(false) }
    var fileForSteer by rememberSaveable { mutableStateOf(false) }
    var previewPendingPath by remember { mutableStateOf<String?>(null) }

    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris ->
        val source = imageSession ?: return@rememberLauncherForActivityResult
        val asSteer = imageForSteer
        imageSession = null
        imageForSteer = false
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        if (state.model?.vision == "NO") {
            onShowNonVisionAlert()
            return@rememberLauncherForActivityResult
        }
        if (asSteer && state.sending && state.activeRunSession == source) {
            onSteerAttach(source, context.applicationContext, uris, true)
        } else {
            onAttach(source, context.applicationContext, uris, true)
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val source = fileSession ?: return@rememberLauncherForActivityResult
        val asSteer = fileForSteer
        fileSession = null
        fileForSteer = false
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val targetAttach = if (asSteer && state.sending && state.activeRunSession == source) onSteerAttach else onAttach
        if (state.model?.vision == "NO") {
            val (imgUris, otherUris) = uris.partition { isImageUri(context, it) }
            if (imgUris.isNotEmpty()) {
                onShowNonVisionAlert()
                if (otherUris.isNotEmpty()) {
                    targetAttach(source, context.applicationContext, otherUris, false)
                }
                return@rememberLauncherForActivityResult
            }
        }
        targetAttach(source, context.applicationContext, uris, false)
    }

    PendingAttachmentStrip(
        state = state,
        steerMode = steerMode,
        compact = compact,
        canMutateHistory = canMutateHistory,
        onPreview = { previewPendingPath = it },
        onRemoveAttachment = onRemoveAttachment,
        onRemoveSteerAttachment = onRemoveSteerAttachment,
    )
    if (travels) TravelsRule()
    val gutter = if (travels || rhine) 16.dp else 10.dp
    val inline = LocalConfiguration.current.run { screenWidthDp >= 560 && screenHeightDp < 500 }
    if (state.skillSelection != null && !compact) {
        SelectedSkillsBar(state, onChooseSkills)
    }
    val composerPadding = Modifier.padding(start = gutter, end = gutter, bottom = if (travels || rhine) 14.dp else 8.dp)
    val tools = @Composable { bar: Modifier ->
        ComposerTools(
            bar = bar,
            state = state,
            rhine = rhine,
            inline = inline,
            colors = colors,
            steerMode = steerMode,
            onPickImage = {
                if (state.model?.vision == "NO") {
                    onShowNonVisionAlert()
                } else {
                    imageSession = state.sessionKey
                    imageForSteer = steerMode
                    images.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            },
            onPickFile = {
                fileSession = state.sessionKey
                fileForSteer = steerMode
                files.launch(arrayOf("*/*"))
            },
            onCycleEffort = onCycleEffort,
            onPickModel = onPickModel,
        )
    }
    val editor = @Composable { field: Modifier ->
        ComposerInputBar(
            field = field,
            state = state,
            compact = compact,
            inline = inline,
            imeOpen = imeOpen,
            travels = travels,
            rhine = rhine,
            terminal = terminal,
            colors = colors,
            steerMode = steerMode,
            otherSessionBusy = otherSessionBusy,
            onDraft = onDraft,
            onSteerInput = onSteerInput,
            onSteer = onSteer,
            onSend = onSend,
            onStop = onStop,
        )
    }
    val modeHint = when {
        steerMode -> "生成中 · 可追加补充要求或图片/文档（当前步完成后吸收）"
        otherSessionBusy -> "其他会话正在生成回复，当前会话暂不可发送"
        else -> null
    }
    if (inline) {
        Row(composerPadding.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            tools(Modifier.weight(1f))
            editor(Modifier.weight(1f))
        }
    } else {
        Column(composerPadding) {
            if (modeHint != null && !compact) {
                Text(
                    modeHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (steerMode) colors.primary else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 2.dp),
                )
            }
            tools(Modifier.fillMaxWidth())
            editor(Modifier)
        }
    }

    previewPendingPath?.let { path ->
        val file = (state.pending + state.steerPending).firstOrNull { it.path == path }
        if (file == null) {
            previewPendingPath = null
        } else {
            AttachmentPreview(
                file = file,
                editable = file.doc != null && !state.sending,
                busy = state.importing,
                onConfigure = { mode, range ->
                    if (mode == PdfMode.IMAGES && state.model?.vision == "NO") {
                        previewPendingPath = null
                        onShowNonVisionAlert()
                    } else {
                        onConfigureDocument(file.path, mode, range)
                    }
                },
                onClose = { previewPendingPath = null },
            )
        }
    }
}
