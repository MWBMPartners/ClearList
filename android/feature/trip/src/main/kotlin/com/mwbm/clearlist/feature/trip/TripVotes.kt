package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.Immutable
import com.mwbm.clearlist.core.data.SharedVotes
import com.mwbm.clearlist.core.featureslogic.VoteTally
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import java.util.UUID
import javax.inject.Inject

/**
 * Where the trip screens read the ideas board's votes (iOS `SharedVotes.shared`, ViewsStopAgendaView.swift): the app's
 * [SharedVotes] store; tests script it, as they do [com.mwbm.clearlist.feature.listdetail.ListBillsSource].
 */
public interface TripVotesSource {
    /** Whether [listId]'s Idea cards may show votes now (this account is a member and the server has votes; `SharedVotes.showsVotes`). */
    public fun showsVotes(listId: UUID): Flow<Boolean>

    /** [listId]'s tallies by plan, including this account's unsent vote. */
    public fun tallies(listId: UUID): Flow<Map<UUID, VoteTally>>

    /** A stop's screen appeared: show the cached votes, probe, pull once and send what waits (`SharedVotes.open`). */
    public fun open(listIds: List<UUID>)

    /** This account's vote on a plan of [listId]: true to vote, false to take it back. */
    public suspend fun setVote(
        voted: Boolean,
        itemId: UUID,
        listId: UUID,
    )
}

/** [TripVotesSource] over the app's [SharedVotes]. */
public class AppTripVotesSource
    @Inject
    constructor(
        private val votes: SharedVotes,
    ) : TripVotesSource {
        override fun showsVotes(listId: UUID): Flow<Boolean> = votes.observeShowsVotes(listId)

        override fun tallies(listId: UUID): Flow<Map<UUID, VoteTally>> = votes.observeTallies(listId)

        override fun open(listIds: List<UUID>): Unit = votes.open(listIds)

        override suspend fun setVote(
            voted: Boolean,
            itemId: UUID,
            listId: UUID,
        ): Unit = votes.setVote(voted, itemId, listId)
    }

@Module
@InstallIn(SingletonComponent::class)
public interface TripVotesModule {
    @Binds
    public fun tripVotes(source: AppTripVotesSource): TripVotesSource
}

/**
 * What the trip's stop screens read of the ideas board's votes: the lists whose Idea cards may show them now ([shown]) and each
 * list's tallies by plan. Only shared lists have an entry (M9c design §A6).
 */
@Immutable
public data class TripVotes(
    val shown: Set<UUID> = emptySet(),
    val tallies: Map<UUID, Map<UUID, VoteTally>> = emptyMap(),
) {
    /** [listId]'s tallies by plan, as `TripPlanEdits.ideas` reads them. */
    public fun tallies(listId: UUID): Map<UUID, VoteTally> = tallies[listId].orEmpty()

    /** One plan's tally: no votes when nothing's held (iOS `SharedVotes.tally(itemID:listID:)`). */
    public fun tally(
        listId: UUID,
        itemId: UUID,
    ): VoteTally = tallies[listId]?.get(itemId) ?: VoteTally(count = 0, mine = false)
}

/** An Idea card's vote button: the tally and what a tap does (iOS `PlanVote`, ViewsPlanCard.swift:31-34). */
internal class PlanVoteUi(
    val count: Int,
    val mine: Boolean,
    val toggle: () -> Unit,
)
