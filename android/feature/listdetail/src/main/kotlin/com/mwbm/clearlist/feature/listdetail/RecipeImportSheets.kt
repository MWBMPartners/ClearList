package com.mwbm.clearlist.feature.listdetail

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AiScanNotice
import com.mwbm.clearlist.core.data.AiScanNoticeStore
import com.mwbm.clearlist.core.data.RecipeDocumentFetch
import com.mwbm.clearlist.core.data.RecipeImports
import com.mwbm.clearlist.core.data.inbox.InboxSidecarReader
import com.mwbm.clearlist.core.data.inbox.InboxTextSidecar
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.PageAction
import com.mwbm.clearlist.core.designsystem.component.PageButton
import com.mwbm.clearlist.core.designsystem.component.PageNote
import com.mwbm.clearlist.core.designsystem.component.PageSection
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.bodySize
import com.mwbm.clearlist.core.featureslogic.PhotoRedaction
import com.mwbm.clearlist.core.featureslogic.PhotoRedactionRefused
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.RecipeForm
import com.mwbm.clearlist.core.featureslogic.RecipeTextDraft
import com.mwbm.clearlist.core.network.AskClients
import com.mwbm.clearlist.core.network.AskFailure
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ReadRecipe
import com.mwbm.clearlist.feature.receipts.CameraAccess
import com.mwbm.clearlist.feature.receipts.PhotoRedactor
import com.mwbm.clearlist.feature.receipts.ReceiptCameraScreen
import com.mwbm.clearlist.feature.receipts.ReceiptJpeg
import com.mwbm.clearlist.feature.receipts.openAppSettings
import com.mwbm.clearlist.feature.receipts.rememberCameraOpener
import com.mwbm.clearlist.feature.receipts.rememberCameraXSession
import com.mwbm.clearlist.feature.receipts.rememberHasCamera
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import com.mwbm.clearlist.feature.receipts.R as ReceiptsR

/** How a recipe comes in (iOS `RecipeImportFlow.Way`). */
internal enum class RecipeWay { LINK, TEXT, PHOTO }

/** What was read, for the editor to open with. Nothing of it is saved. */
internal data class RecipeDraft(
    val base: RecipeDocument,
    val form: RecipeForm,
    val note: RecipeNote? = null,
)

/** How the pages were read, said at the top of the editor (API_CONTRACT §21; OWNER REVIEW). */
internal sealed interface RecipeNote {
    /** [suggestedName]: no page showed the name. [unclear]: something couldn't be read. */
    data class Ai(
        val suggestedName: Boolean,
        val unclear: Boolean,
    ) : RecipeNote

    data object LimitReached : RecipeNote

    data object Offline : RecipeNote

    data object Failed : RecipeNote
}

@Composable
internal fun RecipeNote.words(): String =
    when (this) {
        is RecipeNote.Ai ->
            listOfNotNull(
                stringResource(R.string.import_note_ai),
                stringResource(R.string.import_note_ai_name).takeIf { suggestedName },
                stringResource(R.string.import_note_ai_unclear).takeIf { unclear },
            ).joinToString(" ")
        RecipeNote.LimitReached -> stringResource(R.string.import_note_limit)
        RecipeNote.Offline -> stringResource(R.string.import_note_offline)
        RecipeNote.Failed -> stringResource(R.string.import_note_failed)
    }

internal data class ImportState(
    val working: Boolean = false,
    /** The link's own failure, in the words it gives. */
    val failure: String? = null,
    /** No text could be read from the pictures. */
    val unreadable: Boolean = false,
    /** A picture or file chosen couldn't be opened. */
    val unopened: Boolean = false,
    val draft: RecipeDraft? = null,
    val pictures: List<RecipePicture> = emptyList(),
    /** Pictures chosen are still being made into pages. */
    val adding: Boolean = false,
    /** More were chosen than fit. */
    val dropped: Boolean = false,
    /** Whether the AI can read the pages; null until the server has said. */
    val ai: Boolean? = null,
    /** The one-time AI notice is being shown. */
    val noticePending: Boolean = false,
) {
    val ready: Boolean get() = !adding && pictures.isNotEmpty()
}

/**
 * A recipe from a link, pasted text, photos or a file (iOS `RecipeImportFlow`, ViewsRecipeImport.swift). A link uses the
 * app's own import; text is read on this device. Pictures are read by AI when the server offers it (API_CONTRACT §21),
 * painted over first, and otherwise on this device. Each only fills the editor.
 */
@HiltViewModel
public class RecipeImportFlowViewModel
    @Inject
    constructor(
        private val imports: RecipeImports,
        private val reader: InboxSidecarReader,
        @ApplicationContext private val context: Context,
        private val files: RecipeFiles,
        private val redactor: PhotoRedactor,
        private val redaction: PhotoRedaction,
        private val asks: AskClients,
        private val auth: AuthClient,
        private val notice: AiScanNoticeStore,
    ) : ViewModel() {
        private val current = MutableStateFlow(ImportState())
        internal val state: StateFlow<ImportState> = current.asStateFlow()

        private val jobs = mutableListOf<Job>()

        /** One lot of pictures is added at a time, in the order chosen. */
        private val adds = Mutex()

        /** The server's word on reading with AI, asked as the pictures' page opens. */
        private var status: Job? = null

        internal fun reset() {
            jobs.forEach { it.cancel() }
            jobs.clear()
            status = null
            current.value = ImportState()
        }

        /** The editor was closed: the pages stay. */
        internal fun closeDraft() {
            current.update { it.copy(draft = null) }
        }

        /** The pictures' page opened. */
        internal fun opened() {
            if (status != null) return
            status =
                launch {
                    val available =
                        try {
                            asks.current()?.recipeStatus()?.available == true
                        } catch (_: AskFailure) {
                            false
                        }
                    current.update { it.copy(ai = available) }
                }
        }

        internal fun addPhoto(photo: Bitmap) {
            add { page(photo) }
        }

        internal fun addFiles(uris: List<Uri>) {
            if (uris.isEmpty()) return
            add {
                for (uri in uris) {
                    val room = MAX_PICTURES - current.value.pictures.size
                    val found = files.read(uri, room, ::page)
                    if (found == 0) current.update { it.copy(unopened = true) }
                    if (found > room) current.update { it.copy(dropped = true) }
                }
            }
        }

        private fun add(pages: suspend () -> Unit) {
            current.update { it.copy(adding = true, unreadable = false, unopened = false, dropped = false) }
            launch {
                adds.withLock { pages() }
                current.update { it.copy(adding = false) }
            }
        }

        /** [photo] as a page: at most 2000 px and no metadata. The full-size bitmap isn't kept. */
        private suspend fun page(photo: Bitmap) {
            if (current.value.pictures.size >= MAX_PICTURES) {
                current.update { it.copy(dropped = true) }
                return
            }
            val picture = withContext(Dispatchers.Default) { RecipePicture.of(photo) }
            current.update { if (picture == null) it.copy(unopened = true) else it.copy(pictures = it.pictures + picture) }
        }

        internal fun move(
            from: Int,
            to: Int,
        ) {
            current.update { it.copy(pictures = it.pictures.toMutableList().apply { add(to, removeAt(from)) }) }
        }

        internal fun remove(id: UUID) {
            current.update {
                val left = it.pictures.filter { page -> page.id != id }
                it.copy(pictures = left, dropped = false, unreadable = false, unopened = false)
            }
        }

        /** "Read Recipe". The first AI reading on this account waits for the notice. */
        internal fun read() {
            val state = current.value
            if (state.working || state.adding || state.noticePending || state.pictures.isEmpty()) return
            current.update { it.copy(working = true, unreadable = false, unopened = false) }
            opened()
            launch {
                status?.join()
                val scope = if (auth.isAuthenticated) auth.accountScope else null
                when {
                    current.value.ai != true -> finish(readOnDevice(null))
                    AiScanNotice.needed(scope, notice) -> current.update { it.copy(working = false, noticePending = true) }
                    else -> finish(readWithAi())
                }
            }
        }

        /** "Continue": remembered for this account, then the pages are read with AI. */
        internal fun continueNotice() {
            if (!current.value.noticePending) return
            if (auth.isAuthenticated) AiScanNotice.accept(auth.accountScope, notice)
            current.update { it.copy(noticePending = false, working = true) }
            launch { finish(readWithAi()) }
        }

        /** "Use On-Device": nothing is sent and nothing remembered. */
        internal fun useOnDevice() {
            if (!current.value.noticePending) return
            current.update { it.copy(noticePending = false, working = true) }
            launch { finish(readOnDevice(null)) }
        }

        internal fun dismissNotice() {
            current.update { it.copy(noticePending = false) }
        }

        /** What was read, or that nothing was. */
        private fun finish(draft: RecipeDraft?) {
            current.update { it.copy(working = false, draft = draft, unreadable = draft == null) }
        }

        private suspend fun readWithAi(): RecipeDraft? =
            try {
                val client = asks.current() ?: throw AskFailure.SignedOut
                val asked = client.recipeStatus()
                when {
                    !asked.available -> readOnDevice(null)
                    else -> {
                        if (!asked.consent) client.recipeConsent(asked.consentVersion)
                        val pictures = painted()
                        if (pictures.isEmpty()) null else draftOf(client.recipe(pictures))
                    }
                }
            } catch (e: CancellationException) {
                // The account changed under the call, or the sheet closed (then this stops at once).
                currentCoroutineContext().ensureActive()
                readOnDevice(RecipeNote.Failed)
            } catch (e: AskFailure) {
                readOnDevice(
                    when (e) {
                        AskFailure.LimitReached -> RecipeNote.LimitReached
                        AskFailure.Unreachable -> RecipeNote.Offline
                        else -> RecipeNote.Failed
                    },
                )
            } catch (_: Exception) {
                readOnDevice(RecipeNote.Failed)
            }

        /**
         * The pages in base64, each painted over (docs/gdpr/IMAGE_REDACTION.md). A page with no text is left out; any other
         * refusal throws, so none is sent.
         */
        private suspend fun painted(): List<String> {
            val pictures = current.value.pictures
            val limit = minOf(MAX_PICTURE_BYTES, MAX_TOTAL_BYTES / pictures.size)
            return pictures.mapNotNull { picture ->
                try {
                    val jpeg =
                        redaction.scan({
                            withContext(Dispatchers.Default) { picture.bitmap() }?.let { redactor.redactable(it) }
                        }) { it.jpeg }
                    Base64.getEncoder().encodeToString(withContext(Dispatchers.Default) { within(jpeg, limit) })
                } catch (e: PhotoRedactionRefused) {
                    if (e.reason != PhotoRedactionRefused.Reason.NO_TEXT) throw e
                    null
                }
            }
        }

        /** [jpeg], made smaller until it is at most [limit] bytes. */
        private fun within(
            jpeg: ByteArray,
            limit: Int,
        ): ByteArray {
            if (jpeg.size <= limit) return jpeg
            val bitmap = checkNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
            var side = maxOf(bitmap.width, bitmap.height)
            while (true) {
                val smaller = checkNotNull(ReceiptJpeg.encode(bitmap, side, limit))
                if (smaller.size <= limit || side <= 1) return smaller
                side = side * 3 / 4
            }
        }

        private fun draftOf(read: ReadRecipe): RecipeDraft {
            val form =
                RecipeForm(
                    title = read.title,
                    servings = read.servings?.toString().orEmpty(),
                    prepMinutes = read.prepMinutes?.toString().orEmpty(),
                    cookMinutes = read.cookMinutes?.toString().orEmpty(),
                    ingredients = read.ingredients.map { RecipeForm.Line(it) },
                    steps = read.steps.map { RecipeForm.Step(it) },
                )
            val suggested = !read.titlePrinted && read.title.isNotBlank()
            return RecipeDraft(notTyped(), form, RecipeNote.Ai(suggested, read.unclear))
        }

        /** The pages' words in order, read on this device from copies deleted at once. Null when there are none. */
        private suspend fun readOnDevice(note: RecipeNote?): RecipeDraft? {
            val pages = current.value.pictures
            val text =
                runInterruptible(Dispatchers.IO) {
                    pages.mapNotNull { textOf(it.jpeg) }.joinToString("\n")
                }
            return if (text.isBlank()) null else draftOf(text).copy(note = note)
        }

        private fun textOf(jpeg: ByteArray): String? {
            val copy = File(context.cacheDir, "recipe-import-${UUID.randomUUID()}")
            return try {
                copy.writeBytes(jpeg)
                reader.read(copy, "image/jpeg", InboxTextSidecar.TIMEOUT_MILLIS).text
            } catch (_: IOException) {
                null
            } finally {
                copy.delete()
            }
        }

        private fun launch(block: suspend () -> Unit): Job = viewModelScope.launch { block() }.also { jobs += it }

        internal fun fetch(link: String) {
            work {
                when (val found = imports.fetchDocument(link.trim())) {
                    is RecipeDocumentFetch.Found -> ImportState(draft = RecipeDraft(found.document, RecipeForm.of(found.document)))
                    is RecipeDocumentFetch.Failed -> ImportState(failure = found.message)
                }
            }
        }

        internal fun paste(text: String) {
            if (!current.value.working) current.value = ImportState(draft = draftOf(text))
        }

        private fun work(read: suspend () -> ImportState) {
            if (current.value.working) return
            current.value = ImportState(working = true)
            viewModelScope.launch { current.value = read() }
        }

        /** The words came from somewhere else, so they aren't marked as the person's own. */
        private fun notTyped(): RecipeDocument = RecipeDocument(source = RecipeDocument.Source(typed = false))

        private fun draftOf(text: String): RecipeDraft = RecipeDraft(notTyped(), RecipeForm.of(RecipeTextDraft.read(text)))

        internal companion object {
            const val MAX_PICTURES = 6

            /** The server's limits for one call (API_CONTRACT §21). */
            const val MAX_PICTURE_BYTES = 1_000_000
            const val MAX_TOTAL_BYTES = 4_800_000
        }
    }

/** The import sheet for [way], then the editor filled with what it read. */
@Composable
internal fun RecipeImportSheets(
    way: RecipeWay,
    onDismiss: () -> Unit,
    onSaved: (UUID) -> Unit,
) {
    val viewModel = hiltViewModel<RecipeImportFlowViewModel>()
    val editor = hiltViewModel<RecipeEditorViewModel>(key = "recipe-editor/import")
    val state by viewModel.state.collectAsStateWithLifecycle()
    val close = {
        viewModel.reset()
        editor.close()
        onDismiss()
    }
    val draft = state.draft
    if (draft != null) {
        LaunchedEffect(draft) { editor.start(draft.base, draft.form, draft.note) }
        RecipeEditorSheet(
            editor,
            onDismiss = { viewModel.closeDraft() },
            onSaved = {
                viewModel.reset()
                onSaved(it)
            },
        )
    }
    var link by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val photos =
        rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(), viewModel::addFiles)
    val files =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { uri -> viewModel.addFiles(listOf(uri)) } }
    val camera = remember { mutableStateOf<CameraAccess?>(null) }
    val openCamera = rememberCameraOpener(camera)
    val hasCamera = rememberHasCamera()
    if (way == RecipeWay.PHOTO) LaunchedEffect(Unit) { viewModel.opened() }
    val pages =
        RecipePageActions(
            takePhoto = openCamera.takeIf { hasCamera },
            choosePhotos = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            chooseFile = { files.launch(arrayOf("application/pdf", "image/*")) },
            move = viewModel::move,
            remove = viewModel::remove,
        )
    val title =
        when (way) {
            RecipeWay.LINK -> R.string.recipes_way_link
            RecipeWay.TEXT -> R.string.recipes_way_text
            RecipeWay.PHOTO -> R.string.recipes_way_photo
        }
    val typed = if (way == RecipeWay.LINK) link else text
    RecipePageSheet(
        stringResource(title),
        "recipe-import-cancel",
        close,
        "recipe-import",
        foot = {
            RecipeImportButton(
                way,
                enabled = !state.working && (if (way == RecipeWay.PHOTO) state.ready else typed.isNotBlank()),
            ) {
                when (way) {
                    RecipeWay.LINK -> viewModel.fetch(link)
                    RecipeWay.TEXT -> viewModel.paste(text)
                    RecipeWay.PHOTO -> viewModel.read()
                }
            }
        },
    ) {
        RecipeImportFields(way, state, link, { link = it }, text, { text = it }, pages)
    }
    camera.value?.let { access ->
        ReceiptCameraScreen(
            access = access,
            session = rememberCameraXSession(),
            onPhoto = {
                camera.value = null
                viewModel.addPhoto(it)
            },
            onCancel = { camera.value = null },
            onOpenSettings = { context.openAppSettings() },
        )
    }
    if (state.noticePending) {
        AlertDialog(
            onDismissRequest = viewModel::dismissNotice,
            title = { Text(stringResource(ReceiptsR.string.ai_notice_title)) },
            text = { Text(stringResource(R.string.import_ai_notice_message)) },
            confirmButton = {
                TextButton(onClick = viewModel::continueNotice) { Text(stringResource(ReceiptsR.string.ai_notice_continue)) }
            },
            dismissButton = {
                TextButton(onClick = viewModel::useOnDevice) { Text(stringResource(ReceiptsR.string.ai_notice_on_device)) }
            },
        )
    }
}

/** What the pictures' page can be asked to do. No [takePhoto] without a camera. */
internal class RecipePageActions(
    val takePhoto: (() -> Unit)? = {},
    val choosePhotos: () -> Unit = {},
    val chooseFile: () -> Unit = {},
    val move: (from: Int, to: Int) -> Unit = { _, _ -> },
    val remove: (UUID) -> Unit = {},
)

/** "Read Recipe" for a link or pictures, "Continue" for pasted text. */
@Composable
internal fun RecipeImportButton(
    way: RecipeWay,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    PageButton(
        stringResource(if (way == RecipeWay.TEXT) R.string.import_continue else R.string.import_read),
        onClick,
        Modifier.testTag("recipe-import-continue"),
        primary = true,
        enabled = enabled,
    )
}

@Composable
internal fun RecipeImportFields(
    way: RecipeWay,
    state: ImportState,
    link: String,
    onLink: (String) -> Unit,
    text: String,
    onText: (String) -> Unit,
    pages: RecipePageActions,
) {
    val failure =
        state.failure
            ?: stringResource(R.string.import_unopened).takeIf { state.unopened }
            ?: stringResource(R.string.import_no_text).takeIf { state.unreadable }
    failure?.let { PageNote(it, Modifier.testTag("recipe-import-failure"), warning = true) }
    when (way) {
        RecipeWay.LINK ->
            PageSection(stringResource(R.string.import_link_label), note = stringResource(R.string.import_link_footer)) {
                RecipeInput(
                    link,
                    onLink,
                    stringResource(R.string.import_link_label),
                    "recipe-import-link",
                    Modifier.fillMaxWidth(),
                    placeholder = stringResource(R.string.import_link_placeholder),
                    keyboard = KeyboardType.Uri,
                )
            }

        RecipeWay.TEXT ->
            PageSection(stringResource(R.string.import_text_label), note = stringResource(R.string.import_text_footer)) {
                RecipeInput(
                    text,
                    onText,
                    stringResource(R.string.import_text_label),
                    "recipe-import-text",
                    Modifier.fillMaxWidth(),
                    placeholder = stringResource(R.string.import_text_example),
                    height = 276.dp,
                    top = true,
                )
            }

        RecipeWay.PHOTO -> RecipePictureRows(state, pages)
    }
    if (state.working) {
        val pictures = way == RecipeWay.PHOTO
        val reading = stringResource(if (pictures) R.string.import_reading_pages else R.string.import_reading)
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            CircularProgressIndicator(
                Modifier.size(20.dp).then(if (pictures) Modifier else Modifier.semantics { contentDescription = reading }),
                color = ClearlistTheme.colors.textSecondary,
                strokeWidth = 2.dp,
            )
            if (pictures) PageNote(reading, Modifier.wrapContentWidth())
        }
    }
}

/** The pages chosen, in order, and what adds more. */
@Composable
private fun RecipePictureRows(
    state: ImportState,
    actions: RecipePageActions,
) {
    val full = state.pictures.size >= RecipeImportFlowViewModel.MAX_PICTURES
    val footer =
        when {
            full -> R.string.import_pages_full
            state.ai == true -> R.string.import_photo_footer_ai
            state.ai == false -> R.string.import_photo_footer
            else -> null
        }
    if (state.dropped) {
        PageNote(
            stringResource(R.string.import_pages_dropped, RecipeImportFlowViewModel.MAX_PICTURES),
            Modifier.testTag("recipe-import-dropped"),
            warning = true,
        )
    }
    val enabled = !state.working && !state.adding
    PageSection(stringResource(R.string.import_photo_label), note = footer?.let { stringResource(it) }) {
        if (state.pictures.isNotEmpty()) {
            ReorderColumn(
                state.pictures.map { it.id },
                onMove = { _, from, destination -> actions.move(from, if (destination > from) destination - 1 else destination) },
                gripSize = 48.dp,
            ) { index, position, handle ->
                RecipePictureRow(state.pictures[index], position, enabled, actions.remove, handle)
            }
        }
        if (!full) {
            actions.takePhoto?.let {
                PageAction(
                    stringResource(R.string.import_take_photo),
                    "camera",
                    it,
                    Modifier.testTag("recipe-import-camera"),
                    enabled = enabled,
                )
            }
            PageAction(
                stringResource(R.string.import_choose_photo),
                "photo.on.rectangle.angled",
                actions.choosePhotos,
                Modifier.testTag("recipe-import-photo"),
                enabled = enabled,
            )
            PageAction(
                stringResource(R.string.import_choose_file),
                "doc.text",
                actions.chooseFile,
                Modifier.testTag("recipe-import-file"),
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun RecipePictureRow(
    picture: RecipePicture,
    position: Int,
    enabled: Boolean,
    onRemove: (UUID) -> Unit,
    handle: @Composable (String) -> Unit,
) {
    val name = stringResource(R.string.import_page, position + 1)
    val remove = stringResource(R.string.import_remove_page, position + 1)
    Column {
        if (position > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(ClearlistTheme.colors.separator))
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            Arrangement.spacedBy(8.dp),
            Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .testTag("recipe-import-remove-${position + 1}")
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .clickable(enabled = enabled, role = Role.Button) { onRemove(picture.id) }
                    .semantics { contentDescription = remove },
                contentAlignment = Alignment.Center,
            ) {
                Symbol("minus.circle.fill", 20f, ClearlistTheme.tokens.system.red)
            }
            Image(
                remember(picture) { picture.thumbnail.asImageBitmap() },
                contentDescription = null,
                modifier = Modifier.size(40.dp, 52.dp),
                contentScale = ContentScale.Crop,
            )
            BasicText(name, Modifier.weight(1f), style = appText(ClearlistTheme.tokens.bodySize, ClearlistTheme.colors.text))
            handle(name)
        }
    }
}
