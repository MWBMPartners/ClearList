package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Contrast
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.featureslogic.DayMap
import com.mwbm.clearlist.core.featureslogic.DayMapCaption
import com.mwbm.clearlist.core.featureslogic.DayMapLayout
import com.mwbm.clearlist.core.featureslogic.DayMapPin
import com.mwbm.clearlist.core.featureslogic.DayMapPlan
import com.mwbm.clearlist.core.featureslogic.DayMapStyle
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.platform.openGoogleMapsDirections
import com.mwbm.clearlist.core.platform.openLink
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_CENTRE
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_HEIGHT
import kotlinx.coroutines.launch

// The Day map (holiday plan M9a, docs/plans/designs/M9a-now-next-map-optimise.md §3.4; iOS ViewsDayMapSheet.swift): a sheet from the Day
// screen's "Map" button with numbered pins joined by a dashed line, the selected stop's card with "Directions", and the stops as a list
// (which TalkBack users never need the map for). No user location, no geocoding, no directions request: MapLibre draws OpenFreeMap's
// tiles and the app hands the route to Google Maps on tap.
//   day-map-sheet, day-map-done, day-map-view, day-map-pin-<uuid>, day-map-card, day-map-open, day-map-row-<uuid>, day-map-unplaced,
//   day-map-empty; Android only: day-map-attribution, day-map-fallback.
// Deviations: the sheet is the design system's (LocalSheetWindow), as the other trip sheets are, not a Material ModalBottomSheet; and the
// renderer is also told where a tapped row wants the camera ([DayMapFocus]), which iOS does through its `position` binding.

/** A row's tap asks the map to centre on [pin]; [serial] makes a second tap on the same row move the camera again. */
internal data class DayMapFocus(
    val pin: String,
    val serial: Int,
)

/** What draws the pins and the route: MapLibre on a device ([MapLibreDayMap]), [RouteSchematic] when it can't load and in tests. */
internal fun interface DayMapRenderer {
    @Composable
    fun Render(
        pins: List<DayMapPin>,
        selected: String?,
        accent: Color,
        focus: DayMapFocus?,
        onSelect: (String) -> Unit,
        modifier: Modifier,
        /** Whether the pins are joined in order. Where to stay's map draws no lines. */
        route: Boolean,
    )
}

/** The renderer the sheet uses: MapLibre. Tests and screenshots provide [RouteSchematic], so no test ever loads a tile or a style. */
internal val LocalDayMapRenderer = staticCompositionLocalOf<DayMapRenderer> { MapLibreDayMap }

/** Whether the Day screen opens with its map sheet showing: a screenshot shows the sheet without tapping (a ripple mid-fade isn't repeatable). */
internal val LocalDayMapOpen = compositionLocalOf { false }

/** Opens "Directions" (Google Maps, else the browser) and the attribution's copyright page, replaceable so a test sees what was opened. */
internal class DayMapOpener(
    val openMaps: (String) -> Unit,
    val openLink: (String) -> Unit,
)

internal val LocalDayMapOpener = compositionLocalOf<DayMapOpener?> { null }

/** The opener in use: Google Maps, else the browser (also the Now and next card's Directions, F4 §2). */
@Composable
internal fun rememberDayMapOpener(): DayMapOpener {
    val context = LocalContext.current
    return remember(context) { DayMapOpener({ context.openGoogleMapsDirections(it) }, { context.openLink(it) }) }
}

/** A plan as the map reads it (iOS `DayMapPlan.init(_ item:)`, ViewsDayMapSheet.swift:21-26): its id lowercase. */
internal fun dayMapPlan(item: ListItem): DayMapPlan =
    DayMapPlan(
        id = item.id.toString().lowercase(),
        name = item.name,
        point = item.travelPoint(),
        start = item.startAt?.epochSecond,
        checked = item.isChecked,
        crossedOut = item.isCrossedOut,
        travelModeToNext = item.travelModeToNext,
    )

/** The plans of [day] on [stop] as the map's rules read them, in the order the Day screen shows them. */
internal fun dayMapPlans(
    state: TripState,
    stop: ClearList,
    day: String,
): List<DayMapPlan> = TripPlanEdits.plans(state.items(stop.id), day).map(::dayMapPlan)

/** Whether the Day screen shows its Map button: the flag is on and the day has a placed plan that isn't crossed out. */
internal fun showsDayMapButton(
    state: TripState,
    stop: ClearList,
    day: String,
): Boolean = com.mwbm.clearlist.core.featureslogic.TripFeatures.DAY_MAP && DayMap.isAvailable(dayMapPlans(state, stop, day))

/**
 * The Day map (iOS `DayMapSheet`, ViewsDayMapSheet.swift:41-; `day-map-sheet`), titled as the Day screen is, with Done (`day-map-done`).
 * The selection starts on the next stop and survives edits while its pin exists, else it goes back to the next stop. When the plans
 * change to no pins while it is open, the map and list give way to "No Places on This Day" (`day-map-empty`).
 */
@Composable
internal fun DayMapSheet(
    stop: ClearList,
    state: TripState,
    day: String,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val zone = state.zone(stop)
    val accent = ClearlistTheme.tokens.listBaseColor(stop.accentColorHex)
    val tripDays = state.tripDays()
    val now = LocalTripNow.current()
    val isToday = TripTime.localDate(now, zone) == day
    val items = TripPlanEdits.plans(state.items(stop.id), day)
    val plans = items.map(::dayMapPlan)
    val pins = DayMap.pins(plans, state.defaultTravelMode)
    val byId = items.associateBy { it.id.toString().lowercase() }
    val next = DayMap.nextStop(pins, isToday, now.epochSecond)
    var selection by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = selection?.takeIf { id -> pins.any { it.id == id } } ?: next
    var focus by remember { mutableStateOf<DayMapFocus?>(null) }
    val serial = remember { mutableIntStateOf(0) }
    val title = TripText.dayTitle(TripTime.dayNumber(day, tripDays) ?: 1, day)
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Large), SheetDetent.Large)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    LocalSheetWindow.current.Show(sheet, { dismiss() }, showsGrabber = false, containerColor = colors.canvas) {
        Column(Modifier.fillMaxSize().testTag("day-map-sheet").semantics { paneTitle = title }) {
            SheetBar(
                title,
                height = FORM_BAR_HEIGHT,
                centre = FORM_BAR_CENTRE,
                trailing = {
                    SheetButton(
                        stringResource(R.string.day_map_done),
                        appText(17f, colors.text, FontWeight.SemiBold),
                        modifier = Modifier.testTag("day-map-done"),
                    ) { close() }
                },
            )
            if (pins.isEmpty()) {
                DayMapEmpty()
            } else {
                DayMapContent(
                    pins,
                    byId,
                    DayMap.unplacedCount(plans),
                    selected,
                    focus,
                    accent,
                    zone,
                    isToday,
                    now.epochSecond,
                    onPin = { selection = it },
                    onRow = {
                        selection = it
                        serial.intValue += 1
                        focus = DayMapFocus(it, serial.intValue)
                    },
                )
            }
        }
    }
}

/**
 * "No Places on This Day" (iOS `ContentUnavailableView`, ViewsDayMapSheet.swift:63-67): the map symbol, the title and what to
 * do, centred, as the app's other empty states draw it.
 */
@Composable
private fun DayMapEmpty() {
    val colors = ClearlistTheme.colors
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp)
            .semantics(mergeDescendants = true) {}
            .testTag("day-map-empty"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Symbol("map", 44f, colors.textSecondary)
        Spacer(Modifier.height(14.dp))
        BasicText(
            stringResource(R.string.day_map_empty_title),
            Modifier.semantics { heading() },
            style = appText(22f, colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(4.dp))
        BasicText(
            stringResource(R.string.day_map_empty_message),
            style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
    }
}

@Composable
private fun DayMapContent(
    pins: List<DayMapPin>,
    byId: Map<String, ListItem>,
    unplaced: Int,
    selected: String?,
    focus: DayMapFocus?,
    accent: Color,
    zone: java.time.ZoneId,
    isToday: Boolean,
    now: Long,
    onPin: (String) -> Unit,
    onRow: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val accessible = DayMapLayout.isAccessible(LocalDensity.current.fontScale)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val mapHeight = DayMapLayout.mapHeight(maxHeight.value, accessible).dp
        Column(Modifier.fillMaxSize()) {
            DayMapSurface(pins, selected, accent, focus, onPin, Modifier.fillMaxWidth().height(mapHeight))
            val pin = pins.firstOrNull { it.id == selected }
            val item = pin?.let { byId[it.id] }
            if (pin != null && item != null) {
                DayMapCard(
                    pin,
                    item,
                    DayMap.caption(pin, pins, isToday, now),
                    zone,
                    accessible,
                    Modifier.padding(horizontal = 16.dp).padding(top = 12.dp),
                )
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
                items(pins, key = { it.id }) { row ->
                    val planItem = byId[row.id]
                    if (planItem != null) DayMapRow(row, planItem, row.id == selected, accent, zone) { onRow(row.id) }
                }
                if (unplaced > 0) {
                    item {
                        BasicText(
                            pluralStringResource(R.plurals.day_map_unplaced, unplaced, unplaced),
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("day-map-unplaced"),
                            style = appText(13f, colors.textSecondary),
                        )
                    }
                }
            }
        }
    }
}

/** The map (`day-map-view`): the renderer's, with the attribution always over its bottom start (`day-map-attribution`). */
@Composable
internal fun DayMapSurface(
    pins: List<DayMapPin>,
    selected: String?,
    accent: Color,
    focus: DayMapFocus?,
    onSelect: (String) -> Unit,
    modifier: Modifier,
    route: Boolean = true,
    description: String = pluralStringResource(R.plurals.day_map_description, pins.size, pins.size),
    tag: String = "day-map-view",
) {
    val colors = ClearlistTheme.colors
    val opener = LocalDayMapOpener.current ?: rememberDayMapOpener()
    Box(modifier.testTag(tag).semantics { contentDescription = description }) {
        LocalDayMapRenderer.current.Render(pins, selected, accent, focus, onSelect, Modifier.fillMaxSize(), route)
        BasicText(
            stringResource(R.string.day_map_attribution),
            Modifier
                .align(Alignment.BottomStart)
                .padding(4.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(colors.surface.copy(alpha = ATTRIBUTION_ALPHA))
                .clickable(role = Role.Button) { opener.openLink(DayMapStyle.COPYRIGHT_URL) }
                .padding(horizontal = 6.dp, vertical = 2.dp)
                .testTag("day-map-attribution"),
            style = appText(10f, colors.textSecondary),
        )
    }
}

private const val ATTRIBUTION_ALPHA = 0.85f

/** What a stop shows besides its name: its time, else "No time", then " · " and its place when that differs from the name. */
@Composable
private fun details(
    item: ListItem,
    zone: java.time.ZoneId,
): String {
    val time = TripText.planTime(item.startAt, item.endAt, item.durationMinutes, zone) ?: stringResource(R.string.day_map_no_time)
    val place = item.place?.name
    return if (!place.isNullOrEmpty() && place != item.name) "$time · $place" else time
}

@Composable
private fun captionText(caption: DayMapCaption): String =
    when (caption) {
        DayMapCaption.NextStop -> stringResource(R.string.day_map_next_plan)
        is DayMapCaption.StopOf -> stringResource(R.string.day_map_plan_of, caption.number, caption.total)
    }

/**
 * The selected stop's card (`day-map-card` is its text block only): the caption, the name, the details and "Directions"
 * (`day-map-open`).
 */
@Composable
private fun DayMapCard(
    pin: DayMapPin,
    item: ListItem,
    caption: DayMapCaption,
    zone: java.time.ZoneId,
    stacked: Boolean,
    modifier: Modifier,
) {
    val colors = ClearlistTheme.colors
    val opener = LocalDayMapOpener.current ?: rememberDayMapOpener()
    val text: @Composable (Modifier) -> Unit = { textModifier ->
        Column(
            textModifier.semantics(mergeDescendants = true) {}.testTag("day-map-card"),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            BasicText(captionText(caption), style = appText(12f, colors.textSecondary, FontWeight.SemiBold))
            BasicText(pin.name, style = appText(17f, colors.text, FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
            BasicText(details(item, zone), style = appText(15f, colors.textSecondary))
        }
    }
    val open: @Composable () -> Unit = {
        OpenInMapsButton { opener.openMaps(DayMap.googleMaps(pin.point, pin.modeIn)) }
    }
    val shape = RoundedCornerShape(12.dp)
    if (stacked) {
        Column(
            modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surface)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            text(Modifier.fillMaxWidth())
            open()
        }
    } else {
        Row(
            modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surface)
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            text(Modifier.weight(1f))
            open()
        }
    }
}

/** The primary button, in the accent: 48 dp tall, the symbol then the words. */
@Composable
private fun OpenInMapsButton(onClick: () -> Unit) {
    val tokens = ClearlistTheme.tokens
    val label = stringResource(R.string.day_map_open)
    val shape = RoundedCornerShape(24.dp)
    Row(
        Modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(tokens.colors.accentFill, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp)
            .testTag("day-map-open")
            .semantics { contentDescription = label },
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("arrow.triangle.turn.up.right.diamond", 15f, tokens.colors.onAccentFill)
        BasicText(label, style = appText(15f, tokens.colors.onAccentFill, FontWeight.SemiBold))
    }
}

/** A stop's row (`day-map-row-<uuid>`): one element, "Plan 2, <the plan's label>", selected when it is the card's stop. */
@Composable
private fun DayMapRow(
    pin: DayMapPin,
    item: ListItem,
    selected: Boolean,
    accent: Color,
    zone: java.time.ZoneId,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val label =
        stringResource(
            R.string.day_map_pin_label,
            pin.number,
            TripText.planLabel(
                item.name,
                item.startAt,
                item.endAt,
                item.durationMinutes,
                zone,
                item.place?.name,
                item.bookingRef,
                item.costMinor,
                item.currency,
                item.isChecked,
                item.isCrossedOut,
            ),
        )
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clearAndSetSemantics {
                testTag = "day-map-row-${pin.id}"
                contentDescription = label
                role = Role.Button
                this.selected = selected
                onClick {
                    onClick()
                    true
                }
            },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DayMapBadge(pin.number, accent, selected = false, done = pin.checked)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(pin.name, style = appText(17f, colors.text))
            BasicText(details(item, zone), style = appText(15f, colors.textSecondary))
        }
    }
}

/**
 * A numbered pin (iOS `DayMapBadge`, ViewsDayMapSheet.swift:226-): an accent disc with a white ring, 28 dp; selected 36 dp with a thicker
 * ring; done, faded to 55% with a tick in place of the number.
 */
@Composable
internal fun DayMapBadge(
    number: Int,
    accent: Color,
    selected: Boolean,
    done: Boolean,
    modifier: Modifier = Modifier,
) {
    // The number and tick read on the list's colour (white on Teal or Amber is 1.4:1); the ring stays white.
    val ink = Contrast.textOn(accent)
    Box(
        modifier
            .size(if (selected) SELECTED_BADGE else BADGE)
            .alpha(if (done) DONE_ALPHA else 1f)
            .background(accent, CircleShape)
            .border(if (selected) 3.dp else 2.dp, Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        // iOS draws the badge in a fixed 13 pt, whatever the text size: the disc is the same size, so the glyph is too.
        if (done) {
            Symbol("checkmark", 13f, ink, scales = false)
        } else {
            BasicText(number.toString(), style = appNumber(13f / LocalDensity.current.fontScale, ink, FontWeight.Bold))
        }
    }
}

private val BADGE = 28.dp
private val SELECTED_BADGE = 36.dp
private const val DONE_ALPHA = 0.55f
