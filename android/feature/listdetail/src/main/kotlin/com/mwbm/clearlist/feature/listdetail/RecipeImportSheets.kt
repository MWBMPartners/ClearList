package com.mwbm.clearlist.feature.listdetail

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.RecipeDocumentFetch
import com.mwbm.clearlist.core.data.RecipeImports
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import com.mwbm.clearlist.core.data.inbox.InboxSidecarReader
import com.mwbm.clearlist.core.data.inbox.InboxTextSidecar
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.RecipeForm
import com.mwbm.clearlist.core.featureslogic.RecipeTextDraft
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject

/** How a recipe comes in (iOS `RecipeImportFlow.Way`). */
internal enum class RecipeWay { LINK, TEXT, PHOTO }

/** What was read, for the editor to open with. Nothing of it is saved. */
internal data class RecipeDraft(
    val base: RecipeDocument,
    val form: RecipeForm,
)

internal data class ImportState(
    val working: Boolean = false,
    /** The link's own failure, in the words it gives. */
    val failure: String? = null,
    /** No text could be read from the photo or file. */
    val unreadable: Boolean = false,
    val draft: RecipeDraft? = null,
)

/**
 * A recipe from a link, pasted text, a photo or a file (iOS `RecipeImportFlow`, ViewsRecipeImport.swift). A link uses the
 * app's own import; text, photos and files are read on this device and nothing is sent. Each only fills the editor.
 */
@HiltViewModel
public class RecipeImportFlowViewModel
    @Inject
    constructor(
        private val imports: RecipeImports,
        private val reader: InboxSidecarReader,
        @ApplicationContext private val context: Context,
    ) : ViewModel() {
        private val current = MutableStateFlow(ImportState())
        internal val state: StateFlow<ImportState> = current.asStateFlow()

        internal fun reset() {
            current.value = ImportState()
        }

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

        internal fun file(uri: Uri) {
            work {
                val text = textOf(uri)
                if (text.isNullOrBlank()) ImportState(unreadable = true) else ImportState(draft = draftOf(text))
            }
        }

        private fun work(read: suspend () -> ImportState) {
            if (current.value.working) return
            current.value = ImportState(working = true)
            viewModelScope.launch { current.value = read() }
        }

        /** The words came from somewhere else, so they aren't marked as the person's own. */
        private fun draftOf(text: String): RecipeDraft {
            val base = RecipeDocument(source = RecipeDocument.Source(typed = false))
            return RecipeDraft(base, RecipeForm.of(RecipeTextDraft.read(text)))
        }

        /** The file's words, read on this device from a copy that is deleted at once. Null when there are none. */
        private suspend fun textOf(uri: Uri): String? {
            val mime = context.contentResolver.getType(uri) ?: return null
            val copy = File(context.cacheDir, "recipe-import-${UUID.randomUUID()}")
            return try {
                runInterruptible(Dispatchers.IO) {
                    if (!copyWithin(uri, copy, InboxOutbox.MAX_FILE_BYTES)) return@runInterruptible null
                    reader.read(copy, mime, InboxTextSidecar.TIMEOUT_MILLIS).text
                }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            } finally {
                copy.delete()
            }
        }

        /** False when [uri] is larger than [max] or can't be opened. */
        private fun copyWithin(
            uri: Uri,
            target: File,
            max: Long,
        ): Boolean {
            val input = context.contentResolver.openInputStream(uri) ?: return false
            input.use { from ->
                target.outputStream().use { to ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        val read = from.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > max) return false
                        to.write(buffer, 0, read)
                    }
                }
            }
            return true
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
        LaunchedEffect(draft) { editor.start(draft.base, draft.form) }
        RecipeEditorSheet(
            editor,
            onDismiss = { viewModel.reset() },
            onSaved = {
                viewModel.reset()
                onSaved(it)
            },
        )
    }
    var link by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(viewModel::file) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(viewModel::file) }
    val title =
        when (way) {
            RecipeWay.LINK -> R.string.recipes_way_link
            RecipeWay.TEXT -> R.string.recipes_way_text
            RecipeWay.PHOTO -> R.string.recipes_way_photo
        }
    RecipeSheet(stringResource(title), "recipe-import-cancel", close, "recipe-import") {
        RecipeImportFields(
            way,
            state,
            link,
            { link = it },
            text,
            { text = it },
            onFetch = { viewModel.fetch(link) },
            onPaste = { viewModel.paste(text) },
            onPhoto = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onFile = { files.launch(arrayOf("application/pdf", "image/*")) },
        )
    }
}

@Composable
internal fun RecipeImportFields(
    way: RecipeWay,
    state: ImportState,
    link: String,
    onLink: (String) -> Unit,
    text: String,
    onText: (String) -> Unit,
    onFetch: () -> Unit,
    onPaste: () -> Unit,
    onPhoto: () -> Unit,
    onFile: () -> Unit,
) {
    val failure = state.failure ?: stringResource(R.string.import_no_text).takeIf { state.unreadable }
    failure?.let { BasicText(it, Modifier.testTag("recipe-import-failure"), style = appText(13f, WarningText.color())) }
    val footer: Int
    when (way) {
        RecipeWay.LINK -> {
            footer = R.string.import_link_footer
            RecipeCard {
                RecipeField(
                    stringResource(R.string.import_link_label),
                    link,
                    onLink,
                    "recipe-import-link",
                    placeholder = stringResource(R.string.import_link_placeholder),
                    keyboard = KeyboardType.Uri,
                )
            }
            RecipeAction(
                stringResource(R.string.import_read),
                "link",
                onFetch,
                Modifier.testTag("recipe-import-continue"),
                enabled = link.isNotBlank() && !state.working,
            )
        }

        RecipeWay.TEXT -> {
            footer = R.string.import_text_footer
            RecipeCard {
                RecipeField(stringResource(R.string.import_text_label), text, onText, "recipe-import-text", lines = 8)
            }
            RecipeAction(
                stringResource(R.string.import_continue),
                "doc.on.clipboard",
                onPaste,
                Modifier.testTag("recipe-import-continue"),
                enabled = text.isNotBlank() && !state.working,
            )
        }

        RecipeWay.PHOTO -> {
            footer = R.string.import_photo_footer
            RecipeAction(
                stringResource(R.string.import_choose_photo),
                "photo",
                onPhoto,
                Modifier.testTag("recipe-import-photo"),
                enabled = !state.working,
            )
            RecipeAction(
                stringResource(R.string.import_choose_file),
                "doc",
                onFile,
                Modifier.testTag("recipe-import-file"),
                enabled = !state.working,
            )
        }
    }
    if (state.working) BasicText(stringResource(R.string.import_reading), style = recipeSecondary())
    BasicText(stringResource(footer), style = appText(13f, ClearlistTheme.colors.textSecondary))
}
