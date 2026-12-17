package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.Immutable
import com.mwbm.clearlist.core.data.TripAiAction
import com.mwbm.clearlist.core.data.TripAiOutcome
import com.mwbm.clearlist.core.data.TripAiStore
import com.mwbm.clearlist.core.featureslogic.TripAiEditStop
import com.mwbm.clearlist.core.featureslogic.TripAiPlacement
import com.mwbm.clearlist.core.network.TripAiError
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiSuggestion
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject
import java.util.UUID
import javax.inject.Inject

// AI trip suggestions on the trip screens (AI trips A2; iOS `TripAIStore.shared` as the stop agenda and day pages read it,
// ViewsTripAIDraftCard.swift `TripAIScreen`).

/**
 * Where the trip screens read AI suggestions and act on them: the app's [TripAiStore]; tests script it, as they do [TripVotesSource].
 * Nothing here queues: an action is online-only and answers at once, with the state it leaves (or a refusal) held by the store.
 */
public interface TripAiSource {
    /** Whether the server has the feature: null until the probe answers. */
    public val isAvailable: Flow<Boolean?>

    /** [trip]'s held state (from the server this session, or its cache). */
    public fun state(trip: UUID): Flow<TripAiState?>

    /** [trip]'s held state right now (what the Suggest Itinerary sheet's steps read after each request). */
    public fun held(trip: UUID): TripAiState?

    /** Whether the AI controls count the person as signed in. */
    public val isSignedIn: Boolean

    /** Reads [trip]'s state again (the sheet's progress step does, every few seconds). */
    public suspend fun refresh(trip: UUID)

    /** Whether an action on [trip] is under way. */
    public fun isBusy(trip: UUID): Flow<Boolean>

    /** A trip screen is on show (and the app in the foreground): [trip] is polled, once however many screens ask. */
    public fun startPolling(trip: UUID)

    public fun stopPolling(trip: UUID)

    /** The first read of [trip]'s state (and the probe) when a screen appears. */
    public suspend fun open(trip: UUID)

    /** Does [action] on [trip]: null when it didn't happen, the reason being [error] (or none: another action is under way). */
    public suspend fun perform(
        action: TripAiAction,
        trip: UUID,
        localSnapshot: suspend () -> JsonObject?,
    ): TripAiOutcome?

    public fun error(trip: UUID): TripAiError?
}

/** [TripAiSource] over the app's [TripAiStore]. */
public class AppTripAiSource
    @Inject
    constructor(
        private val store: TripAiStore,
    ) : TripAiSource {
        override val isAvailable: Flow<Boolean?> get() = store.isAvailable

        override fun state(trip: UUID): Flow<TripAiState?> = store.observeState(trip)

        override fun held(trip: UUID): TripAiState? = store.state(trip)

        override val isSignedIn: Boolean get() = store.isSignedIn

        override suspend fun refresh(trip: UUID): Unit = store.refresh(trip)

        override fun isBusy(trip: UUID): Flow<Boolean> = store.busy.map { trip in it }.distinctUntilChanged()

        override fun startPolling(trip: UUID): Unit = store.startPolling(trip)

        override fun stopPolling(trip: UUID): Unit = store.stopPolling(trip)

        override suspend fun open(trip: UUID): Unit = store.open(trip)

        override suspend fun perform(
            action: TripAiAction,
            trip: UUID,
            localSnapshot: suspend () -> JsonObject?,
        ): TripAiOutcome? = store.perform(action, trip, localSnapshot)

        override fun error(trip: UUID): TripAiError? = store.error(trip)
    }

@Module
@InstallIn(SingletonComponent::class)
public interface TripAiModule {
    @Binds
    public fun tripAi(source: AppTripAiSource): TripAiSource
}

/**
 * What a trip screen reads of the AI state (iOS `TripAIScreen.state`): the trip's state when AI suggestions show at all
 * ([TripAiPlacement.shows]: the probe says present and the state is available, or already holds drafts), else null so no screen
 * draws a thing; and whether an action is under way (the buttons are off meanwhile).
 */
@Immutable
public data class TripAiUi(
    val state: TripAiState? = null,
    val busy: Boolean = false,
    /** The probe's answer (null until it comes) and whether the person is signed in: the sparkle shows only for both. */
    val isAvailable: Boolean? = null,
    val signedIn: Boolean = false,
) {
    /** The stop's visible drafts (empty when nothing shows). */
    public fun drafts(stop: UUID): List<TripAiSuggestion> = TripAiPlacement.visible(state, stop)
}

/** What a decision came to, as the card reads it (iOS `run` in `TripAIDraftRow`). */
internal sealed interface TripAiResult {
    /** The server took it (a re-sent accept counts: it answers the same). */
    data object Done : TripAiResult

    /** Nothing happened and nothing is to be said (another action was under way, or no account). */
    data object Skipped : TripAiResult

    /** `checks_required`: ask, then send [action] again with `acknowledgeChecks: true`. */
    data class ChecksRequired(
        val action: TripAiAction,
    ) : TripAiResult

    /** A refusal to tell the person; the state was read again by the store. */
    data class Failed(
        val error: TripAiError,
    ) : TripAiResult

    companion object {
        /** An action's [outcome], else [error] (the store's last for the trip): the card's reading of both. */
        fun of(
            action: TripAiAction,
            outcome: TripAiOutcome?,
            error: TripAiError?,
        ): TripAiResult =
            when {
                outcome != null -> Done
                error is TripAiError.ChecksRequired -> ChecksRequired(action)
                error != null -> Failed(error)
                else -> Skipped
            }
    }
}

/** What the trip's screens ask of AI suggestions (iOS `TripAIVisibility` and the card's `run`). Defaults do nothing. */
internal class TripAiActions(
    /** A trip screen appeared, or the app came back to the foreground: poll the trip and read it once. */
    val begin: () -> Unit = {},
    /** The screen went, or the app did: stop polling. */
    val end: () -> Unit = {},
    /** Does an action on the trip (the snapshot of a local trip goes with an accept or edit). */
    val perform: suspend (TripAiAction) -> TripAiResult = { TripAiResult.Skipped },
    /** What the Suggest Itinerary sheet needs (AI trips A3); null where there is no sheet to open (previews and most tests). */
    val sheet: TripAiSheetPorts? = null,
)

/** The stops a draft can be edited onto: the live stops of the trip with their days and zones (iOS `TripAIScreen.editStops`). */
internal fun TripState.aiEditStops(): List<TripAiEditStop> {
    val tree =
        com.mwbm.clearlist.core.featureslogic.TripTree
            .tree(rootId, lists)
    val hasChildren = children(rootId).isNotEmpty()
    return tree
        .filter { it.id != rootId || !hasChildren }
        .map { TripAiEditStop(it.id, it.name, days(it), zone(it).id) }
}
