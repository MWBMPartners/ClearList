package com.mwbm.clearlist.feature.home

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.HomeFactsFeed
import com.mwbm.clearlist.core.data.HomeFeedStore
import com.mwbm.clearlist.core.data.ListOpenAction
import com.mwbm.clearlist.core.featureslogic.HomeCard
import com.mwbm.clearlist.core.featureslogic.HomeCardKind
import com.mwbm.clearlist.core.featureslogic.HomeFeedFacts
import com.mwbm.clearlist.core.featureslogic.HomeFeedPrefs
import com.mwbm.clearlist.core.featureslogic.TripDayLink
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/** What V2's Home is drawn from; [loaded] is false until the facts have been read once. */
@Immutable
public data class DashboardState(
    val facts: HomeFeedFacts = HomeFeedFacts(),
    val prefs: HomeFeedPrefs = HomeFeedPrefs(),
    val now: Instant = Instant.EPOCH,
    val loaded: Boolean = false,
)

/** V2's Home (iOS `DashboardView`): the facts off the main thread, and what the person does to the cards. */
@HiltViewModel
public class DashboardViewModel
    @Inject
    constructor(
        factsFeed: HomeFactsFeed,
        private val store: HomeFeedStore,
        private val settings: AppSettings,
        private val clock: Clock,
    ) : ViewModel() {
        private val now = MutableStateFlow(clock.instant())

        public val state: StateFlow<DashboardState> =
            combine(factsFeed.facts(now), store.prefs, now) { facts, prefs, at -> DashboardState(facts, prefs, at, loaded = true) }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MILLIS), DashboardState(now = now.value))

        /** The next plan, midnight and a snooze ending all change Home without a save. */
        public fun refresh() {
            now.value = clock.instant()
        }

        public fun change(edit: (HomeFeedPrefs) -> HomeFeedPrefs) {
            viewModelScope.launch { store.change(edit) }
        }

        public fun reset() {
            viewModelScope.launch { store.reset() }
        }

        /**
         * Opens [card]'s list through [then], first leaving what its screen should do: an approvals card opens the review, a
         * plan's card opens its trip on that day.
         */
        public fun open(
            card: HomeCard,
            listId: UUID,
            then: (UUID) -> Unit,
        ) {
            viewModelScope.launch {
                try {
                    if (card.kind == HomeCardKind.APPROVALS) {
                        settings.set(AppSetting.OPEN_LIST_ACTION, ListOpenAction.REVIEW.stored(listId.toString()))
                    }
                    TripDayLink.parse(card.stopID, card.day)?.let { settings.set(AppSetting.OPEN_TRIP_DAY, TripDayLink.stored(it)) }
                } catch (_: IOException) {
                    // Not saved: the list still opens.
                }
                then(listId)
            }
        }

        private companion object {
            const val STOP_MILLIS = 5_000L
        }
    }
