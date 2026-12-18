package com.mwbm.clearlist.feature.receipts

import android.graphics.Bitmap
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Contrast
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.ParsedReceipt
import com.mwbm.clearlist.core.network.ScanBalanceText
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * A receipt the scanner has read, handed to the review screen (iOS `ReceiptReviewView(parsed:accentColor:targetList:
 * aiFallbackMessage:)`): what was read, the list the scan was started from (check-off targets it), and why the AI
 * read failed, if it did.
 */
@Immutable
public data class ScannedReceipt(
    val parsed: ParsedReceipt,
    val targetListId: UUID?,
    val aiFallbackMessage: String?,
    /** The AI that read it was the person's own Anthropic key (GDPR sweep DEV-04): the review says so in one line. */
    val usedPersonalKey: Boolean = false,
)

/**
 * The review screen the scanner hands a read receipt to ([ReviewReceipt], M11c): drawn in the scanner's sheet, as iOS
 * swaps its phase to `ReceiptReviewView`; [done] closes the scanner once the receipt is saved or dropped.
 */
public fun interface ReceiptReview {
    @Composable
    public fun Content(
        receipt: ScannedReceipt,
        done: () -> Unit,
    )
}

/**
 * The bill editor the scanner hands a read bill to (iOS `BillEditorView(mode: .new(draft, list:), aiFallbackMessage:)` in the
 * scanner's review step, holiday plan M7): drawn in the scanner's sheet; [done] closes the scanner once the bill is saved or
 * dropped.
 */
public fun interface BillReview {
    @Composable
    public fun Content(
        draft: BillDraft,
        aiFallbackMessage: String?,
        done: () -> Unit,
    )
}

/**
 * The receipt scanner (iOS `ReceiptScannerView` in a sheet): for a scan started from a list, [targetListId] names it
 * (check-off ticks that list's items). Its view models, the review's too, live as long as this showing does. A receipt
 * read goes to [review], where it's saved; with none the scanner closes there, and nothing is saved. [onDismiss] runs
 * once it has slid away. (iOS's `initialImage`, from Home's receipt-detected card, has no Android twin: Find Receipts in
 * Photos is iPhone-only.)
 */
@Composable
public fun ReceiptScanner(
    onDismiss: () -> Unit,
    targetListId: UUID? = null,
    review: ReceiptReview? = ReviewReceipt,
    /** What the camera is for ([ScanPurpose.BILL]: a restaurant bill to split, read into [billReview]'s editor). */
    purpose: ScanPurpose = ScanPurpose.GROCERIES,
    billReview: BillReview? = null,
) {
    val showing = rememberSaveable { UUID.randomUUID().toString() }
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "The receipt scanner needs a ViewModelStoreOwner" }
    val stores = remember(parent) { ShowingStores.of(parent) }
    val owner = remember(stores, showing, parent) { stores.owner(showing, parent) }
    val viewModel = hiltViewModel<ReceiptScannerViewModel>(owner, key = "scanner")
    // Taken away without closing (the host's screens rebuilt for another account): the showing ends, its read with it.
    // A rotation keeps it.
    val activity = LocalActivity.current
    DisposableEffect(stores, showing) { onDispose { if (activity?.isChangingConfigurations != true) stores.clear(showing) } }
    // The review's view model is made in the same showing.
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
        ReceiptScannerSheet(viewModel, targetListId, review, purpose, billReview) {
            stores.clear(showing)
            onDismiss()
        }
    }
}

/** The scanner's sheet on its view model: the sources, the camera and its permission, the photo picker and Files. */
@Composable
public fun ReceiptScannerSheet(
    viewModel: ReceiptScannerViewModel,
    targetListId: UUID?,
    review: ReceiptReview?,
    purpose: ScanPurpose = ScanPurpose.GROCERIES,
    billReview: BillReview? = null,
    onDismiss: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    // Set as an effect, not inside `remember` (which must not have side effects): before `shown()` reads it, and again if it changes.
    SideEffect { viewModel.purpose = purpose }
    DisposableEffect(viewModel) {
        viewModel.purpose = purpose
        viewModel.shown()
        // Cancel, Back or a swipe closes the sheet mid-read: the read stops (iOS `onDisappear`). A rotation doesn't.
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.close() }
    }
    val context = LocalContext.current
    val cameraAvailable = rememberHasCamera()
    val cameraState = rememberSaveable { mutableStateOf<CameraAccess?>(null) }
    var camera by cameraState
    val openCamera = rememberCameraOpener(cameraState)
    val library =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(viewModel::process) }
    // iOS's document picker types: images (PNG, JPEG, HEIC…) and PDF.
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::process) }
    val actions =
        remember(viewModel, openCamera) {
            ReceiptScannerActions(
                scanPaperReceipt = openCamera,
                uploadPhoto = { library.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                importFiles = { files.launch(arrayOf("image/*", "application/pdf")) },
                tryAnotherPhoto = viewModel::tryAnotherPhoto,
                continueNotice = viewModel::continueNotice,
                useOnDevice = viewModel::useOnDevice,
                dismissNotice = viewModel::dismissNotice,
                enterManually = viewModel::enterManually,
                enterBillManually = viewModel::enterBillManually,
            )
        }
    ReceiptScannerFrame(state, actions, cameraAvailable, targetListId, review, purpose, billReview, onDismiss)
    camera?.let { access ->
        ReceiptCameraScreen(
            access = access,
            session = rememberCameraXSession(),
            onPhoto = { photo ->
                camera = null
                viewModel.process(photo)
            },
            onCancel = { camera = null },
            onOpenSettings = { context.openAppSettings() },
        )
    }
}

/** What the scanner's controls do. */
@Immutable
internal class ReceiptScannerActions(
    val scanPaperReceipt: () -> Unit = {},
    val uploadPhoto: () -> Unit = {},
    val importFiles: () -> Unit = {},
    val tryAnotherPhoto: () -> Unit = {},
    val continueNotice: () -> Unit = {},
    val useOnDevice: () -> Unit = {},
    val dismissNotice: () -> Unit = {},
    val enterManually: () -> Unit = {},
    val enterBillManually: () -> Unit = {},
)

/**
 * The scanner's sheet for [state] (iOS `ReceiptScannerView`'s `NavigationStack` at the large detent): "Scan Receipt"
 * and Cancel over the sources, the read under way, or "No Items Found"; the review screen ([review]) once read. With no
 * [review] the sheet closes there. [cameraAvailable] offers Scan Paper Receipt (iOS: only with a camera).
 */
@Composable
internal fun ReceiptScannerSheet(
    state: ReceiptScannerState,
    actions: ReceiptScannerActions,
    cameraAvailable: Boolean,
    targetListId: UUID?,
    review: ReceiptReview?,
    onDismiss: () -> Unit,
) {
    ReceiptScannerFrame(state, actions, cameraAvailable, targetListId, review, ScanPurpose.GROCERIES, null, onDismiss)
}

/** [ReceiptScannerSheet] for a [purpose]: a bill's sources, words and review ([billReview]) as well as a receipt's. */
@Composable
internal fun ReceiptScannerFrame(
    state: ReceiptScannerState,
    actions: ReceiptScannerActions,
    cameraAvailable: Boolean,
    targetListId: UUID?,
    review: ReceiptReview?,
    purpose: ScanPurpose,
    billReview: BillReview?,
    onDismiss: () -> Unit,
) {
    val isBill = purpose == ScanPurpose.BILL
    val reviewing = state.phase == ScanPhase.REVIEW
    // A swipe must not throw away a reviewed receipt, or close mid-save (iOS `interactiveDismissDisabled` on the
    // review); Cancel still leaves.
    val sheet = rememberClearlistSheetState(DETENTS, dismissible = !reviewing)
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    var closed by remember { mutableStateOf(false) }
    val close: () -> Unit = {
        if (!closed) {
            closed = true
            scope.launch {
                sheet.hide()
                dismissed()
            }
        }
    }
    // With no review screen a read receipt closes the scanner (a frame on, so a sheet that has only just appeared has
    // begun to slide in, and its slide away isn't cut short by it).
    if (reviewing && (if (isBill) billReview else review) == null) {
        LaunchedEffect(Unit) {
            withFrameNanos {}
            close()
        }
    }
    // The one-time AI notice (GDPR sweep DEV-01; iOS `confirmationDialog(AIScanNotice.title…)`): the photo waits for it.
    if (state.noticePending) {
        AlertDialog(
            onDismissRequest = actions.dismissNotice,
            title = { Text(stringResource(R.string.ai_notice_title)) },
            text = { Text(stringResource(R.string.ai_notice_message)) },
            confirmButton = {
                TextButton(actions.continueNotice, Modifier.testTag("ai-notice-continue")) {
                    Text(stringResource(R.string.ai_notice_continue))
                }
            },
            dismissButton = {
                TextButton(actions.useOnDevice, Modifier.testTag("ai-notice-on-device")) {
                    Text(stringResource(R.string.ai_notice_on_device))
                }
            },
        )
    }
    LocalSheetWindow.current.Show(sheet, { if (!closed) dismissed() }, showsGrabber = false, containerColor = sheetBackground()) {
        val inPlace = LocalSheetsInPlace.current
        Column(Modifier.fillMaxSize()) {
            if (!reviewing) {
                SheetBar(
                    stringResource(if (isBill) R.string.scanner_bill_title else R.string.scanner_title),
                    SHEET_BAR_HEIGHT,
                    SHEET_BAR_CENTRE,
                    sheetBarTitle(),
                    centredOnly = true,
                    leading = {
                        SheetButton(
                            stringResource(R.string.scanner_cancel),
                            sheetButtonText(),
                            glassDarkFill = SystemGlass,
                            onClick = close,
                        )
                    },
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (state.phase) {
                    ScanPhase.PICK_SOURCE -> PickSource(state, actions, cameraAvailable, isBill)
                    ScanPhase.PROCESSING -> Processing(state, isBill)
                    ScanPhase.NO_ITEMS -> NoItems(state, actions, isBill)
                    ScanPhase.REVIEW ->
                        if (isBill) {
                            state.billDraft?.let { draft -> billReview?.Content(draft, state.aiFallbackMessage, close) }
                        } else {
                            state.parsed?.let { parsed ->
                                review?.Content(ScannedReceipt(parsed, targetListId, state.aiFallbackMessage, state.usedPersonalKey), close)
                            }
                        }
                }
            }
            // Clear of the navigation bar (or, drawn in place, the home indicator it stands in for); under the review,
            // its foot's surface reaches down behind it, as the background of iOS's bar does.
            val clear =
                if (inPlace !=
                    null
                ) {
                    Modifier.height(inPlace.bottomInset)
                } else {
                    Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars)
                }
            Spacer(
                clear
                    .fillMaxWidth()
                    .background(if (reviewing && review != null) ClearlistTheme.colors.surface else Color.Transparent),
            )
        }
    }
}

private val DETENTS = listOf(SheetDetent.Large)

/**
 * "Add Receipt" ([ImageSourcePicker]): the receipt glyph in the scanner's teal, the title and prompt, the camera (when
 * there is one), the photo library and Files; at the foot, this month's AI scans (`scan-allowance`) once the server
 * has said.
 */
@Composable
private fun PickSource(
    state: ReceiptScannerState,
    actions: ReceiptScannerActions,
    cameraAvailable: Boolean,
    isBill: Boolean = false,
) {
    ImageSourcePicker(
        title = stringResource(if (isBill) R.string.scanner_add_bill else R.string.scanner_add_receipt),
        message = stringResource(if (isBill) R.string.scanner_add_bill_message else R.string.scanner_add_receipt_message),
        accent = ScannerAccent,
        cameraTitle = stringResource(if (isBill) R.string.scanner_scan_paper_bill else R.string.scanner_scan_paper),
        libraryTitle = stringResource(R.string.scanner_upload_photo),
        onCamera = actions.scanPaperReceipt.takeIf { cameraAvailable },
        onLibrary = actions.uploadPhoto,
        onFiles = actions.importFiles,
        manualTitle = if (isBill) stringResource(R.string.scanner_enter_bill_manually) else null,
        manualTag = "scanner-bill-manual",
        onManual = if (isBill) actions.enterBillManually else null,
    ) {
        // iOS `safeAreaInset(edge: .bottom)`: the line sits on the foot, the rest centred above it.
        state.allowance?.let { balance ->
            Row(
                Modifier.padding(bottom = 8.dp).testTag("scan-allowance").semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val secondary = ClearlistTheme.colors.textSecondary
                Symbol("sparkles", 13f, secondary)
                BasicText(
                    ScanBalanceText.scannerLine(balance, locale = LocalLocale.current.platformLocale),
                    style = appText(AppTextStyle.FOOTNOTE, secondary),
                )
            }
        }
    }
}

/**
 * Reading (iOS `processingView`): the photo (at most 200 tall), then the AI's sparkles with "Analysing with AI…", or a
 * spinner with "Reading receipt…"; and, when the AI read failed, why, while the device reads it.
 */
@Composable
private fun Processing(
    state: ReceiptScannerState,
    isBill: Boolean = false,
) {
    CentredColumn {
        state.photo?.let { photo -> PhotoPreview(photo) }
        if (state.usingAi) {
            Box(Modifier.size(56.dp).background(ScannerSparkle.copy(alpha = 0.12f), CircleShape), contentAlignment = Alignment.Center) {
                Symbol("sparkles", 24f, ScannerSparkle)
            }
            BasicText(
                stringResource(if (isBill) R.string.scanner_reading_bill else R.string.scanner_analysing),
                style = appText(17f, SystemLabel.primary(), FontWeight.Medium),
            )
            BasicText(
                stringResource(if (isBill) R.string.scanner_finding_lines else R.string.scanner_claude_reading),
                style = appText(14f, ClearlistTheme.colors.textSecondary),
            )
        } else {
            CircularProgressIndicator(Modifier.size(28.dp), color = SystemLabel.secondary(), strokeWidth = 3.dp)
            BasicText(
                stringResource(if (isBill) R.string.scanner_reading_bill_ocr else R.string.scanner_reading),
                style = appText(17f, ClearlistTheme.colors.textSecondary),
            )
            BasicText(
                stringResource(if (isBill) R.string.scanner_extracting_lines else R.string.scanner_extracting),
                style = appText(14f, ClearlistTheme.colors.textSecondary),
            )
        }
        state.aiFallbackMessage?.let { message -> AiFallbackBanner(message, Modifier.padding(horizontal = 20.dp), isBill) }
    }
}

/** The photo being read, fitted into 200 tall with rounded corners and a soft shadow. */
@Composable
private fun PhotoPreview(photo: Bitmap) {
    val image = remember(photo) { photo.asImageBitmap() }
    val shape = RoundedCornerShape(12.dp)
    val aspect = if (photo.height > 0) photo.width.toFloat() / photo.height else 1f
    Image(
        image,
        contentDescription = null,
        modifier =
            Modifier
                .heightIn(max = 200.dp)
                .widthIn(max = (200 * aspect).dp)
                .shadow(4.dp, shape)
                .clip(shape),
        contentScale = ContentScale.Fit,
    )
}

/**
 * "No Items Found" (iOS `noItemsView`): the magnifier, the advice, why the AI read failed if it did, "Try Another Photo"
 * and "Enter Items Manually".
 */
@Composable
private fun NoItems(
    state: ReceiptScannerState,
    actions: ReceiptScannerActions,
    isBill: Boolean = false,
) {
    CentredColumn {
        Symbol("doc.text.magnifyingglass", 56f, SystemLabel.secondary())
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicText(
                stringResource(if (isBill) R.string.scanner_no_lines else R.string.scanner_no_items),
                Modifier.semantics { heading() },
                style = appText(22f, SystemLabel.primary(), FontWeight.Bold),
            )
            BasicText(
                stringResource(if (isBill) R.string.scanner_no_lines_message else R.string.scanner_no_items_message),
                style = appText(15f, ClearlistTheme.colors.textSecondary).copy(textAlign = TextAlign.Center),
            )
        }
        state.aiFallbackMessage?.let { AiFallbackBanner(it, isBill = isBill) }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val shape = RoundedCornerShape(14.dp)
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(ScannerAccent, shape)
                    .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = actions.tryAnotherPhoto)
                    .padding(vertical = 15.dp),
                contentAlignment = Alignment.Center,
            ) {
                // White or black, whichever reads on the teal (white in light mode, black on the bright dark-mode teal).
                BasicText(
                    stringResource(R.string.scanner_try_another),
                    style = appText(16f, Contrast.textOn(ScannerAccent), FontWeight.SemiBold),
                )
            }
            Box(
                Modifier
                    .heightIn(min = MinTouch)
                    .testTag(if (isBill) "scanner-bill-manual" else "scanner-items-manual")
                    .clickable(
                        interactionSource = null,
                        indication = ripple(),
                        role = Role.Button,
                        onClick = if (isBill) actions.enterBillManually else actions.enterManually,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    stringResource(if (isBill) R.string.scanner_enter_bill_manually else R.string.scanner_enter_manually),
                    style = appText(15f, ScannerAccent, FontWeight.Medium),
                )
            }
        }
    }
}

/** iOS's `VStack(spacing: 20) { Spacer() … Spacer() }.padding(.horizontal, 32)`: the content centred in the sheet. */
@Composable
private fun CentredColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

/**
 * The AI didn't read the receipt or bill and the phone did instead (iOS `ReceiptAIFallbackBanner`); [message] says why
 * (a dropped connection, or the AI's own refusal).
 */
@Composable
public fun AiFallbackBanner(
    message: String,
    modifier: Modifier = Modifier,
    isBill: Boolean = false,
) {
    val text = stringResource(if (isBill) R.string.scanner_ai_unavailable_bill else R.string.scanner_ai_unavailable, message)
    Row(
        modifier
            .background(ClearlistTheme.colors.field, RoundedCornerShape(10.dp))
            .padding(10.dp)
            .semantics(mergeDescendants = true) { contentDescription = text },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("exclamationmark.triangle", 12f, ClearlistTheme.tokens.system.orange)
        BasicText(text, style = appText(12f, ClearlistTheme.colors.textSecondary))
    }
}
