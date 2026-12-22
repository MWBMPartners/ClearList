package com.mwbm.clearlist.feature.trip

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.featureslogic.BookingPlans
import com.mwbm.clearlist.core.featureslogic.MinorUnitsText
import com.mwbm.clearlist.core.featureslogic.StayDraft
import com.mwbm.clearlist.core.featureslogic.StayInput
import com.mwbm.clearlist.core.featureslogic.StayLeg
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

/** Travel times guessed from straight-line distances between everything with a point; what the person typed wins. */
internal fun stayEstimates(
    draft: StayDraft,
    trip: StayTrip,
): List<StayLeg> {
    val chosen = draft.activities.map { it.item }.toSet()
    val points =
        draft.bases.map { it.id to TravelPoint(it.lat, it.lng) } +
            trip.plans.filter { it.id in chosen }.mapNotNull { plan ->
                val lat = plan.lat ?: return@mapNotNull null
                val lng = plan.lng ?: return@mapNotNull null
                plan.id to TravelPoint(lat, lng)
            } +
            StayDraft.booked(trip).mapNotNull { stay ->
                val lat = stay.lat ?: return@mapNotNull null
                val lng = stay.lng ?: return@mapNotNull null
                stay.id to TravelPoint(lat, lng)
            }
    return points.flatMap { (from, at) ->
        points.filter { it.first != from }.map { (to, there) ->
            StayLeg(from, to, TripHubText.estimatedMinutes(BookingPlans.meters(at, there)), "estimated")
        }
    }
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
 * estimated from straight-line distances, said so, and never stored.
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

    val input = remember(draft, trip) { draft?.let { it.setup(trip, stayEstimates(it, trip)).input } }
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
            bases += { position ->
                HubTextRow(position, "stay-base-${base.name}") {
                    BasicText(base.name, style = formBody(ClearlistTheme.colors.text, FontWeight.SemiBold))
                    base.address?.let { BasicText(it, style = appText(13f, formSecondaryText())) }
                    if (!canEdit) nightly?.let { BasicText(it, style = appText(13f, ClearlistTheme.colors.text)) }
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
                bases += { position ->
                    HubButtonRow(
                        position,
                        remove,
                        "stay-remove-${base.name}",
                        {
                            prices = HashMap(prices).apply { remove(base.id) }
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
            sections +=
                FormSection(
                    stringResource(R.string.stay_plan_around),
                    placed.map { plan ->
                        val row: @Composable (FormRowPosition) -> Unit = { position ->
                            FormToggleRow(
                                position,
                                plan.name,
                                draft.activities.any { it.item == plan.id },
                                { on ->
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
                        row
                    },
                    footer = stringResource(R.string.stay_plan_footer, StayDraft.ASSUMED_MINUTES),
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
                Box(Modifier.size(1.dp).semantics {
                    liveRegion = LiveRegionMode.Polite
                    stateDescription = compareDone
                })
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
                            rows += { position -> OptionRow(position, option.stays, plan, suggested, words, ::name) }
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
    val misses =
        plan.leftOut
            .takeIf { it.isNotEmpty() }
            ?.let { left -> stringResource(R.string.stay_doesnt_fit, left.joinToString(", ") { name(it.id) ?: placeName }) }
    HubTextRow(position, "stay-option-$count") {
        // Marked by its words and a symbol, never by colour alone.
        suggested?.let {
            androidx.compose.foundation.layout.Row {
                Box(Modifier.padding(end = 8.dp)) { Symbol("lightbulb", 15f, ClearlistTheme.colors.text) }
                BasicText(it, Modifier.weight(1f), style = appText(13f, ClearlistTheme.colors.text, FontWeight.SemiBold))
            }
        }
        lines.forEach { BasicText(it, style = formBody(ClearlistTheme.colors.text)) }
        val small = appText(13f, ClearlistTheme.colors.text)
        (words.travel(plan.travel) + words.cost(plan.cost)).forEach { BasicText(it, style = small) }
        changes?.let { BasicText(it, style = small) }
        misses?.let { BasicText(it, style = small) }
    }
}

/** `StayPlanner`'s largest price. */
private const val MAX_PRICE = 1_000_000_000L
