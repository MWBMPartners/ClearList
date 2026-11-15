package com.mwbm.clearlist.feature.share

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.featureslogic.ShareForm
import com.mwbm.clearlist.core.featureslogic.ShareImport
import com.mwbm.clearlist.core.featureslogic.ShareItem
import com.mwbm.clearlist.core.model.TripType
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

// testTags (iOS's share extension names none).
internal const val SHARE_CANCEL_TAG = "share-cancel"
internal const val SHARE_ADD_TAG = "share-add"
internal const val SHARE_CREATE_TAG = "share-create-packing-list"
internal const val SHARE_LIST_PICKER_TAG = "share-list"
internal const val SHARE_RECIPE_TAG = "share-recipe"
internal const val SHARE_ADD_ITEM_TAG = "share-add-item"
internal const val SHARE_SWITCH_TAG = "share-switch-to-items"
internal const val SHARE_DESTINATION_TAG = "share-destination"
internal const val SHARE_TRIP_TYPE_TAG = "share-trip-type"
internal const val SHARE_IMPORT_BOOKING_TAG = "share-import-booking"
internal const val SHARE_BOOKING_TOO_LARGE_TAG = "share-booking-too-large"

/** An item row's tick, and its name field, by the row's key. */
internal fun shareItemToggleTag(key: Long): String = "share-item-toggle-$key"

internal fun shareItemNameTag(key: Long): String = "share-item-name-$key"

/** What the sheet's controls do. */
internal class ShareActions(
    val toggle: (Long) -> Unit = {},
    val rename: (Long, String) -> Unit = { _, _ -> },
    val addItem: () -> Unit = {},
    val chooseList: (String) -> Unit = {},
    val setRecipe: (String) -> Unit = {},
    val setDestination: (String) -> Unit = {},
    val setStart: (LocalDate) -> Unit = {},
    val setEnd: (LocalDate) -> Unit = {},
    val setTripType: (String) -> Unit = {},
    val switchToItemImport: () -> Unit = {},
    val add: () -> Unit = {},
    val createPackingList: () -> Unit = {},
    val dismissError: () -> Unit = {},
    val dismissRedirect: () -> Unit = {},
    val importBooking: () -> Unit = {},
)

/** The share sheet on its [viewModel]; [onClose] once it has gone (added, made, or cancelled). */
@Composable
public fun ShareScreen(
    viewModel: ShareViewModel,
    onClose: () -> Unit,
    /** The booking is in the inbox: open the app on it (M9b design §1.12). */
    onOpenApp: (inboxId: String) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions =
        remember(viewModel) {
            ShareActions(
                viewModel::toggle,
                viewModel::rename,
                viewModel::addItem,
                viewModel::chooseList,
                viewModel::setRecipe,
                viewModel::setDestination,
                viewModel::setStart,
                viewModel::setEnd,
                viewModel::setTripType,
                viewModel::switchToItemImport,
                viewModel::add,
                viewModel::createPackingList,
                viewModel::dismissError,
                viewModel::dismissRedirect,
                viewModel::importBooking,
            )
        }
    val openApp by rememberUpdatedState(onOpenApp)
    LaunchedEffect(state.importedId) { state.importedId?.let { openApp(it) } }
    ShareSheet(state, actions, onClose)
}

/**
 * "Add to Clearlist" (iOS `ShareView`): a large sheet with Cancel and Add, or the Travel Booking form with Create
 * Packing List when the text looks like a booking. It slides away once added or made, or on Cancel, a drag down or
 * Back; [onClose] runs once it has gone.
 */
@Composable
internal fun ShareSheet(
    state: ShareState,
    actions: ShareActions,
    onClose: () -> Unit,
) {
    val form = state.form ?: return
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val closed by rememberUpdatedState(onClose)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            closed()
        }
    }
    LaunchedEffect(state.finished) { if (state.finished) close() }
    val isPdf = state.pdfName != null
    val title =
        stringResource(
            when {
                isPdf -> R.string.share_booking_title
                form.isTravelBooking -> R.string.share_travel_title
                else -> R.string.share_target_title
            },
        )
    LocalSheetWindow.current.Show(sheet, onClose, false, ShareColors.sheet()) {
        val inPlace = LocalSheetsInPlace.current
        // Clear of the navigation bar, and of the keyboard while it shows.
        val insets =
            if (inPlace != null) {
                Modifier.padding(bottom = inPlace.bottomInset)
            } else {
                Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            }
        Column(Modifier.fillMaxSize().then(insets).semantics { paneTitle = title }) {
            // The title centred between the buttons when it fits there, else from the leading edge, cut short as
            // UIKit's is; Cancel and the confirming button on glass, drawn as they are on when they're off (iOS 26
            // draws a sheet's disabled confirmation button undimmed, sharetarget-nolists' Add).
            val bold = systemText(17f, ShareColors.label(), FontWeight.SemiBold)
            SheetBar(
                title,
                SHEET_BAR_HEIGHT,
                BAR_CENTRE,
                bold,
                leading = {
                    SheetButton(
                        stringResource(R.string.share_cancel),
                        systemText(17f, ShareColors.label()),
                        Modifier.testTag(SHARE_CANCEL_TAG),
                        glassDarkFill = SystemGlass,
                        onClick = close,
                    )
                },
                trailing = {
                    if (isPdf) {
                        // The Import Booking form's only button is in its list, as iOS's is: nothing is added here.
                    } else if (form.isTravelBooking) {
                        SheetButton(
                            stringResource(R.string.share_create_packing_list),
                            bold,
                            Modifier.testTag(SHARE_CREATE_TAG),
                            enabled = form.canCreatePackingList,
                            glassDarkFill = SystemGlass,
                            onClick = actions.createPackingList,
                        )
                    } else {
                        SheetButton(
                            stringResource(R.string.share_add),
                            bold,
                            Modifier.testTag(SHARE_ADD_TAG),
                            enabled = form.canAdd,
                            glassDarkFill = SystemGlass,
                            onClick = actions.add,
                        )
                    }
                },
            )
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                when {
                    isPdf -> BookingFileForm(state, actions)
                    form.isTravelBooking -> {
                        if (state.canImportBooking) ImportBookingSection(state, actions, first = true)
                        TravelBookingForm(form, actions, first = !state.canImportBooking)
                    }
                    else -> {
                        ItemImportForm(form, actions)
                        if (state.canImportBooking) ImportBookingSection(state, actions, first = false)
                    }
                }
                Spacer(Modifier.padding(bottom = 24.dp))
            }
        }
    }
    if (state.error != null) {
        AlertDialog(
            onDismissRequest = actions.dismissError,
            title = { Text(stringResource(R.string.share_target_error_title)) },
            text = {
                Text(
                    stringResource(
                        if (state.error ==
                            ShareError.BOOKING_NOT_SAVED
                        ) {
                            R.string.share_booking_not_saved
                        } else {
                            R.string.share_account_changed
                        },
                    ),
                )
            },
            confirmButton = { TextButton(actions.dismissError) { Text(stringResource(R.string.share_ok)) } },
        )
    }
    state.redirected?.let { redirected ->
        AlertDialog(
            onDismissRequest = actions.dismissRedirect,
            title = { Text(stringResource(R.string.share_redirected_title, redirected.listName)) },
            text = { Text(pluralStringResource(R.plurals.share_redirected, redirected.count, redirected.count, redirected.listName)) },
            confirmButton = { TextButton(actions.dismissRedirect) { Text(stringResource(R.string.share_ok)) } },
        )
    }
}

/**
 * "Import into a Trip" (iOS `importBookingSection`, ShareView.swift:204-211; `share-import-booking`): the booking is kept for the
 * app, which opens on it. Off while it is being kept.
 */
@Composable
private fun ImportBookingSection(
    state: ShareState,
    actions: ShareActions,
    first: Boolean,
) {
    Section(
        header = null,
        first = first,
        rows =
            listOf { position ->
                FormRow(
                    position,
                    Modifier
                        .testTag(SHARE_IMPORT_BOOKING_TAG)
                        .clickable(
                            enabled = !state.isImporting,
                            interactionSource = null,
                            indication = ripple(),
                            role = Role.Button,
                            onClick = actions.importBooking,
                        ),
                ) {
                    Symbol("suitcase", 17f, ShareColors.blue())
                    Spacer(Modifier.width(16.dp))
                    BasicText(stringResource(R.string.share_import_booking), style = systemText(17f, ShareColors.blue()))
                }
            },
    )
}

/** A shared PDF's form (iOS `bookingFileForm`, ShareView.swift:213-232): its name, the 10 MB note, and Import into a Trip. */
@Composable
private fun BookingFileForm(
    state: ShareState,
    actions: ShareActions,
) {
    Section(
        header = null,
        first = true,
        rows =
            listOf { position ->
                FormRow(position) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        // The file's own name, shown as plain text.
                        BasicText(state.pdfName.orEmpty(), style = systemText(17f, ShareColors.label()), maxLines = 2)
                        if (state.pdfTooLarge) {
                            BasicText(
                                stringResource(R.string.share_booking_too_large),
                                Modifier.testTag(SHARE_BOOKING_TOO_LARGE_TAG),
                                style = systemText(13f, ShareColors.secondary()),
                            )
                        }
                    }
                }
            },
    )
    if (state.canImportBooking) ImportBookingSection(state, actions, first = false)
}

/** The item import form (iOS `itemImportForm`): Add to, From recipe (optional), Items to add. */
@Composable
private fun ItemImportForm(
    form: ShareForm,
    actions: ShareActions,
) {
    val focus = remember { mutableStateOf<Long?>(null) }
    if (form.lists.isEmpty()) {
        Section(
            header = null,
            first = true,
            rows =
                listOf { position ->
                    FormRow(position) {
                        BasicText(stringResource(R.string.share_no_lists), style = systemText(13f, ShareColors.secondary()))
                    }
                },
        )
    } else {
        Section(
            header = stringResource(R.string.share_add_to),
            first = true,
            rows =
                listOf { position ->
                    PickerRow(
                        position,
                        title = stringResource(R.string.share_list),
                        value = form.selectedList?.name.orEmpty(),
                        options = form.lists.map { it.name },
                        selectedIndex = form.lists.indexOfFirst { it.id == form.selectedListId },
                        onSelect = { actions.chooseList(form.lists[it].id) },
                        modifier = Modifier.testTag(SHARE_LIST_PICKER_TAG),
                        leadingSymbol = "list.bullet",
                    )
                },
        )
    }
    Section(
        header = stringResource(R.string.share_from_recipe),
        first = false,
        rows =
            listOf { position ->
                FormRow(position) {
                    TextInput(
                        form.recipeName,
                        stringResource(R.string.share_recipe_prompt),
                        actions.setRecipe,
                        Modifier.testTag(SHARE_RECIPE_TAG),
                    )
                }
            },
    )
    val addItem = stringResource(R.string.share_add_item)
    val rows =
        buildList<@Composable (RowPosition) -> Unit> {
            for (item in form.items) add { position -> ItemRow(position, item, actions, focus.value == item.key) }
            add { position ->
                FormRow(
                    position,
                    Modifier
                        .testTag(SHARE_ADD_ITEM_TAG)
                        .clickable(interactionSource = null, indication = ripple(), role = Role.Button) {
                            focus.value = form.nextKey()
                            actions.addItem()
                        },
                ) { BasicText(addItem, style = systemText(15f, ShareColors.label())) }
            }
        }
    Section(header = stringResource(R.string.share_items_to_add), first = false, rows = rows)
}

/**
 * One item to add: its circle (ticked in the system's blue, else an empty circle in `.secondary`), then its name to
 * edit, struck through and grey once unticked. A new row ("Add item") takes the focus.
 */
@Composable
private fun ItemRow(
    position: RowPosition,
    item: ShareItem,
    actions: ShareActions,
    focused: Boolean,
) {
    val label =
        if (item.isSelected) {
            stringResource(R.string.share_dont_add, item.name)
        } else {
            stringResource(R.string.share_add_named, item.name)
        }
    FormRow(position) {
        Box(
            Modifier
                .testTag(shareItemToggleTag(item.key))
                .clip(RoundedCornerShape(50))
                .clickable(interactionSource = null, indication = ripple(bounded = false), role = Role.Button) { actions.toggle(item.key) }
                .semantics { contentDescription = label },
        ) {
            if (item.isSelected) {
                Symbol("checkmark.circle.fill", 17f, ShareColors.blue())
            } else {
                Symbol("circle", 17f, ShareColors.secondary())
            }
        }
        Spacer(Modifier.width(8.dp))
        val requester = remember { FocusRequester() }
        LaunchedEffect(focused) { if (focused) requester.requestFocus() }
        TextInput(
            item.name,
            stringResource(R.string.share_item_name),
            { actions.rename(item.key, it) },
            Modifier.testTag(shareItemNameTag(item.key)).focusRequester(requester),
            struck = !item.isSelected,
        )
    }
}

/** A Form's `TextField`: the text as typed, its prompt in the placeholder colour while empty. */
@Composable
private fun androidx.compose.foundation.layout.RowScope.TextInput(
    text: String,
    prompt: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    struck: Boolean = false,
) {
    val focusManager = LocalFocusManager.current
    val style =
        systemText(17f, if (struck) ShareColors.secondary() else ShareColors.label())
            .copy(textDecoration = if (struck) TextDecoration.LineThrough else null)
    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
        if (text.isEmpty()) BasicText(prompt, style = systemText(17f, ShareColors.placeholder()), maxLines = 1)
        BasicTextField(
            text,
            onChange,
            modifier.fillMaxWidth().semantics { contentDescription = prompt },
            textStyle = style,
            singleLine = true,
            cursorBrush = SolidColor(ShareColors.blue()),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
        )
    }
}

/**
 * The Travel Booking form (iOS `travelBookingForm`): "✈️ Travel Booking Detected", Trip Details (Destination, the
 * start and end days, Trip Type) and Switch to Item Import.
 */
@Composable
private fun TravelBookingForm(
    form: ShareForm,
    actions: ShareActions,
    first: Boolean = true,
) {
    val zone = ZoneId.systemDefault()
    val locale = LocalConfiguration.current.locales[0]
    Section(
        header = null,
        first = first,
        rows =
            listOf { position ->
                FormRow(position) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        BasicText("✈️", style = systemText(28f, ShareColors.label()))
                        BasicText(
                            stringResource(R.string.share_travel_detected),
                            style = systemText(17f, ShareColors.label(), FontWeight.SemiBold),
                        )
                    }
                }
            },
    )
    val tripTypes = ShareImport.tripTypes
    val typeNames = tripTypes.map { tripTypeName(it) }
    Section(
        header = stringResource(R.string.share_trip_details),
        first = false,
        rows =
            listOf(
                { position ->
                    FormRow(position) {
                        TextInput(
                            form.destination,
                            stringResource(R.string.share_destination),
                            actions.setDestination,
                            Modifier.testTag(SHARE_DESTINATION_TAG),
                        )
                    }
                },
                { position ->
                    FormRow(position) {
                        BasicText(
                            stringResource(R.string.share_start_date),
                            Modifier.weight(1f),
                            style = systemText(17f, ShareColors.label()),
                        )
                        DateButton(form.startDate, null, zone, locale, actions.setStart)
                    }
                },
                { position ->
                    FormRow(position) {
                        BasicText(
                            stringResource(R.string.share_end_date),
                            Modifier.weight(1f),
                            style = systemText(17f, ShareColors.label()),
                        )
                        // `in: travelStartDate...`: no day before the start.
                        DateButton(form.endDate, form.startDate, zone, locale, actions.setEnd)
                    }
                },
                { position ->
                    val selected = tripTypes.indexOfFirst { it.raw == form.tripTypeRaw }
                    PickerRow(
                        position,
                        title = stringResource(R.string.share_trip_type),
                        value = typeNames.getOrElse(selected) { "" },
                        options = typeNames,
                        selectedIndex = selected,
                        onSelect = { actions.setTripType(tripTypes[it].raw) },
                        modifier = Modifier.testTag(SHARE_TRIP_TYPE_TAG),
                    )
                },
            ),
    )
    Section(
        header = null,
        first = false,
        rows =
            listOf { position ->
                FormRow(
                    position,
                    Modifier
                        .testTag(SHARE_SWITCH_TAG)
                        .clickable(
                            interactionSource = null,
                            indication = ripple(),
                            role = Role.Button,
                            onClick = actions.switchToItemImport,
                        ),
                ) {
                    Symbol("list.bullet", 17f, ShareColors.blue())
                    Spacer(Modifier.width(16.dp))
                    BasicText(stringResource(R.string.share_switch_to_items), style = systemText(17f, ShareColors.blue()))
                }
            },
    )
}

@Composable
private fun tripTypeName(type: TripType): String =
    stringResource(
        when (type) {
            TripType.BEACH -> R.string.share_trip_beach
            TripType.CITY -> R.string.share_trip_city
            TripType.BUSINESS -> R.string.share_trip_business
            TripType.ADVENTURE -> R.string.share_trip_adventure
            TripType.SKI -> R.string.share_trip_ski
            TripType.CAMPING -> R.string.share_trip_camping
            TripType.ROAD_TRIP -> R.string.share_trip_road_trip
            TripType.CRUISE -> R.string.share_trip_cruise
            TripType.FAMILY -> R.string.share_trip_family
            TripType.GENERAL -> R.string.share_trip_general
        },
    )

/**
 * A day (iOS's compact `DatePicker`, `.date`): the medium date ("30 Oct 2026", "Oct 30, 2026") on the system fill,
 * a capsule; a tap opens the calendar, where no day before [earliest] can be picked.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateButton(
    date: Instant,
    earliest: Instant?,
    zone: ZoneId,
    locale: Locale,
    onPick: (LocalDate) -> Unit,
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    BasicText(
        ShareImport.dayText(date, zone, locale),
        Modifier
            .heightIn(min = 34.dp)
            .clip(shape)
            .background(ShareColors.tertiaryFill(), shape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button) { picking = true }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        style = systemText(17f, ShareColors.label()),
        maxLines = 1,
    )
    if (picking) {
        val first = earliest?.atZone(zone)?.toLocalDate()
        val picker =
            rememberDatePickerState(
                initialSelectedDateMillis = date.atZone(zone).toLocalDate().utcMillis(),
                selectableDates =
                    object : SelectableDates {
                        override fun isSelectableDate(utcTimeMillis: Long): Boolean = first == null || utcTimeMillis >= first.utcMillis()

                        override fun isSelectableYear(year: Int): Boolean = first == null || year >= first.year
                    },
            )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    picking = false
                    picker.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate()) }
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(android.R.string.cancel)) } },
        ) { DatePicker(picker) }
    }
}

/** Material's date picker counts days as UTC midnights. */
private fun LocalDate.utcMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
