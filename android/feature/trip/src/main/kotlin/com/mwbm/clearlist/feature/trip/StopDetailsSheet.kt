package com.mwbm.clearlist.feature.trip

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.RangeCalendar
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
import com.mwbm.clearlist.core.featureslogic.DateRangePick
import com.mwbm.clearlist.core.featureslogic.TripStay
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_CENTRE
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_HEIGHT
import com.mwbm.clearlist.feature.listdetail.PlaceSearchPage
import kotlinx.coroutines.launch
import java.time.DateTimeException
import java.time.ZoneId

/**
 * Add a stop under [parent], edit [node] (a stop, or the trip itself), or add a stay to [stop] (iOS `StopDetailsMode`,
 * ViewsStopDetailsSheet.swift).
 */
internal sealed interface StopDetailsMode {
    data class Add(
        val parent: ClearList,
    ) : StopDetailsMode

    data class Edit(
        val node: ClearList,
    ) : StopDetailsMode

    /** F5 §3 (docs/plans/designs/F5-trip-setup.md): a hotel and its nights in a stop (or a trip without stops). */
    data class Stay(
        val stop: ClearList,
    ) : StopDetailsMode
}

/** F5 §3: Add Stay is offered for a node without stops of its own that has a night (iOS `TripSheet.offersStay`). */
internal fun TripState.offersStay(node: ClearList): Boolean = children(node.id).isEmpty() && days(node).size >= 2

/**
 * The form as it opens: iOS `StopDetailsSheet.load`. Add Stop's and Add Stay's days are a proposal (F5 §2-3): one tap on a later
 * day moves the last day.
 */
internal data class StopFormStart(
    val name: String,
    val place: Place?,
    val hasDates: Boolean,
    val firstDay: String,
    val lastDay: String?,
    val proposed: Boolean = false,
) {
    companion object {
        fun of(
            mode: StopDetailsMode,
            state: TripState,
        ): StopFormStart {
            val zone = baseZone(mode, state)
            val today = TripTime.localDate(state.now, zone)
            return when (mode) {
                is StopDetailsMode.Edit -> {
                    val days = state.days(mode.node)
                    val first = days.firstOrNull() ?: today
                    StopFormStart(
                        mode.node.name,
                        com.mwbm.clearlist.core.featureslogic.EventPlace
                            .effective(mode.node),
                        days.isNotEmpty(),
                        first,
                        days.lastOrNull() ?: first,
                    )
                }
                is StopDetailsMode.Add -> {
                    val siblings = state.children(mode.parent.id)
                    val parentDays = state.days(mode.parent)
                    val first = siblings.lastOrNull()?.let { state.days(it).lastOrNull() } ?: parentDays.firstOrNull() ?: today
                    // F5 §2: to the parent's last day when it has one on or after the first, else 3 days.
                    val parentLast = parentDays.lastOrNull()
                    val threeDays = TripTime.parseDay(first)?.plusDays(2)?.toString() ?: first
                    val last = if (parentLast != null && parentLast >= first) parentLast else threeDays
                    StopFormStart("", null, true, first, last, proposed = true)
                }
                is StopDetailsMode.Stay -> {
                    val plans = state.items(mode.stop.id).map { it.name to it.dayDate }
                    val proposal = TripStay.proposal(state.days(mode.stop), plans)
                    StopFormStart("", null, true, proposal?.first ?: today, proposal?.last, proposed = proposal != null)
                }
            }
        }

        fun baseZone(
            mode: StopDetailsMode,
            state: TripState,
        ): ZoneId =
            when (mode) {
                is StopDetailsMode.Edit -> state.zone(mode.node)
                is StopDetailsMode.Add -> state.zone(mode.parent)
                is StopDetailsMode.Stay -> state.zone(mode.stop)
            }
    }
}

/**
 * Stop Details (iOS `StopDetailsSheet`, ViewsStopDetailsSheet.swift; `stop-details-sheet`): a name (`stop-name`), a place
 * (M4's picker; `stop-place`, `stop-place-remove`), and the days, two taps on the range calendar (F2 §4.3, `range-calendar`),
 * stored at local noon in the place's zone; a stop can have no dates (`stop-dates-toggle`). Cancel, and Add or Done
 * (`stop-save`). Add Stop opens on Find a Place (F2 §4.2), so the first result is one tap away; its back arrow leaves the
 * form to fill by hand. Add Stay (F5 §3) is the same sheet for a hotel and its nights: always dated, in the stop's zone, with
 * a footer saying what Add writes (`stay-note`) and when the nights leave the stop's days (`stay-outside`).
 */
@Composable
internal fun StopDetailsSheet(
    mode: StopDetailsMode,
    state: TripState,
    onSave: (StopForm) -> Unit,
    onDismiss: () -> Unit,
    placeQuery: (String) -> Unit,
    resolvePlace: suspend (PlaceSearch.Suggestion) -> Place?,
    initialDetent: SheetDetent = LocalStopSheetDetent.current,
) {
    val opened = remember { StopFormStart.of(mode, state) }
    var name by rememberSaveable { mutableStateOf(opened.name) }
    var place by remember { mutableStateOf(opened.place) }
    var hasDates by rememberSaveable { mutableStateOf(opened.hasDates) }
    // The range as two saveable days (iOS `range`, a DateRangePick): the last is null while the calendar awaits it.
    var rangeFirst by rememberSaveable { mutableStateOf<String?>(opened.firstDay) }
    var rangeLast by rememberSaveable { mutableStateOf(opened.lastDay) }
    var rangeProposed by rememberSaveable { mutableStateOf(opened.proposed) }
    val range = DateRangePick(rangeFirst, rangeLast, rangeProposed)
    // F2 §4.2: a new stop starts on Find a Place when there is one (iOS's MapKit search always is; Android's needs the
    // places client); editing opens on the form. Add Stay (F5 §3) starts there too: the hotel's result names the stay.
    var searching by rememberSaveable { mutableStateOf(mode !is StopDetailsMode.Edit && state.canFindPlace) }
    val editing = mode as? StopDetailsMode.Edit
    val staying = mode as? StopDetailsMode.Stay
    val stayDays = staying?.let { state.days(it.stop) }.orEmpty()
    // The zone the dates read in: the picked place's, else the node's / parent's. A stay's are the stop's: its plans read at
    // 15:00 and 11:00 on the stop's agenda, whatever zone the hotel's result names.
    val zone = (if (staying == null) zoneOf(place?.timeZoneId) else null) ?: StopFormStart.baseZone(mode, state)
    val canSave =
        if (staying != null) {
            name.isNotBlank() && TripStay.canAdd(range, stayDays)
        } else {
            editing != null || name.isNotBlank() || place != null
        }
    val title =
        stringResource(
            when {
                staying != null -> R.string.stay_title
                editing == null -> R.string.trip_add_stop
                editing.node.isStop -> R.string.stop_details
                else -> R.string.trip_details
            },
        )
    val colors = ClearlistTheme.colors
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), initialDetent)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    LocalSheetWindow.current.Show(sheet, { dismiss() }, showsGrabber = true, containerColor = colors.canvas) {
        BackHandler(enabled = searching) { searching = false }
        Box(Modifier.testTag("stop-details-sheet")) {
            if (searching) {
                PlaceSearchPage(
                    state.placeSearch,
                    initialQuery = place?.name ?: name,
                    onQuery = placeQuery,
                    onResolve = resolvePlace,
                    onPicked = { picked ->
                        place = picked
                        if (name.isBlank()) name = picked.name
                        searching = false
                    },
                    onBack = { searching = false },
                    // Add Stop opens here, so its way back names the form it goes to (iOS's back button, "Add Stop").
                    backLabel = if (editing == null) title else stringResource(R.string.trip_cancel),
                )
            } else {
                Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
                    SheetBar(
                        title,
                        height = FORM_BAR_HEIGHT,
                        centre = FORM_BAR_CENTRE,
                        leading = { SheetButton(stringResource(R.string.trip_cancel), appText(17f, colors.text)) { close() } },
                        trailing = {
                            SheetButton(
                                stringResource(if (editing == null) R.string.stop_add else R.string.trip_reorder_done),
                                appText(17f, colors.text, FontWeight.SemiBold),
                                enabled = canSave,
                                modifier = Modifier.testTag("stop-save"),
                            ) {
                                // An unset last day saves as the first (one day); none with Add Dates off. A stay's nights
                                // are checked again where they're written.
                                val days = range.saved.takeIf { hasDates || staying != null }
                                onSave(StopForm(name, place, days?.first, days?.second))
                                close()
                            }
                        },
                    )
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding()) {
                        FormSections(
                            sections(
                                name,
                                { name = it },
                                place,
                                state.canFindPlace,
                                { searching = true },
                                { place = null },
                                hasDates,
                                { hasDates = it },
                                range,
                                TripTime.localDate(state.now, zone),
                                onRange = {
                                    rangeFirst = it.first
                                    rangeLast = it.last
                                    rangeProposed = it.proposed
                                },
                                stay = staying?.let { range.saved != null && !TripStay.isInside(range, stayDays) },
                            ),
                        )
                        Spacer(Modifier.height(32.dp))
                        val inPlace = LocalSheetsInPlace.current
                        if (inPlace !=
                            null
                        ) {
                            Spacer(Modifier.height(inPlace.bottomInset))
                        } else {
                            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun sections(
    name: String,
    onName: (String) -> Unit,
    place: Place?,
    canFindPlace: Boolean,
    onFind: () -> Unit,
    onRemovePlace: () -> Unit,
    hasDates: Boolean,
    onHasDates: (Boolean) -> Unit,
    range: DateRangePick,
    today: String,
    onRange: (DateRangePick) -> Unit,
    // F5 §3: a stay's dates section, with whether the nights leave the stop's days; null for a stop's.
    stay: Boolean? = null,
): List<FormSection> {
    val colors = ClearlistTheme.colors
    val namePrompt = stringResource(R.string.stop_name)
    return listOf(
        FormSection(
            null,
            listOf { position ->
                FormRow(position) {
                    Box(Modifier.weight(1f).testTag("stop-name"), contentAlignment = Alignment.CenterStart) {
                        if (name.isEmpty()) BasicText(namePrompt, style = formBody(formSecondaryText()), maxLines = 1)
                        BasicTextField(
                            name,
                            onName,
                            textStyle = formBody(colors.text),
                            cursorBrush = SolidColor(colors.accent),
                            singleLine = true,
                        )
                    }
                }
            },
        ),
        FormSection(
            stringResource(R.string.stop_place),
            buildList {
                if (place != null) {
                    add { position -> PickedPlaceRow(position, place, canFindPlace, onFind) }
                    add { position ->
                        FormActionRow(
                            position,
                            stringResource(R.string.event_remove_place),
                            onClick = onRemovePlace,
                            modifier = Modifier.testTag("stop-place-remove"),
                        )
                    }
                } else {
                    add { position ->
                        FormActionRow(
                            position,
                            stringResource(R.string.event_find_on_map),
                            onClick = onFind,
                            enabled = canFindPlace,
                            modifier = Modifier.testTag("stop-place"),
                            symbol = "magnifyingglass",
                        )
                    }
                }
            },
        ),
        if (stay != null) {
            staySection(range, today, onRange, outside = stay)
        } else {
            FormSection(
                null,
                buildList {
                    add { position ->
                        FormToggleRow(
                            position,
                            stringResource(R.string.stop_dates_toggle),
                            hasDates,
                            onHasDates,
                            Modifier.testTag("stop-dates-toggle"),
                        )
                    }
                    if (hasDates) {
                        add { position ->
                            FormRow(position, vertical = CALENDAR_ROW_PADDING) {
                                RangeCalendar(range, onRange, today, Modifier.weight(1f))
                            }
                        }
                    }
                },
            )
        },
    )
}

/** F5 §3 (iOS `staySection`): the nights, always on (a stay has dates), and a footer saying what Add writes. */
@Composable
private fun staySection(
    range: DateRangePick,
    today: String,
    onRange: (DateRangePick) -> Unit,
    outside: Boolean,
): FormSection {
    val note = stringResource(R.string.stay_note)
    val outsideText = stringResource(R.string.stay_outside)
    val secondary = formSecondaryText()
    val warning = ClearlistTheme.tokens.system.red
    return FormSection(
        null,
        listOf { position ->
            FormRow(position, vertical = CALENDAR_ROW_PADDING) {
                RangeCalendar(range, onRange, today, Modifier.weight(1f))
            }
        },
        footer = if (outside) "$note\n$outsideText" else note,
        footerContent = {
            BasicText(note, Modifier.testTag("stay-note"), style = formTextStyle(AppTextStyle.FOOTNOTE, secondary))
            if (outside) {
                BasicText(
                    outsideText,
                    Modifier.padding(top = 4.dp).testTag("stay-outside"),
                    style = formTextStyle(AppTextStyle.FOOTNOTE, warning),
                )
            }
        },
    )
}

/** The picked place's row: its name and address; tapping it opens Find a Place (iOS `placeSection`, :113-136). */
@Composable
private fun PickedPlaceRow(
    position: com.mwbm.clearlist.core.designsystem.component.FormRowPosition,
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
            .testTag("stop-place")
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = hint, onClick = onOpen)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                onClick(hint) {
                    onOpen()
                    true
                }
            },
    ) {
        Symbol("mappin.and.ellipse", 17f, formSecondaryText())
        Spacer(Modifier.width(10.dp))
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

private fun zoneOf(id: String?): ZoneId? =
    id?.let {
        try {
            ZoneId.of(it)
        } catch (_: DateTimeException) {
            null
        }
    }

private val CALENDAR_ROW_PADDING = 8.dp
private const val DISABLED_ALPHA = 0.5f

/** Whether the device shows 24-hour times. */
@Composable
internal fun rememberUse24Hour(): Boolean = DateFormat.is24HourFormat(androidx.compose.ui.platform.LocalContext.current)

/** The detent Stop Details opens at (iOS `presentationDetents([.medium, .large])`); a test or screenshot may open it taller. */
internal val LocalStopSheetDetent = androidx.compose.runtime.staticCompositionLocalOf<SheetDetent> { SheetDetent.Medium }
