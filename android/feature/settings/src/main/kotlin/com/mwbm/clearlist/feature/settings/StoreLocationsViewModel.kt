package com.mwbm.clearlist.feature.settings

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.LocationPrompt
import com.mwbm.clearlist.core.data.LocationService
import com.mwbm.clearlist.core.featureslogic.AccessChangeAction
import com.mwbm.clearlist.core.featureslogic.FixStep
import com.mwbm.clearlist.core.featureslogic.LocationAccess
import com.mwbm.clearlist.core.featureslogic.LocationPermissions
import com.mwbm.clearlist.core.featureslogic.LocationProblem
import com.mwbm.clearlist.core.featureslogic.LocationRequest
import com.mwbm.clearlist.core.featureslogic.StoreLocationRow
import com.mwbm.clearlist.core.featureslogic.StoreLocations
import com.mwbm.clearlist.core.network.AuthClient
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/** A permission prompt for the page to show: location's, after notifications' when [notifications] (iOS `enableArrivalAlerts`). */
@Immutable
public data class LocationAsk(
    val location: LocationRequest,
    val notifications: Boolean,
)

/** What Settings ▸ Store Locations shows (iOS `StoreLocationsView`, ViewsStoreLocationsView.swift). */
@Immutable
public data class StoreLocationsState(
    /** The saved stores, most recently visited first, each with its Linked List choices. */
    val rows: List<StoreLocationRow> = emptyList(),
    /** False until the stores have been read, so "No saved stores" doesn't flash up before them. */
    val loaded: Boolean = false,
    /** Where location access stands (iOS `locationService.authorizationStatus`), which decides the banner. */
    val access: LocationAccess = LocationAccess.NOT_DETERMINED,
    /** "Location Unavailable" while it's up. */
    val problem: LocationProblem? = null,
    /** A prompt the page should show now ([StoreLocationsViewModel.askShown] once it has). */
    val ask: LocationAsk? = null,
    /**
     * Android only: the background-location disclosure Google Play asks for, up just before Android's "Allow all the
     * time" request, which shows only once it is continued ([StoreLocationsViewModel.backgroundDisclosureContinued]).
     */
    val backgroundDisclosure: Boolean = false,
    /** When the rows' visits are measured from: when the stores were read or the page came back. */
    val now: Instant = Instant.EPOCH,
)

/**
 * Settings ▸ Store Locations' view model, for as long as the page shows (iOS `StoreLocationsView` with
 * `LocationService`): the saved stores and the grocery lists they can be linked to follow the store; the banner
 * follows location access, which the page reads from Android ([accessChanged]) as it shows, comes back, and after each
 * prompt. Asking is iOS's: foreground access first (with notifications for arrival alerts), then background as a
 * second prompt once foreground was granted from never asked, or when "Turn On Arrival Alerts" is tapped once; after
 * that, or once refused for good, "Location Unavailable" sends the person to Android's settings. Add Store saves the
 * current position under the typed name, asking for access first when it never was.
 */
@HiltViewModel
public class StoreLocationsViewModel
    @Inject
    constructor(
        private val location: LocationService,
        lists: ListStore,
        auth: AuthClient,
        private val settings: AppSettings,
        private val prompt: LocationPrompt,
        private val clock: Clock,
    ) : ViewModel() {
        private val mutableState = MutableStateFlow(StoreLocationsState(now = clock.instant()))
        public val state: StateFlow<StoreLocationsState> = mutableState.asStateFlow()

        /** A store name waiting for a position, while access is asked for (iOS's `locationCompletions`). */
        private var waitingName: String? = null

        /** Whether access was read from Android yet: the first reading isn't a change. */
        private var accessRead = false

        init {
            val scope = auth.accountScope
            viewModelScope.launch {
                combine(location.stores(), lists.activeLists(scope), lists.templates(scope)) { stores, active, templates ->
                    StoreLocations.rows(stores, StoreLocations.linkableLists(active + templates))
                }.collect { rows -> mutableState.update { it.copy(rows = rows, loaded = true, now = clock.instant()) } }
            }
        }

        /** Whether the app has shown Android's location prompt before ([LocationPrompt]). */
        public val askedBefore: Boolean get() = prompt.hasAsked

        /**
         * Location access as Android has it now (iOS `locationManagerDidChangeAuthorization`): Always sets the geofences;
         * When In Use granted from never asked asks for background next; a position waiting for access is fetched, or
         * fails once access is refused. The rows' visits are measured again from now.
         */
        public fun accessChanged(current: LocationAccess) {
            val previous = mutableState.value.access
            val first = !accessRead
            accessRead = true
            mutableState.update { it.copy(access = current, now = clock.instant()) }
            // iOS hears of changes only; the page's first reading is where things stand.
            if (!first && previous != current) {
                when (LocationPermissions.afterChange(previous, current)) {
                    AccessChangeAction.REGISTER_GEOFENCES -> launchKept { location.register() }
                    AccessChangeAction.ASK_ALWAYS -> askAlways(notifications = false)
                    null -> {}
                }
            }
            val name = waitingName ?: return
            when (LocationPermissions.fixStep(current)) {
                FixStep.REQUEST -> {
                    waitingName = null
                    fetchAndSave(name)
                }
                FixStep.FAIL -> {
                    waitingName = null
                    mutableState.update { it.copy(problem = LocationProblem.DENIED) }
                }
                FixStep.WAIT_FOR_ACCESS -> {}
            }
        }

        /**
         * Android answered a prompt with [current] access. A position still waiting fails as iOS's refused one does
         * (Android shows no "not determined" after its prompt, only a refusal it may ask about again).
         */
        public fun promptAnswered(current: LocationAccess) {
            accessChanged(current)
            if (waitingName != null && !LocationPermissions.isAuthorized(current)) {
                waitingName = null
                mutableState.update { it.copy(problem = LocationProblem.DENIED) }
            }
        }

        /** The banner's Enable Location / Turn On Arrival Alerts (iOS `enableArrivalAlerts`, or the Settings alert). */
        public fun enableArrivalAlerts() {
            val current = mutableState.value
            LocationPermissions.problem(current.access, settings[AppSetting.LOCATION_REQUESTED_ALWAYS])?.let { problem ->
                mutableState.update { it.copy(problem = problem) }
                return
            }
            when (LocationPermissions.enableArrivalAlerts(current.access)) {
                LocationRequest.ASK_WHEN_IN_USE -> mutableState.update { it.copy(ask = LocationAsk(LocationRequest.ASK_WHEN_IN_USE, true)) }
                LocationRequest.ASK_ALWAYS -> askAlways(notifications = true)
            }
        }

        /** The toolbar's +: false (and "Location Unavailable") when access was refused, else Add Store opens. */
        public fun addTapped(): Boolean {
            if (mutableState.value.access != LocationAccess.DENIED) return true
            mutableState.update { it.copy(problem = LocationProblem.DENIED) }
            return false
        }

        /**
         * Add Store ▸ Use Current Location (iOS `addStoreAtCurrentLocation`): [typed] trimmed; nothing for no name. The
         * position is asked for (access first, when never asked), and the store saved there, linked to no list; with no
         * position, "Location Unavailable" says why.
         */
        public fun useCurrentLocation(typed: String) {
            val name = StoreLocations.addedName(typed) ?: return
            when (LocationPermissions.fixStep(mutableState.value.access)) {
                FixStep.WAIT_FOR_ACCESS -> {
                    waitingName = name
                    mutableState.update { it.copy(ask = LocationAsk(LocationRequest.ASK_WHEN_IN_USE, false)) }
                }
                FixStep.REQUEST -> fetchAndSave(name)
                FixStep.FAIL -> mutableState.update { it.copy(problem = LocationProblem.DENIED) }
            }
        }

        /** The page is showing [state]'s prompt. */
        public fun askShown() {
            mutableState.update { it.copy(ask = null) }
        }

        /** Android's foreground location prompt is showing: the app has asked from now on. */
        public fun locationAsked() {
            prompt.asking()
        }

        /**
         * The page is about to ask Android for background location ("Allow all the time", Android 10+): the disclosure
         * goes up first, every time (Google Play's prominent disclosure, STATUS M12i). Android is asked only once the
         * person continues.
         */
        public fun discloseBackgroundLocation() {
            mutableState.update { it.copy(backgroundDisclosure = true) }
        }

        /**
         * The disclosure's Continue: Android's background request shows now. Only from here is it marked as asked
         * (iOS offers the Always prompt once; after that only Settings can grant it).
         */
        public fun backgroundDisclosureContinued() {
            mutableState.update { it.copy(backgroundDisclosure = false) }
            launchKept { settings.set(AppSetting.LOCATION_REQUESTED_ALWAYS, true) }
        }

        /**
         * The disclosure's Not Now (or Back): Android isn't asked, and it isn't counted as asked, so Turn On Arrival
         * Alerts shows the disclosure, then Android's request, again.
         */
        public fun backgroundDisclosureDeclined() {
            mutableState.update { it.copy(backgroundDisclosure = false) }
        }

        /** "Location Unavailable" closed (Open Settings or OK). */
        public fun problemDismissed() {
            mutableState.update { it.copy(problem = null) }
        }

        /** A row's Linked List picker. */
        public fun link(
            storeId: UUID,
            listId: UUID?,
        ) {
            launchKept { location.link(storeId, listId) }
        }

        /** A row's swipe Delete (iOS `deleteStores`, no question asked): the store goes, and the geofences are set again. */
        public fun delete(storeId: UUID) {
            launchKept { location.deleteStores(listOf(storeId)) }
        }

        private fun askAlways(notifications: Boolean) {
            // Marked as asked once the disclosure before it is continued (backgroundDisclosureContinued); below
            // Android 10, where foreground access is enough, there is nothing more to ask.
            mutableState.update { it.copy(ask = LocationAsk(LocationRequest.ASK_ALWAYS, notifications)) }
        }

        private fun fetchAndSave(name: String) {
            launchKept {
                val here = location.requestCurrentLocation()
                if (here == null) {
                    val problem = if (location.access() == LocationAccess.DENIED) LocationProblem.DENIED else LocationProblem.NO_FIX
                    mutableState.update { it.copy(problem = problem) }
                } else {
                    location.saveStore(name, here, linkedListId = null)
                }
            }
        }

        /** Finished even if Settings closes meanwhile. */
        private fun launchKept(block: suspend () -> Unit) {
            viewModelScope.launch { withContext(NonCancellable) { block() } }
        }
    }
