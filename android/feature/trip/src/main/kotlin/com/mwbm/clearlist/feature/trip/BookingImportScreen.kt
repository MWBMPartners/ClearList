package com.mwbm.clearlist.feature.trip

import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.BookingAddResult
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formTextStyle
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.network.ScanBalanceText
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_CENTRE
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_HEIGHT
import com.mwbm.clearlist.feature.receipts.CameraAccess
import com.mwbm.clearlist.feature.receipts.ReceiptCameraScreen
import com.mwbm.clearlist.feature.receipts.openAppSettings
import com.mwbm.clearlist.feature.receipts.rememberCameraOpener
import com.mwbm.clearlist.feature.receipts.rememberCameraXSession
import com.mwbm.clearlist.feature.receipts.rememberHasCamera
import kotlinx.coroutines.launch

// Import Booking (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.11; iOS ViewsBookingImportView.swift): the
// sheet's phase 1 (choose a source: paste, scan, photo or PDF), phase 2 (reading) and the error alert; phase 3 is
// BookingReviewScreen.kt. Opened from a trip's More menu or from the share target. Everything from the booking is shown as
// plain text (BasicText and Prompt's Text take a String, never markup): nothing in it is linkified or followed.

/** What the Import sheet's controls do. */
internal class BookingImportActions(
    val setText: (String) -> Unit = {},
    val paste: () -> Unit = {},
    val scanTicket: () -> Unit = {},
    val choosePhoto: () -> Unit = {},
    val choosePdf: () -> Unit = {},
    val removeFile: () -> Unit = {},
    val read: () -> Unit = {},
    val continueNotice: () -> Unit = {},
    val cancelNotice: () -> Unit = {},
    val cancel: () -> Unit = {},
    val dismissFailure: () -> Unit = {},
    val discard: () -> Unit = {},
    val keepForLater: () -> Unit = {},
    val keepEditing: () -> Unit = {},
    val add: () -> Unit = {},
    val review: BookingReviewActions = BookingReviewActions(),
)

/**
 * The Import sheet on [model] (iOS `BookingImportView`): [onAdded] gets "Added 3 plans to Spring tour" once the plans are
 * written, for the screen that presented it to show; [onDismiss] closes it; [onKeepForLater] is the discard dialog's "Keep for
 * Later" (the shared entry stays in the inbox).
 */
@Composable
internal fun BookingImportScreen(
    model: BookingImportViewModel,
    onAdded: (String) -> Unit,
    onDismiss: () -> Unit,
    onKeepForLater: () -> Unit = onDismiss,
) {
    val files = model.files
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cameraAvailable = rememberHasCamera()
    val cameraState = rememberSaveable { mutableStateOf<CameraAccess?>(null) }
    var camera by cameraState
    val openCamera = rememberCameraOpener(cameraState)
    val unreadablePhoto = stringResource(R.string.booking_photo_unreadable)
    val pdfTooLarge = stringResource(R.string.booking_pdf_too_large)
    val photoPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                scope.launch {
                    val photo = files.photo(uri)
                    if (photo != null) model.setPhoto(photo.jpeg, photo.thumbnail, read = true) else model.fail(unreadablePhoto)
                }
            }
        }
    val pdfPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                scope.launch {
                    val bytes = files.pdfBytes(uri)
                    if (bytes != null) model.setPdf(bytes, files.displayName(uri), read = true) else model.fail(pdfTooLarge)
                }
            }
        }
    val resources = context.resources
    val added: (BookingAddResult) -> Unit = { result ->
        onAdded(resources.getQuantityString(R.plurals.booking_added, result.added, result.added, result.tripName))
        onDismiss()
    }
    val actions =
        BookingImportActions(
            setText = model::setText,
            paste = { clipboardText(context)?.let(model::setText) },
            scanTicket = openCamera,
            choosePhoto = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            choosePdf = { pdfPicker.launch(arrayOf("application/pdf")) },
            removeFile = model::removeFile,
            read = model::startReading,
            continueNotice = model::continueNotice,
            cancelNotice = model::cancelNotice,
            cancel = { if (state.isShared) model.showDiscardDialog(true) else onDismiss() },
            dismissFailure = model::dismissFailure,
            discard = {
                model.discardShared()
                onDismiss()
            },
            keepForLater = onKeepForLater,
            keepEditing = { model.showDiscardDialog(false) },
            add = { model.add(added) },
            review = reviewActions(model),
        )
    BookingImportSheet(state, actions, cameraAvailable, onDismiss = { actions.cancel() }, dismissible = !state.isShared)
    if (state.gone) androidx.compose.runtime.LaunchedEffect(Unit) { onDismiss() }
    androidx.compose.runtime.DisposableEffect(model) { onDispose { model.abandon() } }
    camera?.let { access ->
        ReceiptCameraScreen(
            access = access,
            session = rememberCameraXSession(),
            onPhoto = { bitmap ->
                camera = null
                scope.launch {
                    val photo = files.photo(bitmap)
                    if (photo != null) model.setPhoto(photo.jpeg, photo.thumbnail, read = true) else model.fail(unreadablePhoto)
                }
            },
            onCancel = { camera = null },
            onOpenSettings = { context.openAppSettings() },
        )
    }
}

private fun clipboardText(context: Context): String? =
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
        ?.primaryClip
        ?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)
        ?.coerceToText(context)
        ?.toString()

/**
 * The sheet for [state] (iOS `BookingImportView`'s `NavigationStack`): "Import Booking" or "Review Booking" and Cancel over the
 * phase, Add in the review's bar. A shared booking can't be swiped away ([dismissible] false, iOS `interactiveDismissDisabled`):
 * Cancel asks what to do with it.
 */
@Composable
internal fun BookingImportSheet(
    state: BookingImportState,
    actions: BookingImportActions,
    cameraAvailable: Boolean,
    onDismiss: () -> Unit,
    dismissible: Boolean = true,
) {
    val colors = ClearlistTheme.colors
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Large), dismissible = dismissible)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val reviewing = state.phase == BookingPhase.REVIEW
    val title = stringResource(if (reviewing) R.string.booking_review_title else R.string.booking_import_title)
    LocalSheetWindow.current.Show(sheet, { dismiss() }, showsGrabber = false, containerColor = colors.canvas) {
        BackHandler(enabled = !dismissible) { actions.cancel() }
        val inPlace = LocalSheetsInPlace.current
        Column(Modifier.fillMaxSize().testTag("booking-import").semantics { paneTitle = title }) {
            SheetBar(
                title,
                height = FORM_BAR_HEIGHT,
                centre = FORM_BAR_CENTRE,
                leading = {
                    SheetButton(
                        stringResource(R.string.booking_cancel),
                        appText(17f, colors.text),
                        modifier = Modifier.testTag("booking-cancel"),
                        onClick = actions.cancel,
                    )
                },
                trailing =
                    if (reviewing) {
                        {
                            val label = state.review?.addLabel.orEmpty()
                            // While another "Add to" trip is being prepared the review on screen is still the old trip's (iOS `model.findingPlaces`).
                            val enabled = state.review?.canAdd == true && !state.adding && !state.findingPlaces
                            SheetButton(
                                label,
                                appText(17f, if (enabled) colors.text else formSecondaryText(), FontWeight.SemiBold),
                                enabled = enabled,
                                modifier = Modifier.testTag("booking-add"),
                                onClick = actions.add,
                            )
                        }
                    } else {
                        null
                    },
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (state.phase) {
                    BookingPhase.SOURCE -> SourceForm(state, actions, cameraAvailable)
                    BookingPhase.READING -> Progress(state)
                    BookingPhase.REVIEW -> BookingReviewContent(state, actions.review)
                }
            }
            Spacer(
                if (inPlace != null) {
                    Modifier.height(inPlace.bottomInset)
                } else {
                    Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars)
                },
            )
        }
        if (state.noticePending) {
            AlertDialog(
                onDismissRequest = actions.cancelNotice,
                title = { Text(stringResource(com.mwbm.clearlist.feature.receipts.R.string.ai_notice_title)) },
                text = { Text(stringResource(R.string.booking_ai_notice_message)) },
                confirmButton = {
                    TextButton(actions.continueNotice, Modifier.testTag("booking-ai-notice-continue")) {
                        Text(stringResource(com.mwbm.clearlist.feature.receipts.R.string.ai_notice_continue))
                    }
                },
                dismissButton = {
                    TextButton(actions.cancelNotice, Modifier.testTag("booking-ai-notice-cancel")) {
                        Text(stringResource(R.string.booking_ai_notice_cancel))
                    }
                },
            )
        }
        state.failure?.let { failure ->
            Prompt(
                stringResource(R.string.booking_error_title),
                onDismiss = actions.dismissFailure,
                buttons = { PromptButton(stringResource(R.string.booking_ok), actions.dismissFailure, bold = true) },
            ) {
                Column(Modifier.testTag("booking-error")) {
                    // The server's words, as they came, shown as plain text.
                    PromptMessage(failure.message)
                    if (failure.refunded) {
                        Spacer(Modifier.height(12.dp))
                        PromptMessage(stringResource(R.string.booking_refunded))
                    }
                }
            }
        }
        if (state.showDiscardDialog) {
            Prompt(
                stringResource(R.string.booking_discard_title),
                onDismiss = actions.keepEditing,
                buttons = {
                    PromptButton(stringResource(R.string.booking_keep_editing), actions.keepEditing, bold = true)
                    PromptButton(stringResource(R.string.booking_keep_later), actions.keepForLater)
                    PromptButton(stringResource(R.string.booking_discard), actions.discard, color = ClearlistTheme.tokens.system.red)
                },
            ) {}
        }
    }
}

/** Phase 1: the intro, the source (text or a chosen file), the three sources, the allowance and footnote, and Read. */
@Composable
private fun SourceForm(
    state: BookingImportState,
    actions: BookingImportActions,
    cameraAvailable: Boolean,
) {
    val file = state.file
    val locale = LocalConfiguration.current.locales[0]
    val readHint =
        when {
            state.canRead -> null
            state.signedIn -> stringResource(R.string.booking_hint_text)
            else -> stringResource(R.string.booking_hint_sign_in)
        }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding()) {
        FormSections(
            listOf(
                FormSection(
                    null,
                    listOf { position ->
                        FormRow(position) {
                            BasicText(
                                stringResource(R.string.booking_intro),
                                Modifier.testTag("booking-intro"),
                                style = formTextStyle(AppTextStyle.SUBHEADLINE, formSecondaryText()),
                            )
                        }
                    },
                ),
                FormSection(
                    null,
                    buildList {
                        if (file != null) {
                            add { position -> FileRow(position, file, actions.removeFile) }
                        } else {
                            add { position -> TextArea(position, state.text, actions.setText) }
                            add { position ->
                                FormActionRow(
                                    position,
                                    stringResource(R.string.booking_paste),
                                    actions.paste,
                                    Modifier.testTag("booking-paste"),
                                    symbol = "doc.on.clipboard",
                                )
                            }
                        }
                    },
                ),
            ),
        )
        if (file == null && state.textIsCut) Note(stringResource(R.string.booking_text_cut), "booking-text-cut")
        if (file != null && file.locked) {
            Note(stringResource(R.string.booking_pdf_locked), "booking-pdf-locked", WarningText.color())
        } else if (file != null && file.firstPageOnly) {
            Note(stringResource(R.string.booking_pdf_first_page), "booking-pdf-first-page")
        }
        FormSections(
            listOf(
                FormSection(
                    null,
                    buildList {
                        if (cameraAvailable) {
                            add { position ->
                                FormActionRow(
                                    position,
                                    stringResource(R.string.booking_scan),
                                    actions.scanTicket,
                                    Modifier.testTag("booking-scan"),
                                    symbol = "camera",
                                )
                            }
                        }
                        add { position ->
                            FormActionRow(
                                position,
                                stringResource(R.string.booking_photo),
                                actions.choosePhoto,
                                Modifier.testTag("booking-photo"),
                                symbol = "photo.on.rectangle.angled",
                            )
                        }
                        add { position ->
                            FormActionRow(
                                position,
                                stringResource(R.string.booking_pdf),
                                actions.choosePdf,
                                Modifier.testTag("booking-pdf"),
                                symbol = "doc.text",
                            )
                        }
                    },
                ),
                FormSection(
                    null,
                    buildList {
                        if (state.signedIn) {
                            state.allowance?.let { balance ->
                                add { position ->
                                    FormRow(position) {
                                        Symbol("sparkles", 14f, formSecondaryText())
                                        Spacer(Modifier.size(8.dp))
                                        BasicText(
                                            ScanBalanceText.scannerLine(balance, locale = locale),
                                            Modifier.testTag("booking-allowance"),
                                            style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()),
                                        )
                                    }
                                }
                            }
                        } else {
                            add { position ->
                                FormRow(position) {
                                    BasicText(
                                        stringResource(R.string.booking_signed_out),
                                        Modifier.testTag("booking-signed-out"),
                                        style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()),
                                    )
                                }
                            }
                        }
                        add { position ->
                            FormRow(position) {
                                BasicText(
                                    stringResource(R.string.booking_footnote),
                                    Modifier.testTag("booking-footnote"),
                                    style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()),
                                )
                            }
                        }
                    },
                ),
            ),
        )
        Spacer(Modifier.height(20.dp))
        AccentButton(
            stringResource(R.string.booking_read),
            actions.read,
            Modifier
                .padding(horizontal = 16.dp)
                .testTag("booking-read")
                .semantics { if (readHint != null) stateDescription = readHint },
            enabled = state.canRead,
        )
        Spacer(Modifier.height(32.dp))
    }
}

/** A footnote under the source: the cut text, a long PDF, or a locked one (red, and Read stays off). */
@Composable
private fun Note(
    text: String,
    tag: String,
    color: androidx.compose.ui.graphics.Color? = null,
) {
    BasicText(
        text,
        Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 8.dp).testTag(tag),
        style = formTextStyle(AppTextStyle.FOOTNOTE, color ?: formSecondaryText()),
    )
}

/** The paste area (iOS `TextEditor`, `booking-text`): at least six lines, its words plain text. */
@Composable
private fun TextArea(
    position: FormRowPosition,
    text: String,
    onText: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val placeholder = stringResource(R.string.booking_text_placeholder)
    FormRow(position) {
        Box(Modifier.weight(1f).heightIn(min = 140.dp)) {
            if (text.isEmpty()) BasicText(placeholder, style = formBody(formSecondaryText()))
            BasicTextField(
                text,
                onText,
                Modifier.fillMaxWidth().heightIn(min = 140.dp).testTag("booking-text"),
                textStyle = formBody(colors.text),
                cursorBrush = SolidColor(colors.accent),
            )
        }
    }
}

/** A chosen file or photo (`booking-file`): a thumbnail or a document icon, its name, and Remove (`booking-file-remove`). */
@Composable
private fun FileRow(
    position: FormRowPosition,
    file: BookingFile,
    onRemove: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val thumbnail = remember(file) { file.thumbnail?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    val name = if (file.isPdf) file.name else stringResource(R.string.booking_photo_row)
    FormRow(position, Modifier.testTag("booking-file")) {
        if (thumbnail != null) {
            Image(thumbnail, null, Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
        } else {
            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Symbol("doc.text", 24f, formSecondaryText()) }
        }
        Spacer(Modifier.size(12.dp))
        BasicText(name, Modifier.weight(1f), style = formBody(colors.text), maxLines = 2)
        Spacer(Modifier.size(8.dp))
        BasicText(
            stringResource(R.string.booking_remove),
            Modifier
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onRemove)
                .padding(vertical = 14.dp)
                .testTag("booking-file-remove"),
            style = formBody(colors.accent),
        )
    }
}

/** Phase 2: "Reading your booking…", then "Finding places…" once the reply is in (`booking-progress`). */
@Composable
private fun Progress(state: BookingImportState) {
    val colors = ClearlistTheme.colors
    Column(
        Modifier.fillMaxSize().padding(16.dp).testTag("booking-progress"),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(color = colors.accent)
        BasicText(
            stringResource(if (state.findingPlaces) R.string.booking_finding_places else R.string.booking_reading_title),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = appText(17f, colors.text, FontWeight.SemiBold).copy(textAlign = TextAlign.Center),
        )
        BasicText(
            stringResource(R.string.booking_reading_detail),
            style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
    }
}
