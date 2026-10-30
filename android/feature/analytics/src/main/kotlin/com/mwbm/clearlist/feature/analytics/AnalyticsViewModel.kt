package com.mwbm.clearlist.feature.analytics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.data.AnalyticsStore
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.NutritionRepository
import com.mwbm.clearlist.core.featureslogic.AnalyticsCalendar
import com.mwbm.clearlist.core.featureslogic.AnalyticsInputs
import com.mwbm.clearlist.core.featureslogic.AnalyticsSection
import com.mwbm.clearlist.core.featureslogic.AnalyticsSectionData
import com.mwbm.clearlist.core.featureslogic.AnalyticsSeries
import com.mwbm.clearlist.core.featureslogic.AnalyticsSnapshot
import com.mwbm.clearlist.core.featureslogic.ChartInterval
import com.mwbm.clearlist.core.featureslogic.ItemLookup
import com.mwbm.clearlist.core.featureslogic.TimePeriod
import com.mwbm.clearlist.core.model.NutritionCache
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import javax.inject.Inject

/** What the Analytics tab draws (iOS `AnalyticsView`'s `@State` and `AnalyticsSnapshot`). */
public data class AnalyticsState(
    val section: AnalyticsSection = AnalyticsSection.OVERVIEW,
    val period: TimePeriod = TimePeriod.DEFAULT,
    val interval: ChartInterval = ChartInterval.DEFAULT,
    /** False until the receipts, cards, household and check-offs have been read once. */
    val loaded: Boolean = false,
    /** Every receipt on the device, whatever the period: the overview's "Scan receipts to unlock analytics". */
    val hasReceipts: Boolean = false,
    /** Cards exist: the overview's Loyalty Points card. */
    val hasLoyaltyCards: Boolean = false,
    /** The overview's Basket Tracker card ("1 basket tracked"); hidden at 0. */
    val trackedBaskets: Int = 0,
    /** Each section's latest figures; a section never shown is missing (iOS keeps the last result per section). */
    val sections: Map<AnalyticsSection, AnalyticsSectionData> = emptyMap(),
    /** The charted series of Spending, Nutrition and Points; missing until first worked out. */
    val series: Map<AnalyticsSection, AnalyticsSeries> = emptyMap(),
    /** Item Lookup's field as typed. */
    val lookupText: String = "",
    /** Item Lookup's answer for [lookupText] once looked up; null while the field is empty. */
    val lookup: ItemLookup? = null,
    /** Settings ▸ Currency: every amount is written in it (iOS redraws when it changes). */
    val currencyCode: String = CurrencyFormat.DEFAULT_CODE,
) {
    /** The figures the chosen section shows, or null before they're first worked out. */
    val data: AnalyticsSectionData? get() = sections[section]

    /** The chosen section's chart, if it has one and it's been worked out. */
    val currentSeries: AnalyticsSeries? get() = series[section]
}

/**
 * The Analytics tab (iOS `AnalyticsView`, ViewsAnalyticsView.swift): the section, period and interval chosen, and the
 * figures for them, worked out from one read of everything the tab needs ([AnalyticsStore]) and again whenever any
 * of it changes, as iOS's `.task(id:)` keys do (:130-135). Each section keeps its last figures, so going back to one
 * shows them at once. Item Lookup waits for typing to pause (250 ms) before it looks. Amounts and dates follow the
 * device's calendar at the moment they're worked out (iOS `Calendar.current`).
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
public class AnalyticsViewModel
    @Inject
    constructor(
        store: AnalyticsStore,
        private val nutrition: NutritionRepository,
        private val settings: AppSettings,
        private val clock: Clock,
    ) : ViewModel() {
        private data class Selection(
            val section: AnalyticsSection = AnalyticsSection.OVERVIEW,
            val period: TimePeriod = TimePeriod.DEFAULT,
            val interval: ChartInterval = ChartInterval.DEFAULT,
        )

        private val selection = MutableStateFlow(Selection())
        private val lookupText = MutableStateFlow("")
        private val sections = MutableStateFlow<Map<AnalyticsSection, AnalyticsSectionData>>(emptyMap())
        private val series = MutableStateFlow<Map<AnalyticsSection, AnalyticsSeries>>(emptyMap())
        private val lookup = MutableStateFlow<ItemLookup?>(null)

        private val inputs: StateFlow<AnalyticsInputs?> =
            combine(
                store.receipts(),
                store.loyaltyCards(),
                store.householdMembers(),
                store.trackedBasketCount(),
                store.purchaseHistory(),
                ::AnalyticsInputs,
            ).stateIn(viewModelScope, SharingStarted.Eagerly, null)

        init {
            // iOS `refreshSection`: the chosen section for the chosen period, again after any change to the inputs.
            viewModelScope.launch {
                combine(inputs.filterNotNull(), selection.map { it.copy(interval = ChartInterval.DEFAULT) }.distinctUntilChanged(), ::Pair)
                    .collectLatest { refreshSection(it.first, it.second) }
            }
            // iOS `refreshSeries`: the charted series, kept apart so a new interval doesn't redo the section's figures.
            viewModelScope.launch {
                combine(inputs.filterNotNull(), selection, ::Pair).collectLatest { refreshSeries(it.first, it.second) }
            }
            // iOS `refreshItemLookup`: after a pause in typing; an empty field clears it at once.
            viewModelScope.launch {
                combine(inputs.filterNotNull(), lookupText, selection.map { it.period }.distinctUntilChanged(), ::Triple)
                    .collectLatest { refreshLookup(it.first, it.second, it.third) }
            }
        }

        private suspend fun refreshSection(
            read: AnalyticsInputs,
            chosen: Selection,
        ) {
            val now = clock.instant()
            val calendar = AnalyticsCalendar()
            val cache = cacheRows(AnalyticsSnapshot.nutritionKeys(chosen.section, chosen.period, read, now, calendar))
            val data = AnalyticsSnapshot.section(chosen.section, chosen.period, read, cache, now, calendar)
            sections.update { it + (chosen.section to data) }
        }

        private suspend fun refreshSeries(
            read: AnalyticsInputs,
            chosen: Selection,
        ) {
            val now = clock.instant()
            val calendar = AnalyticsCalendar()
            val cache = cacheRows(AnalyticsSnapshot.nutritionKeys(chosen.section, chosen.period, read, now, calendar))
            val found = AnalyticsSnapshot.series(chosen.section, chosen.period, chosen.interval, read, cache, now, calendar) ?: return
            series.update { it + (chosen.section to found) }
        }

        private suspend fun refreshLookup(
            read: AnalyticsInputs,
            text: String,
            period: TimePeriod,
        ) {
            if (text.isEmpty()) {
                lookup.value = null
                return
            }
            delay(ItemLookup.DEBOUNCE_MILLIS)
            lookup.value = ItemLookup.of(text, period, read, clock.instant(), AnalyticsCalendar())
        }

        private suspend fun cacheRows(keys: Set<String>): Map<String, NutritionCache> =
            if (keys.isEmpty()) emptyMap() else nutrition.cachedEntries(keys)

        public val state: StateFlow<AnalyticsState> =
            combine(
                combine(selection, inputs, ::Pair),
                sections,
                series,
                combine(lookupText, lookup, ::Pair),
                settings.flow(AppSetting.CURRENCY_CODE),
            ) { chosenAndRead, figures, charts, typedAndFound, currency ->
                val chosen = chosenAndRead.first
                val read = chosenAndRead.second
                val text = typedAndFound.first
                AnalyticsState(
                    section = chosen.section,
                    period = chosen.period,
                    interval = chosen.interval,
                    loaded = read != null,
                    hasReceipts = read?.receipts?.isNotEmpty() == true,
                    hasLoyaltyCards = read?.cards?.isNotEmpty() == true,
                    trackedBaskets = read?.trackedBaskets ?: 0,
                    sections = figures,
                    series = charts,
                    lookupText = text,
                    lookup = typedAndFound.second.takeIf { text.isNotEmpty() },
                    currencyCode = currency,
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, AnalyticsState())

        /**
         * The AI hint above the section picker (iOS `AIHintBanner`, ViewsAnalyticsView.swift:63-66): while AI & Automation
         * is on and it hasn't been dismissed (`clearlist.ai.hint.analytics.dismissed`).
         */
        public val aiHint: StateFlow<Boolean> =
            combine(settings.flow(AppSetting.AI_ENABLED), settings.flow(AppSetting.AI_HINT_ANALYTICS_DISMISSED)) { on, dismissed ->
                on && !dismissed
            }.distinctUntilChanged()
                .stateIn(viewModelScope, SharingStarted.Eagerly, false)

        /** Dismiss Tip: gone for good. */
        public fun dismissAiHint() {
            viewModelScope.launch { settings.set(AppSetting.AI_HINT_ANALYTICS_DISMISSED, true) }
        }

        /** The section picker (also the overview's Loyalty Points card, which opens Points). */
        public fun selectSection(section: AnalyticsSection): Unit = selection.update { it.copy(section = section) }

        /** The period picker, shared by every section that has one. */
        public fun selectPeriod(period: TimePeriod): Unit = selection.update { it.copy(period = period) }

        /** The interval picker, shared by the spending, Nutri-Score and points charts. */
        public fun selectInterval(interval: ChartInterval): Unit = selection.update { it.copy(interval = interval) }

        /** Item Lookup's field. */
        public fun setLookupText(text: String) {
            lookupText.value = text
        }
    }
