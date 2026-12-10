package com.mwbm.clearlist.feature.trip

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.DateRangePick
import com.mwbm.clearlist.core.featureslogic.EventPlace
import com.mwbm.clearlist.core.featureslogic.TravelPoint
import com.mwbm.clearlist.core.featureslogic.TripStay
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.feature.listdetail.ContextMenu
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_CENTRE
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_HEIGHT
import com.mwbm.clearlist.feature.listdetail.MenuEntry
import com.mwbm.clearlist.feature.listdetail.PlaceSearchPage
import kotlinx.coroutines.launch
import java.time.DateTimeException
import java.time.ZoneId
import java.util.Locale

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

    /**
     * F5 §3 (docs/plans/designs/F5-trip-setup.md): a hotel and its nights in a stop (or a trip without stops). F6 §2: [stop] is
     * where the sheet was opened, a leg or a node with legs below it; the stay goes in the leg the hotel picks.
     */
    data class Stay(
        val stop: ClearList,
    ) : StopDetailsMode
}

/** F5 §3: a leg, the node a stay goes in: no stops of its own and a night, two days or more (iOS `TripSheet.isStayLeg`). */
internal fun TripState.isStayLeg(node: ClearList): Boolean = children(node.id).isEmpty() && days(node).size >= 2

/**
 * F6 §2 (docs/plans/designs/F6-stay-finds-its-leg.md): Add Stay is offered on a leg, and on a node with one below (iOS
 * `TripSheet.offersStay`).
 */
internal fun TripState.offersStay(node: ClearList): Boolean = isStayLeg(node) || TripTree.descendants(node.id, lists).any { isStayLeg(it) }

/** F6 §1: the legs at or below [node], in the trip's order: by first day, then tree order (iOS `TripSheet.stayLegs`). */
internal fun TripState.stayLegs(node: ClearList): List<ClearList> =
    (listOf(node) + TripTree.descendants(node.id, lists))
        .withIndex()
        .filter { isStayLeg(it.value) }
        .sortedWith(compareBy<IndexedValue<ClearList>>({ days(it.value).first() }, { it.index }))
        .map { it.value }

/**
 * F6 §1: a leg as `TripStay.leg` reads it. Its point is its place's, else the nearest ancestor's, as booking import reads a
 * stop's (iOS `TripSheet.stayLeg`).
 */
internal fun TripState.stayLeg(leg: ClearList): TripStay.Leg {
    val point =
        generateSequence(leg) { node -> node.parentListId?.let { list(it) }?.takeIf { it.id != node.id } }
            .take(TripLayout.MAX_DEPTH)
            .firstNotNullOfOrNull { EventPlace.effective(it) }
            ?.let { TravelPoint(it.latitude, it.longitude) }
    return TripStay.Leg(leg.id.toString(), leg.name, point, days(leg), items(leg.id).map { it.name to it.dayDate })
}

/** F5 §3: a leg's nights, from its last check-out, else its first day, to its last day (iOS `proposeNights`). */
internal fun TripState.stayNights(leg: ClearList?): DateRangePick? =
    leg?.let { TripStay.proposal(days(it), items(it.id).map { plan -> plan.name to plan.dayDate }) }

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
    /** F6 §2: the leg a stay opens on, chosen (Add Stay on a leg) or suggested (on the trip, with two legs or more). */
    val stayPick: TripStay.Pick? = null,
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
                    // F6 §2: the node itself when it's a leg (chosen), else the first of its legs with nights left (suggested).
                    val legs = state.stayLegs(mode.stop)
                    val pick = TripStay.Pick.opening(mode.stop.id.toString(), legs.map { state.stayLeg(it) })
                    val proposal = state.stayNights(legs.firstOrNull { it.id.toString() == pick.leg })
                    StopFormStart("", null, true, proposal?.first ?: today, proposal?.last, proposed = proposal != null, stayPick = pick)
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
    placeQuery: (String, TravelPoint?) -> Unit,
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
    // F6 §2: the leg shown and the leg the user chose (iOS `stayPick`). The app only suggests: a leg the user hasn't chosen
    // (the hotel's, or the first with nights left when Add Stay was opened on the trip) shows greyed until it is tapped.
    var stayLegId by rememberSaveable { mutableStateOf(opened.stayPick?.leg) }
    var stayChosenId by rememberSaveable { mutableStateOf(opened.stayPick?.chosen) }
    var stayByHotel by rememberSaveable { mutableStateOf(opened.stayPick?.byHotel == true) }
    val stayPick = TripStay.Pick(stayLegId, stayChosenId, stayByHotel)
    val setStayPick: (TripStay.Pick) -> Unit = {
        stayLegId = it.leg
        stayChosenId = it.chosen
        stayByHotel = it.byHotel
    }
    // F2 §4.2: a new stop starts on Find a Place when there is one (iOS's MapKit search always is; Android's needs the
    // places client); editing opens on the form. Add Stay (F5 §3) starts there too: the hotel's result names the stay.
    var searching by rememberSaveable { mutableStateOf(mode !is StopDetailsMode.Edit && state.canFindPlace) }
    val editing = mode as? StopDetailsMode.Edit
    val staying = mode as? StopDetailsMode.Stay
    // F6 §1: every leg of the trip, in its order: the hotel can go in any of them.
    val stayLegs = staying?.let { state.stayLegs(TripTree.root(it.stop, state.lists) ?: it.stop) }.orEmpty()
    // The leg shown: the stay goes in it once the user has chosen it.
    val stayLeg = stayLegs.firstOrNull { it.id.toString() == stayLegId }
    val stayDays = stayLeg?.let { state.days(it) }.orEmpty()
    // F6 §1: where the picked hotel is among the legs; null before one is picked.
    val stayMatch =
        place?.takeIf { staying != null }?.let {
            TripStay.leg(it, stayLegs.map { leg -> state.stayLeg(leg) }, stayChosenId ?: stayLegId)
        }
    // The zone the dates read in: the picked place's, else the node's / parent's. A stay's are its leg's: its plans read at
    // 15:00 and 11:00 on the leg's agenda, whatever zone the hotel's result names.
    val zone =
        when {
            staying != null -> state.zone(stayLeg ?: staying.stop)
            else -> zoneOf(place?.timeZoneId) ?: StopFormStart.baseZone(mode, state)
        }
    val proposeNights: (ClearList?) -> Unit = { leg ->
        val nights = state.stayNights(leg)
        rangeFirst = nights?.first
        rangeLast = nights?.last
        rangeProposed = nights != null
    }
    // F6 §2: a leg picked from the Stop menu is chosen. Another leg proposes its own nights, unless the nights were tapped and
    // fit it: the user's dates are theirs too.
    // F7 §2: a light tap when a suggestion becomes the user's (iOS `.sensoryFeedback(.selection)`, LIGHT as BillClaimScreen's).
    val haptics = rememberClearlistHaptics()
    val chooseStayLeg: (String) -> Unit = { id ->
        if (stayPick.isSuggestion) haptics(ClearlistHaptic.LIGHT)
        val moved = id != stayLegId
        val leg = stayLegs.firstOrNull { it.id.toString() == id }
        setStayPick(stayPick.choosing(id))
        val days = leg?.let { state.days(it) }.orEmpty()
        if (moved && (range.proposed || range.saved == null || !TripStay.isInside(range, days))) proposeNights(leg)
    }
    // F6 §2: the hotel suggests its leg; the user confirms it with a tap. The nights follow the suggestion unless they've been
    // tapped. A hotel far from every leg, or none (Remove Place), takes its suggestion with it (§9).
    val followHotel: (Place?) -> Unit = { hotel ->
        val match = TripStay.leg(hotel, stayLegs.map { state.stayLeg(it) }, stayChosenId ?: stayLegId)
        val next = stayPick.hotel(match)
        val moved = next.leg != stayLegId
        setStayPick(next)
        if (moved && (range.proposed || range.saved == null)) {
            proposeNights(stayLegs.firstOrNull { it.id.toString() == next.leg })
        }
    }
    val canSave =
        if (staying != null) {
            // F6 §2: a suggested leg waits for a tap.
            name.isNotBlank() && stayLeg != null && !stayPick.isSuggestion && TripStay.canAdd(range, stayDays)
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
                    // F7 §3: a hotel is looked for near the stay's leg first (its place, else its parent's).
                    onQuery = { placeQuery(it, stayLeg?.let { leg -> state.stayLeg(leg).point }) },
                    onResolve = resolvePlace,
                    onPicked = { picked ->
                        place = picked
                        if (name.isBlank()) name = picked.name
                        if (staying != null) followHotel(picked)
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
                                // are checked again where they're written, in its leg (F6).
                                val days = range.saved.takeIf { hasDates || staying != null }
                                onSave(StopForm(name, place, days?.first, days?.second, stayLeg?.id))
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
                                {
                                    place = null
                                    // F6 §9: a removed hotel's suggestion goes with it.
                                    if (staying != null) followHotel(null)
                                },
                                hasDates,
                                { hasDates = it },
                                range,
                                TripTime.localDate(state.now, zone),
                                onRange = {
                                    rangeFirst = it.first
                                    rangeLast = it.last
                                    rangeProposed = it.proposed
                                },
                                stay =
                                    staying?.let {
                                        StayFooter(
                                            outside = range.saved != null && !TripStay.isInside(range, stayDays),
                                            far = stayMatch?.far == true,
                                            suggested = stayPick.isSuggestion && stayLeg != null,
                                            byHotel = stayPick.byHotel && place != null,
                                            // F7 §2: the suggestion says why: "3 km", or "2 mi" where roads are signed in miles.
                                            distance =
                                                place?.let { hotel -> stayLeg?.let { TripStay.meters(hotel, state.stayLeg(it)) } }?.let {
                                                    TripStay.distanceText(it, TripStay.usesMiles(Locale.getDefault().country))
                                                },
                                            legName = stayLeg?.name.orEmpty(),
                                            legs = stayLegs.map { leg -> leg.id.toString() to stayLegLabel(state, leg) },
                                            leg = stayLegId,
                                            onLeg = chooseStayLeg,
                                            onConfirm = {
                                                setStayPick(stayPick.confirmed())
                                                haptics(ClearlistHaptic.LIGHT)
                                            },
                                        )
                                    },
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
    // F5 §3: a stay's dates section, with its leg and footer (F6 §2); null for a stop's.
    stay: StayFooter? = null,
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
            staySection(range, today, onRange, stay)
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

/**
 * F6 §2: what a stay's section shows besides its nights: the legs for the Stop row (id and "Cape Town · Sun 8 – Mon 15 Mar"),
 * the one shown, whether it is a suggestion still to confirm (and whether the hotel made it), and the footer's notes. F7 §2: the
 * hotel's distance from the leg ("3 km"; null for a leg without a place, matched by name) and the leg's name, for why.
 */
internal data class StayFooter(
    val outside: Boolean,
    val far: Boolean,
    val suggested: Boolean,
    val byHotel: Boolean,
    val distance: String?,
    val legName: String,
    val legs: List<Pair<String, String>>,
    val leg: String?,
    val onLeg: (String) -> Unit,
    val onConfirm: () -> Unit,
)

/** "Cape Town · Sun 8 – Mon 15 Mar" (iOS `stayLegLabel`). */
private fun stayLegLabel(
    state: TripState,
    leg: ClearList,
): String {
    val days = state.days(leg)
    val first = days.firstOrNull() ?: return leg.name
    return "${leg.name} · ${TripText.dayRange(first, days.last())}"
}

/**
 * F5 §3 (iOS `staySection`): the nights, always on (a stay has dates), and a footer saying what Add writes. F6 §2: the leg, as
 * a menu when the trip has two or more (`stay-stop`); a suggested one greyed, confirmed with a tap (`stay-stop-suggested`
 * says how); and whether the hotel is far from them all (`stay-far`, not red: a stopover hotel between stops is fine).
 */
@Composable
private fun staySection(
    range: DateRangePick,
    today: String,
    onRange: (DateRangePick) -> Unit,
    stay: StayFooter,
): FormSection {
    val note = stringResource(R.string.stay_note)
    val outsideText = stringResource(R.string.stay_outside)
    val farText = stringResource(R.string.stay_far)
    // F7 §2: the suggestion says why.
    val suggestedText =
        when {
            !stay.byHotel -> stringResource(R.string.stay_suggested)
            stay.distance != null -> stringResource(R.string.stay_suggested_near, stay.distance, stay.legName)
            else -> stringResource(R.string.stay_suggested_named, stay.legName)
        }
    val stopTitle = stringResource(R.string.stay_stop)
    val secondary = formSecondaryText()
    val warning = ClearlistTheme.tokens.system.red
    val extras =
        listOfNotNull(
            (suggestedText to "stay-stop-suggested").takeIf { stay.suggested },
            (farText to "stay-far").takeIf { stay.far },
        )
    return FormSection(
        null,
        buildList {
            if (stay.suggested || stay.legs.size >= 2) {
                add { position -> StayStopRow(position, stopTitle, stay) }
            }
            if (stay.suggested && stay.legs.size >= 2) add { position -> OtherStayLegsRow(position, stay) }
            add { position ->
                FormRow(position, vertical = CALENDAR_ROW_PADDING) {
                    RangeCalendar(range, onRange, today, Modifier.weight(1f))
                }
            }
        },
        footer = (listOf(note) + extras.map { it.first } + listOfNotNull(outsideText.takeIf { stay.outside })).joinToString("\n"),
        footerContent = {
            BasicText(note, Modifier.testTag("stay-note"), style = formTextStyle(AppTextStyle.FOOTNOTE, secondary))
            extras.forEach { (text, tag) ->
                BasicText(text, Modifier.padding(top = 4.dp).testTag(tag), style = formTextStyle(AppTextStyle.FOOTNOTE, secondary))
            }
            if (stay.outside) {
                BasicText(
                    outsideText,
                    Modifier.padding(top = 4.dp).testTag("stay-outside"),
                    style = formTextStyle(AppTextStyle.FOOTNOTE, warning),
                )
            }
        },
    )
}

/**
 * F6 §2: the Stop row. A chosen leg is a Form picker in iOS's menu style (`Picker("Stop").pickerStyle(.menu)`): the leg in
 * the accent with ⌃⌄, a tap opening the legs with the chosen one ticked. A suggested leg is iOS's
 * `Menu(primaryAction:)`: greyed with an empty check, a tap confirming it and touch and hold opening the legs; TalkBack
 * offers each leg as an action, as iOS's `accessibilityActions` do.
 */
@Composable
private fun StayStopRow(
    position: com.mwbm.clearlist.core.designsystem.component.FormRowPosition,
    title: String,
    stay: StayFooter,
) {
    val colors = ClearlistTheme.colors
    var open by remember { mutableStateOf(false) }
    val suggested = stay.suggested
    val confirmHint = stringResource(R.string.stay_confirm_hint)
    val suggestedState = stringResource(R.string.stay_suggested_state)
    val tap =
        if (suggested) {
            Modifier.combinedClickable(
                role = Role.Button,
                onClickLabel = confirmHint,
                onClick = stay.onConfirm,
                onLongClick = { open = true },
            )
        } else {
            // No click label: the title would read "Double-tap to Stop". TalkBack reads "Stop, {leg}, drop down list" and
            // its own "Double-tap to activate".
            Modifier.clickable(role = Role.DropdownList) { open = true }
        }
    FormRow(
        position,
        Modifier
            .testTag("stay-stop")
            .then(tap)
            .semantics(mergeDescendants = true) {
                if (suggested) {
                    // Not by grey alone: TalkBack says it is a suggestion (iOS's accessibilityValue).
                    stateDescription = suggestedState
                    customActions =
                        stay.legs.map { (id, label) ->
                            CustomAccessibilityAction(label) {
                                stay.onLeg(id)
                                true
                            }
                        }
                }
            },
    ) {
        BasicText(title, Modifier.weight(1f), style = formBody(colors.text))
        Box {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                val tint = if (suggested) formSecondaryText() else colors.accent
                BasicText(
                    stay.legs.firstOrNull { it.first == stay.leg }?.second.orEmpty(),
                    style = formBody(tint),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Symbol(if (suggested) "checkmark.circle" else "chevron.up.chevron.down", if (suggested) 17f else 13f, tint)
            }
            ContextMenu(
                open,
                onDismiss = { open = false },
                entries =
                    stay.legs.map { (id, label) ->
                        MenuEntry(label, null, checked = !suggested && id == stay.leg) { stay.onLeg(id) }
                    },
            )
        }
    }
}

/**
 * F7 §2 (iOS `otherStayLegs`): the other legs, in plain sight under the suggestion; touch and hold on it lists them too. A
 * row in the accent, as iOS's Menu label is in a Form, opening the legs but the suggested one.
 */
@Composable
private fun OtherStayLegsRow(
    position: com.mwbm.clearlist.core.designsystem.component.FormRowPosition,
    stay: StayFooter,
) {
    var open by remember { mutableStateOf(false) }
    FormRow(
        position,
        Modifier
            .testTag("stay-stop-other")
            .clickable(role = Role.Button) { open = true },
    ) {
        Box(Modifier.weight(1f)) {
            BasicText(stringResource(R.string.stay_stop_other), style = formBody(ClearlistTheme.colors.accent))
            ContextMenu(
                open,
                onDismiss = { open = false },
                entries = stay.legs.filter { it.first != stay.leg }.map { (id, label) -> MenuEntry(label, null) { stay.onLeg(id) } },
            )
        }
    }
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
