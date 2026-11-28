package com.mwbm.clearlist.feature.receipts

import android.graphics.Bitmap
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.tactile
import com.mwbm.clearlist.core.featureslogic.ScannedListItems
import kotlinx.coroutines.launch
import java.util.UUID

/** A line of Scan List's preview, by its place, for tests. */
internal fun ocrLineTag(index: Int): String = "ocr-line-$index"

/**
 * The add bar's Scan text with camera (iOS `OCRScanSheet` in a sheet, ViewsOCRScanSheet.swift): a photo from the camera
 * or the library is read on the device, its lines offered to choose from, and Add hands the chosen names to [onAdd]
 * (the list adds them as Bulk Add's are) as the sheet closes. [accent] is the list's colour. Its view model lives as
 * long as this showing does; [onDismiss] runs once the sheet has slid away.
 */
@Composable
public fun OcrScanSheet(
    accent: Color,
    onAdd: (names: List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val showing = rememberSaveable { UUID.randomUUID().toString() }
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "Scan List needs a ViewModelStoreOwner" }
    val stores = remember(parent) { ShowingStores.of(parent) }
    val owner = remember(stores, showing, parent) { stores.owner(showing, parent) }
    val viewModel = hiltViewModel<OcrScanViewModel>(owner, key = "ocr")
    // Taken away without closing (the list's screen gone): the showing ends, its read with it. A rotation keeps it.
    val activity = LocalActivity.current
    DisposableEffect(stores, showing) { onDispose { if (activity?.isChangingConfigurations != true) stores.clear(showing) } }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
        OcrScanSheet(viewModel, accent, onAdd) {
            stores.clear(showing)
            onDismiss()
        }
    }
}

/**
 * Scan List on its view model: the sources, the camera and its permission (iOS's camera wording when refused), and
 * the photo picker; the camera is CameraX's ([rememberCameraXSession]), a test's own in the overload that takes one.
 */
@Composable
public fun OcrScanSheet(
    viewModel: OcrScanViewModel,
    accent: Color,
    onAdd: (names: List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    OcrScanSheet(viewModel, accent, onAdd, onDismiss) { rememberCameraXSession() }
}

@Composable
internal fun OcrScanSheet(
    viewModel: OcrScanViewModel,
    accent: Color,
    onAdd: (names: List<String>) -> Unit,
    onDismiss: () -> Unit,
    camera: @Composable () -> CameraSession,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    DisposableEffect(viewModel) {
        // Cancel, Back or a swipe closes the sheet mid-read: the read stops (iOS `onDisappear`). A rotation doesn't.
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.close() }
    }
    val context = LocalContext.current
    val cameraAvailable = rememberHasCamera()
    val cameraState = rememberSaveable { mutableStateOf<CameraAccess?>(null) }
    var cameraAccess by cameraState
    val openCamera = rememberCameraOpener(cameraState)
    // iOS's library picker: photos only.
    val library = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(viewModel::process) }
    val adding by rememberUpdatedState(onAdd)
    val actions =
        remember(viewModel, openCamera) {
            OcrScanActions(
                takePhoto = openCamera,
                chooseFromLibrary = { library.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                toggle = viewModel::toggle,
                toggleAll = viewModel::toggleAll,
                add = { names -> adding(names) },
                pickAgain = viewModel::pickAgain,
            )
        }
    OcrScanSheet(state, actions, cameraAvailable, accent, onDismiss)
    cameraAccess?.let { access ->
        ReceiptCameraScreen(
            access = access,
            session = camera(),
            onPhoto = { photo: Bitmap ->
                cameraAccess = null
                viewModel.process(photo)
            },
            onCancel = { cameraAccess = null },
            onOpenSettings = { context.openAppSettings() },
        )
    }
}

/** What Scan List's controls do. */
@Immutable
internal class OcrScanActions(
    val takePhoto: () -> Unit = {},
    val chooseFromLibrary: () -> Unit = {},
    val toggle: (index: Int) -> Unit = {},
    val toggleAll: () -> Unit = {},
    /** Add, with the chosen names (never none). */
    val add: (names: List<String>) -> Unit = {},
    /** Rescan, and No Text Found's Try Again. */
    val pickAgain: () -> Unit = {},
)

/**
 * Scan List for [state] (iOS `OCRScanSheet`'s `NavigationStack` in a sheet with no detents, so large): "Scan List" with
 * Cancel, and Rescan while the lines show; the sources, "Reading text…", the lines to choose from with Add, or "No Text
 * Found". Add hands the chosen names over and closes the sheet. [cameraAvailable] offers Take a Photo (iOS: only with a
 * camera).
 */
@Composable
internal fun OcrScanSheet(
    state: OcrScanState,
    actions: OcrScanActions,
    cameraAvailable: Boolean,
    accent: Color,
    onDismiss: () -> Unit,
) {
    val sheet = rememberClearlistSheetState(DETENTS)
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
    val previewing = state.phase == OcrScanPhase.PREVIEW
    // The lines show on the style's canvas (iOS `styledList`); the rest on the sheet's own background.
    val background = if (previewing) ClearlistTheme.colors.canvas else sheetBackground()
    LocalSheetWindow.current.Show(sheet, { if (!closed) dismissed() }, showsGrabber = false, containerColor = background) {
        val inPlace = LocalSheetsInPlace.current
        Column(Modifier.fillMaxSize()) {
            // Over the lines the bar ends 2 below its buttons' foot (their reach to 48 dp), so Select All's 48 dp fits
            // between them and the card, with "N items found" where iOS has it.
            SheetBar(
                stringResource(R.string.ocr_title),
                height = if (previewing) PREVIEW_BAR_HEIGHT else SHEET_BAR_HEIGHT,
                centre = SHEET_BAR_CENTRE,
                titleStyle = sheetBarTitle(),
                centredOnly = true,
                leading = {
                    SheetButton(
                        stringResource(R.string.ocr_cancel),
                        sheetButtonText(),
                        glassDarkFill = SystemGlass,
                        onClick = close,
                    )
                },
                trailing = {
                    if (previewing) {
                        SheetButton(
                            stringResource(R.string.ocr_rescan),
                            sheetButtonText(),
                            glassDarkFill = SystemGlass,
                            onClick = actions.pickAgain,
                        )
                    }
                },
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (state.phase) {
                    OcrScanPhase.PICK_SOURCE ->
                        ImageSourcePicker(
                            title = stringResource(R.string.ocr_pick_title),
                            message = stringResource(R.string.ocr_pick_message),
                            accent = accent,
                            cameraTitle = stringResource(R.string.ocr_take_photo),
                            libraryTitle = stringResource(R.string.ocr_choose_library),
                            onCamera = actions.takePhoto.takeIf { cameraAvailable },
                            onLibrary = actions.chooseFromLibrary,
                        )
                    OcrScanPhase.PROCESSING -> Reading()
                    OcrScanPhase.PREVIEW ->
                        Preview(state.items, accent, actions) { names ->
                            actions.add(names)
                            close()
                        }
                    OcrScanPhase.NO_TEXT -> NoText(accent, actions.pickAgain)
                }
            }
            // Clear of the navigation bar (or, drawn in place, the home indicator it stands in for); under the lines, Add's
            // surface reaches down behind it.
            val clear = inPlace?.let { Modifier.height(it.bottomInset) } ?: Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars)
            Spacer(clear.fillMaxWidth().background(if (previewing) ClearlistTheme.colors.surface else Color.Transparent))
        }
    }
}

private val DETENTS = listOf(SheetDetent.Large)

/** "Reading text…" (iOS `processingView`): the spinner, 1.4 times its size, in the style's accent. */
@Composable
private fun Reading() {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(Modifier.size(28.dp), color = ClearlistTheme.colors.accent, strokeWidth = 3.dp)
        BasicText(stringResource(R.string.ocr_reading), style = appText(17f, SystemLabel.secondary()))
    }
}

/**
 * The lines read (iOS `previewView`): "N items found" with Select All or Deselect All over an inset-grouped card of
 * rows, each its circle (ticked in the list's colour), its emoji and its name; a tap leaves a line out or brings it
 * back. At the foot, on the style's surface under a hairline, "Add N Items" in the style's accent, or a grey "Select
 * Items to Add" that does nothing.
 */
@Composable
private fun Preview(
    items: ScannedListItems,
    accent: Color,
    actions: OcrScanActions,
    onAdd: (List<String>) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            item(key = "header", contentType = "header") { Header(items, actions.toggleAll) }
            itemsIndexed(items.lines, key = { index, line -> "$index/${line.name}" }, contentType = { _, _ -> "line" }) { index, line ->
                LineRow(
                    name = line.name,
                    emoji = line.emoji,
                    chosen = items.chosen[index],
                    accent = accent,
                    position = RowPlace.of(index, items.count),
                    modifier = Modifier.testTag(ocrLineTag(index)),
                ) { actions.toggle(index) }
            }
        }
        Column(Modifier.fillMaxWidth().background(colors.surface)) {
            Hairline()
            val count = items.selectedCount
            val shape = RoundedCornerShape(14.dp)
            val source = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp)
                    .fillMaxWidth()
                    .tactile(source)
                    .clip(shape)
                    .background(if (count == 0) tokens.system.gray3 else colors.accentFill, shape)
                    .clickable(source, ripple(), enabled = count > 0, role = Role.Button) { onAdd(items.selectedNames) }
                    .padding(vertical = 15.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    if (count == 0) stringResource(R.string.ocr_select_items) else pluralStringResource(R.plurals.ocr_add, count, count),
                    style = appText(17f, if (count == 0) Color.White else colors.onAccentFill, FontWeight.SemiBold),
                )
            }
        }
    }
}

/**
 * "N items found" and Select All or Deselect All, over the card, in the style's text colour. Select All takes the
 * header's whole 48 dp (iOS has 47 between the bar's buttons and the card), its words 2 below its middle, where iOS
 * centres them; the card is 3 lower than iOS's.
 */
@Composable
private fun Header(
    items: ScannedListItems,
    onToggleAll: () -> Unit,
) {
    val text = ClearlistTheme.colors.text
    Row(
        Modifier.fillMaxWidth().height(HEADER_HEIGHT).padding(start = GROUP_TEXT_INSET, end = GROUP_TEXT_INSET - HEADER_BUTTON_PADDING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            pluralStringResource(R.plurals.ocr_found, items.count, items.count),
            Modifier.weight(1f).padding(top = HEADER_TEXT_DROP).semantics { heading() },
            style = appText(13f, text, FontWeight.SemiBold),
        )
        Box(
            Modifier
                .fillMaxHeight()
                .clickable(role = Role.Button, onClick = onToggleAll)
                .padding(horizontal = HEADER_BUTTON_PADDING),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                stringResource(if (items.allSelected) R.string.ocr_deselect_all else R.string.ocr_select_all),
                Modifier.padding(top = HEADER_TEXT_DROP),
                style = appText(13f, text),
            )
        }
    }
}

/**
 * A line's row on the card: 52 tall at least, its circle (22 pt) 12 from the emoji (20 pt, none when the person chose
 * none) and the emoji 12 from the name (16 pt); a hairline below from the emoji's edge, unless it's the last. TalkBack
 * reads the name and whether it's chosen (iOS `accessibilityLabel(item.name)` with the selected trait).
 */
@Composable
private fun LineRow(
    name: String,
    emoji: String,
    chosen: Boolean,
    accent: Color,
    position: RowPlace,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val fill = if (tokens.style == ClearlistStyle.TINT) colors.field else colors.surface
    val separator = colors.separator
    val shape = position.shape(GROUP_RADIUS)
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = GROUP_CARD_INSET)
            .clip(shape)
            .background(fill, shape)
            .selectable(chosen, role = Role.Button, onClick = onToggle)
            .semantics { contentDescription = name }
            .drawBehind {
                if (position.hasRowBelow) {
                    val start = (GROUP_CARD_INSET + CIRCLE_WIDTH + ROW_SPACING).toPx()
                    val hairline = (1f / 3f).dp.toPx()
                    drawRect(
                        separator,
                        Offset(start, size.height - hairline),
                        Size(size.width - start - GROUP_CARD_INSET.toPx(), hairline),
                    )
                }
            }.heightIn(min = 52.dp)
            .padding(horizontal = GROUP_CARD_INSET, vertical = ROW_PADDING),
        horizontalArrangement = Arrangement.spacedBy(ROW_SPACING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // SF Symbols' 22-point circle is 26 wide; Material's glyph box is a little wider, and overhangs it.
        Box(Modifier.width(CIRCLE_WIDTH), contentAlignment = Alignment.Center) {
            Symbol(
                if (chosen) "checkmark.circle.fill" else "circle",
                22f,
                if (chosen) accent else tokens.system.gray3,
                Modifier.wrapContentSize(unbounded = true),
            )
        }
        BasicText(emoji, Modifier.clearAndSetSemantics {}, style = appText(20f, colors.text))
        BasicText(name, Modifier.weight(1f).clearAndSetSemantics {}, style = appText(16f, colors.text))
    }
}

/**
 * "No Text Found" (iOS `noTextView`): the text viewfinder, the advice, and Try Again as a prominent capsule in the
 * list's colour (`.borderedProminent.tint(accentColor)`), its label in the style's text colour as the app's foreground
 * style sets it. Ledger's list colours are its text colour, so iOS draws that label black on black (white on white in
 * dark), unreadable; where the two can't be told apart, Android draws it in the list colour's own ink.
 */
@Composable
private fun NoText(
    accent: Color,
    onTryAgain: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Symbol("text.viewfinder", 56f, SystemLabel.secondary())
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicText(
                stringResource(R.string.ocr_no_text),
                Modifier.semantics { heading() },
                style = appText(20f, SystemLabel.primary(), FontWeight.Bold),
            )
            BasicText(
                stringResource(R.string.ocr_no_text_message),
                style = appText(15f, SystemLabel.secondary()).copy(textAlign = TextAlign.Center),
            )
        }
        Box(
            Modifier
                .heightIn(min = PROMINENT_HEIGHT)
                .clip(CircleShape)
                .background(accent, CircleShape)
                .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onTryAgain)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            val ink = if (contrast(tokens.colors.text, accent) < MIN_LABEL_CONTRAST) tokens.onListColor else tokens.colors.text
            BasicText(stringResource(R.string.ocr_try_again), style = appText(17f, ink))
        }
    }
}

/** WCAG's contrast ratio between two colours (1 for the same colour, 21 for black on white). */
private fun contrast(
    a: Color,
    b: Color,
): Float {
    val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
    return (light + 0.05f) / (dark + 0.05f)
}

/** Below this a label can't be read on its capsule. */
private const val MIN_LABEL_CONTRAST = 1.5f

/** SwiftUI's `Divider`: a hairline in UIKit's separator colour. */
@Composable
private fun Hairline() {
    Box(Modifier.fillMaxWidth().height(Dp.Hairline).background(systemSeparator()))
}

/** A row's place in its card: which corners it rounds, and whether a hairline follows. */
private enum class RowPlace {
    ONLY,
    FIRST,
    MIDDLE,
    LAST,
    ;

    fun shape(radius: Dp): Shape =
        when (this) {
            ONLY -> RoundedCornerShape(radius)
            FIRST -> RoundedCornerShape(topStart = radius, topEnd = radius)
            MIDDLE -> RectangleShape
            LAST -> RoundedCornerShape(bottomStart = radius, bottomEnd = radius)
        }

    val hasRowBelow: Boolean get() = this == FIRST || this == MIDDLE

    companion object {
        fun of(
            index: Int,
            count: Int,
        ): RowPlace =
            when {
                count <= 1 -> ONLY
                index == 0 -> FIRST
                index == count - 1 -> LAST
                else -> MIDDLE
            }
    }
}

/** iOS 26's inset-grouped card: 16 in from the sides, 26 corners; its header and text 32 in. */
private val GROUP_CARD_INSET = 16.dp
private val GROUP_TEXT_INSET = 32.dp
private val GROUP_RADIUS = 26.dp

/**
 * The bar over the lines: 2 below its buttons' foot (their middle 37 down, 44 tall), so Rescan reaches 48 dp, its buttons
 * where they were.
 */
private val PREVIEW_BAR_HEIGHT = 61.dp

/**
 * The header's height (Select All's 48 dp target), the padding over its words (which sets them half that below its
 * middle), and the room Select All takes either side of its words.
 */
private val HEADER_HEIGHT = 48.dp
private val HEADER_TEXT_DROP = 4.dp
private val HEADER_BUTTON_PADDING = 8.dp

/** A row's circle column (22 pt's glyph box), the space between its parts, and its padding above and below. */
private val CIRCLE_WIDTH = 26.dp
private val ROW_SPACING = 12.dp
private val ROW_PADDING = 14.dp

/** A regular `.borderedProminent` capsule's height. */
private val PROMINENT_HEIGHT = 34.dp
