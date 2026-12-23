package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.TravelDirections
import com.mwbm.clearlist.core.featureslogic.TravelMath
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TravelRequest
import com.mwbm.clearlist.core.featureslogic.TravelRequests
import com.mwbm.clearlist.core.featureslogic.TravelText
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.platform.openGoogleMapsDirections
import com.mwbm.clearlist.core.platform.openLink
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId

/** Opens a directions link: Apple Maps' in the browser, Google Maps' in its app when installed, else the browser (iOS `TravelOpener`). */
internal class DirectionsOpener(
    val appleMaps: (String) -> Unit,
    val googleMaps: (String) -> Unit,
)

@Composable
internal fun rememberDirectionsOpener(): DirectionsOpener {
    val context = LocalContext.current
    return remember(context) { DirectionsOpener({ context.openLink(it) }, { context.openGoogleMapsDirections(it) }) }
}

/** The opener the gap rows use, replaceable so a test sees what was opened. */
internal val LocalDirectionsOpener = androidx.compose.runtime.compositionLocalOf<DirectionsOpener?> { null }

/** The gap (its earlier plan's lowercase uuid) whose menu starts open: a screenshot shows the menu without tapping, as iOS's captures do. */
internal val LocalTravelMenuOpen = androidx.compose.runtime.compositionLocalOf<String?> { null }

/** The plan's place as a point for routing (iOS `ListItem.travelPoint`, ViewsTravelGap.swift:48). */
internal fun ListItem.travelPoint(): com.mwbm.clearlist.core.featureslogic.TravelPoint? =
    place?.let {
        com.mwbm.clearlist.core.featureslogic
            .TravelPoint(it.latitude, it.longitude)
    }

/**
 * What the row asks the travel store for, or null: nothing when either plan has no place, and nothing when the earlier plan "ends
 * elsewhere" (`travelModeToNext == "none"`, a flight's departure): no row, no request (iOS `TravelGapSlot.makeRequest`,
 * ViewsTravelGap.swift:61-69).
 */
internal fun travelRequest(
    from: ListItem,
    to: ListItem,
    mode: TravelMode,
    zone: ZoneId,
): TravelRequest? {
    if (from.travelModeToNext == TravelMode.NO_GAP) return null
    val a = from.travelPoint() ?: return null
    val b = to.travelPoint() ?: return null
    return TravelRequests.of(a, b, mode, from.planEnd?.epochSecond, zone)
}

/**
 * The row between two plans that both have a place (iOS `TravelGapSlot`, ViewsTravelGap.swift:40-180): a mode icon and the travel
 * time, then "8 min late" in amber when the trip won't fit, else "Leave by 10:42" during the trip. It opens a menu to change the
 * mode for this gap (stored on the earlier plan as `travelModeToNext`, which syncs) or to open directions. A gap with no known time
 * reads "Directions"; a stale or failed value is greyed and spoken with "; last known".
 *
 * [to] is the next live plan (a crossed-out plan between is skipped, as the rules do). The row asks for its time only while
 * [active] (on screen, on the current page) and takes the request back when it leaves before the second's wait is over. "Leave by"
 * is recomputed each minute. Identifiers use the earlier plan's lowercase uuid: `gap-<from>`, `gap-mode-<from>-<mode>`,
 * `gap-apple-<from>`, `gap-google-<from>`. [leading] is the space on the leading side (the Day screen's time rail); with none the
 * row pads 16 dp as the agenda's cards do.
 */
@Composable
internal fun TravelGapRow(
    from: ListItem,
    to: ListItem,
    stop: com.mwbm.clearlist.core.model.ClearList,
    zone: ZoneId,
    state: TripState,
    actions: TripActions,
    modifier: Modifier = Modifier,
    leading: Dp = 0.dp,
    active: Boolean = true,
) {
    val colors = ClearlistTheme.colors
    val fromId = from.id.toString().lowercase()
    val slot = "$fromId|${to.id.toString().lowercase()}"
    val mode = TravelMode.effective(from.travelModeToNext, state.defaultTravelMode)
    // Nothing to ask for without both places, or when the earlier plan ends elsewhere ("none": a flight's departure).
    val request =
        remember(from.place, to.place, from.travelModeToNext, mode, from.endAt, from.startAt, from.durationMinutes, zone) {
            travelRequest(from, to, mode, zone)
        } ?: return
    // Ask only while this row is on screen on the current page; leaving takes a still-waiting request back.
    DisposableEffect(active, request) {
        if (active) actions.wantTravel(slot, request)
        onDispose { if (active) actions.unwantTravel(slot, request) }
    }
    val store = state.travel
    val eta = state.travelRevision.let { store?.value(request) }
    val minutes = eta?.seconds?.let(TravelMath::minutes)
    // "Leave by" moves with the clock: the row reads it again each minute while it is on screen.
    val tripNow = LocalTripNow.current
    // Stable across recompositions, so the ticker below isn't cancelled and relaunched by each one.
    val clock: () -> Instant = remember(store, tripNow) { store?.let { { it.now } } ?: tripNow }
    val now by produceState(clock(), clock) {
        while (true) {
            value = clock()
            delay(MINUTE_MILLIS - clock().toEpochMilli() % MINUTE_MILLIS)
        }
    }
    val tripDays = state.tripDays()
    val verdict =
        if (minutes == null) {
            TravelMath.Verdict.None
        } else {
            val today = TripTime.localDate(now, zone)
            val shows = TravelMath.showsLeaveBy(from.dayDate.orEmpty(), today, tripDays.firstOrNull(), tripDays.lastOrNull())
            TravelMath.verdict(minutes, from.planEnd?.epochSecond, to.startAt?.epochSecond, shows, now.epochSecond)
        }
    val leaveClock = (verdict as? TravelMath.Verdict.LeaveBy)?.let { TripText.time(Instant.ofEpochSecond(it.epoch), zone) }
    val stale = eta?.isStale == true
    val spoken = TravelText.sentence(minutes, mode, to.name, verdict, leaveClock, stale)
    val hint = stringResource(R.string.travel_hint)
    val warning = WarningText.color()
    val opener = LocalDirectionsOpener.current ?: rememberDirectionsOpener()
    val startsOpen = LocalTravelMenuOpen.current == fromId
    var open by remember { mutableStateOf(startsOpen) }
    val entries = travelMenu(fromId, mode, request, state.access.canEdit, opener) { actions.setTravelMode(stop.id, from.id, it) }
    val textColor = if (stale) colors.textTertiary else colors.textSecondary
    Row(
        modifier.fillMaxWidth().padding(horizontal = if (leading == 0.dp) 16.dp else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(leading))
        Box {
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .clickable(onClickLabel = hint, role = Role.Button) { open = true }
                    .semantics {
                        testTag = "gap-$fromId"
                        contentDescription = spoken
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    Modifier.clearAndSetSemantics {},
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Symbol(TravelText.symbol(mode), 13f, textColor)
                    BasicText(
                        minutes?.let(TravelText::time) ?: stringResource(R.string.travel_directions),
                        style = appNumber(13f, textColor, FontWeight.Medium),
                    )
                    when (verdict) {
                        is TravelMath.Verdict.Late -> {
                            Symbol("exclamationmark.triangle.fill", 13f, warning)
                            BasicText(TravelText.late(verdict.minutes), style = appText(13f, warning, FontWeight.Medium))
                        }
                        is TravelMath.Verdict.LeaveBy ->
                            leaveClock?.let { BasicText("· " + TravelText.leaveBy(it), style = appText(13f, textColor, FontWeight.Medium)) }
                        TravelMath.Verdict.None -> Unit
                    }
                }
            }
            ContextMenu(open, onDismiss = { open = false }, entries = entries)
        }
    }
}

/** The gap's menu (iOS `TravelGapSlot.menu`, ViewsTravelGap.swift:153-179): the three modes (a tick on the current one) for an editor, then both maps. */
@Composable
private fun travelMenu(
    fromId: String,
    mode: TravelMode,
    request: TravelRequest,
    canEdit: Boolean,
    opener: DirectionsOpener,
    onMode: (TravelMode) -> Unit,
): List<MenuEntry> {
    val names =
        mapOf(
            TravelMode.WALK to stringResource(R.string.travel_walk),
            TravelMode.DRIVE to stringResource(R.string.travel_drive),
            TravelMode.TRANSIT to stringResource(R.string.travel_transit),
        )
    val apple = stringResource(R.string.travel_apple_maps)
    val google = stringResource(R.string.travel_google_maps)
    return buildList {
        if (canEdit) {
            for (option in TravelMode.entries) {
                add(
                    MenuEntry(
                        names.getValue(option),
                        TravelText.symbol(option),
                        checked = option == mode,
                        tag = "gap-mode-$fromId-${option.raw}",
                        onClick = { onMode(option) },
                    ),
                )
            }
        }
        add(
            MenuEntry(
                apple,
                "arrow.triangle.turn.up.right.diamond",
                divided = canEdit,
                tag = "gap-apple-$fromId",
                onClick = { opener.appleMaps(TravelDirections.appleMaps(request.from, request.to, mode)) },
            ),
        )
        add(
            MenuEntry(
                google,
                "arrow.triangle.turn.up.right.diamond",
                tag = "gap-google-$fromId",
                onClick = { opener.googleMaps(TravelDirections.googleMaps(request.from, request.to, mode)) },
            ),
        )
    }
}

private const val MINUTE_MILLIS = 60_000L
