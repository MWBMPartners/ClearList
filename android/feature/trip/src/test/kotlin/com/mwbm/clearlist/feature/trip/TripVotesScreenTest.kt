package com.mwbm.clearlist.feature.trip

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.VoteTally
import com.mwbm.clearlist.core.model.ShareRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Ports of iOS TripVotesUITests (ClearlistUITests/TripVotesUITests.swift, same names) on the seeded "Spring tour" made a shared trip
 * (`-clearlist.uiTestSeedVotes`, [TripGallery.votesSeed]): the London stop's ideas are Borough Market, Thames walk, Camden Market
 * (two votes from other people) and a crossed-out "Old idea" (three). The screens are drawn over [TripHarness], whose vote action keeps
 * this account's vote as the store does; nothing reaches a server. Plus the archived trip, which iOS's tests don't cover.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class TripVotesScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val names = listOf("Borough Market", "Thames walk", "Camden Market", "Old idea")

    private fun harness(
        role: ShareRole = ShareRole.EDITOR,
        shared: Boolean = true,
    ): Pair<TripHarness, TripGallery.VotesSeed> {
        val seed = TripGallery.votesSeed(role, shared)
        return TripHarness(seed.seeded, initialVotes = seed.votes) to seed
    }

    private fun show(h: TripHarness) {
        compose.setContent { TripFrame { TripScreen(h.state, h.actions, onBack = {}) } }
        val london = h.lists.first { it.name == TripSeed.LONDON_NAME }
        compose.onNodeWithTag("stop-card-${london.id.toString().lowercase()}").performClick()
        compose.onNodeWithTag("stop-agenda").assertExists()
        // The stop opens on a day; the ideas board is the Ideas chip (iOS TripVotesUITests.openLondon, `showStopIdeas`).
        compose.onNodeWithTag("day-chip-ideas").performClick()
        compose.waitForIdle()
    }

    private fun id(
        seed: TripGallery.VotesSeed,
        name: String,
    ) = seed
        .item(name)
        .id
        .toString()
        .lowercase()

    private fun nodeOrNull(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().firstOrNull()

    private fun voteButtons() =
        compose
            .onAllNodes(
                androidx.compose.ui.test.SemanticsMatcher("a vote button") {
                    it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("plan-vote-") == true
                },
            ).fetchSemanticsNodes()

    /** The ideas' names top to bottom. */
    private fun order(seed: TripGallery.VotesSeed): List<String> =
        names
            .mapNotNull { name -> nodeOrNull("plan-${id(seed, name)}")?.let { name to it.boundsInRoot.top } }
            .sortedBy { it.second }
            .map { it.first }

    private fun headerLabel(): String? = nodeOrNull("stop-ideas")?.config?.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()

    private fun value(tag: String): String? = nodeOrNull(tag)?.config?.getOrNull(SemanticsProperties.StateDescription)

    private fun selected(tag: String): Boolean? = nodeOrNull(tag)?.config?.getOrNull(SemanticsProperties.Selected)

    private fun label(tag: String): String? = nodeOrNull(tag)?.config?.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()

    /** I3 (2 votes) first; voting for I2 puts it second (1 vote beats 0), and taking the vote back puts it last again. */
    @Test
    fun testIdeasSortByVotesAndTheVoteButtonToggles() {
        val (h, seed) = harness()
        show(h)
        assertEquals(listOf("Camden Market", "Borough Market", "Thames walk", "Old idea"), order(seed))
        assertEquals("Ideas, 4, most votes first", headerLabel())
        assertEquals(
            "Only the three live Idea cards have a vote button: not the crossed-out one, not the scheduled plans",
            3,
            voteButtons().size,
        )
        assertNull("No vote on a crossed-out idea", nodeOrNull("plan-vote-${id(seed, "Old idea")}"))
        val third = "plan-vote-${id(seed, "Camden Market")}"
        assertEquals("Vote", label(third))
        assertEquals("2 votes", value(third))
        assertEquals(false, selected(third))

        val second = "plan-vote-${id(seed, "Thames walk")}"
        assertEquals("No votes", value(second))
        compose.onNodeWithTag(second).performClick()
        compose.waitForIdle()
        assertEquals("Your vote", value(second))
        assertEquals("A vote of mine reads as selected", true, selected(second))
        assertEquals("One vote beats none", listOf("Camden Market", "Thames walk", "Borough Market", "Old idea"), order(seed))

        compose.onNodeWithTag(second).performClick()
        compose.waitForIdle()
        assertEquals("No votes", value(second))
        assertEquals(false, selected(second))
        assertEquals("Back to sort order", listOf("Camden Market", "Borough Market", "Thames walk", "Old idea"), order(seed))
        assertEquals(listOf("vote ${seed.item("Thames walk").id} true", "vote ${seed.item("Thames walk").id} false"), h.calls)
    }

    /** Viewers vote too (they only can't add or drag). */
    @Test
    fun testViewersCanVoteButNotAddPlans() {
        val (h, seed) = harness(role = ShareRole.VIEWER)
        show(h)
        assertEquals("Camden Market", order(seed).first())
        assertNull("A viewer has no add bar", nodeOrNull("add-plan"))
        val button = "plan-vote-${id(seed, "Borough Market")}"
        compose.onNodeWithTag(button).assertExists()
        compose.onNodeWithTag(button).performClick()
        compose.waitForIdle()
        assertEquals("Your vote", value(button))
        assertEquals(listOf("Camden Market", "Borough Market", "Thames walk", "Old idea"), order(seed))
        // Voting is the viewer's only action: the card offers no drag or edit actions to TalkBack.
        val actions =
            nodeOrNull(
                "plan-${id(seed, "Borough Market")}",
            )!!.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.CustomActions)
        assertTrue(actions.isNullOrEmpty())
    }

    /** A personal trip has no votes: no buttons, no "most votes first", ideas by sort order. */
    @Test
    fun testAPersonalTripShowsNoVotes() {
        val plain = TripHarness()
        show(plain)
        assertEquals("Ideas, 2", headerLabel())
        assertEquals(0, voteButtons().size)
        assertNull(nodeOrNull("stop-ideas-sorted"))
        val borough = plain.items.getValue(plain.lists.first { it.name == TripSeed.LONDON_NAME }.id).first { it.name == "Borough Market" }
        assertTrue(nodeOrNull("plan-${borough.id.toString().lowercase()}") != null)
    }

    /** The store holds votes for the stop, but the trip is personal: still no votes on screen. */
    @Test
    fun testAPersonalTripShowsNoVotesEvenWhenTheStoreHoldsSome() {
        val seed = TripGallery.votesSeed(shared = false)
        // The store (here the harness) shows the stop and holds tallies, as iOS's `personal` seed does; the trip isn't shared.
        val h = TripHarness(seed.seeded, initialVotes = seed.votes.copy(shown = setOf(seed.london.id)))
        show(h)
        assertEquals("Ideas, 4", headerLabel())
        assertEquals(0, voteButtons().size)
        assertNull(nodeOrNull("stop-ideas-sorted"))
        assertEquals("Sort order, not votes", listOf("Borough Market", "Thames walk", "Camden Market", "Old idea"), order(seed))
    }

    /** At the largest text size the button sits under the text, can be tapped, and the name keeps the card's width. */
    @Test
    @Config(qualifiers = "en-rGB-w402dp-h874dp", fontScale = 2.0f)
    fun testVoteButtonAtLargestTextSize() {
        val (h, seed) = harness()
        show(h)
        val button = "plan-vote-${id(seed, "Camden Market")}"
        compose.onNodeWithTag(button).assertIsDisplayed()
        compose.onNodeWithTag(button).assertHasClickAction()
        val card = nodeOrNull("plan-${id(seed, "Camden Market")}")!!.boundsInRoot
        val vote = nodeOrNull(button)!!.boundsInRoot
        assertTrue("The button is under the card's text: ${vote.top} vs ${card.bottom}", vote.top >= card.bottom - 1f)
        assertTrue("The name keeps the card's width: ${card.width} vs ${vote.width}", card.width > vote.width * 1.5f)
        compose.onNodeWithTag(button).performClick()
        compose.waitForIdle()
        assertEquals("3 votes, including yours", value(button))
    }

    /** The thumb carries the count beside it once anyone has voted, and no number before (TalkBack reads the value instead). */
    @Test
    fun testTheVoteButtonShowsItsCountOnceAnyoneHasVoted() {
        val (h, seed) = harness()
        show(h)

        fun count(name: String): List<String>? =
            nodeOrNull("plan-vote-${id(seed, name)}")?.config?.getOrNull(SemanticsProperties.Text)?.map { it.text }
        assertEquals(listOf("2"), count("Camden Market"))
        assertNull("No votes, no number", count("Thames walk"))
        compose.onNodeWithTag("plan-vote-${id(seed, "Thames walk")}").performClick()
        compose.waitForIdle()
        assertEquals(listOf("1"), count("Thames walk"))
        compose.onNodeWithTag("plan-vote-${id(seed, "Camden Market")}").performClick()
        compose.waitForIdle()
        assertEquals(listOf("3"), count("Camden Market"))
    }

    /** At the normal size the button sits beside the text, top aligned with the name (not under it). */
    @Test
    fun testVoteButtonAtNormalTextSizeSitsBesideTheText() {
        val (h, seed) = harness()
        show(h)
        val card = nodeOrNull("plan-${id(seed, "Camden Market")}")!!.boundsInRoot
        val vote = nodeOrNull("plan-vote-${id(seed, "Camden Market")}")!!.boundsInRoot
        assertTrue("Beside the text: ${vote.left} vs ${card.right}", vote.left >= card.right - 1f)
        val minimum = with(compose.density) { 44.dp.toPx() }
        assertTrue("At least 44 dp square: ${vote.width} x ${vote.height}", vote.width >= minimum - 1f && vote.height >= minimum - 1f)
    }

    /** An archived (read-only) trip shows no vote button, though the store would show votes (iOS's UI tests missed this). */
    @Test
    fun testAnArchivedTripShowsNoVoteButton() {
        val (h, seed) = harness()
        h.readOnly = true
        show(h)
        assertEquals(0, voteButtons().size)
        assertEquals("Sort order, not votes", listOf("Borough Market", "Thames walk", "Camden Market", "Old idea"), order(seed))
        assertEquals("Ideas, 4", headerLabel())
        assertNull(nodeOrNull("stop-ideas-sorted"))
        assertTrue("An archived trip pulls no votes", h.votesShownFor.isEmpty())
    }

    /** A trip whose root is archived shows no votes either. */
    @Test
    fun testAnArchivedRootShowsNoVoteButton() {
        val seed = TripGallery.votesSeed()
        val archived = seed.seeded.lists.map { if (it.parentListId == null) it.copy(isArchived = true) else it }
        val h = TripHarness(TripSeed.Seeded(archived, seed.seeded.items), initialVotes = seed.votes)
        show(h)
        assertEquals(0, voteButtons().size)
        assertEquals("Ideas, 4", headerLabel())
    }

    /** A revoked member sees no votes. */
    @Test
    fun testARevokedMemberSeesNoVotes() {
        val (h, _) = harness(role = ShareRole.REVOKED)
        show(h)
        assertEquals(0, voteButtons().size)
        assertEquals("Ideas, 4", headerLabel())
    }

    /** Votes only on the crossed-out idea weigh nothing: the order stays the sort order and the header doesn't say "most votes first". */
    @Test
    fun testVotesOnlyOnACrossedOutIdeaDoNotSortTheBoard() {
        val seed = TripGallery.votesSeed()
        val onlyOld = seed.votes.copy(tallies = mapOf(seed.london.id to mapOf(seed.item("Old idea").id to VoteTally(3, false))))
        val h = TripHarness(seed.seeded, initialVotes = onlyOld)
        show(h)
        assertEquals("Ideas, 4", headerLabel())
        assertEquals(listOf("Borough Market", "Thames walk", "Camden Market", "Old idea"), order(seed))
        assertEquals("The live ideas still have their buttons", 3, voteButtons().size)
    }

    /** Scheduled cards and the Day screen carry no votes. */
    @Test
    fun testScheduledPlansAndTheDayScreenHaveNoVoteButtons() {
        val (h, seed) = harness()
        show(h)
        val scheduled = seed.item("British Museum")
        // The scheduled card is on its day, one chip away from the Ideas `show` opens on.
        compose.onNodeWithTag("day-chip-${TripGallery.day(0)}").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("plan-${scheduled.id.toString().lowercase()}").assertExists()
        assertNull(nodeOrNull("plan-vote-${scheduled.id.toString().lowercase()}"))
        compose.onNodeWithTag("day-open-${TripGallery.day(0)}").performClick()
        compose.onNodeWithTag("trip-day").assertExists()
        assertEquals(0, voteButtons().size)
    }

    /** The stop's screen asks the store for its votes when it appears, and the vote button's tally reaches the card. */
    @Test
    fun testTheStopAsksForItsVotesOnAppearing() {
        val (h, seed) = harness()
        show(h)
        assertEquals(listOf(seed.london.id), h.votesShownFor.distinct())
        assertEquals(VoteTally(2, false), h.votes.tally(seed.london.id, seed.item("Camden Market").id))
    }

    /** The context menu has Vote after View Details, outside the editors-only entries (a viewer has it too), and Remove Vote once voted. */
    @Test
    fun testTheCardMenuOffersVoteAndRemoveVote() {
        val (h, seed) = harness(role = ShareRole.VIEWER)
        show(h)
        val card = "plan-${id(seed, "Thames walk")}"
        longPress(card)
        compose.waitForIdle()
        compose
            .onNode(
                androidx.compose.ui.test
                    .hasText("View Details"),
            ).assertExists()
        compose
            .onNode(
                androidx.compose.ui.test
                    .hasText("Vote"),
            ).assertExists()
        assertFalse(
            compose
                .onAllNodes(
                    androidx.compose.ui.test
                        .hasText("Delete"),
                ).fetchSemanticsNodes()
                .isNotEmpty(),
        )
        compose
            .onNode(
                androidx.compose.ui.test
                    .hasText("Vote"),
            ).performClick()
        compose.waitForIdle()
        assertEquals("Your vote", value("plan-vote-${id(seed, "Thames walk")}"))
        longPress(card)
        compose.waitForIdle()
        compose
            .onNode(
                androidx.compose.ui.test
                    .hasText("Remove Vote"),
            ).assertExists()
    }

    /** A long press on the card (the lift that opens its menu): the semantics action of the row that holds it. */
    private fun longPress(card: String) {
        compose
            .onAllNodes(
                androidx.compose.ui.test.SemanticsMatcher
                    .keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.OnLongClick) and
                    androidx.compose.ui.test
                        .hasAnyDescendant(hasTestTag(card)),
            ).onFirst()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
    }
}
