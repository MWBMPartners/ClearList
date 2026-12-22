package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ClearList V2's shell and Home (iOS `HomeFeedTests`; docs/clearlist-v2/ARCHITECTURE.md A1 to A3). */
class HomeFeedTest {
    private val now = Instant.ofEpochSecond(1_798_020_000)

    private fun card(
        kind: HomeCardKind,
        fingerprint: String = "1",
        count: Int? = null,
    ) = HomeCard("${kind.raw}:x", kind, fingerprint, count = count)

    @Test
    fun `v2 is never on in a build that does not offer it`() {
        assertFalse(V2Flags.isShellOn(stored = true, offered = false))
        assertFalse(V2Flags.isShellOn(stored = false, offered = true))
        assertTrue(V2Flags.isShellOn(stored = true, offered = true))
        assertNull(StartScreen.fromRaw("nonsense"))
    }

    @Test
    fun `the tabs are those of the brief and V1 keeps its two`() {
        assertEquals(listOf(ShellTab.LISTS, ShellTab.ANALYTICS), ShellTab.V1)
        assertEquals(listOf(ShellTab.HOME, ShellTab.LISTS, ShellTab.GROUPS), ShellTab.V2)
    }

    @Test
    fun `choices survive encoding, and reset keeps use`() {
        val prefs =
            HomeFeedPrefs()
                .dismiss(card(HomeCardKind.OVERDUE), now)
                .snooze(card(HomeCardKind.INBOX, count = 1), now, ZoneOffset.UTC)
                .mute(HomeCardKind.LOW_STOCK)
                .show(HomeSection.PLANS, false)
                .recordOpen("ABC", now)
        assertEquals(prefs, HomeFeedPrefs.decode(prefs.encoded()))
        val reset = prefs.reset()
        assertEquals(HomeFeedPrefs(opens = prefs.opens), reset)
        assertEquals(1, reset.use("abc", now).count)
        assertEquals(HomeFeedPrefs(), HomeFeedPrefs.decode(""))
        assertEquals(HomeFeedPrefs(), HomeFeedPrefs.decode("[1]"))
    }

    @Test
    fun `use is bounded and forgotten`() {
        var prefs = HomeFeedPrefs()
        repeat(30) { prefs = prefs.recordOpen("A", now.plusSeconds(it * 60L)) }
        assertEquals(HomeFeedPrefs.MAX_OPENS, prefs.opens["a"]?.size)
        prefs = prefs.recordOpen("B", now.plus(HomeFeedPrefs.USE_WINDOW).plusSeconds(3_600))
        assertNull(prefs.opens["a"])
        assertEquals(1, prefs.opens["b"]?.size)
    }

    @Test
    fun `dismissals are bounded, oldest first`() {
        var prefs = HomeFeedPrefs()
        repeat(HomeFeedPrefs.MAX_DISMISSED + 5) {
            prefs = prefs.dismiss(HomeCard("overdue:$it", HomeCardKind.OVERDUE, "1"), now.plusSeconds(it.toLong()))
        }
        assertEquals(HomeFeedPrefs.MAX_DISMISSED, prefs.dismissed.size)
        assertNull(prefs.dismissed["overdue:4"])
        assertTrue("overdue:5" in prefs.dismissed)
    }

    @Test
    fun `a snooze ends when tomorrow starts`() {
        val card = card(HomeCardKind.INBOX, count = 1)
        val prefs = HomeFeedPrefs().snooze(card, now, ZoneOffset.UTC)
        val midnight = WidgetTimelines.startOfTomorrow(now, ZoneOffset.UTC)
        assertTrue(prefs.hides(card, midnight.minusSeconds(1)))
        assertFalse(prefs.hides(card, midnight))
    }

    @Test
    fun `pinned lists cannot be dismissed, put off or stopped`() {
        val card = card(HomeCardKind.PINNED)
        val prefs = HomeFeedPrefs().dismiss(card, now).snooze(card, now, ZoneOffset.UTC).mute(HomeCardKind.PINNED)
        assertFalse(prefs.hides(card, now))
    }

    @Test
    fun `a trip's overlapping plans are found`() {
        val zone = ZoneId.of("Europe/London")
        val trip = ClearList(name = "Rome", emoji = "✈️", layout = TripLayout.ITINERARY, eventDate = now)
        val day = TripTime.localDate(now, zone)
        val items =
            listOf("Lunch" to 0L, "Museum" to 1_800L).mapIndexed { index, (name, offset) ->
                ListItem(name = name, dayDate = day, startAt = now.plusSeconds(offset), durationMinutes = 60, sortOrder = index)
            }
        val facts = HomeFacts.trips(listOf(trip), mapOf(trip.id to items), ClearList.GUEST_SCOPE, now, zone)
        assertEquals(1, facts.size)
        assertEquals(listOf("Museum"), facts.first().clashes.map { it.planName })
        assertEquals(
            "Lunch",
            facts
                .first()
                .clashes
                .first()
                .otherName,
        )
    }

    @Test
    fun `a shopping habit is read from six months of check-offs`() {
        fun bought(
            daysAgo: Long,
            listName: String? = "Groceries",
        ) = PurchaseRecord(
            itemName = "milk",
            quantity = 1.0,
            unit = "each",
            purchasedAt = now.minusSeconds(daysAgo * 86_400),
            listName = listName,
        )
        assertEquals(emptyList(), HomeFacts.stock(listOf(bought(1), bought(8), bought(15), bought(200), bought(22, null)), now))
        assertEquals(listOf("milk"), HomeFacts.stock(listOf(bought(1), bought(8), bought(15), bought(22)), now).map { it.name })
    }
}
