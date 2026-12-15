package com.mwbm.clearlist.feature.newlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.RecentReceipts
import com.mwbm.clearlist.core.data.SuggestionTallyStore
import com.mwbm.clearlist.core.data.TripDetails
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.featureslogic.Analytics
import com.mwbm.clearlist.core.featureslogic.DateRangePick
import com.mwbm.clearlist.core.featureslogic.LocalizedStandardOrder
import com.mwbm.clearlist.core.featureslogic.NewListForm
import com.mwbm.clearlist.core.featureslogic.SuggestionTally
import com.mwbm.clearlist.core.featureslogic.TripSplit
import com.mwbm.clearlist.core.featureslogic.TripStart
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject

/** A template the sheet offers, with how many items it starts a list with (iOS `template.totalCount`). */
public data class NewListTemplate(
    val list: ClearList,
    val itemCount: Int,
)

/**
 * A trip's places and days, set before it exists (F2 §1.1, docs/plans/designs/F2-fewer-taps-itineraries.md; iOS `tripPlaces`,
 * `tripRange`). Kept while another kind is picked, in case Trip is picked again; used only when a trip is made. Two or
 * more places make a stop each, sharing the days (F5 §1, docs/plans/designs/F5-trip-setup.md).
 */
public data class NewListTrip(
    val places: List<Place> = emptyList(),
    val range: DateRangePick = DateRangePick(),
    /**
     * F7 §1 (docs/plans/designs/F7-suggest-dont-decide.md): the places' days the user set, by row (iOS `tripPins`). The others'
     * are a suggestion, shared around them, until tapped.
     */
    val pins: Map<Int, Pair<String, String>> = emptyMap(),
) {
    /** The first place: the trip's own when it's the only one. */
    public val place: Place? get() = places.firstOrNull()

    /** Another place can be added: one stop each under the trip, within a tree's list limit (iOS `maxTripPlaces`). */
    public val canAddPlace: Boolean get() = places.size < MAX_PLACES

    /**
     * The days the user set that still fit: inside the trip's days, on a row that's still there (iOS `activeTripPins`). Others
     * are suggested again, and come back if the trip's days grow to hold them.
     */
    public val activePins: Map<Int, Pair<String, String>>
        get() {
            val days = range.saved ?: return emptyMap()
            return pins.filter { (row, pin) -> row < places.size && days.first <= pin.first && pin.second <= days.second }
        }

    /**
     * Each place's share of the days, once there are two places and dates (iOS `tripShares`): the user's own where set, the
     * rest shared around them (F7 §1).
     */
    public val shares: List<Pair<String, String>>
        get() {
            val days = range.saved
            return if (places.size < 2 || days == null) {
                emptyList()
            } else {
                TripSplit.ranges(days.first, days.second, places.size, activePins)
            }
        }

    public companion object {
        public const val MAX_PLACES: Int = TripLayout.MAX_LISTS - 1
    }
}

/** What the New List sheet draws (iOS `NewListSheet`). */
public data class NewListState(
    val form: NewListForm,
    /** This account's templates, by name as iOS's query sorts them; the section shows only when there are some. */
    val templates: List<NewListTemplate> = emptyList(),
    /** The suggested budget from recent receipts, or none (fewer than two). */
    val suggestedBudget: Double? = null,
    /** The ISO 4217 code amounts are shown in (Settings ▸ Currency). */
    val currencyCode: String = "GBP",
    /** The Where and When rows' values (F2 §1.1). */
    val trip: NewListTrip = NewListTrip(),
    /** Find a Place behind the Where row, and whether it's offered (signed in, the service up). */
    val placeSearch: PlaceSearch.State = PlaceSearch.State(),
    val canFindPlace: Boolean = false,
) {
    /** The Trip kind with no template: Where and When show under the name (iOS `makesTrip`). */
    val makesTrip: Boolean get() = form.kind?.id == "trip" && chosenTemplate == null

    /** The chosen template while it still exists (iOS `chosenTemplate`): the button reads "Create with n Items". */
    val chosenTemplate: NewListTemplate? get() = form.template?.let { key -> templates.firstOrNull { it.list.key == key } }

    /** The "✨ Suggested" pill shows while the budget field is empty. */
    val showsSuggestedBudget: Boolean get() = suggestedBudget != null && form.budgetText.isEmpty()
}

/**
 * The New List sheet (iOS `NewListSheet`): its form, this account's templates, Settings' defaults, the suggested
 * budget, and Create, which makes the list through [ListRepository] for the caller to open. One per account
 * generation (it lives with Home); [present] starts a fresh form each time the sheet opens, as iOS makes a new
 * sheet with its defaults read then.
 */
@HiltViewModel
public class NewListViewModel
    @Inject
    constructor(
        store: ListStore,
        auth: AuthClient,
        private val settings: AppSettings,
        private val repository: ListRepository,
        private val receipts: RecentReceipts,
        private val clock: Clock,
        private val places: PlaceSearch,
        private val trips: TripRepository,
    ) : ViewModel() {
        private val scope: String = auth.account.value.lease.scope
        private val form = MutableStateFlow(startingForm())
        private val suggestedBudget = MutableStateFlow<Double?>(null)
        private val trip = MutableStateFlow(NewListTrip())
        private var presentation: String? = null
        private var suggesting: Job? = null
        private var creating = false

        private val templates: StateFlow<List<NewListTemplate>> =
            combine(store.templates(scope), store.visibleItems(scope)) { templates, items ->
                val names = LocalizedStandardOrder(Locale.getDefault())
                templates
                    .filter { it.isTemplate && !it.isArchived && it.isVisible(scope) }
                    .sortedWith(compareBy<ClearList, String>(names) { it.name }.thenBy { it.id.toString().uppercase() })
                    .map { NewListTemplate(it, items[it.key].orEmpty().size) }
            }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

        public val state: StateFlow<NewListState> =
            combine(
                combine(form, templates, suggestedBudget, settings.flow(AppSetting.CURRENCY_CODE), trip) { f, t, b, c, trip ->
                    NewListState(f, t, b, c, trip)
                },
                places.state,
                // Re-read when sign-in or the search gate changes on its own, as List Detail does (`places.availability`).
                places.availability,
            ) { sheet, search, available -> sheet.copy(placeSearch = search, canFindPlace = available) }
                .stateIn(
                    viewModelScope,
                    SharingStarted.Eagerly,
                    NewListState(form.value, currencyCode = settings[AppSetting.CURRENCY_CODE]),
                )

        init {
            // A chosen template that sync deletes is forgotten (iOS `dropDeletedTemplate` on each save).
            viewModelScope.launch {
                templates.collect { shown ->
                    val keys = shown.map { it.list.key }.toSet()
                    form.update { current ->
                        if (current.template == null ||
                            current.template in keys
                        ) {
                            current
                        } else {
                            current.withoutTemplate()
                        }
                    }
                }
            }
        }

        /**
         * The sheet opened, as presentation [id]: a fresh form from Settings' Default List Type and Default Accent
         * Color, and the suggested budget worked out from the newest receipts (iOS `init` and `onAppear`). The same
         * [id] again (the screen recreated) keeps what was typed.
         */
        public fun present(id: String) {
            if (id == presentation) return
            presentation = id
            creating = false
            form.value = startingForm()
            trip.value = NewListTrip()
            suggestedBudget.value = null
            suggesting?.cancel()
            suggesting =
                viewModelScope.launch {
                    suggestedBudget.value = Analytics.suggestedBudget(receipts.newest(SUGGESTION_RECEIPTS), SUGGESTION_RECEIPTS)
                }
        }

        public fun typeName(text: String): Unit = form.update { it.typing(text) }

        public fun pickKind(kind: ListKind): Unit = form.update { it.picking(kind) }

        public fun pickColor(hex: String): Unit = form.update { it.pickingColor(hex) }

        public fun chooseTemplate(template: ClearList): Unit = form.update { it.choosing(template) }

        public fun typeBudget(text: String): Unit = form.update { it.withBudgetText(text) }

        /**
         * F2 §1.1, F5 §1: a place from Find a Place changes the row at [index], else is added (iOS `pickTripPlace`); an empty
         * name takes the place's.
         */
        public fun pickTripPlace(
            place: Place,
            index: Int? = null,
        ) {
            trip.update { current ->
                when {
                    index != null && index in current.places.indices ->
                        current.copy(places = current.places.toMutableList().also { it[index] = place })
                    current.canAddPlace -> current.copy(places = current.places + place)
                    else -> current
                }
            }
            form.update { if (it.trimmedName.isEmpty()) it.typing(place.name) else it }
        }

        /** The place at [index] goes ("Remove Place"); the rows after it move up, and their own days with them. */
        public fun removeTripPlace(index: Int): Unit =
            trip.update { current ->
                current.copy(
                    places = current.places.filterIndexed { i, _ -> i != index },
                    pins = current.pins.filterKeys { it != index }.mapKeys { (row, _) -> if (row > index) row - 1 else row },
                )
            }

        /**
         * F7 §1: a whole range tapped on a place's calendar is that place's own; the trip widens to hold it (iOS
         * `tripShareBinding`).
         */
        public fun pinTripDays(
            index: Int,
            days: Pair<String, String>,
        ): Unit =
            trip.update { current ->
                val whole = current.range.saved
                val range =
                    if (whole != null && (days.first < whole.first || days.second > whole.second)) {
                        DateRangePick(minOf(whole.first, days.first), maxOf(whole.second, days.second))
                    } else {
                        current.range
                    }
                current.copy(pins = current.pins + (index to days), range = range)
            }

        /** F7 §1: "Use Suggested Days": the place shares the days again. */
        public fun unpinTripDays(index: Int): Unit = trip.update { it.copy(pins = it.pins - index) }

        /** A tap on the When row's calendar. */
        public fun pickTripDays(range: DateRangePick): Unit = trip.update { it.copy(range = range) }

        public fun placeQuery(text: String): Unit = places.setQuery(text)

        public suspend fun resolvePlace(suggestion: PlaceSearch.Suggestion): Place? = places.resolve(suggestion)

        /** The "✨ Suggested" pill. */
        public fun useSuggestedBudget() {
            val amount = suggestedBudget.value ?: return
            form.update { it.usingSuggestedBudget(amount) }
        }

        /**
         * Create (iOS `createList`): the list as the form describes it, started from the chosen template when there
         * is one, stored as a new personal list. Returns it, to open; null when nothing was made: a blank name, a
         * create already under way, or a template sync deleted meanwhile (it's forgotten, and the button reads
         * "Create List" again).
         */
        public suspend fun create(): ClearList? {
            val current = form.value
            if (!current.canCreate || creating) return null
            creating = true
            val now = clock.instant()
            val template = current.template?.let { key -> templates.value.firstOrNull { it.list.key == key }?.list }
            val created =
                when {
                    // The Trip kind makes an itinerary: stops, days and plans instead of items (iOS `createList`,
                    // ViewsNewListSheet.swift `createList`; holiday plan M5 design 6.2).
                    current.template == null ->
                        current.newList(null, emptyList(), now)?.let { (list, _) ->
                            if (current.kind?.id == "trip") {
                                startTrip(repository.createList(list.copy(layout = TripLayout.ITINERARY)))
                            } else {
                                repository.createList(list)
                            }
                        }
                    template == null -> null
                    else -> repository.startList(template) { stored, items -> current.newList(stored, items, now) }
                }
            if (created == null) {
                creating = false
                if (current.template != null) form.update { it.withoutTemplate() }
            }
            created?.let { made ->
                // F2 §1.2, F3 §17 (iOS `createList`): whatever was made, its first add bar takes the keyboard once (a trip's
                // agenda, any other list's own screen).
                TripStart.markFresh(made.id)
            }
            return created
        }

        /**
         * F2 §1.2 (iOS `createList`'s trip branch): the place and days through Trip Details' own save (zones, noon storage and
         * bounds alike), in the phone's zone for a trip with no place ([create] marks it fresh, as any list). F5 §1: with
         * two or more places the trip gets the whole range and no place, and each place becomes a stop, as Add Stop makes one,
         * with its share of the days.
         */
        private suspend fun startTrip(made: ClearList): ClearList {
            val details = trip.value
            val days = details.range.saved
            if (details.places.size >= 2) {
                if (days != null) {
                    TripDetails.save(
                        repository,
                        made,
                        null,
                        null,
                        days.first,
                        days.second,
                        listOf(made),
                        emptyMap(),
                        ZoneId.systemDefault(),
                    )
                }
                val shares = details.shares
                details.places.forEachIndexed { index, place ->
                    val share = shares.getOrNull(index)
                    trips.addStop(place.name, place, share?.first, share?.second, made)
                }
                // F8 §3 (docs/plans/designs/F8-suggestions-you-can-trust.md): each share kept as offered, or set by the user,
                // counted on this device only (iOS `createList`, ViewsNewListSheet.swift:696-701).
                if (shares.isNotEmpty()) {
                    val own = details.activePins
                    SuggestionTallyStore.record(settings, details.places.indices.map { SuggestionTally.Kind.TRIP_DAYS to (it !in own) })
                }
            } else if (details.place != null || days != null) {
                TripDetails.save(
                    repository,
                    made,
                    null,
                    details.place,
                    days?.first,
                    days?.second,
                    listOf(made),
                    emptyMap(),
                    ZoneId.systemDefault(),
                )
            }
            return made
        }

        private fun startingForm(): NewListForm =
            NewListForm.start(settings[AppSetting.DEFAULT_LIST_TYPE], settings[AppSetting.DEFAULT_ACCENT_HEX])

        private companion object {
            /** iOS `suggestedBudget(sampleCount: 5)`. */
            const val SUGGESTION_RECEIPTS = 5
        }
    }
