package com.mwbm.clearlist.feature.trip

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.featureslogic.MinorUnitsText
import com.mwbm.clearlist.core.featureslogic.StayDraft
import com.mwbm.clearlist.core.featureslogic.StayInput
import com.mwbm.clearlist.core.featureslogic.StayLimits
import com.mwbm.clearlist.core.featureslogic.StayPlan
import com.mwbm.clearlist.core.featureslogic.StayPlanNames
import com.mwbm.clearlist.core.featureslogic.StayPrice
import com.mwbm.clearlist.core.featureslogic.StayResult
import com.mwbm.clearlist.core.featureslogic.StayTrip
import com.mwbm.clearlist.core.featureslogic.StayTripPlan
import com.mwbm.clearlist.core.featureslogic.TravelPoint
import com.mwbm.clearlist.core.featureslogic.tripBudget
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.feature.listdetail.PlaceSearchPage
import kotlinx.coroutines.launch
import java.util.UUID

/** Find a Place, as the trip's view model offers it. */
internal class StayPlaceSearch(
    val state: PlaceSearch.State = PlaceSearch.State(),
    val query: (String, TravelPoint?) -> Unit = { _, _ -> },
    val resolve: suspend (PlaceSearch.Suggestion) -> Place? = { null },
)

/** The plans with a place that can be planned around: not cancelled, and not a stay's own. */
internal fun stayActivities(trip: StayTrip): List<StayTripPlan> =
    trip.plans.filter {
        !it.cancelled &&
            it.lat != null &&
            it.lng != null &&
            !it.name.startsWith(StayPlanNames.CHECK_IN) &&
            !it.name.startsWith(StayPlanNames.CHECK_OUT)
    }

/** The draft a sheet starts with when none is stored: every activity with a place is suggested, and a tap leaves one out. */
private fun newDraft(trip: StayTrip) =
    StayDraft(
        id = UUID.randomUUID().toString(),
        activities = stayActivities(trip).take(StayDraft.MAX_ACTIVITIES).map { StayDraft.Activity(it.id) },
    )

/** Whether [draft] holds something a person chose or typed that isn't stored. */
internal fun stayUnsaved(
    draft: String?,
    stored: String?,
    first: String?,
): Boolean = draft != stored && draft != first

/**
 * Where to stay (V2 P7-2, API_CONTRACT §18.3 and §18.5; iOS ViewsStaySheet.swift): the places to stay the person adds
 * (there's no hotel search, so none is ever offered), the activities to plan around, `StayPlanner`'s one, two and three
 * bases with why, a draft saved on the trip, and a preview of what accepting it adds. Travel times it wasn't given are
 * estimated from straight-line distances, said so, and never stored; the map draws no lines. What the person types about
 * places, plans and journeys is optional.
 */
@Composable
internal fun StaySheet(
    ui: TripHubUi,
    canEdit: Boolean,
    search: StayPlaceSearch,
    actions: TripHubActions,
    onDismiss: () -> Unit,
) {
    val facts = ui.facts ?: return
    val root = facts.root
    val words = rememberHubText()
    val locale = LocalLocale.current.platformLocale
    val trip = remember(facts) { facts.stayTrip() }
    val reading = remember(root.stayDraftJson) { StayDraft.read(root.stayDraftJson) }
    val newer = rememberSaveable { reading == StayDraft.Reading.Newer }
    // The draft as it was first: the stored one, or a new one. Kept as its stored text, which is what survives a restart.
    val first = rememberSaveable { ((reading as? StayDraft.Reading.Draft)?.draft?.text ?: newDraft(trip).text).orEmpty() }
    var edited by rememberSaveable { mutableStateOf<String?>(null) }
    var stored by rememberSaveable { mutableStateOf((reading as? StayDraft.Reading.Draft)?.draft?.text) }
    // Someone who can't edit sees what is stored, as it changes.
    val text = if (!canEdit) (reading as? StayDraft.Reading.Draft)?.draft?.text else edited ?: first
    val draft = remember(text) { (StayDraft.read(text) as? StayDraft.Reading.Draft)?.draft }
    var prices by rememberSaveable {
        mutableStateOf(
            HashMap(
                draft
                    ?.bases
                    ?.mapNotNull { base ->
                        base.price?.let { base.id to MinorUnitsText.plain(it.minor, it.currency, locale) }
                    }.orEmpty()
                    .toMap(),
            ),
        )
    }
    // Times of day as typed, by field: only a whole one is kept in the draft.
    var clocks by rememberSaveable { mutableStateOf(HashMap<String, String>()) }
    var journeyFrom by rememberSaveable { mutableStateOf("") }
    var journeyTo by rememberSaveable { mutableStateOf("") }
    var journeyMinutes by rememberSaveable { mutableStateOf("") }
    var compared by rememberSaveable { mutableStateOf(false) }
    var reviewing by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var saved by rememberSaveable { mutableStateOf(false) }
    var added by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    // What was last compared, with what it was compared from.
    var planned by remember { mutableStateOf<Pair<StayInput, StayResult>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val unsaved = canEdit && !added && stayUnsaved(text, stored, first.takeIf { stored == null })
    val currency = root.tripBudget?.currency ?: "USD"

    val input = remember(draft, trip) { draft?.let { it.setup(trip, it.estimates(trip)).input } }
    val wanted = (compared || reviewing) && input != null
    // The comparison isn't saved: it is worked out again after a restart, and after anything that changes it.
    LaunchedEffect(input, wanted) {
        if (wanted && planned?.first != input) planned = input to actions.planStays(input)
    }
    // One that finished after the draft or the trip changed is not of what is on screen: it isn't shown.
    val result = planned?.takeIf { wanted && it.first == input }?.second
    val comparing = wanted && result == null

    /** Anything that changes what was compared drops the comparison and the preview. */
    fun change(edit: (StayDraft) -> StayDraft) {
        val next = draft?.let(edit)?.text
        if (next == null) {
            error = R.string.stay_save_failed
            return
        }
        edited = next
        compared = false
        reviewing = false
        saved = false
        error = null
    }

    fun changeBase(
        id: String,
        edit: (StayDraft.Base) -> StayDraft.Base,
    ) = change { current -> current.copy(bases = current.bases.map { if (it.id == id) edit(it) else it }) }

    fun changeActivity(
        id: String,
        edit: (StayDraft.Activity) -> StayDraft.Activity,
    ) = change { current -> current.copy(activities = current.activities.map { if (it.item == id) edit(it) else it }) }

    /** An optional time of day typed as 24-hour "HH:MM". Only a whole time is kept; anything else counts as not given. */
    fun clockRow(
        field: String,
        value: String?,
        prompt: String,
        label: String,
        invalid: String,
        tag: String,
        set: (String?) -> Unit,
    ): @Composable (FormRowPosition) -> Unit =
        { position ->
            val typed = clocks[field] ?: value.orEmpty()
            HubField(
                position,
                typed,
                { next ->
                    clocks = HashMap(clocks).apply { put(field, next) }
                    val read = TripHubText.clock(next)
                    if (read != value) set(read)
                },
                prompt,
                label,
                tag,
                KeyboardType.Text,
                warning = invalid.takeIf { typed.isNotEmpty() && TripHubText.clock(typed) == null },
                caption = label,
            )
        }

    fun name(id: String): String? =
        draft?.bases?.firstOrNull { it.id == id }?.name
            ?: StayDraft.booked(trip).firstOrNull { it.id == id }?.hotel
            ?: trip.plans.firstOrNull { it.id == id }?.name

    val near = stayActivities(trip).firstOrNull()?.let { plan -> TravelPoint(plan.lat!!, plan.lng!!) }
    val title = stringResource(R.string.stay_where_title)
    HubSheet(
        title,
        leading = stringResource(if (unsaved) R.string.stay_cancel else R.string.stay_close),
        onDismiss = onDismiss,
        closeTag = "stay-close",
        dismissible = !unsaved,
        body =
            if (!searching) {
                null
            } else {
                {
                    BackHandler { searching = false }
                    PlaceSearchPage(
                        search.state,
                        initialQuery = "",
                        onQuery = { search.query(it, near) },
                        onResolve = search.resolve,
                        onPicked = { place ->
                            searching = false
                            change { added ->
                                val used = added.bases.map { it.id }.toSet()
                                val id = generateSequence(1) { it + 1 }.map { "b$it" }.first { it !in used }
                                added.copy(
                                    bases =
                                        added.bases +
                                            StayDraft.Base(
                                                id,
                                                place.name,
                                                place.latitude,
                                                place.longitude,
                                                place.address,
                                                place.timeZoneId,
                                            ),
                                )
                            }
                        },
                        onBack = { searching = false },
                        backLabel = title,
                    )
                }
            },
    ) {
        if (newer) {
            SheetNote(stringResource(R.string.stay_newer), Modifier.testTag("stay-newer"), formBody(ClearlistTheme.colors.text))
            return@HubSheet
        }
        if (added) {
            val done = stringResource(R.string.stay_added)
            SheetNote(
                done,
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("stay-added"),
                formBody(ClearlistTheme.colors.text),
            )
            return@HubSheet
        }
        if (draft == null) return@HubSheet
        SheetNote(stringResource(R.string.stay_unchecked), style = appText(13f, ClearlistTheme.colors.text))
        if (root.isSharedRemotely && canEdit) SheetNote(stringResource(R.string.trip_hub_shared_note))

        // Places to stay
        val bases = mutableListOf<@Composable (FormRowPosition) -> Unit>()
        draft.bases.forEach { base ->
            val code = base.price?.currency ?: currency
            val prompt = stringResource(R.string.stay_price_prompt, code)
            val label = stringResource(R.string.stay_price_label, base.name)
            val remove = stringResource(R.string.stay_remove)
            val removeSpoken = stringResource(R.string.stay_remove_spoken, base.name)
            val nightly = base.price?.let { stringResource(R.string.stay_price_night, words.money(it.minor, it.currency)) }
            val facts =
                listOfNotNull(
                    nightly,
                    base.checkIn?.let { stringResource(R.string.stay_check_in_from, it) },
                    base.checkOut?.let { stringResource(R.string.stay_check_out_by, it) },
                    base.minNights?.let { stringResource(R.string.stay_at_least, words.nights(it)) },
                )
            val inPrompt = stringResource(R.string.stay_check_in_prompt)
            val inLabel = stringResource(R.string.stay_check_in_field, base.name)
            val outPrompt = stringResource(R.string.stay_check_out_prompt)
            val outLabel = stringResource(R.string.stay_check_out_field, base.name)
            val invalidTime = stringResource(R.string.stay_time_invalid)
            val minimum = stringResource(R.string.stay_min_nights)
            val notGiven = stringResource(R.string.stay_not_given)
            bases += { position ->
                HubTextRow(position, "stay-base-${base.name}") {
                    BasicText(base.name, style = formBody(ClearlistTheme.colors.text, FontWeight.SemiBold))
                    base.address?.let { BasicText(it, style = appText(13f, formSecondaryText())) }
                    if (!canEdit) facts.forEach { BasicText(it, style = appText(13f, ClearlistTheme.colors.text)) }
                }
            }
            if (canEdit) {
                bases += { position ->
                    HubField(
                        position,
                        prices[base.id].orEmpty(),
                        { typed ->
                            prices = HashMap(prices).apply { put(base.id, typed) }
                            change { current ->
                                // An amount that can't be read yet counts as no price.
                                val minor =
                                    MinorUnitsText
                                        .parseExact(typed, code, locale)
                                        ?.takeIf { it in 0..MAX_PRICE }
                                current.copy(
                                    bases =
                                        current.bases.map {
                                            if (it.id == base.id) it.copy(price = minor?.let { m -> StayPrice(m, code) }) else it
                                        },
                                )
                            }
                        },
                        prompt,
                        label,
                        "stay-price-${base.name}",
                        KeyboardType.Decimal,
                    )
                }
                bases +=
                    clockRow("in:${base.id}", base.checkIn, inPrompt, inLabel, invalidTime, "stay-checkin-${base.name}") { time ->
                        changeBase(base.id) { it.copy(checkIn = time) }
                    }
                bases +=
                    clockRow("out:${base.id}", base.checkOut, outPrompt, outLabel, invalidTime, "stay-checkout-${base.name}") { time ->
                        changeBase(base.id) { it.copy(checkOut = time) }
                    }
                bases += { position ->
                    StayPickRow(
                        position,
                        minimum,
                        listOf(0 to notGiven) + (1..StayLimits().maxNights).map { it to it.toString() },
                        base.minNights ?: 0,
                        "stay-minnights-${base.name}",
                    ) { nights -> changeBase(base.id) { it.copy(minNights = nights.takeIf { n -> n > 0 }) } }
                }
                bases += { position ->
                    HubButtonRow(
                        position,
                        remove,
                        "stay-remove-${base.name}",
                        {
                            prices = HashMap(prices).apply { remove(base.id) }
                            // Its id may be given to the next place added.
                            clocks = HashMap(clocks).apply { keys.removeAll(setOf("in:${base.id}", "out:${base.id}")) }
                            change { current ->
                                current.copy(
                                    bases = current.bases.filter { it.id != base.id },
                                    legs = current.legs.filter { it.from != base.id && it.to != base.id },
                                    stays = current.stays.filter { it.base != base.id },
                                )
                            }
                        },
                        removeSpoken,
                    )
                }
            }
        }
        if (canEdit && draft.bases.size < StayDraft.MAX_BASES) {
            val add = stringResource(R.string.stay_add_place)
            bases += { position -> HubButtonRow(position, add, "stay-add-place", { searching = true }) }
        }
        val sections = mutableListOf<FormSection>()
        sections +=
            FormSection(
                stringResource(R.string.stay_places_header),
                bases,
                footer = stringResource(R.string.stay_places_footer),
            )

        // Activities
        val placed = stayActivities(trip)
        if (placed.isNotEmpty()) {
            val noDay = stringResource(R.string.stay_no_day)
            val around = mutableListOf<@Composable (FormRowPosition) -> Unit>()
            placed.forEach { plan ->
                around += { position ->
                    FormToggleRow(
                        position,
                        plan.name,
                        draft.activities.any { it.item == plan.id },
                        { on ->
                            clocks = HashMap(clocks).apply { keys.removeAll(setOf("opens:${plan.id}", "closes:${plan.id}")) }
                            change { current ->
                                val others = current.activities.filter { it.item != plan.id }
                                if (on && others.size < StayDraft.MAX_ACTIVITIES) {
                                    current.copy(activities = others + StayDraft.Activity(plan.id))
                                } else {
                                    current.copy(activities = others)
                                }
                            }
                        },
                        Modifier.testTag("stay-activity-${plan.name}"),
                        caption = plan.day?.let(words::day) ?: noDay,
                        enabled = canEdit,
                    )
                }
                val activity = draft.activities.firstOrNull { it.item == plan.id } ?: return@forEach
                if (canEdit) {
                    val opensPrompt = stringResource(R.string.stay_opens_prompt)
                    val opensLabel = stringResource(R.string.stay_opens_field, plan.name)
                    val closesPrompt = stringResource(R.string.stay_closes_prompt)
                    val closesLabel = stringResource(R.string.stay_closes_field, plan.name)
                    val invalidTime = stringResource(R.string.stay_time_invalid)
                    around +=
                        clockRow(
                            "opens:${plan.id}",
                            activity.opens,
                            opensPrompt,
                            opensLabel,
                            invalidTime,
                            "stay-opens-${plan.name}",
                        ) { time ->
                            changeActivity(plan.id) { it.copy(opens = time) }
                        }
                    around +=
                        clockRow(
                            "closes:${plan.id}",
                            activity.closes,
                            closesPrompt,
                            closesLabel,
                            invalidTime,
                            "stay-closes-${plan.name}",
                        ) { time ->
                            changeActivity(plan.id) { it.copy(closes = time) }
                        }
                } else if (activity.opens != null || activity.closes != null) {
                    val open = stringResource(R.string.stay_open_hours, activity.opens ?: "?", activity.closes ?: "?")
                    around += { position ->
                        HubTextRow(position, "stay-hours-${plan.name}") {
                            BasicText(open, style = appText(13f, ClearlistTheme.colors.text))
                        }
                    }
                }
            }
            sections +=
                FormSection(
                    stringResource(R.string.stay_plan_around),
                    around,
                    footer = stringResource(R.string.stay_plan_footer, StayDraft.ASSUMED_MINUTES),
                )
        }

        // Map
        val chosen = draft.activities.map { it.item }.toSet()
        val points =
            draft.bases.map { StayMapPoint(it.id, it.name, it.lat, it.lng, true) } +
                StayDraft.booked(trip).mapNotNull { stay ->
                    StayMapPoint(stay.id, stay.hotel, stay.lat ?: return@mapNotNull null, stay.lng ?: return@mapNotNull null, true)
                } +
                placed.filter { it.id in chosen }.map { StayMapPoint(it.id, it.name, it.lat!!, it.lng!!, false) }
        if (points.isNotEmpty()) {
            val accent = ClearlistTheme.tokens.listBaseColor(root.accentColorHex)
            sections +=
                FormSection(
                    stringResource(R.string.stay_map),
                    listOf { position -> StayMapRow(position, points, accent) },
                    footer = stringResource(R.string.stay_map_footer),
                )
        }

        // Getting around
        val notGiven = stringResource(R.string.stay_not_given)
        val how = stringResource(R.string.stay_how_travel)
        val modes = listOf("" to notGiven) + listOf("walk", "transit", "drive").map { it to words.mode(it) }
        val longestTitle =
            stringResource(if (draft.mode == "walk") R.string.stay_longest_walk else R.string.stay_longest_journey)
        val lengths =
            listOf(0 to notGiven) +
                (listOf(10, 15, 20, 30, 45, 60, 90, 120) + listOfNotNull(draft.longest))
                    .distinct()
                    .sorted()
                    .map { it to words.duration(it.toLong()) }
        sections +=
            FormSection(
                stringResource(R.string.stay_getting_around),
                listOf(
                    { position ->
                        StayPickRow(position, how, modes, draft.mode.orEmpty(), "stay-mode", canEdit) { mode ->
                            change { it.copy(mode = mode.ifEmpty { null }) }
                        }
                    },
                    { position ->
                        StayPickRow(position, longestTitle, lengths, draft.longest ?: 0, "stay-longest", canEdit) { minutes ->
                            change { it.copy(longest = minutes.takeIf { m -> m > 0 }) }
                        }
                    },
                ),
            )

        // Journey times the person knows
        val ids =
            draft.bases.map { it.id } +
                StayDraft.booked(trip).map { it.id } +
                placed.map { it.id }.filter { it in chosen }
        if (ids.size >= 2) {
            val placeName = stringResource(R.string.stay_a_place)
            val journeys = mutableListOf<@Composable (FormRowPosition) -> Unit>()
            draft.legs.forEach { leg ->
                val from = name(leg.from) ?: placeName
                val to = name(leg.to) ?: placeName
                val line = stringResource(R.string.stay_journey, from, to, words.duration(leg.minutes.toLong()))
                val remove = stringResource(R.string.stay_remove)
                val removeSpoken = stringResource(R.string.stay_journey_remove, from, to)
                journeys += { position ->
                    HubTextRow(position, "stay-journey-$from-$to") {
                        BasicText(line, style = formBody(ClearlistTheme.colors.text))
                    }
                }
                if (canEdit) {
                    journeys += { position ->
                        HubButtonRow(
                            position,
                            remove,
                            "stay-journey-remove-$from-$to",
                            { change { current -> current.copy(legs = current.legs - leg) } },
                            removeSpoken,
                        )
                    }
                }
            }
            if (canEdit) {
                val choices = listOf("" to stringResource(R.string.stay_journey_choose)) + ids.map { it to (name(it) ?: placeName) }
                val fromTitle = stringResource(R.string.stay_journey_from)
                val toTitle = stringResource(R.string.stay_journey_to)
                val prompt = stringResource(R.string.stay_journey_minutes)
                val label = stringResource(R.string.stay_journey_minutes_label)
                val add = stringResource(R.string.stay_journey_add)
                val minutes = journeyMinutes.toIntOrNull()?.takeIf { it in 1..1440 }
                val leg =
                    minutes
                        ?.takeIf { journeyFrom in ids && journeyTo in ids && journeyFrom != journeyTo }
                        ?.let { StayDraft.Leg(journeyFrom, journeyTo, it) }
                // What stays when this one is added: the same two places' time, either way round, is replaced.
                val others =
                    draft.legs.filterNot {
                        (it.from == journeyFrom && it.to == journeyTo) || (it.from == journeyTo && it.to == journeyFrom)
                    }
                journeys += { position ->
                    StayPickRow(position, fromTitle, choices, journeyFrom, "stay-journey-from") { journeyFrom = it }
                }
                journeys += { position ->
                    StayPickRow(position, toTitle, choices, journeyTo, "stay-journey-to") { journeyTo = it }
                }
                journeys += { position ->
                    HubField(
                        position,
                        journeyMinutes,
                        { journeyMinutes = it },
                        prompt,
                        label,
                        "stay-journey-minutes",
                        KeyboardType.Number,
                    )
                }
                journeys += { position ->
                    HubButtonRow(
                        position,
                        add,
                        "stay-journey-add",
                        {
                            if (leg != null) {
                                change { it.copy(legs = others + leg) }
                                journeyMinutes = ""
                            }
                        },
                        enabled = leg != null && others.size < StayDraft.MAX_LEGS,
                    )
                }
            }
            sections +=
                FormSection(
                    stringResource(R.string.stay_journeys_header),
                    journeys,
                    footer = stringResource(R.string.stay_journeys_footer),
                )
        }

        val comparingTitle = stringResource(if (comparing) R.string.stay_comparing else R.string.stay_compare)
        val canCompare = !comparing && draft.bases.isNotEmpty()
        sections +=
            FormSection(
                null,
                listOf { position ->
                    HubButtonRow(position, comparingTitle, "stay-compare", { compared = true }, enabled = canCompare)
                },
                footer = stringResource(R.string.stay_compare_first).takeIf { draft.bases.isEmpty() },
            )
        FormSections(sections)

        // Options
        val found = result
        if (compared && found != null) {
            val compareDone = stringResource(R.string.stay_compared)
            if (found.status != "ok") {
                SheetError(words.refusal(found.refusal))
            } else {
                Box(
                    Modifier.size(1.dp).semantics {
                        liveRegion = LiveRegionMode.Polite
                        stateDescription = compareDone
                    },
                )
                val placeName = stringResource(R.string.stay_a_place)
                found.ruledOut?.let { ruled ->
                    val lines = ruled.map { words.ruledOut(name(it.base) ?: placeName, it.nights) }
                    FormSections(
                        listOf(
                            FormSection(
                                null,
                                listOf { position ->
                                    HubTextRow(position, "stay-ruled-out") {
                                        lines.forEach { BasicText(it, style = formBody(ClearlistTheme.colors.text)) }
                                    }
                                },
                            ),
                        ),
                    )
                }
                FormSections(
                    found.options.orEmpty().map { option ->
                        val plan = option.plan
                        val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
                        if (plan == null) {
                            val why = words.unavailable(option.unavailable)
                            rows += { position ->
                                HubTextRow(position, "stay-option-${option.stays}") {
                                    BasicText(why, style = appText(13f, formSecondaryText()))
                                }
                            }
                        } else {
                            val suggested =
                                found.suggested?.takeIf { it.stays == option.stays }?.let { words.why(it.reasons) }
                            val behind = option.behind?.let(words::behind)
                            rows += { position -> OptionRow(position, option.stays, plan, suggested, behind, words, ::name) }
                            if (canEdit) {
                                val choose = stringResource(R.string.stay_choose)
                                val spoken = stringResource(R.string.stay_choose_spoken, words.bases(option.stays))
                                rows += { position ->
                                    HubButtonRow(
                                        position,
                                        choose,
                                        "stay-choose-${option.stays}",
                                        {
                                            edited = draft.choosing(plan, trip).text ?: edited
                                            reviewing = false
                                            saved = false
                                        },
                                        spoken,
                                    )
                                }
                            }
                        }
                        FormSection(words.bases(option.stays), rows)
                    },
                )
            }
        }

        // The choice
        val choice = mutableListOf<@Composable (FormRowPosition) -> Unit>()
        if (draft.stays.isEmpty()) {
            val nothing = stringResource(R.string.stay_nothing_chosen)
            choice += { position ->
                HubTextRow(position, "stay-choice") { BasicText(nothing, style = appText(13f, formSecondaryText())) }
            }
        } else {
            val placeName = stringResource(R.string.stay_a_place)
            val lines =
                draft.stays.map {
                    stringResource(R.string.stay_line, name(it.base) ?: placeName, words.nights(it.nights), words.day(it.from))
                }
            choice += { position ->
                HubTextRow(position, "stay-choice") {
                    lines.forEach { BasicText(it, style = formBody(ClearlistTheme.colors.text)) }
                }
            }
        }
        if (canEdit) {
            val save = stringResource(R.string.stay_save)
            val changed = text != stored
            choice += { position ->
                HubButtonRow(
                    position,
                    save,
                    "stay-save",
                    {
                        if (!busy) {
                            busy = true
                            error = null
                            scope.launch {
                                if (actions.saveStay(draft)) {
                                    stored = text
                                    saved = true
                                } else {
                                    error = R.string.stay_save_failed
                                }
                                busy = false
                            }
                        }
                    },
                    enabled = changed,
                )
            }
            if (draft.stays.isNotEmpty()) {
                val review = stringResource(R.string.stay_review)
                choice += { position -> HubButtonRow(position, review, "stay-review", { reviewing = true }) }
            }
        }
        FormSections(listOf(FormSection(stringResource(R.string.stay_your_choice), choice)))
        if (saved) {
            SheetNote(
                stringResource(R.string.stay_saved),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("stay-saved"),
                appText(13f, ClearlistTheme.colors.text),
            )
        }

        // What accepting adds
        if (reviewing && found != null) {
            val option =
                found.options
                    .orEmpty()
                    .mapNotNull { it.plan }
                    .firstOrNull { draft.choosing(it, trip).stays == draft.stays }
            val days =
                option
                    ?.stays
                    .orEmpty()
                    .flatMap { it.days }
                    .flatMap { day -> day.places.map { it to day.date } }
                    .toMap()
            val acceptance = draft.accept(trip, days)
            val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
            if (acceptance.status != "ok") {
                val why = words.refusal(acceptance.refusal)
                rows += { position ->
                    HubTextRow(position, "stay-preview") { BasicText(why, style = formBody(WarningText.color())) }
                }
            } else {
                val placeName = stringResource(R.string.stay_a_place)
                val lines = mutableListOf<String>()
                if (acceptance.stays.isEmpty()) lines += stringResource(R.string.stay_already)
                acceptance.stays.forEach { stay ->
                    val at = name(stay.base) ?: placeName
                    lines += stringResource(R.string.stay_check_in, at, words.day(stay.checkIn))
                    lines += stringResource(R.string.stay_check_out, at, words.day(stay.checkOut))
                }
                acceptance.days.forEach { write ->
                    lines += stringResource(R.string.stay_goes_on, name(write.item) ?: placeName, words.day(write.day))
                }
                if (acceptance.leftAlone.isNotEmpty()) {
                    lines +=
                        stringResource(
                            R.string.stay_left_alone,
                            acceptance.leftAlone.joinToString(", ") { name(it) ?: placeName },
                        )
                }
                val nothing = stringResource(R.string.stay_nothing_booked)
                val add = stringResource(R.string.stay_add_to_trip)
                rows += { position ->
                    HubTextRow(position, "stay-preview") {
                        lines.forEach { BasicText(it, style = formBody(ClearlistTheme.colors.text)) }
                        BasicText(nothing, style = appText(13f, ClearlistTheme.colors.text))
                    }
                }
                if (canEdit) {
                    rows += { position ->
                        HubButtonRow(position, add, "stay-add-to-trip", {
                            if (!busy) {
                                busy = true
                                error = null
                                scope.launch {
                                    if (actions.acceptStay(draft, days) != null) {
                                        added = true
                                    } else {
                                        error = R.string.stay_add_failed
                                    }
                                    busy = false
                                }
                            }
                        })
                    }
                }
            }
            FormSections(listOf(FormSection(stringResource(R.string.stay_will_add), rows)))
        }
        error?.let { SheetError(stringResource(it)) }
    }
}

@Composable
private fun OptionRow(
    position: FormRowPosition,
    count: Int,
    plan: StayPlan,
    suggested: String?,
    behind: String?,
    words: TripHubText,
    name: (String) -> String?,
) {
    val placeName = stringResource(R.string.stay_a_place)
    val lines =
        plan.stays.map {
            stringResource(R.string.stay_line, name(it.baseId) ?: placeName, words.nights(it.nights), words.day(it.from))
        }
    val changes =
        when (plan.transfers) {
            0 -> null
            1 -> stringResource(R.string.stay_one_change)
            else -> stringResource(R.string.stay_changes, plan.transfers)
        }
    val misses = plan.leftOut.map { words.leftOut(name(it.id) ?: placeName, it.reason) }
    HubTextRow(position, "stay-option-$count") {
        // Marked by its words and a symbol, never by colour alone.
        suggested?.let {
            androidx.compose.foundation.layout.Row {
                Box(Modifier.padding(end = 8.dp)) { Symbol("lightbulb", 15f, ClearlistTheme.colors.text) }
                BasicText(it, Modifier.weight(1f), style = appText(13f, ClearlistTheme.colors.text, FontWeight.SemiBold))
            }
        }
        val small = appText(13f, ClearlistTheme.colors.text)
        behind?.let { BasicText(it, style = small) }
        lines.forEach { BasicText(it, style = formBody(ClearlistTheme.colors.text)) }
        (words.travel(plan.travel) + words.cost(plan.cost)).forEach { BasicText(it, style = small) }
        changes?.let { BasicText(it, style = small) }
        (misses + words.checks(plan)).forEach { BasicText(it, style = small) }
    }
}

/** `StayPlanner`'s largest price. */
private const val MAX_PRICE = 1_000_000_000L
