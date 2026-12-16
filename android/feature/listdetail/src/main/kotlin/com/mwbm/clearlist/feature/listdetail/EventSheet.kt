package com.mwbm.clearlist.feature.listdetail

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormMetrics
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.PersonAvatar
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formTertiaryLabel
import com.mwbm.clearlist.core.designsystem.component.formTextStyle
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.EventForm
import com.mwbm.clearlist.core.featureslogic.EventPlaceLink
import com.mwbm.clearlist.core.featureslogic.EventRange
import com.mwbm.clearlist.core.featureslogic.EventRangeInput
import com.mwbm.clearlist.core.featureslogic.EventReplies
import com.mwbm.clearlist.core.featureslogic.ItemDetail
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.RsvpStatus
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The Event sheet (iOS `ListEventSheet`, ViewsListEventSheet.swift), over the list at the medium detent and
 * raised to large: "Event" with Done, then iOS 26's Form on the style's canvas (`styledList`, drawn by the design
 * system's [FormSections]). **When**: "Date & Time" and, while on, "Starts" with the date and the time in the
 * capsules of iOS's compact picker, each opening Android's picker. **Where**: "Place or address" and "Open in Maps"
 * once there's a place. On a shared list, **Who's Coming**: "Your Reply" (No Reply, Going, Maybe, Can't Go) and each
 * member with an account and their reply, with "Couldn't save your reply" when the last one failed. Then "Remove Event
 * Details" on a list with an event. Done saves the form ([ListDetailActions.saveEvent]); a drag, the dim or Back close
 * it unsaved, as on iOS. A view-only copy's When and Where can't be changed, but its member can reply.
 */
@Composable
internal fun EventSheet(
    list: ClearList,
    people: List<AssignablePerson>,
    replies: Map<String, String>,
    replyFailed: Boolean,
    actions: ListDetailActions,
    onDismiss: () -> Unit,
    initialDetent: SheetDetent = SheetDetent.Medium,
    placeSearch: PlaceSearch.State = PlaceSearch.State(),
    canFindPlace: Boolean = false,
    initialPlaceSearch: Boolean = false,
) {
    val zone = LocalZone.current()
    val now = LocalNow.current()
    val shown by rememberUpdatedState(actions.eventShown)
    LaunchedEffect(Unit) { shown() }
    // The form as it opened (iOS `onAppear`), kept across a configuration change.
    val opened = remember { EventForm.of(list, now, zone) }
    var hasDate by rememberSaveable { mutableStateOf(opened.hasDate) }
    var dateMillis by rememberSaveable { mutableLongStateOf(opened.date.toEpochMilli()) }
    var place by rememberSaveable { mutableStateOf(opened.place) }
    var hasEnd by rememberSaveable { mutableStateOf(opened.hasEnd) }
    var endMillis by rememberSaveable { mutableLongStateOf(opened.end.toEpochMilli()) }
    var picked by rememberSaveable(stateSaver = PlaceSaver) { mutableStateOf(opened.picked) }
    // Find a Place is a page of the sheet (iOS pushes it); coming back keeps what was picked (`loadedFields`).
    var searching by rememberSaveable { mutableStateOf(initialPlaceSearch) }
    val form = EventForm(hasDate, Instant.ofEpochMilli(dateMillis), place, hasEnd, Instant.ofEpochMilli(endMillis), picked)
    val canEdit = !list.isSharedViewer

    val sheet = rememberClearlistSheetState(EVENT_DETENTS, initialDetent)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    val save: (EventForm) -> Unit = { if (canEdit) actions.saveEvent(it) }
    val colors = ClearlistTheme.colors
    val title = stringResource(R.string.event_title)
    LocalSheetWindow.current.Show(sheet, { dismiss() }, showsGrabber = true, containerColor = colors.canvas) {
        // However it closes (Done, a drag, Back), the keyboard goes with it: the place field leaves with the sheet.
        val keyboard = LocalSoftwareKeyboardController.current
        DisposableEffect(Unit) { onDispose { keyboard?.hide() } }
        BackHandler(enabled = searching) { searching = false }
        if (searching) {
            PlaceSearchPage(
                placeSearch,
                initialQuery = form.picked?.name ?: form.place,
                onQuery = actions.placeQuery,
                onResolve = actions.resolvePlace,
                onPicked = { found ->
                    picked = found
                    place = found.name
                    searching = false
                },
                onBack = { searching = false },
            )
        } else {
            Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
                SheetBar(title, height = FORM_BAR_HEIGHT, centre = FORM_BAR_CENTRE, trailing = {
                    SheetButton(stringResource(R.string.list_done), appText(17f, colors.text, FontWeight.SemiBold)) {
                        save(form)
                        close()
                    }
                })
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding()) {
                    FormSections(
                        eventSections(
                            list,
                            form,
                            canEdit,
                            canFindPlace,
                            people,
                            replies,
                            replyFailed,
                            zone,
                            onDateToggled = { hasDate = it },
                            onDateChanged = {
                                dateMillis = it.date.toEpochMilli()
                                endMillis = it.end.toEpochMilli()
                            },
                            onEndToggled = {
                                val changed = form.withEnd(it, EventRange.isTripLike(list), zone)
                                hasEnd = changed.hasEnd
                                endMillis = changed.end.toEpochMilli()
                            },
                            onEndChanged = { endMillis = it.end.toEpochMilli() },
                            onPlaceChanged = { place = it },
                            onFindPlace = { searching = true },
                            onRemovePlace = {
                                picked = null
                                place = ""
                            },
                            onOpenMaps = actions.openMaps,
                            onOpenPlace = actions.openPlaceInMaps,
                            onReply = actions.replyToEvent,
                            onRemove = {
                                val removed = form.removed()
                                hasDate = removed.hasDate
                                hasEnd = removed.hasEnd
                                picked = removed.picked
                                place = removed.place
                                save(removed)
                                close()
                            },
                        ),
                    )
                    Spacer(Modifier.height(32.dp))
                    val inPlace = LocalSheetsInPlace.current
                    if (inPlace != null) {
                        Spacer(Modifier.height(inPlace.bottomInset))
                    } else {
                        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                    }
                }
            }
        }
    }
}

/** The sheet's sections, in iOS's order, each only when iOS shows it. */
@Composable
private fun eventSections(
    list: ClearList,
    form: EventForm,
    canEdit: Boolean,
    canFindPlace: Boolean,
    people: List<AssignablePerson>,
    replies: Map<String, String>,
    replyFailed: Boolean,
    zone: ZoneId,
    onDateToggled: (Boolean) -> Unit,
    onDateChanged: (EventForm) -> Unit,
    onEndToggled: (Boolean) -> Unit,
    onEndChanged: (EventForm) -> Unit,
    onPlaceChanged: (String) -> Unit,
    onFindPlace: () -> Unit,
    onRemovePlace: () -> Unit,
    onOpenMaps: (String) -> Unit,
    onOpenPlace: (Place) -> Unit,
    onReply: (RsvpStatus?) -> Unit,
    onRemove: () -> Unit,
): List<FormSection> {
    val dateAndTime = stringResource(R.string.event_date_and_time)
    val endDate = stringResource(R.string.event_end_date)
    val remove = stringResource(R.string.event_remove)
    val warning = WarningText.color()
    return buildList {
        add(
            FormSection(
                stringResource(R.string.event_when),
                buildList {
                    add { position ->
                        FormToggleRow(position, dateAndTime, form.hasDate, onDateToggled, enabled = canEdit)
                    }
                    if (form.hasDate) {
                        add { position ->
                            DateTimeRow(
                                position,
                                stringResource(R.string.event_starts),
                                form.date,
                                canEdit,
                                zone,
                                onDay = { onDateChanged(form.on(it, zone)) },
                                onTime = { hour, minute -> onDateChanged(form.at(hour, minute, zone)) },
                            )
                        }
                        add { position ->
                            FormToggleRow(
                                position,
                                endDate,
                                form.hasEnd,
                                onEndToggled,
                                Modifier.testTag("event-end-toggle"),
                                enabled = canEdit,
                            )
                        }
                        if (form.hasEnd) {
                            add { position ->
                                // The end can't be before the start or more than 366 days after it (`EventRangeInput.endRange`).
                                val range = EventRangeInput.endRange(form.date)
                                DateTimeRow(
                                    position,
                                    stringResource(R.string.event_ends),
                                    form.end,
                                    canEdit,
                                    zone,
                                    onDay = { onEndChanged(form.endOn(it, zone)) },
                                    onTime = { hour, minute -> onEndChanged(form.endAt(hour, minute, zone)) },
                                    selectable = range.start.atZone(zone).toLocalDate()..range.endInclusive.atZone(zone).toLocalDate(),
                                    modifier = Modifier.testTag("event-ends"),
                                )
                            }
                        }
                    }
                },
            ),
        )
        add(
            FormSection(
                stringResource(R.string.event_where),
                whereRows(form, canEdit, canFindPlace, onPlaceChanged, onFindPlace, onRemovePlace, onOpenMaps, onOpenPlace),
            ),
        )
        if (list.isSharedRemotely) {
            val rows = EventReplies.rows(people, replies)
            add(
                FormSection(
                    stringResource(R.string.event_whos_coming),
                    buildList {
                        add { position -> ReplyPickerRow(position, EventReplies.mine(people, replies), onReply) }
                        rows.forEach { (person, status) -> add { position -> PersonReplyRow(position, person, status) } }
                    },
                    footer = if (replyFailed) stringResource(R.string.event_reply_failed) else null,
                    footerColor = warning,
                ),
            )
        }
        if (canEdit && EventForm.offersRemove(list)) {
            add(FormSection(null, listOf { position -> FormActionRow(position, remove, onClick = onRemove) }))
        }
    }
}

/**
 * The Where rows (iOS `whereSection`, ViewsListEventSheet.swift:374-432). A place picked on the map is a row (its name
 * and address, `event-place`, "Changes the place") with Open in Maps and Remove Place (`event-place-remove`); a place
 * typed by hand keeps its text field (`event-place-field`), with Find on Map (`event-place-search`, only where place
 * search is offered) to upgrade it, and Open in Maps once there's text.
 */
@Composable
private fun whereRows(
    form: EventForm,
    canEdit: Boolean,
    canFindPlace: Boolean,
    onPlaceChanged: (String) -> Unit,
    onFindPlace: () -> Unit,
    onRemovePlace: () -> Unit,
    onOpenMaps: (String) -> Unit,
    onOpenPlace: (Place) -> Unit,
): List<@Composable (FormRowPosition) -> Unit> {
    val openInMaps = stringResource(R.string.event_open_in_maps)
    val picked = form.picked
    return buildList {
        if (picked != null) {
            add { position -> PickedPlaceRow(position, picked, canEdit && canFindPlace, onFindPlace) }
            add { position -> FormActionRow(position, openInMaps, onClick = { onOpenPlace(picked) }, symbol = "map") }
            if (canEdit) {
                add { position ->
                    FormActionRow(
                        position,
                        stringResource(R.string.event_remove_place),
                        onClick = onRemovePlace,
                        modifier = Modifier.testTag("event-place-remove"),
                    )
                }
            }
        } else {
            add { position -> PlaceRow(position, form.place, canEdit, onPlaceChanged) }
            if (canEdit && canFindPlace) {
                add { position ->
                    FormActionRow(
                        position,
                        stringResource(R.string.event_find_on_map),
                        onClick = onFindPlace,
                        modifier = Modifier.testTag("event-place-search"),
                        symbol = "magnifyingglass",
                    )
                }
            }
            form.mapsQuery?.let { query ->
                add { position -> FormActionRow(position, openInMaps, onClick = { onOpenMaps(query) }, symbol = "map") }
            }
        }
    }
}

/**
 * The picked place's row: `mappin.and.ellipse`, the name and, under it, the address in two lines at most. Tapping it opens
 * Find a Place, so it is [enabled] only for someone who can edit while place search is offered (signed in, gate open);
 * otherwise it reads as disabled.
 */
@Composable
private fun PickedPlaceRow(
    position: FormRowPosition,
    place: Place,
    enabled: Boolean,
    onOpen: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val label = listOfNotNull(place.name, place.address).filter { it.isNotEmpty() }.joinToString(", ")
    val hint = stringResource(R.string.event_place_hint)
    FormRow(
        position,
        Modifier
            .testTag("event-place")
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = hint, onClick = onOpen)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (enabled) {
                    onClick(hint) {
                        onOpen()
                        true
                    }
                } else {
                    disabled()
                }
            },
    ) {
        Symbol("mappin.and.ellipse", 17f, formSecondaryText())
        Spacer(Modifier.width(PLACE_ICON_GAP))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(place.name, style = formBody(colors.text))
            place.address?.takeIf { it.isNotEmpty() }?.let {
                BasicText(
                    it,
                    style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * A date row (iOS `DatePicker`, compact): the title, then the date ("1 Nov 2026") and the time ("19:00") in the
 * capsules of iOS 26's compact picker, as Item Details' "Due by" draws them, each opening Android's picker. [selectable]
 * limits the days the date picker allows (the end's: the start to 366 days on).
 */
@Composable
private fun DateTimeRow(
    position: FormRowPosition,
    title: String,
    value: Instant,
    enabled: Boolean,
    zone: ZoneId,
    onDay: (LocalDate) -> Unit,
    onTime: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
    selectable: ClosedRange<LocalDate>? = null,
) {
    val locale = LocalConfiguration.current.locales[0]
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val accent = ClearlistTheme.colors.accent
    var picking by remember { mutableStateOf<StartsPart?>(null) }
    FormRow(position, modifier.alpha(if (enabled) 1f else DISABLED_ALPHA), vertical = STARTS_ROW_PADDING) {
        BasicText(title, Modifier.weight(1f), style = formBody(ClearlistTheme.colors.text))
        Row(horizontalArrangement = Arrangement.spacedBy(PICKER_GAP), verticalAlignment = Alignment.CenterVertically) {
            PickerCapsule(ItemDetail.dueDateText(value, zone, locale), enabled) { picking = StartsPart.DATE }
            PickerCapsule(ItemDetail.dueTimeText(value, zone, locale, use24Hour), enabled) { picking = StartsPart.TIME }
        }
    }
    when (picking) {
        StartsPart.DATE ->
            EventDateDialog(value, zone, accent, onDismiss = { picking = null }, selectable = selectable) { day ->
                picking = null
                onDay(day)
            }
        StartsPart.TIME ->
            EventTimeDialog(value, zone, accent, use24Hour, onDismiss = { picking = null }) { hour, minute ->
                picking = null
                onTime(hour, minute)
            }
        null -> Unit
    }
}

internal enum class StartsPart { DATE, TIME }

/** A capsule of iOS's compact date picker: the value in the system body font, on the card darkened (12% black, 11% white in dark). */
@Composable
public fun PickerCapsule(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val dark = ClearlistTheme.tokens.darkMode
    val fill = if (dark) Color.White.copy(alpha = 0.11f) else Color.Black.copy(alpha = 0.12f)
    Box(
        Modifier
            .requiredHeight(PICKER_HEIGHT)
            .clip(CircleShape)
            .background(fill, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = PICKER_PADDING),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(text, style = systemBody(if (dark) Color.White else Color.Black), maxLines = 1)
    }
}

/** Android's date picker for "Starts" and "Ends", in the style's accent: the day picked keeps the time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
public fun EventDateDialog(
    date: Instant,
    zone: ZoneId,
    accent: Color,
    onDismiss: () -> Unit,
    selectable: ClosedRange<LocalDate>? = null,
    onPick: (LocalDate) -> Unit,
) {
    val day = date.atZone(zone).toLocalDate()
    val state =
        rememberDatePickerState(
            initialSelectedDateMillis = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates =
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                        selectable == null || Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate() in selectable
                },
        )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton({
                val picked = state.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                if (picked == null || picked == day) onDismiss() else onPick(picked)
            }) { Text(stringResource(android.R.string.ok), color = accent) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = accent) } },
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

/** Android's time picker for "Starts", on the device's 12- or 24-hour clock, in the style's accent: the time picked keeps the day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
public fun EventTimeDialog(
    date: Instant,
    zone: ZoneId,
    accent: Color,
    use24Hour: Boolean,
    onDismiss: () -> Unit,
    onPick: (Int, Int) -> Unit,
) {
    val time = date.atZone(zone).toLocalTime()
    val state = rememberTimePickerState(initialHour = time.hour, initialMinute = time.minute, is24Hour = use24Hour)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton({ onPick(state.hour, state.minute) }) { Text(stringResource(android.R.string.ok), color = accent) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = accent) } },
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

/** "Place or address" (iOS `TextField`): the place as typed, with the prompt in the tertiary label colour while empty. */
@Composable
private fun PlaceRow(
    position: FormRowPosition,
    place: String,
    enabled: Boolean,
    onChange: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val prompt = stringResource(R.string.event_place)
    val focus = LocalFocusManager.current
    FormRow(position) {
        Box(Modifier.weight(1f).testTag("event-place-field"), contentAlignment = Alignment.CenterStart) {
            if (place.isEmpty()) BasicText(prompt, style = formBody(formTertiaryLabel()), maxLines = 1)
            BasicTextField(
                place,
                onChange,
                Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = prompt },
                enabled = enabled,
                textStyle = formBody(colors.text),
                singleLine = true,
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            )
        }
    }
}

/**
 * "Your Reply" (iOS `Picker` in a Form, iOS 26's menu style): the reply in the style's accent with ⌃⌄, a tap opening
 * No Reply, Going, Maybe and Can't Go with the chosen one ticked. Picking the same again changes nothing, as iOS's
 * picker doesn't call its binding then.
 */
@Composable
private fun ReplyPickerRow(
    position: FormRowPosition,
    mine: RsvpStatus?,
    onReply: (RsvpStatus?) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val accent = colors.accent
    var open by remember { mutableStateOf(false) }
    val choices: List<RsvpStatus?> = listOf(null) + RsvpStatus.entries
    val labels = choices.map { replyChoiceLabel(it) }
    val title = stringResource(R.string.event_your_reply)
    FormRow(
        position,
        Modifier
            .clickable(role = Role.DropdownList, onClickLabel = title) { open = true }
            .semantics(mergeDescendants = true) {},
    ) {
        BasicText(title, Modifier.weight(1f), style = formBody(colors.text))
        Box {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(labels[choices.indexOf(mine)], style = formBody(accent), maxLines = 1)
                Symbol("chevron.up.chevron.down", 13f, accent)
            }
            ContextMenu(
                open,
                onDismiss = { open = false },
                entries =
                    choices.mapIndexed { index, choice ->
                        MenuEntry(labels[index], null, checked = choice == mine) { if (choice != mine) onReply(choice) }
                    },
            )
        }
    }
}

/** A picker choice's words: "No Reply", or the reply's ("Going", "Maybe", "Can't Go"). */
@Composable
private fun replyChoiceLabel(status: RsvpStatus?): String =
    if (status ==
        null
    ) {
        stringResource(R.string.event_no_reply_choice)
    } else {
        replyLabel(status)
    }

@Composable
private fun replyLabel(status: RsvpStatus): String =
    stringResource(
        when (status) {
            RsvpStatus.GOING -> R.string.event_going
            RsvpStatus.MAYBE -> R.string.event_maybe
            RsvpStatus.NOT_GOING -> R.string.event_not_going
        },
    )

/**
 * A member and their reply (iOS's `HStack`: `PersonAvatar` 26, the name, wrapping as iOS's does, then the reply's `Label`
 * in its colour, or "No Reply" in the secondary text colour, as Can't Go's words), in the subheadline font. Below a reply
 * iOS starts the separator where the reply's words start, as a List aligns it to a row's `Label` title; below "No Reply",
 * at the row's content edge.
 */
@Composable
private fun PersonReplyRow(
    position: FormRowPosition,
    person: AssignablePerson,
    status: RsvpStatus?,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val style = formTextStyle(AppTextStyle.SUBHEADLINE, colors.text)
    val density = LocalDensity.current
    // Where the reply's words start in the row, once laid out.
    var textStart by remember { mutableStateOf<Dp?>(null) }
    val reply = status?.let { replyLabel(it) } ?: stringResource(R.string.event_no_reply)
    FormRow(
        position,
        Modifier.semantics(mergeDescendants = true) {},
        separatorStart = textStart?.takeIf { status != null }?.let { FormMetrics.CardPadding + it } ?: FormMetrics.CardPadding,
        vertical = PERSON_ROW_PADDING,
    ) {
        PersonAvatar(person, AVATAR_SIZE)
        Spacer(Modifier.width(AVATAR_GAP))
        BasicText(person.displayName, Modifier.weight(1f), style = style)
        Spacer(Modifier.width(8.dp))
        val placed = Modifier.onPlaced { textStart = with(density) { it.positionInParent().x.toDp() } - FormMetrics.CardPadding }
        if (status == null) {
            BasicText(reply, placed, style = style.copy(color = colors.textSecondary), maxLines = 1)
        } else {
            Symbol(replySymbol(status), style.fontSize.value, replyColor(status))
            Spacer(Modifier.width(LABEL_GAP))
            BasicText(reply, placed, style = style.copy(color = replyTextColor(status)), maxLines = 1)
        }
    }
}

/** iOS `RSVPStatus.symbol`. */
private fun replySymbol(status: RsvpStatus): String =
    when (status) {
        RsvpStatus.GOING -> "checkmark.circle.fill"
        RsvpStatus.MAYBE -> "questionmark.circle.fill"
        RsvpStatus.NOT_GOING -> "xmark.circle.fill"
    }

/** iOS `RSVPStatus.color`: UIKit's green and orange, and `.secondary` for Can't Go. */
@Composable
private fun replyColor(status: RsvpStatus): Color {
    val tokens = ClearlistTheme.tokens
    return when (status) {
        RsvpStatus.GOING -> tokens.system.green
        RsvpStatus.MAYBE -> tokens.system.orange
        RsvpStatus.NOT_GOING -> tokens.colors.textSecondary
    }
}

/** iOS `RSVPStatus.textColor`: the reply's words beside its coloured symbol (green and orange words were 2.2:1 on white). */
@Composable
private fun replyTextColor(status: RsvpStatus): Color =
    if (status == RsvpStatus.MAYBE) WarningText.color() else ClearlistTheme.colors.textSecondary

/** Text iOS draws in the system font whatever the style (a compact date picker's capsules). */
@Composable
private fun systemBody(color: Color) = AppFont.app(ClearlistStyle.NATIVE, 17f).copy(color = color)

/**
 * "Open in Maps" (iOS opens Apple Maps' search, `https://maps.apple.com/?q=`): a `geo:` search, which the maps app
 * answers; with no maps app, Google Maps' search in the browser, so it always opens something, as iOS's link does.
 */
internal fun Context.openMaps(place: String) {
    val query = Uri.encode(place)
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$query")))
    } catch (_: ActivityNotFoundException) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$WEB_MAPS_SEARCH$query")))
        } catch (_: ActivityNotFoundException) {
            // No browser either: nothing to open it in.
        }
    }
}

/**
 * "Open in Maps" for a picked place (iOS `EventPlaceLink.url(for:)`: Apple Maps at the coordinate, named): a `geo:` pin
 * at the coordinate labelled with the name; with no maps app, Google Maps in the browser at the coordinate.
 */
internal fun Context.openPlaceInMaps(place: Place) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(EventPlaceLink.geoUri(place))))
    } catch (_: ActivityNotFoundException) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(EventPlaceLink.webUri(place))))
        } catch (_: ActivityNotFoundException) {
            // No browser either: nothing to open it in.
        }
    }
}

/** Google Maps' cross-platform search link (developers.google.com/maps/documentation/urls). */
internal const val WEB_MAPS_SEARCH: String = "https://www.google.com/maps/search/?api=1&query="

/** The picked place across a configuration change: its six fields in a list. */
private val PlaceSaver: Saver<Place?, Any> =
    Saver(
        save = { place -> place?.let { listOf(it.name, it.address, it.latitude, it.longitude, it.appleMapsId, it.timeZoneId) } },
        restore = { saved ->
            val fields = saved as List<*>
            Place(
                fields[0] as String,
                fields[1] as String?,
                fields[2] as Double,
                fields[3] as Double,
                fields[4] as String?,
                fields[5] as String?,
            )
        },
    )

private val PLACE_ICON_GAP = 10.dp
private val EVENT_DETENTS = listOf(SheetDetent.Medium, SheetDetent.Large)

/** iOS 26's bar over a Form: the content 66 below the sheet's top, the title and Done 37 down (event-*.png, as settings-*.png). */
public val FORM_BAR_HEIGHT: Dp = 66.dp
public val FORM_BAR_CENTRE: Dp = 37.dp

/** The "Starts" row is 66 tall: the 36-point capsules with 15 above and below (event-rsvp-*.png). */
public val STARTS_ROW_PADDING: Dp = 15.dp
private val PICKER_HEIGHT = 36.dp
private val PICKER_PADDING = 11.dp
public val PICKER_GAP: Dp = 5.dp

/** A member's row is 56 tall: the 26-point avatar with 15 above and below, the name 10 after it (event-rsvp-*.png). */
private val PERSON_ROW_PADDING = 15.dp
private val AVATAR_SIZE = 26.dp
private val AVATAR_GAP = 10.dp

/** A List `Label`'s gap between the reply's icon and its words (event-rsvp-*.png: about 19.5 points). */
private val LABEL_GAP = 19.5.dp
private const val DISABLED_ALPHA = 0.5f
