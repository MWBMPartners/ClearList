package com.mwbm.clearlist.feature.analytics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.data.AnalyticsStore
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.TrackedBasketStore
import com.mwbm.clearlist.core.featureslogic.AnalyticsCalendar
import com.mwbm.clearlist.core.featureslogic.BasketCard
import com.mwbm.clearlist.core.featureslogic.BasketDetail
import com.mwbm.clearlist.core.featureslogic.BasketDetailFigures
import com.mwbm.clearlist.core.featureslogic.BasketTracker
import com.mwbm.clearlist.core.featureslogic.BasketTrackerList
import com.mwbm.clearlist.core.featureslogic.CreateBasketForm
import com.mwbm.clearlist.core.featureslogic.TimePeriod
import com.mwbm.clearlist.core.featureslogic.TrackedBasket
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.util.UUID
import javax.inject.Inject

/** What the Basket Tracker draws (iOS `BasketTrackerView`). */
public data class BasketTrackerState(
    /** False until the baskets have been read once. */
    val loaded: Boolean = false,
    /** A card per basket, newest first, at today's prices. */
    val cards: List<BasketCard> = emptyList(),
    val currencyCode: String = CurrencyFormat.DEFAULT_CODE,
) {
    /** "Track Basket Costs": no baskets at all. */
    val isEmpty: Boolean get() = loaded && cards.isEmpty()

    /** The basket [id] names, while it's still stored (the delete confirmation's title). */
    public fun basket(id: UUID?): TrackedBasket? = cards.firstOrNull { it.basket.id == id }?.basket
}

/**
 * The Basket Tracker pushed from Analytics' Overview (iOS `BasketTrackerView`, ViewsBasketTrackerView.swift:14-187):
 * every basket on the device, each costed at the newest prices on the device's receipts, again after any change to
 * either. Deleting one, confirmed, deletes it with its items (no Undo, as on iOS); receipts are untouched.
 */
@HiltViewModel
public class BasketTrackerViewModel
    @Inject
    constructor(
        private val baskets: TrackedBasketStore,
        analytics: AnalyticsStore,
        settings: AppSettings,
    ) : ViewModel() {
        /** A delete runs to the end even once the screen has gone. */
        private val writes = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        public val state: StateFlow<BasketTrackerState> =
            combine(baskets.baskets(), analytics.receipts(), settings.flow(AppSetting.CURRENCY_CODE)) { stored, receipts, currency ->
                BasketTrackerState(loaded = true, cards = BasketTrackerList.cards(stored, receipts), currencyCode = currency)
            }.stateIn(viewModelScope, SharingStarted.Eagerly, BasketTrackerState())

        /** The confirmation's Delete (iOS: only while the basket is still there, so a basket already gone is nothing). */
        public fun delete(id: UUID) {
            writes.launch { baskets.delete(id) }
        }
    }

/** What Create Basket draws: the form and what its search finds. */
public data class CreateBasketState(
    val form: CreateBasketForm = CreateBasketForm(),
    /** The receipt products the search finds (key and emoji), at most eight. */
    val matches: List<Pair<String, String>> = emptyList(),
)

/**
 * Create Basket (iOS `CreateBasketSheet`, :153-338) for one showing of the sheet: the product names on the device's
 * receipts read once as it opens (iOS's `.task`, not per keystroke), the form, and Save storing the basket made now.
 */
@HiltViewModel
public class CreateBasketViewModel
    @Inject
    constructor(
        private val baskets: TrackedBasketStore,
        analytics: AnalyticsStore,
        private val clock: Clock,
    ) : ViewModel() {
        /** Save's write runs to the end once the sheet has gone. */
        private val writes = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val form = MutableStateFlow(CreateBasketForm())
        private val receiptItemNames = MutableStateFlow<List<Pair<String, String>>>(emptyList())

        init {
            viewModelScope.launch { receiptItemNames.value = BasketTracker.receiptItemNames(analytics.receipts().first()) }
        }

        public val state: StateFlow<CreateBasketState> =
            combine(form, receiptItemNames) { current, names -> CreateBasketState(current, current.matches(names)) }
                .stateIn(viewModelScope, SharingStarted.Eagerly, CreateBasketState())

        public fun setName(name: String) {
            form.update { it.copy(name = name) }
        }

        public fun setEmoji(emoji: String) {
            form.update { it.copy(emoji = emoji) }
        }

        public fun setSearchText(text: String) {
            form.update { it.copy(searchText = text) }
        }

        /** A search result's tap: the product added, the search cleared. */
        public fun pick(match: Pair<String, String>) {
            form.update { it.picking(match.first, match.second) }
        }

        /** A chip's ✕. */
        public fun remove(id: UUID) {
            form.update { it.removing(id) }
        }

        /** Quick Start's "Use “Weekly Essentials” Template". */
        public fun useWeeklyEssentials() {
            form.update { it.withWeeklyEssentials() }
        }

        /** Save: the basket stored as the form describes it; false (nothing stored) while Save is off. */
        public fun save(): Boolean {
            val current = form.value
            if (!current.canSave) return false
            val basket = current.basket(clock.instant())
            writes.launch { baskets.save(basket) }
            return true
        }
    }

/** What a basket's detail draws (iOS `BasketDetailView`). */
public data class BasketDetailState(
    /** False until the basket has been read once. */
    val loaded: Boolean = false,
    /** The basket as stored now; null before it's read and once it has gone. */
    val basket: TrackedBasket? = null,
    /** It was deleted elsewhere: the screen closes (iOS `dismiss()`). */
    val isGone: Boolean = false,
    val period: TimePeriod = TimePeriod.DEFAULT,
    /** The period's figures, once worked out. */
    val figures: BasketDetailFigures? = null,
    val currencyCode: String = CurrencyFormat.DEFAULT_CODE,
)

/**
 * A basket opened from the Basket Tracker (iOS `BasketDetailView`, :342-644): its cost over the chosen period (3M at
 * first), its items at their newest prices and the period's highlights, worked out in the device's calendar from the
 * device's receipts, again after any change to the basket, the receipts or the period. One per showing.
 */
@HiltViewModel(assistedFactory = BasketDetailViewModel.Factory::class)
public class BasketDetailViewModel
    @AssistedInject
    constructor(
        @Assisted basketId: UUID,
        baskets: TrackedBasketStore,
        analytics: AnalyticsStore,
        settings: AppSettings,
        private val clock: Clock,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(basketId: UUID): BasketDetailViewModel
        }

        private val period = MutableStateFlow(TimePeriod.DEFAULT)

        public val state: StateFlow<BasketDetailState> =
            combine(
                baskets.basket(basketId),
                analytics.receipts(),
                period,
                settings.flow(AppSetting.CURRENCY_CODE),
            ) { basket, receipts, chosen, currency ->
                BasketDetailState(
                    loaded = true,
                    basket = basket,
                    isGone = basket == null,
                    period = chosen,
                    figures = basket?.let { BasketDetail.figures(it, receipts, chosen, clock.instant(), AnalyticsCalendar()) },
                    currencyCode = currency,
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, BasketDetailState())

        /** The period picker. */
        public fun selectPeriod(chosen: TimePeriod) {
            period.value = chosen
        }
    }
