package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.featureslogic.VoteTally
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When a stop's Idea cards carry votes (M9c §A6; iOS `StopAgendaView.showsVotes`): the trip is shared, not archived and not
 * read-only, this account isn't revoked and the store says to show them. Every condition on its own turns them off.
 */
class TripStateVotesTest {
    private val seed = TripGallery.votesSeed()
    private val london get() = seed.london

    private fun state(
        readOnly: Boolean = false,
        shown: Boolean = true,
        change: (ClearList) -> ClearList = { it },
        lists: List<ClearList> = seed.seeded.lists,
    ) = TripState(
        rootId = lists.first { it.parentListId == null }.id,
        lists = lists.map { if (it.parentListId == null) change(it) else it },
        items = seed.seeded.items,
        readOnly = readOnly,
        votes = seed.votes.copy(shown = if (shown) setOf(london.id) else emptySet()),
    )

    @Test
    fun `a shared stop the store shows votes for shows them`() {
        assertTrue(state().showsVotes(london))
        for (role in listOf(ShareRole.OWNER, ShareRole.EDITOR, ShareRole.VIEWER)) {
            assertTrue("$role", state(change = { it.copy(shareRole = role) }).showsVotes(london))
        }
    }

    @Test
    fun `no votes on an archived trip's screen`() {
        assertFalse(state(readOnly = true).showsVotes(london))
    }

    @Test
    fun `no votes on an archived root`() {
        assertFalse(state(change = { it.copy(isArchived = true) }).showsVotes(london))
    }

    @Test
    fun `no votes on a personal trip, whatever the store holds`() {
        val personal = TripGallery.votesSeed(shared = false).seeded.lists
        assertFalse(state(lists = personal).showsVotes(london))
        assertFalse(state(change = { it.copy(isSharedRemotely = false) }).showsVotes(london))
    }

    @Test
    fun `no votes once the account is revoked`() {
        assertFalse(state(change = { it.copy(shareRole = ShareRole.REVOKED) }).showsVotes(london))
    }

    @Test
    fun `no votes where the store doesn't show them`() {
        assertFalse(state(shown = false).showsVotes(london))
        assertFalse(state().showsVotes(seed.seeded.parisStop))
    }

    @Test
    fun `a plan without a tally has no votes`() {
        assertEquals(VoteTally(0, false), state().votes.tally(london.id, seed.item("Thames walk").id))
        assertEquals(VoteTally(2, false), state().votes.tally(london.id, seed.item("Camden Market").id))
    }
}
