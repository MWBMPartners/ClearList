package com.mwbm.clearlist.feature.itemdetail

import android.net.Uri
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.QuantityFormat
import com.mwbm.clearlist.core.data.BuiltInNames
import com.mwbm.clearlist.core.data.detailBuiltIns
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.IosSwitch
import com.mwbm.clearlist.core.designsystem.component.LabelValueRow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSmartCapture
import com.mwbm.clearlist.core.designsystem.component.PersonAvatar
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SmartCapture
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.FontDesign
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.ItemDetail
import com.mwbm.clearlist.core.featureslogic.ItemStats
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.CaptureOrigin
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import com.mwbm.clearlist.core.designsystem.R as DesignR

/** What the sheet's controls do: the view model's writes. */
@Immutable
internal class ItemDetailActions(
    val setName: (String) -> Unit = {},
    val setEmoji: (String) -> Unit = {},
    val removeEmoji: () -> Unit = {},
    /** A photo came back from the system photo picker. */
    val addPhoto: (Uri) -> Unit = {},
    val removePhoto: () -> Unit = {},
    /** The Link section's field committed: the normalised https link, or null to remove it. */
    val setLink: (String?) -> Unit = {},
    /** "Check Price Now" tapped. */
    val checkPrice: () -> Unit = {},
    val increaseQuantity: () -> Unit = {},
    val decreaseQuantity: () -> Unit = {},
    val setUnit: (String) -> Unit = {},
    val setCategory: (AisleCategory) -> Unit = {},
    val setPriceText: (String) -> Unit = {},
    val setNotes: (String) -> Unit = {},
    /** "Who's getting it": the item to someone, or to nobody with null. */
    val assign: (AssignablePerson?) -> Unit = {},
    /** "Due" switched on or off. */
    val setDue: (Boolean) -> Unit = {},
    /** "Due by"'s date picked. */
    val setDueDate: (LocalDate) -> Unit = {},
    /** "Due by"'s time picked: the hour and minute. */
    val setDueTime: (Int, Int) -> Unit = { _, _ -> },
    val delete: () -> Unit = {},
    /** The sheet has closed (iOS `onDisappear`). */
    val dismissed: () -> Unit = {},
    /** The Plan section's writes (holiday plan M5), for an item in a trip. */
    val plan: PlanActions = PlanActions(),
    /** The detail editor's Save (V2 A12), with the app's names for the places it already has. */
    val saveDetail: (DetailDraft, Locale, BuiltInNames) -> Boolean = { _, _, _ -> false },
    val changeDetail: (String, DetailChange) -> Unit = { _, _ -> },
    val undoDetail: () -> Unit = {},
)

/**
 * Item Details (iOS `ItemDetailSheet`, ViewsItemDetailSheet.swift), a sheet over the list at the medium detent that
 * can be raised to large: "Item Details" with Done, the emoji tile and name, the photo, Details (amount, unit,
 * aisle, price), Purchase Intelligence, Notes, Info and Delete Item. A view-only list's item is shown but can't be
 * changed. The sheet closes by Done, by dragging it down or tapping above it, by Back, and by itself once the item
 * has gone; then [onDismiss] runs.
 */
@Composable
public fun ItemDetailSheet(
    viewModel: ItemDetailViewModel,
    onDismiss: () -> Unit,
    /**
     * Find on Map for a plan (iOS `PlaceSearchView`, pushed over the sheet): the page for [initialQuery], handing the place
     * found to `onPicked` and closing with `onBack`. The caller supplies it (the trip screens' module); empty by default.
     */
    planPlacePicker: @Composable (initialQuery: String, onPicked: (Place) -> Unit, onBack: () -> Unit) -> Unit = { _, _, _ -> },
    /** The item shows but can't be changed (iOS `forceReadOnly`: a trip the person can't edit, an archived one). */
    forceReadOnly: Boolean = false,
    /**
     * Opens with the name focused and all of it selected, so typing replaces it (iOS `startsRenaming`: Rename from the list's
     * long-press menu or the link toast, ViewsItemDetailSheet.swift:26, :208).
     */
    startsRenaming: Boolean = false,
    /**
     * Deletes the item with the list's own Undo toast (iOS `onDelete`; the swipe's way): true once it is deleted. Without it
     * (a trip's plan, which has no Undo) Delete Item asks first, as it always did.
     */
    deleteWithUndo: ((ListItem) -> Boolean)? = null,
) {
    viewModel.forceReadOnly = forceReadOnly
    val loaded by viewModel.state.collectAsStateWithLifecycle()
    val state = if (forceReadOnly) loaded.copy(forceReadOnly = true) else loaded
    val actions =
        remember(viewModel) {
            ItemDetailActions(
                setName = viewModel::setName,
                setEmoji = viewModel::setEmoji,
                removeEmoji = viewModel::removeEmoji,
                addPhoto = viewModel::addPhoto,
                removePhoto = viewModel::removePhoto,
                setLink = viewModel::setLink,
                checkPrice = viewModel::checkPrice,
                increaseQuantity = viewModel::increaseQuantity,
                decreaseQuantity = viewModel::decreaseQuantity,
                setUnit = viewModel::setUnit,
                setCategory = viewModel::setCategory,
                setPriceText = { viewModel.setPriceText(it) },
                setNotes = viewModel::setNotes,
                assign = viewModel::assign,
                setDue = viewModel::setDue,
                setDueDate = viewModel::setDueDate,
                setDueTime = viewModel::setDueTime,
                delete = viewModel::delete,
                dismissed = viewModel::dismissed,
                saveDetail = viewModel::saveDetail,
                changeDetail = viewModel::changeDetail,
                undoDetail = viewModel::undoDetail,
                plan =
                    PlanActions(
                        setDay = viewModel::setPlanDay,
                        setTimed = viewModel::setPlanTimed,
                        setStart = viewModel::setPlanStart,
                        setLength = viewModel::setPlanLength,
                        setEnd = viewModel::setPlanEnd,
                        setDuration = viewModel::setPlanDuration,
                        removePlace = { viewModel.setPlanPlace(null) },
                        setBookingRef = viewModel::setPlanBookingRef,
                        setCost = { text, currency -> viewModel.setPlanCost(text, currency) },
                    ),
            )
        }
    val places = viewModel.extras.takeIf { LocalSmartCapture.current != null }
    val whenWhere = viewModel.whenWhere.takeIf { LocalSmartCapture.current != null }
    val page = remember(whenWhere) { whenWhere?.let { ItemWhenWherePage(it, viewModel::setFacts) } }
    CompositionLocalProvider(LocalItemPlaces provides places, LocalItemWhenWhere provides page) {
        if (state.loaded) {
            ItemDetailSheet(
                state,
                actions,
                onDismiss,
                startsRenaming = startsRenaming,
                onDeleteWithUndo = deleteWithUndo?.let { delete -> { item -> delete(item) } },
                planPlacePicker = { query, onBack -> planPlacePicker(query, { viewModel.setPlanPlace(it) }, onBack) },
            )
        }
    }
}

/**
 * The sheet for [state]. The `initial…` arguments open it as screenshots need it: at a detent, with the emoji sheet
 * or the delete confirmation up.
 */
@Composable
internal fun ItemDetailSheet(
    state: ItemDetailState,
    actions: ItemDetailActions,
    onDismiss: () -> Unit,
    initialDetent: SheetDetent = SheetDetent.Medium,
    initialEmojiPicker: Boolean = false,
    initialDeleteConfirm: Boolean = false,
    startsRenaming: Boolean = false,
    onDeleteWithUndo: ((ListItem) -> Unit)? = null,
    planPlacePicker: @Composable (initialQuery: String, onBack: () -> Unit) -> Unit = { _, _ -> },
) {
    val sheet = rememberClearlistSheetState(DETENTS, initialDetent)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val dismissed by rememberUpdatedState(actions.dismissed)
    var finished by remember { mutableStateOf(false) }
    val finish: () -> Unit = {
        if (!finished) {
            finished = true
            dismissed()
            dismiss()
        }
    }
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            finish()
        }
    }
    // Deleted here or elsewhere, or its list has gone: the sheet goes too (iOS `dismiss()` when not available).
    LaunchedEffect(state.isGone) { if (state.isGone) close() }
    var picking by rememberSaveable { mutableStateOf(initialEmojiPicker) }
    var confirmingDelete by rememberSaveable { mutableStateOf(initialDeleteConfirm) }
    // Find on Map for a plan, pushed over the sheet's content (iOS `navigationDestination` of its place search).
    var placeQuery by rememberSaveable { mutableStateOf<String?>(null) }
    val list = state.list
    val item = state.item
    val accent = list?.let { ClearlistTheme.tokens.listBaseColor(it.accentColorHex) } ?: ClearlistTheme.colors.accent
    val background by animateColorAsState(sheetColor(sheet.currentDetent, ClearlistTheme.tokens.darkMode), label = "sheet")

    LocalSheetWindow.current.Show(sheet, finish, showsGrabber = true, containerColor = background) {
        val searching = placeQuery
        if (searching != null) {
            planPlacePicker(searching) { placeQuery = null }
            return@Show
        }
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(R.string.item_title),
                ITEM_BAR_HEIGHT,
                ITEM_BAR_CENTRE,
                trailing = { SheetButton(stringResource(R.string.item_done), appText(17f, accent, FontWeight.SemiBold), onClick = close) },
            )
            if (list != null && item != null) {
                ItemDetailContent(
                    item,
                    state,
                    accent,
                    actions,
                    onPickEmoji = { picking = true },
                    onDelete = {
                        if (onDeleteWithUndo == null) {
                            confirmingDelete = true
                        } else {
                            // The row goes at once and the list offers Undo (iOS `onDelete`): no question first.
                            if (!state.isReadOnly) onDeleteWithUndo(item)
                            close()
                        }
                    },
                    onFindPlace = { placeQuery = it },
                    startsRenaming = startsRenaming,
                )
            }
        }
    }
    if (picking && item != null) {
        EmojiPickerSheet(
            selected = state.shownEmoji.orEmpty(),
            onPick = actions.setEmoji,
            onRemove = actions.removeEmoji,
            onDismiss = { picking = false },
        )
    }
    if (confirmingDelete && item != null) {
        DeleteAlert(
            item.name,
            onConfirm = {
                if (!state.isReadOnly) actions.delete()
                close()
            },
            onDismiss = { confirmingDelete = false },
        )
    }
}

/** The sheet scrolling below its bar (iOS's `ScrollView` of sections, 24 apart, 16 in from the sides). */
@Composable
private fun ItemDetailContent(
    item: ListItem,
    state: ItemDetailState,
    accent: Color,
    actions: ItemDetailActions,
    onPickEmoji: () -> Unit,
    onDelete: () -> Unit,
    onFindPlace: (String) -> Unit,
    startsRenaming: Boolean,
) {
    val readOnly = state.isReadOnly
    val locale = LocalConfiguration.current.locales[0]
    Column(
        Modifier
            .fillMaxSize()
            // Outside the scroll, so the keyboard shortens the scrolling area (iOS's ScrollView ends at the keyboard) and
            // bringing the notes into view stops at the keyboard's top rather than under it.
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Header(item, state.shownEmoji, accent, readOnly, onPickEmoji, actions.setName, startsRenaming)
        PhotoSection(state.photo, accent, readOnly, actions.addPhoto, actions.removePhoto)
        // Not disabled for a view-only copy, which can still open and copy a link (iOS :100-102).
        LinkSection(
            item.link,
            state.linkPreview,
            state.linkPicture,
            accent,
            state.list?.let { ClearlistTheme.tokens.listColors(it.accentColorHex).ink } ?: accent,
            readOnly,
            actions.setLink,
            state.linkPrice,
            actions.checkPrice,
            locale,
            LocalItemDetailZone.current ?: ZoneId.systemDefault(),
        )
        if (state.isPlan) {
            // A plan has a day, a time, a place, a booking and a cost instead of an amount and an aisle (iOS :99-108).
            PlanDetailsSection(
                item,
                state,
                accent,
                readOnly,
                actions.plan,
                onFindPlace,
                LocalItemDetailZone.current ?: ZoneId.systemDefault(),
            )
        } else {
            DetailsSection(item, state.people, state.currencyCode, accent, readOnly, locale, actions)
            state.stats?.let { PurchaseIntelligence(it, state.currencyCode, locale) }
        }
        // ClearList V2's details, the same for every item (A12); the app fills the capture slot only while V2 is on.
        if (LocalSmartCapture.current != null) {
            val names =
                BuiltInNames(
                    price = stringResource(R.string.details_price_name),
                    link = stringResource(DesignR.string.details_link),
                    notes = stringResource(R.string.details_notes_name),
                    due = stringResource(R.string.details_due_name),
                    place = stringResource(DesignR.string.details_place),
                )
            ItemFactsSection(
                item,
                state.detailNames,
                state.currencyCode,
                accent,
                readOnly,
                locale,
                save = { actions.saveDetail(it, locale, names) },
                change = actions.changeDetail,
                builtIn = item.detailBuiltIns(names, state.currencyCode, state.isPlan),
                undo = actions.undoDetail,
            )
            val list = state.list
            LocalItemWhenWhere.current?.let { ItemWhenWhereSection(it, item, list, state.reminderRows, readOnly, accent) }
            val places = LocalItemPlaces.current
            if (places != null && list != null) ItemPlacesSection(list, item, places, readOnly)
            if (!readOnly) SmartCapture(CaptureOrigin.of(item), Modifier.fillMaxWidth(), titled = true)
        }
        NotesSection(item.notes, readOnly, actions.setNotes)
        InfoSection(item, locale)
        if (!readOnly) DeleteButton(onDelete)
    }
}

// Header (iOS `headerSection`, :198-234)

@Composable
private fun Header(
    item: ListItem,
    emoji: String?,
    accent: Color,
    readOnly: Boolean,
    onPickEmoji: () -> Unit,
    onNameChange: (String) -> Unit,
    startsRenaming: Boolean,
) {
    val tokens = ClearlistTheme.tokens
    val label = stringResource(if (emoji == null) R.string.item_add_emoji else R.string.item_change_emoji)
    val none = stringResource(R.string.item_emoji_none)
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .testTag(ITEM_EMOJI_TAG)
                .clickable(enabled = !readOnly, interactionSource = null, indication = null, role = Role.Button, onClick = onPickEmoji)
                .clearAndSetSemantics {
                    contentDescription = label
                    stateDescription = emoji ?: none
                    role = Role.Button
                    if (readOnly) disabled() else onClick { true.also { onPickEmoji() } }
                },
        ) {
            Box(
                Modifier.size(76.dp).background(accent.copy(alpha = 0.12f), RoundedCornerShape(20.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (emoji != null) {
                    BasicText(emoji, style = appText(52f, tokens.colors.text))
                } else {
                    Symbol("face.smiling", 30f, accent)
                }
            }
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .offset(4.dp, 4.dp)
                    .background(tokens.colors.surface, CircleShape),
            ) { Symbol(if (emoji == null) "plus.circle.fill" else "pencil.circle.fill", 20f, accent) }
        }
        NameField(item.name, readOnly, accent, startsRenaming, onNameChange)
    }
}

/**
 * The name (iOS `TextField("Item name")`, 24 bold, centred) with a pencil right after it (ViewsItemDetailSheet.swift:265-282):
 * stored as it's typed. While it's being edited the field keeps what's typed; otherwise it follows the stored name, as a
 * collaborator may rename the item meanwhile. The field is as wide as its text (up to the row), so the name and the pencil
 * sit together, centred. The pencil (`item-name-edit`, "Rename"; none when view-only) focuses the name and selects all of
 * it; [startsRenaming] does the same once the sheet has settled (iOS `beginRenaming`, :290-300).
 */
@Composable
private fun NameField(
    stored: String,
    readOnly: Boolean,
    accent: Color,
    startsRenaming: Boolean,
    onChange: (String) -> Unit,
) {
    val labels = systemLabels()
    val focus = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    var value by remember { mutableStateOf(TextFieldValue(stored, TextRange(stored.length))) }
    var focused by remember { mutableStateOf(false) }
    var renames by remember { mutableIntStateOf(0) }
    LaunchedEffect(stored) { if (!focused && value.text != stored) value = TextFieldValue(stored, TextRange(stored.length)) }
    LaunchedEffect(Unit) {
        if (startsRenaming) {
            delay(SHEET_SETTLE_MILLIS)
            renames++
        }
    }
    LaunchedEffect(renames) {
        if (renames > 0 && !readOnly) {
            focusRequester.requestFocus()
            value = value.copy(selection = TextRange(0, value.text.length))
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            value,
            { new ->
                val changed = new.text != value.text
                value = new
                if (changed) onChange(new.text)
            },
            Modifier.weight(1f, fill = false).focusRequester(focusRequester).onFocusChanged { focused = it.isFocused },
            enabled = !readOnly,
            textStyle = appText(24f, labels.primary, FontWeight.Bold).copy(textAlign = TextAlign.Center),
            // A long name shows in full over up to three lines, as iOS's (a one-line field cut "…4 x 415g" off, FL2-L2).
            singleLine = false,
            minLines = 1,
            maxLines = NAME_MAX_LINES,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions =
                androidx.compose.foundation.text
                    .KeyboardActions(onDone = { focus.clearFocus() }),
            cursorBrush = SolidColor(ClearlistTheme.colors.accent),
            decorationBox = { field ->
                Box(contentAlignment = Alignment.Center) {
                    if (value.text.isEmpty()) {
                        BasicText(
                            stringResource(R.string.item_name_placeholder),
                            style =
                                appText(
                                    24f,
                                    ClearlistTheme.tokens.system.placeholder,
                                    FontWeight.Bold,
                                ).copy(textAlign = TextAlign.Center),
                        )
                    }
                    field()
                }
            },
        )
        if (!readOnly) {
            val rename = stringResource(R.string.item_rename)
            Box(
                Modifier
                    .padding(start = 8.dp)
                    .size(MinTouch)
                    .testTag(ITEM_NAME_EDIT_TAG)
                    .clickable(interactionSource = null, indication = null, role = Role.Button) { renames++ }
                    .semantics { contentDescription = rename },
                contentAlignment = Alignment.Center,
            ) { Symbol("pencil", 16f, accent) }
        }
    }
}

// Photo (iOS `photoSection`, :238-293)

/** The item's photo 200 tall with ✕ "Remove Photo", or "📷 Add Photo", which opens the system photo picker. */
@Composable
private fun PhotoSection(
    photo: ItemPhotoImage?,
    accent: Color,
    readOnly: Boolean,
    onPicked: (Uri) -> Unit,
    onRemove: () -> Unit,
) {
    val picked by rememberUpdatedState(onPicked)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(picked) }
    if (photo != null) {
        val shape = RoundedCornerShape(14.dp)
        Box(Modifier.fillMaxWidth().height(200.dp)) {
            PhotoImage(photo, Modifier.fillMaxSize().clip(shape).background(ClearlistTheme.colors.field, shape))
            val remove = stringResource(R.string.item_remove_photo)
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(2.dp)
                    .size(44.dp)
                    .clickable(enabled = !readOnly, interactionSource = null, indication = null, role = Role.Button, onClick = onRemove)
                    .semantics { contentDescription = remove },
                contentAlignment = Alignment.Center,
            ) {
                Symbol(
                    "xmark.circle.fill",
                    24f,
                    Color.White,
                    Modifier.shadow(
                        4.dp,
                        CircleShape,
                        ambientColor = Color.Black.copy(alpha = 0.33f),
                        spotColor = Color.Black.copy(alpha = 0.33f),
                    ),
                )
            }
        }
    } else {
        val shape = RoundedCornerShape(12.dp)
        Row(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(accent.copy(alpha = 0.08f), shape)
                .clickable(enabled = !readOnly, role = Role.Button) {
                    launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }.padding(vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol("camera.fill", 15f, accent)
            BasicText(stringResource(R.string.item_add_photo), style = appText(15f, accent, FontWeight.Medium))
        }
    }
}

/** The image loader the photo draws with: Coil's app-wide one, or a test's that loads at once. */
internal val LocalPhotoImageLoader: ProvidableCompositionLocal<ImageLoader?> = staticCompositionLocalOf { null }

/** The photo, filling its frame (iOS `scaledToFill`), decoded off the main thread at the size it's drawn. */
@Composable
private fun PhotoImage(
    photo: ItemPhotoImage,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val loader = LocalPhotoImageLoader.current ?: SingletonImageLoader.get(context)
    val request = remember(photo, context) { ImageRequest.Builder(context).data(photo.jpeg).build() }
    AsyncImage(request, contentDescription = null, imageLoader = loader, modifier = modifier, contentScale = ContentScale.Crop)
}

// Details (iOS `quickDetailsSection`, :378-494)

@Composable
private fun DetailsSection(
    item: ListItem,
    people: List<AssignablePerson>,
    currencyCode: String,
    accent: Color,
    readOnly: Boolean,
    locale: Locale,
    actions: ItemDetailActions,
) {
    val labels = systemLabels()
    Section(stringResource(R.string.item_details)) {
        Card(Arrangement.spacedBy(12.dp)) {
            // No lines under these, as iOS draws none before Quantity's.
            if (people.isNotEmpty()) AssigneeRow(item, people, readOnly, actions.assign)
            DueRow(item, accent, readOnly, locale, actions)
            QuantityRow(item, accent, readOnly, locale, actions)
            Divider()
            val units = ItemDetail.unitOptions(item.unit)
            PickerRow(
                stringResource(R.string.item_unit),
                units.map { it.label },
                selectedIndex = units.indexOfFirst { it.tag == item.unit },
                enabled = !readOnly,
            ) { actions.setUnit(units[it].tag) }
            Divider()
            val categories = AisleCategory.entries
            val categoryOption = R.string.item_category_option
            PickerRow(
                stringResource(R.string.item_category),
                categories.map { stringResource(categoryOption, it.emoji, it.displayName) },
                selectedIndex = categories.indexOf(item.category),
                enabled = !readOnly,
            ) { actions.setCategory(categories[it]) }
            Divider()
            LabelValueRow(Modifier.fillMaxWidth(), label = { RowLabel(stringResource(R.string.item_estimated_price)) }) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicText(CurrencyFormat.symbol(currencyCode, locale), style = systemText(labels.secondary))
                    PriceField(item.estimatedPrice, readOnly, locale, actions.setPriceText)
                }
            }
        }
    }
}

/**
 * "Who's getting it" (iOS `assigneeRow`, ViewsItemDetailSheet.swift:413-454): whose it is, their 22 avatar and name
 * ("You" for the user's own), or "Nobody yet", with ⌃⌄; a tap opens everyone, a tick on whoever has it, and Nobody
 * once it's someone's. Off on a view-only copy.
 */
@Composable
private fun AssigneeRow(
    item: ListItem,
    people: List<AssignablePerson>,
    readOnly: Boolean,
    onAssign: (AssignablePerson?) -> Unit,
) {
    val labels = systemLabels()
    val tokens = ClearlistTheme.tokens
    val haptics = rememberClearlistHaptics()
    val current = item.assigneeKey?.let { key -> people.firstOrNull { it.id == key } }
    var open by remember { mutableStateOf(false) }
    val pick: (AssignablePerson?) -> Unit = { person ->
        open = false
        // Giving it out plays the light haptic (iOS `assign`).
        haptics(ClearlistHaptic.LIGHT)
        onAssign(person)
    }
    LabelValueRow(Modifier.fillMaxWidth(), label = { RowLabel(stringResource(R.string.item_whos_getting_it)) }) {
        Box {
            Row(
                Modifier
                    .heightIn(min = 44.dp)
                    .testTag("item-assignee")
                    .clickable(enabled = !readOnly, interactionSource = null, indication = null, role = Role.DropdownList) { open = true },
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (current != null) {
                    PersonAvatar(current, 22.dp)
                    BasicText(current.displayName, style = appText(15f, labels.primary, FontWeight.Medium), maxLines = 1)
                } else {
                    BasicText(
                        stringResource(R.string.item_nobody_yet),
                        style = appText(15f, labels.secondary, FontWeight.Medium),
                        maxLines = 1,
                    )
                }
                Symbol("chevron.up.chevron.down", 11f, labels.secondary)
            }
            DropdownMenu(
                expanded = open,
                onDismissRequest = { open = false },
                shape = RoundedCornerShape(14.dp),
                containerColor = tokens.colors.surface,
            ) {
                people.forEach { person ->
                    DropdownMenuItem(
                        text = { BasicText(person.displayName, style = systemText(tokens.colors.text), maxLines = 1) },
                        onClick = { pick(person) },
                        trailingIcon = if (current?.id == person.id) ({ Symbol("checkmark", 17f, tokens.colors.text) }) else null,
                        modifier = Modifier.semantics { selected = current?.id == person.id },
                    )
                }
                if (current != null) {
                    val red = tokens.system.red
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { BasicText(stringResource(R.string.item_assign_nobody), style = systemText(red), maxLines = 1) },
                        onClick = { pick(null) },
                        trailingIcon = { Symbol("person.slash", 17f, red) },
                    )
                }
            }
        }
    }
}

/**
 * "Due" (iOS `dueRow`, ViewsItemDetailSheet.swift:377-406) with iOS 26's switch in the list's colour, the row reading
 * as the switch (`item-due-toggle`); on, "Due by" with the date and the time in the capsules of iOS's compact date
 * picker, each opening Android's picker for it. Nothing changes on a view-only copy.
 */
@Composable
private fun DueRow(
    item: ListItem,
    accent: Color,
    readOnly: Boolean,
    locale: Locale,
    actions: ItemDetailActions,
) {
    val due = item.dueDate
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LabelValueRow(
            Modifier
                .fillMaxWidth()
                .testTag(ITEM_DUE_TOGGLE_TAG)
                .toggleable(
                    value = due != null,
                    enabled = !readOnly,
                    role = Role.Switch,
                    interactionSource = null,
                    indication = null,
                    onValueChange = actions.setDue,
                ),
            label = { RowLabel(stringResource(R.string.item_due)) },
        ) { IosSwitch(due != null, tint = accent) }
        if (due != null) DueByRow(due, accent, readOnly, locale, actions)
    }
}

/** "Due by", then the date ("30 Oct 2026") and the time ("09:00") as iOS's compact date picker shows them. */
@Composable
private fun DueByRow(
    due: Instant,
    accent: Color,
    readOnly: Boolean,
    locale: Locale,
    actions: ItemDetailActions,
) {
    val zone = LocalItemDetailZone.current ?: ZoneId.systemDefault()
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    var picking by remember { mutableStateOf<DuePart?>(null) }
    LabelValueRow(Modifier.fillMaxWidth(), lineHeight = DUE_BY_HEIGHT, label = { RowLabel(stringResource(R.string.item_due_by)) }) {
        Row(horizontalArrangement = Arrangement.spacedBy(DUE_PILL_GAP), verticalAlignment = Alignment.CenterVertically) {
            DuePill(ItemDetail.dueDateText(due, zone, locale), enabled = !readOnly) { picking = DuePart.DATE }
            DuePill(ItemDetail.dueTimeText(due, zone, locale, use24Hour), enabled = !readOnly) { picking = DuePart.TIME }
        }
    }
    when (picking) {
        DuePart.DATE ->
            DueDateDialog(due, zone, accent, onDismiss = { picking = null }) { date ->
                picking = null
                actions.setDueDate(date)
            }
        DuePart.TIME ->
            DueTimeDialog(due, zone, accent, use24Hour, onDismiss = { picking = null }) { hour, minute ->
                picking = null
                actions.setDueTime(hour, minute)
            }
        null -> Unit
    }
}

private enum class DuePart { DATE, TIME }

/** A capsule of iOS's compact date picker: the value in the body font, on the card darkened (12% black, 11% white in dark). */
@Composable
internal fun DuePill(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val fill = if (ClearlistTheme.tokens.darkMode) Color.White.copy(alpha = 0.11f) else Color.Black.copy(alpha = 0.12f)
    Box(
        Modifier
            .requiredHeight(DUE_PILL_HEIGHT)
            .clip(CircleShape)
            .background(fill, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = DUE_PILL_PADDING),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(text, style = systemText(systemLabels().primary), maxLines = 1)
    }
}

/** Android's date picker for "Due by", in the list's colour: the day picked keeps the time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DueDateDialog(
    due: Instant,
    zone: ZoneId,
    accent: Color,
    onDismiss: () -> Unit,
    onPick: (LocalDate) -> Unit,
) {
    val day = due.atZone(zone).toLocalDate()
    val state = rememberDatePickerState(initialSelectedDateMillis = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton({
                val picked = state.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                if (picked == null || picked == day) onDismiss() else onPick(picked)
            }) { Text(stringResource(android.R.string.ok), color = accent) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.item_cancel), color = accent) } },
    ) {
        DatePicker(
            state,
            colors =
                DatePickerDefaults.colors(
                    selectedDayContainerColor = accent,
                    todayDateBorderColor = accent,
                    todayContentColor = accent,
                    selectedYearContainerColor = accent,
                ),
        )
    }
}

/** Android's time picker for "Due by", on the device's 12- or 24-hour clock, in the list's colour: the time picked keeps the day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DueTimeDialog(
    due: Instant,
    zone: ZoneId,
    accent: Color,
    use24Hour: Boolean,
    onDismiss: () -> Unit,
    onPick: (Int, Int) -> Unit,
) {
    val time = due.atZone(zone).toLocalTime()
    val state = rememberTimePickerState(initialHour = time.hour, initialMinute = time.minute, is24Hour = use24Hour)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton({ onPick(state.hour, state.minute) }) { Text(stringResource(android.R.string.ok), color = accent) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.item_cancel), color = accent) } },
        text = {
            TimePicker(
                state,
                colors =
                    TimePickerDefaults.colors(
                        selectorColor = accent,
                        timeSelectorSelectedContainerColor = accent.copy(alpha = 0.16f),
                        periodSelectorSelectedContainerColor = accent.copy(alpha = 0.16f),
                    ),
            )
        },
    )
}

/** "Quantity" with − and + (28, the list's colour; − grey and off at nothing) around the amount, 20 bold rounded. */
@Composable
private fun QuantityRow(
    item: ListItem,
    accent: Color,
    readOnly: Boolean,
    locale: Locale,
    actions: ItemDetailActions,
) {
    val labels = systemLabels()
    val canDecrease = ItemDetail.canDecrease(item.quantity)
    LabelValueRow(Modifier.fillMaxWidth(), label = { RowLabel(stringResource(R.string.item_quantity)) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepperButton(
                "minus.circle.fill",
                stringResource(R.string.item_decrease_quantity),
                if (canDecrease) accent else ClearlistTheme.tokens.system.gray4,
                enabled = canDecrease && !readOnly,
                onClick = actions.decreaseQuantity,
            )
            BasicText(
                QuantityFormat.number(item.quantity, locale),
                Modifier.widthIn(min = 44.dp),
                style =
                    appText(20f, labels.primary, FontWeight.Bold, FontDesign.ROUNDED)
                        .copy(fontFeatureSettings = AppFont.TABULAR_DIGITS, textAlign = TextAlign.Center),
                maxLines = 1,
            )
            StepperButton(
                "plus.circle.fill",
                stringResource(R.string.item_increase_quantity),
                accent,
                enabled = !readOnly,
                onClick = actions.increaseQuantity,
            )
        }
    }
}

@Composable
internal fun StepperButton(
    symbol: String,
    label: String,
    tint: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(44.dp)
            .clickable(enabled = enabled, interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Symbol(symbol, 28f, tint) }
}

/**
 * A row with a menu picker (iOS `Picker` in a details row, iOS 26's menu style): the label, then the choice in the
 * text colour with ⌃⌄; a tap opens the options with the chosen one ticked.
 */
@Composable
internal fun PickerRow(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    enabled: Boolean,
    tag: String? = null,
    onSelect: (Int) -> Unit,
) {
    val labels = systemLabels()
    val tokens = ClearlistTheme.tokens
    var open by remember { mutableStateOf(false) }
    LabelValueRow(
        Modifier
            .fillMaxWidth()
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .semantics(mergeDescendants = true) {},
        label = { RowLabel(label) },
    ) {
        Box {
            Row(
                Modifier
                    .heightIn(min = PICKER_MIN_HEIGHT)
                    .clickable(enabled = enabled, interactionSource = null, indication = null, role = Role.DropdownList) { open = true },
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    options.getOrElse(selectedIndex) { "" },
                    Modifier.widthIn(max = 220.dp),
                    style = systemText(labels.primary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Symbol("chevron.up.chevron.down", 12f, labels.secondary)
            }
            DropdownMenu(
                expanded = open,
                onDismissRequest = { open = false },
                shape = RoundedCornerShape(14.dp),
                containerColor = tokens.colors.surface,
            ) {
                options.forEachIndexed { index, option ->
                    DropdownMenuItem(
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                                    if (index == selectedIndex) Symbol("checkmark", 14f, tokens.colors.text)
                                }
                                BasicText(option, style = systemText(tokens.colors.text), maxLines = 1)
                            }
                        },
                        onClick = {
                            open = false
                            if (index != selectedIndex) onSelect(index)
                        },
                        modifier = Modifier.semantics { selected = index == selectedIndex },
                    )
                }
            }
        }
    }
}

/**
 * The price (iOS `TextField("0.00")` on the decimal pad, at least 70 wide and wider for a longer price, trailing): opened
 * with the stored price, then every change goes to [onChange], which keeps what parses.
 */
@Composable
private fun PriceField(
    price: Double?,
    readOnly: Boolean,
    locale: Locale,
    onChange: (String) -> Unit,
) {
    val labels = systemLabels()
    val label = stringResource(R.string.item_estimated_price)
    var text by rememberSaveable { mutableStateOf(ItemDetail.priceText(price, locale)) }
    val style = systemText(labels.primary).copy(textAlign = TextAlign.End)
    // iOS's 70 points fit "0.00" at its fixed size; Android's text grows with the font size, and "0.00" split across
    // two lines at the largest (M14a device check), so the field's least width grows as its text does, and a longer
    // price widens it rather than being cut off (iOS `.frame(minWidth: 70)`). It is as wide as that and no wider: left
    // to its own width the field took the whole row and split the label's words ("Estimated") at the largest font.
    val density = LocalDensity.current
    val grows = with(density) { style.fontSize.toPx() / (style.fontSize.value * density.density) }.coerceAtLeast(1f)
    BasicTextField(
        text,
        { new ->
            if (new != text) {
                text = new
                onChange(new)
            }
        },
        Modifier
            .widthIn(min = PRICE_FIELD_WIDTH * grows)
            .width(IntrinsicSize.Max)
            // The label is a sibling text, so a screen reader read the field as "0.00" (FL2-L3).
            .semantics { contentDescription = label },
        enabled = !readOnly,
        textStyle = style,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        cursorBrush = SolidColor(ClearlistTheme.colors.accent),
        decorationBox = { field ->
            Box(contentAlignment = Alignment.CenterEnd) {
                if (text.isEmpty()) {
                    BasicText(
                        stringResource(R.string.item_price_placeholder),
                        // The field is named by its label above; the placeholder isn't read again after it.
                        Modifier.semantics { hideFromAccessibility() },
                        style = systemText(ClearlistTheme.tokens.system.placeholder).copy(textAlign = TextAlign.End),
                        maxLines = 1,
                    )
                }
                field()
            }
        },
    )
}

// Price History (iOS `purchaseIntelligenceSection`, :578-605)

@Composable
private fun PurchaseIntelligence(
    stats: ItemStats,
    currencyCode: String,
    locale: Locale,
) {
    fun money(value: Double) = CurrencyFormat.asCurrency(value, currencyCode, locale)
    Section(stringResource(R.string.item_price_history)) {
        Card(Arrangement.spacedBy(12.dp)) {
            StatRow(stringResource(R.string.item_avg_price), money(stats.averagePrice))
            Divider()
            StatRow(
                stringResource(R.string.item_price_range),
                stringResource(R.string.item_price_range_value, money(stats.minPrice), money(stats.maxPrice)),
            )
            Divider()
            StatRow(stringResource(R.string.item_times_purchased), stats.purchaseCount.toString())
            Divider()
            StatRow(stringResource(R.string.item_total_spend), money(stats.totalSpend))
            stats.cheapestStore?.let {
                Divider()
                StatRow(stringResource(R.string.item_cheapest_at), it)
            }
            ItemDetail.purchaseIntervalDays(stats.averageDaysBetween)?.let {
                Divider()
                StatRow(stringResource(R.string.item_buy_every), pluralStringResource(R.plurals.buy_every_days, it, it))
            }
        }
    }
}

@Composable
private fun StatRow(
    label: String,
    value: String,
) {
    val labels = systemLabels()
    LabelValueRow(Modifier.fillMaxWidth(), label = { BasicText(label, style = appText(14f, labels.secondary)) }) {
        BasicText(value, style = appText(14f, labels.primary, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// Notes (iOS `notesSection`, :537-550)

/**
 * "Add a note…", three lines tall and growing without a cap (iOS `.lineLimit(3...)`, :550); follows the stored notes
 * while it isn't being edited. While it has focus the caret is kept in view above the keyboard: it is brought into
 * view when the field gains focus and whenever the selection, the text, the keyboard's height or the field's size
 * change (iOS keeps the field's bottom in view with `scrollNotesIntoView`, ViewsItemDetailSheet.swift:131-138;
 * following the caret keeps that bottom in view while typing at the end and lets a long note be edited anywhere),
 * as `imePadding` on the sheet's column leaves the room. The keyboard's height is read inside the effect, so
 * the keyboard's animation doesn't recompose the field. Android's scroll animation already follows the system's
 * animation scale.
 */
@Composable
private fun NotesSection(
    notes: String?,
    readOnly: Boolean,
    onChange: (String) -> Unit,
) {
    val labels = systemLabels()
    val stored = notes.orEmpty()
    var value by remember { mutableStateOf(TextFieldValue(stored, TextRange(stored.length))) }
    var focused by remember { mutableStateOf(false) }
    val bringIntoView = remember { BringIntoViewRequester() }
    var fieldSize by remember { mutableStateOf(IntSize.Zero) }
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    LaunchedEffect(focused) {
        if (!focused) return@LaunchedEffect
        val inset = with(density) { NOTES_PADDING.toPx() }
        val margin = with(density) { NOTES_CARET_MARGIN.toPx() }
        snapshotFlow { CaretView(value.selection.end, value.text, fieldSize, textLayout, ime.getBottom(density)) }
            .collectLatest { view ->
                val layout = view.layout
                if (layout != null && view.size.height > 0) {
                    val caret = layout.getCursorRect(view.offset.coerceIn(0, layout.layoutInput.text.length))
                    // The text sits inside the field's padding; the requester is on the field itself.
                    bringIntoView.bringIntoView(caret.translate(inset, inset).inflate(margin))
                }
            }
    }
    LaunchedEffect(stored) { if (!focused && value.text != stored) value = TextFieldValue(stored, TextRange(stored.length)) }
    val shape = RoundedCornerShape(14.dp)
    Section(stringResource(R.string.item_notes)) {
        BasicTextField(
            value,
            { new ->
                val changed = new.text != value.text
                value = new
                if (changed) onChange(new.text)
            },
            Modifier
                .fillMaxWidth()
                .testTag(ITEM_NOTES_TAG)
                .bringIntoViewRequester(bringIntoView)
                .onSizeChanged { fieldSize = it }
                .background(ClearlistTheme.colors.field, shape)
                .padding(NOTES_PADDING)
                .onFocusChanged { focused = it.isFocused },
            enabled = !readOnly,
            textStyle = appText(15f, labels.primary),
            onTextLayout = { textLayout = it },
            minLines = 3,
            cursorBrush = SolidColor(ClearlistTheme.colors.accent),
            decorationBox = { field ->
                Box {
                    if (value.text.isEmpty()) {
                        BasicText(
                            stringResource(R.string.item_notes_placeholder),
                            style = appText(15f, ClearlistTheme.tokens.system.placeholder),
                        )
                    }
                    field()
                }
            },
        )
    }
}

/** The notes field's testTag (iOS `.accessibilityIdentifier("item-notes")`). */
internal const val ITEM_NOTES_TAG = "item-notes"

/** The padding inside the notes field (iOS `.padding(16)`, :561). */
private val NOTES_PADDING = 16.dp

/** How far past the caret's line stays in view: a little of the lines above and below it. */
private val NOTES_CARET_MARGIN = 12.dp

/** What decides where the notes field's caret must be seen: the caret, the text laid out, the field and the keyboard. */
private data class CaretView(
    val offset: Int,
    val text: String,
    val size: IntSize,
    val layout: TextLayoutResult?,
    val keyboard: Int,
)

// Info (iOS `metadataSection`, :554-582)

/**
 * The zone Info's dates and a plan's zone footer are read in; fixed in screenshots and tests. Not provided, the phone's zone is read
 * each time (a static default would be read once and miss a change of the system's zone).
 */
internal val LocalItemDetailZone: ProvidableCompositionLocal<ZoneId?> = staticCompositionLocalOf { null }

/** Created, Collected (once it is) and Added by (on a shared list), 13 in secondary (tertiary was too faint). */
@Composable
private fun InfoSection(
    item: ListItem,
    locale: Locale,
) {
    val zone = LocalItemDetailZone.current ?: ZoneId.systemDefault()
    Section(stringResource(R.string.item_info)) {
        Card(Arrangement.spacedBy(8.dp)) {
            InfoRow(stringResource(R.string.item_created), ItemDetail.infoDate(item.createdAt, zone, locale))
            item.checkedAt?.let { InfoRow(stringResource(R.string.item_collected), ItemDetail.infoDate(it, zone, locale)) }
            item.addedBy?.let { InfoRow(stringResource(R.string.item_added_by), it) }
        }
    }
}

@Composable
private fun InfoRow(
    label: String,
    value: String,
) {
    val labels = systemLabels()
    LabelValueRow(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
        },
        label = { BasicText(label, style = appText(13f, labels.secondary)) },
    ) {
        BasicText(value, style = appText(13f, labels.secondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// Delete (iOS `deleteSection`, :586-596, and the confirmation, :149-161)

@Composable
private fun DeleteButton(onClick: () -> Unit) {
    val red = ClearlistTheme.tokens.system.red
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ClearlistTheme.colors.field, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("trash", 15f, red)
        BasicText(stringResource(R.string.item_delete), style = appText(15f, red, FontWeight.Medium))
    }
}

/** `Delete "{name}"?` with "Delete Item" (red) and Cancel (iOS's confirmation dialog). */
@Composable
private fun DeleteAlert(
    name: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val red = ClearlistTheme.tokens.system.red
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.item_delete_title, name)) },
        confirmButton = {
            TextButton({
                onDismiss()
                onConfirm()
            }) { Text(stringResource(R.string.item_delete), color = red) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.item_cancel)) } },
    )
}

// Building blocks

/** A titled section (iOS `sectionHeader`: 13 semibold, upper case, secondary, 6 above its card). */
@Composable
internal fun Section(
    title: String,
    content: @Composable () -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    Column(Modifier.fillMaxWidth()) {
        BasicText(
            title.uppercase(locale),
            Modifier.fillMaxWidth().padding(bottom = 6.dp).semantics { heading() },
            style = appText(13f, systemLabels().secondary, FontWeight.SemiBold),
        )
        content()
    }
}

/** A details card: the field colour, 14 corners, 16 in. */
@Composable
internal fun Card(
    arrangement: Arrangement.Vertical,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().background(ClearlistTheme.colors.field, shape).padding(16.dp),
        verticalArrangement = arrangement,
        content = content,
    )
}

/** A row's label: 15, secondary. */
@Composable
internal fun RowLabel(text: String) {
    BasicText(text, style = appText(15f, systemLabels().secondary))
}

/** SwiftUI's `Divider()`: a hairline in the separator colour. */
@Composable
internal fun Divider() {
    val color = ClearlistTheme.colors.separator
    Spacer(
        Modifier.fillMaxWidth().height(1.dp).drawBehind {
            val hairline = (1f / 3f).dp.toPx()
            drawRect(color, Offset(0f, (size.height - hairline) / 2), Size(size.width, hairline))
        },
    )
}

/** Text iOS sets without a font of its own: the system body (SF Pro 17 there, the platform sans here). */
@Composable
internal fun systemText(color: Color) = AppFont.app(com.mwbm.clearlist.core.designsystem.ClearlistStyle.NATIVE, 17f).copy(color = color)

/**
 * UIKit's label colours (`.primary`, `.secondary`, `.tertiary`), which iOS draws this sheet's text in whatever the
 * style; measured on the iOS 26.2 simulator's captures (docs/ios-reference/components/item-*.png).
 */
@Immutable
internal class SystemLabels(
    val primary: Color,
    val secondary: Color,
    val tertiary: Color,
)

private val LightLabels = SystemLabels(Color.Black, Color(0xFF75757C), Color(0xFFBBBBC1))
private val DarkLabels = SystemLabels(Color.White, Color(0xFF94949A), Color(0xFF65656A))

@Composable
internal fun systemLabels(): SystemLabels = if (ClearlistTheme.tokens.darkMode) DarkLabels else LightLabels

/**
 * The sheet's own background, as iOS 26 draws a sheet without one: glass at the medium detent (measured over the
 * dimmed list: #ECECEC, #1E1E1E in dark) and opaque at large (#FFFFFF, #1C1C1E).
 */
internal fun sheetColor(
    detent: SheetDetent,
    dark: Boolean,
): Color =
    when {
        detent == SheetDetent.Large -> if (dark) Color(0xFF1C1C1E) else Color.White
        else -> if (dark) Color(0xFF1E1E1E) else Color(0xFFECECEC)
    }

private val DETENTS = listOf(SheetDetent.Medium, SheetDetent.Large)

/** An iOS 26 menu picker's label: about 29 tall, so its row stands taller than its text (item-*.png). */
private val PICKER_MIN_HEIGHT = 29.dp

/** iOS's price field's least width, `.frame(minWidth: 70)` (ViewsItemDetailSheet.swift:557), at font scale 1.0. */
private val PRICE_FIELD_WIDTH = 70.dp

/** A long item name takes up to three lines (iOS `lineLimit(1...3)`). */
private const val NAME_MAX_LINES = 3

/** iOS 26's bar at the medium detent: content 66 below the sheet's top, the title and Done 37 down (item-*.png). */
private val ITEM_BAR_HEIGHT = 66.dp
private val ITEM_BAR_CENTRE = 37.dp

/** iOS's accessibility identifier for the emoji tile. */
internal const val ITEM_EMOJI_TAG: String = "item-emoji"

/** The pencil beside the name (iOS `item-name-edit`, ViewsItemDetailSheet.swift:295). */
internal const val ITEM_NAME_EDIT_TAG: String = "item-name-edit"

/** How long the sheet gets to settle before a rename request focuses the name (iOS waits 800 ms, :205). */
private const val SHEET_SETTLE_MILLIS = 400L

/** iOS's accessibility identifier for the Due switch. */
internal const val ITEM_DUE_TOGGLE_TAG: String = "item-due-toggle"

/**
 * iOS 26's compact date picker (due-item-*.png, the medium sheet's ≈0.96 scale taken out): its row about 34 tall, the
 * capsules 36 tall, 11 in at the sides and 5 apart.
 */
private val DUE_BY_HEIGHT = 34.dp
internal val DUE_PILL_HEIGHT = 36.dp
internal val DUE_PILL_PADDING = 11.dp
internal val DUE_PILL_GAP = 5.dp
