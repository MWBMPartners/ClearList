package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.StyleProgressBar
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.featureslogic.SavedPlaces
import com.mwbm.clearlist.core.featureslogic.StayDraft
import com.mwbm.clearlist.core.featureslogic.TripAccess
import com.mwbm.clearlist.core.featureslogic.TripHub
import com.mwbm.clearlist.core.featureslogic.TripHubFacts
import com.mwbm.clearlist.core.featureslogic.TripHubResult
import com.mwbm.clearlist.core.featureslogic.TripHubStep
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTravel
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.tripBudget
import com.mwbm.clearlist.core.featureslogic.tripTravellers
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import java.time.Instant
import java.util.Locale
import java.util.UUID

/** The words for this configuration. */
@Composable
internal fun rememberHubText(): TripHubText {
    val resources = LocalResources.current
    val context = LocalContext.current
    return remember(resources, context) { TripHubText(resources) }
}

/** What a tap on the hub asks for. */
internal class TripHubTaps(
    val openPlan: (list: UUID, item: UUID) -> Unit = { _, _ -> },
    val openList: (UUID) -> Unit = {},
    val editTrip: () -> Unit = {},
    val editFacts: () -> Unit = {},
    val addPacking: () -> Unit = {},
    val stay: () -> Unit = {},
    val copy: () -> Unit = {},
)

/**
 * The trip hub (ClearList V2 P7-1, API_CONTRACT §18.5; iOS ViewsTripHubSection.swift), at the top of the trip's own screen:
 * the next step, travellers and budget, overlaps, bookings with their cancel-by dates, packing, where to stay and copying a
 * finished trip. What it says is `TripHub`'s. A part with nothing to say is left out.
 */
@Composable
internal fun TripHubCards(
    ui: TripHubUi,
    access: TripAccess,
    taps: TripHubTaps,
    modifier: Modifier = Modifier,
    /** Why the last tap on the hub didn't go through. */
    error: String? = null,
) {
    val facts = ui.facts ?: return
    val words = rememberHubText()
    val input = remember(facts, ui.now, ui.bills) { facts.input(ui.now, ui.bills) }
    val hub = remember(input) { TripHub.make(input) }
    val bookings = remember(input) { TripHubText.bookings(input.plans) }
    Column(modifier.fillMaxWidth().testTag("trip-hub"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (error != null) {
            BasicText(
                error,
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("trip-hub-error"),
                style = appText(13f, WarningText.color()),
            )
        }
        NextStep(hub, facts, words, access, taps) { id -> input.plans.firstOrNull { it.id == id }?.name }
        Facts(hub, facts, words, access, taps)
        Overlaps(hub, facts, words, taps)
        if (bookings.isNotEmpty()) Bookings(bookings, hub, facts, words, input.now, taps)
        if (hub.phase != "over") GettingThere(facts, words, ui.now, taps)
        Packing(facts, words, access, taps)
        SavedPlacesCard(facts, words, taps)
        Planning(hub, facts, access, taps)
    }
}

@Composable
private fun HubCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().styledCard().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        StyleSectionTitle(title)
        content()
    }
}

@Composable
private fun secondary(): TextStyle = appText(13f, ClearlistTheme.colors.textSecondary)

@Composable
private fun primary(weight: FontWeight = FontWeight.Normal): TextStyle = appText(16f, ClearlistTheme.colors.text, weight)

/** A row of the hub at least 48 tall; a button when it does something. */
@Composable
private fun HubRow(
    tag: String,
    onClick: (() -> Unit)?,
    spoken: String? = null,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .testTag(tag)
            .then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick))
            .semantics(mergeDescendants = true) { if (spoken != null) contentDescription = spoken }
            .heightIn(min = 48.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        // Spoken whole, the row's own texts aren't read again.
        Column(
            if (spoken == null) Modifier else Modifier.clearAndSetSemantics {},
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) { content() }
    }
}

/** An action of a card: its symbol and words, in the accent. */
@Composable
internal fun HubAction(
    title: String,
    symbol: String,
    tag: String,
    onClick: () -> Unit,
) {
    val accent = ClearlistTheme.colors.accent
    Row(
        Modifier
            .fillMaxWidth()
            .testTag(tag)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Symbol(symbol, 17f, accent)
        BasicText(title, Modifier.weight(1f), style = appText(15f, accent, FontWeight.SemiBold))
    }
}

@Composable
private fun NextStep(
    hub: TripHubResult,
    facts: TripHubFacts,
    words: TripHubText,
    access: TripAccess,
    taps: TripHubTaps,
    planName: (String?) -> String?,
) {
    val next = hub.next ?: return
    val step =
        words.step(
            next,
            planName(next.planID),
            hub.overlaps.firstOrNull(),
            hub.bookings
                .firstOrNull { it.planID == next.planID }
                ?.missing
                .orEmpty(),
        )
    HubCard(stringResource(R.string.trip_hub_next)) {
        HubRow("trip-hub-next", take(next, facts, access, taps)) {
            BasicText(step.title, style = primary(FontWeight.SemiBold))
            BasicText(step.detail, style = secondary())
        }
    }
}

/** What tapping the next step does; null when there is nothing to open. */
private fun take(
    step: TripHubStep,
    facts: TripHubFacts,
    access: TripAccess,
    taps: TripHubTaps,
): (() -> Unit)? =
    when (step.kind) {
        "copyTrip" -> taps.copy
        "addDates" -> taps.editTrip.takeIf { access.canEdit }
        "addPlan" -> null
        "pack" ->
            facts.packingLists
                .firstNotNullOfOrNull { list -> facts.plans(list).firstOrNull { it.isOpen }?.let { list.id to it.id } }
                ?.let { (list, item) -> { taps.openPlan(list, item) } }
        else -> step.planID?.let(facts::find)?.let { (list, item) -> { taps.openPlan(list.id, item.id) } }
    }

@Composable
private fun Facts(
    hub: TripHubResult,
    facts: TripHubFacts,
    words: TripHubText,
    access: TripAccess,
    taps: TripHubTaps,
) {
    val travellers = facts.root.tripTravellers
    if (travellers == null && hub.spending.isEmpty() && !access.canEdit) return
    HubCard(stringResource(R.string.trip_hub_facts_title)) {
        Column(
            Modifier.fillMaxWidth().testTag("trip-hub-facts").semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            travellers?.let { BasicText(words.travellers(it), style = primary()) }
            hub.spending.forEach { spending ->
                val style =
                    if (spending.over) appText(13f, WarningText.color(), FontWeight.SemiBold) else secondary()
                words.spending(spending).forEach { BasicText(it, style = style) }
            }
            if (hub.spending.isNotEmpty()) {
                words.unknownAmounts(hub.unknownAmounts)?.let { BasicText(it, style = secondary()) }
            }
        }
        if (access.canEdit) {
            HubAction(
                stringResource(
                    if (travellers == null && facts.root.tripBudget == null) {
                        R.string.trip_hub_add_facts
                    } else {
                        R.string.trip_hub_edit_facts
                    },
                ),
                "person.2",
                "trip-hub-edit-facts",
                taps.editFacts,
            )
        }
    }
}

@Composable
private fun Overlaps(
    hub: TripHubResult,
    facts: TripHubFacts,
    words: TripHubText,
    taps: TripHubTaps,
) {
    if (hub.overlaps.isEmpty()) return
    HubCard(stringResource(R.string.trip_hub_overlaps)) {
        hub.overlaps.forEach { clash ->
            val day = words.day(clash.day)
            val found = facts.find(clash.planID)
            HubRow(
                "trip-hub-overlap",
                found?.let { (list, item) -> { taps.openPlan(list.id, item.id) } },
                stringResource(R.string.trip_hub_overlap_spoken, day, clash.planName, clash.otherName),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Symbol("exclamationmark.triangle", 17f, WarningText.color())
                    Column(Modifier.weight(1f)) {
                        BasicText(
                            stringResource(R.string.trip_hub_overlap_pair, clash.planName, clash.otherName),
                            style = primary(),
                        )
                        BasicText(day, style = secondary())
                    }
                }
            }
        }
        if (hub.moreOverlaps > 0) {
            BasicText(stringResource(R.string.trip_hub_overlap_more, hub.moreOverlaps), style = secondary())
        }
    }
}

@Composable
private fun Bookings(
    bookings: List<TripHubText.Booking>,
    hub: TripHubResult,
    facts: TripHubFacts,
    words: TripHubText,
    now: Long,
    taps: TripHubTaps,
) {
    HubCard(stringResource(R.string.trip_hub_bookings)) {
        val cancelled = stringResource(R.string.trip_hub_cancelled)
        bookings.forEach { booking ->
            val missing =
                words.missing(
                    hub.bookings
                        .firstOrNull { it.planID == booking.id }
                        ?.missing
                        .orEmpty(),
                )
            val cancelBy = if (booking.cancelled) null else words.cancelBy(booking.cancelBy, now)
            val notes = listOfNotNull(cancelled.takeIf { booking.cancelled }, booking.day?.let(words::day), cancelBy, missing)
            val found = facts.find(booking.id)
            HubRow(
                "trip-hub-booking-${booking.name}",
                found?.let { (list, item) -> { taps.openPlan(list.id, item.id) } },
                (listOf(booking.name) + notes).joinToString(", "),
            ) {
                BasicText(
                    booking.name,
                    style =
                        primary().copy(
                            textDecoration = TextDecoration.LineThrough.takeIf { booking.cancelled },
                        ),
                )
                notes.forEach { BasicText(it, style = secondary()) }
            }
        }
    }
}

/** A move between stops with no travel plan, and an arrival before check-in ([TripTravel]). */
@Composable
private fun GettingThere(
    facts: TripHubFacts,
    words: TripHubText,
    now: Instant,
    taps: TripHubTaps,
) {
    val travel = remember(facts, now) { TripTravel.make(facts.travel(now)) }
    if (travel.legs.isEmpty() && travel.early.isEmpty()) return
    HubCard(stringResource(R.string.trip_hub_travel)) {
        travel.legs.forEach { leg ->
            val text = stringResource(R.string.trip_hub_leg, leg.from, leg.to, words.day(leg.day))
            HubRow("trip-hub-leg", null) { BasicText(text, style = primary()) }
        }
        travel.early.forEach { early ->
            val found = facts.find(early.stayID)
            val zone = found?.let { facts.zone(it.first) } ?: facts.zone(facts.root)

            fun clock(epoch: Long) = TripTime.minuteOfDay(epoch, zone).let { "%02d:%02d".format(Locale.ROOT, it / 60, it % 60) }
            val text =
                stringResource(
                    R.string.trip_hub_early,
                    early.arrivalName,
                    clock(early.arrival),
                    clock(early.checkIn),
                    early.stayName,
                )
            HubRow("trip-hub-early", found?.let { (list, item) -> { taps.openPlan(list.id, item.id) } }) {
                BasicText(text, style = primary())
            }
        }
    }
}

@Composable
private fun Packing(
    facts: TripHubFacts,
    words: TripHubText,
    access: TripAccess,
    taps: TripHubTaps,
) {
    val checklists = facts.lists.filter(facts::isChecklist)
    val packingIds = facts.packingLists.map { it.id }.toSet()
    val canAdd = canAddPacking(facts.root, facts.lists, packingIds.isEmpty(), access)
    if (checklists.isEmpty() && !canAdd) return
    HubCard(stringResource(R.string.trip_hub_packing_title)) {
        facts.packing?.let { progress ->
            BasicText(words.packing(progress), style = secondary())
            if (progress.total > 0) {
                StyleProgressBar(
                    (progress.total - progress.left).toFloat() / progress.total,
                    accentOf(facts.root),
                    Modifier.clearAndSetSemantics {},
                )
            }
        }
        checklists.forEach { list ->
            HubAction(
                "${list.emoji} ${list.name}",
                "list.bullet",
                "trip-hub-${if (list.id in packingIds) "packing" else "list"}-${list.name}",
            ) { taps.openList(list.id) }
        }
        if (canAdd) {
            if (facts.root.isSharedRemotely) BasicText(stringResource(R.string.trip_hub_shared_note), style = secondary())
            HubAction(stringResource(R.string.trip_hub_add_packing), "plus.circle", "trip-hub-add-packing", taps.addPacking)
        }
    }
}

/** The trip's saved places ([SavedPlaces]), each opening its item. */
@Composable
internal fun SavedPlacesCard(
    facts: TripHubFacts,
    words: TripHubText,
    taps: TripHubTaps,
) {
    val places = remember(facts) { SavedPlaces.rows(facts.savedPlaces()) }
    var all by rememberSaveable { mutableStateOf(false) }
    val addIdea = LocalHubAddIdea.current
    if (places.isEmpty()) return
    HubCard(stringResource(R.string.trip_hub_places)) {
        places.take(if (all) places.size else SavedPlaces.SHOWN).forEach { place ->
            val day = place.day
            val list = place.list
            val detail =
                when {
                    list != null -> stringResource(R.string.trip_hub_place_in, list)
                    day != null -> words.day(day)
                    else -> stringResource(R.string.trip_hub_place_idea)
                }
            val found = facts.find(place.id)
            HubRow(
                "trip-hub-place-${place.title}",
                found?.let { (node, item) -> { taps.openPlan(node.id, item.id) } },
                "${place.title}, $detail",
            ) {
                BasicText(place.title, style = primary())
                BasicText(detail, style = secondary())
            }
        }
        if (places.size > SavedPlaces.SHOWN && !all) {
            HubAction(stringResource(R.string.trip_hub_all_places, places.size), "chevron.down", "trip-hub-all-places") { all = true }
        }
        if (addIdea != null) HubAction(stringResource(R.string.trip_hub_add_idea), "lightbulb", "trip-hub-add-idea", addIdea)
    }
}

/** Gives the screen's add bar the keyboard for an idea; null where the hub's screen has no add bar. */
internal val LocalHubAddIdea = compositionLocalOf<(() -> Unit)?> { null }

private fun canAddPacking(
    root: ClearList,
    lists: List<ClearList>,
    noneYet: Boolean,
    access: TripAccess,
): Boolean = noneYet && access.canShape && root.listType != ListType.PACKING && TripTree.canAddChild(root, lists)

@Composable
private fun accentOf(list: ClearList): Color = ClearlistTheme.tokens.listBaseColor(list.accentColorHex)

@Composable
private fun Planning(
    hub: TripHubResult,
    facts: TripHubFacts,
    access: TripAccess,
    taps: TripHubTaps,
) {
    val days = remember(facts) { facts.stayTrip().days.size }
    val over = hub.phase == "over"
    val stay = !over && days >= 2 && (access.canEdit || StayDraft.read(facts.root.stayDraftJson) != StayDraft.Reading.None)
    if (!stay && !over) return
    HubCard(stringResource(R.string.trip_hub_planning)) {
        if (stay) HubAction(stringResource(R.string.trip_hub_stay), "bed.double", "trip-hub-stay", taps.stay)
        if (over) HubAction(stringResource(R.string.trip_hub_copy), "doc.on.doc", "trip-hub-copy", taps.copy)
    }
}

/** A hairline, where a card's parts are divided. */
@Composable
internal fun HubDivider() {
    Box(Modifier.fillMaxWidth().heightIn(min = 1.dp).background(ClearlistTheme.colors.separator))
}
