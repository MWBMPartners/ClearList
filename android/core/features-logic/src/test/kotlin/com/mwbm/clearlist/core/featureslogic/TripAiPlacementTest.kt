package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.TripAiStamp
import com.mwbm.clearlist.core.network.TripAiChanges
import com.mwbm.clearlist.core.network.TripAiConflict
import com.mwbm.clearlist.core.network.TripAiItem
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.core.network.TripAiPlace
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiSuggestion
import com.mwbm.clearlist.core.network.TripAiTaxonomy
import com.mwbm.clearlist.core.network.TripAiText
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the trip screens show of AI suggestions (AI trips A2): whether anything shows, which drafts sit where, the words on a card
 * and what each decision sends, and the edit form. Ports of iOS's `TripAIPresentationTests` (ClearlistTests/TripAIPresentationTests
 * .swift), by name: pure rules over states, no views and no network. The card's own semantics are `TripAiCardTest`'s.
 */
class TripAiPlacementTest {
    private val stopA = UUID.fromString("00000000-0000-4000-a000-0000000000a1")
    private val stopB = UUID.fromString("00000000-0000-4000-a000-0000000000b1")
    private val trip = UUID.fromString("00000000-0000-4000-a000-000000000001")
    private val me = UUID.fromString("00000000-0000-4000-8000-0000000000aa")
    private val london = ZoneId.of("Europe/London")
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val en = Locale.forLanguageTag("en-GB")

    private fun at(text: String): Instant = TripAiStamp.parse(text)!!

    private fun draft(
        n: Int,
        stop: UUID = stopA,
        day: String? = "2027-03-01",
        start: String? = null,
        end: String? = null,
        status: String = "suggested",
        validation: String = "current",
        poll: Boolean = false,
        yes: Int = 0,
        no: Int = 0,
        name: String? = null,
    ): TripAiSuggestion =
        TripAiSuggestion(
            id = UUID.fromString("00000000-0000-4000-c000-%012d".format(n)),
            listId = stop,
            name = name ?: "Draft $n",
            dayDate = day,
            startAt = start?.let(::at),
            endAt = end?.let(::at),
            zone = "Europe/London",
            validation = validation,
            status = status,
            pollOpen = poll,
            interested = yes,
            notInterested = no,
            createdAt = at("2027-02-27T10:00:00Z"),
        )

    private fun state(
        drafts: List<TripAiSuggestion>,
        mode: TripAiMode = TripAiMode.SHARED,
        canManage: Boolean = true,
        available: Boolean = true,
        members: Int = 7,
    ): TripAiState =
        TripAiState(
            tripId = trip,
            mode = mode,
            available = available,
            canManage = canManage,
            ownerId = me,
            memberCount = members,
            suggestions = drafts,
            serverTime = at("2026-12-16T12:00:00Z"),
        )

    private fun plan(
        n: Int,
        start: String?,
    ) = TimedPlan("PLAN-$n", "Plan $n", start?.let(::at), null, false)

    private val stops =
        listOf(
            TripAiEditStop(stopA, "London", listOf("2027-03-01", "2027-03-02"), "Europe/London"),
            TripAiEditStop(stopB, "Paris", listOf("2027-03-03"), "Europe/Paris"),
        )

    // Whether anything shows

    @Test
    fun `nothing shows unless the server has the feature and the switch is on`() {
        val withDrafts = state(listOf(draft(1, start = "2027-03-01T09:00:00Z", end = "2027-03-01T10:00:00Z")))
        val empty = state(emptyList(), available = true)
        val off = state(emptyList(), available = false)
        assertTrue(TripAiPlacement.shows(true, empty))
        assertFalse(TripAiPlacement.shows(null, empty), "the probe hasn't answered")
        assertFalse(TripAiPlacement.shows(false, empty), "a server without the feature")
        assertFalse(TripAiPlacement.shows(true, null), "no state yet")
        assertFalse(TripAiPlacement.shows(true, off), "the switch is off for this caller")
        // A switch turned off later keeps existing drafts readable, votable and decidable.
        val turnedOff = withDrafts.copy(available = false)
        assertTrue(TripAiPlacement.shows(true, turnedOff))
        assertFalse(TripAiPlacement.shows(false, turnedOff))
        assertTrue(TripAiPlacement.visible(null, stopA).isEmpty())
    }

    // Where drafts sit

    @Test
    fun `a draft sits before the first plan that starts after it`() {
        val plans = listOf(plan(1, "2027-03-01T08:00:00Z"), plan(2, "2027-03-01T13:00:00Z"), plan(3, "2027-03-01T15:00:00Z"))
        val between = draft(1, start = "2027-03-01T12:00:00Z", end = "2027-03-01T12:45:00Z")
        val first = draft(2, start = "2027-03-01T07:00:00Z", end = "2027-03-01T07:30:00Z")
        val last = draft(3, start = "2027-03-01T18:00:00Z", end = "2027-03-01T19:00:00Z")
        val same = draft(4, start = "2027-03-01T12:30:00Z", end = "2027-03-01T13:00:00Z")
        val rows = TripAiPlacement.rows(plans, listOf(last, between, first, same), "2027-03-01")
        assertEquals(
            listOf(
                TripAiRow.Draft(first),
                TripAiRow.Plan("PLAN-1"),
                TripAiRow.Draft(between),
                TripAiRow.Draft(same),
                TripAiRow.Plan("PLAN-2"),
                TripAiRow.Plan("PLAN-3"),
                TripAiRow.Draft(last),
            ),
            rows,
        )
        // Untimed plans are never the anchor, and a draft that starts with a plan sits before the one after it.
        val mixed = listOf(plan(1, "2027-03-01T08:00:00Z"), plan(2, null), plan(3, "2027-03-01T13:00:00Z"))
        assertEquals(
            listOf(TripAiRow.Plan("PLAN-1"), TripAiRow.Plan("PLAN-2"), TripAiRow.Draft(between), TripAiRow.Plan("PLAN-3")),
            TripAiPlacement.rows(mixed, listOf(between), "2027-03-01"),
        )
        assertEquals(listOf(TripAiRow.Draft(between)), TripAiPlacement.rows(emptyList(), listOf(between), "2027-03-01"))
    }

    @Test
    fun `untimed drafts go to ideas`() {
        val idea = draft(1, day = null)
        val timed = draft(2, start = "2027-03-01T09:00:00Z", end = "2027-03-01T10:00:00Z")
        val dayOnly = draft(3, day = "2027-03-01")
        val gone = draft(4, day = "2027-03-09", start = "2027-03-09T09:00:00Z", end = "2027-03-09T10:00:00Z")
        val ideas = TripAiPlacement.ideaDrafts(listOf(timed, idea, dayOnly, gone), listOf("2027-03-01", "2027-03-02"))
        assertEquals(
            setOf(idea.id, dayOnly.id, gone.id),
            ideas.map { it.id }.toSet(),
            "untimed ones, and one whose day the stop no longer has",
        )
        val rows = TripAiPlacement.rows(listOf(plan(1, null)), ideas, null)
        assertEquals(TripAiRow.Plan("PLAN-1"), rows.first())
        assertEquals(4, rows.size)
        // A day never shows an untimed draft.
        assertTrue(TripAiPlacement.rows(emptyList(), listOf(idea, dayOnly), "2027-03-01").isEmpty())
    }

    @Test
    fun `only suggested drafts show and discarded ones offer undo`() {
        val all =
            listOf(
                draft(1),
                draft(2, status = "discarded"),
                draft(3, status = "accepted"),
                draft(4, status = "superseded"),
                draft(5, status = "archived"),
            )
        assertEquals(
            listOf("Draft 1", "Draft 2"),
            TripAiPlacement.visible(state(all), stopA).map { it.name },
            "suggested, and discarded for Undo",
        )
        assertEquals(
            listOf("Draft 1"),
            TripAiPlacement.visible(state(all, canManage = false), stopA).map { it.name },
            "someone who can't decide has no Undo",
        )
    }

    @Test
    fun `drafts of another stop or day are not shown`() {
        val here = draft(1, start = "2027-03-01T09:00:00Z", end = "2027-03-01T10:00:00Z")
        val otherStop = draft(2, stop = stopB, start = "2027-03-01T09:00:00Z", end = "2027-03-01T10:00:00Z")
        val otherDay = draft(3, day = "2027-03-02", start = "2027-03-02T09:00:00Z", end = "2027-03-02T10:00:00Z")
        val s = state(listOf(here, otherStop, otherDay))
        val mine = TripAiPlacement.visible(s, stopA)
        assertEquals(listOf(here.id, otherDay.id), mine.map { it.id })
        assertEquals(listOf(TripAiRow.Draft(here)), TripAiPlacement.rows(emptyList(), mine, "2027-03-01"))
        assertEquals(listOf(TripAiRow.Draft(otherDay)), TripAiPlacement.rows(emptyList(), mine, "2027-03-02"))
        assertEquals(listOf(otherStop.id), TripAiPlacement.visible(s, stopB).map { it.id })
    }

    // Words

    @Test
    fun `card words render as typed not as markdown`() {
        val loud = draft(1, name = "**Louvre** [tickets](https://example.com) <b>x</b>")
        assertTrue("**Louvre** [tickets](https://example.com) <b>x</b>" in TripAiDraftText.accessibilityLabel(loud, london))
        // The card shows names, places and reasons as plain strings in a Text, never an AnnotatedString parsed from markup:
        // TripAiCardTest pins that on the drawn card, and TripAiCardSourcesTest on the source.
        assertEquals(
            "Tate, Bankside",
            TripAiDraftText.placeLine(loud.copy(place = TripAiPlace("Tate", "Bankside", 51.5, -0.1, null, null))),
        )
    }

    @Test
    fun `tally words count members who haven't voted`() {
        val polled = draft(1, poll = true, yes = 4, no = 1)
        assertEquals("4 interested · 1 not for me · 2 haven't voted", TripAiDecisions.tallies(state(listOf(polled), members = 7), polled))
        assertEquals("4 interested · 1 not for me · 0 haven't voted", TripAiDecisions.tallies(state(listOf(polled), members = 5), polled))
        assertTrue(TripAiDecisions.tallies(state(listOf(polled), members = 3), polled)!!.endsWith("0 haven't voted"), "never negative")
        val quiet = draft(2)
        assertNull(TripAiDecisions.tallies(state(listOf(quiet)), quiet), "no poll and no votes: nothing to report")
        val closed = draft(3, yes = 1)
        assertEquals(
            "1 interested · 0 not for me · 3 haven't voted",
            TripAiDecisions.tallies(state(listOf(closed), members = 4), closed),
            "a closed poll keeps its votes",
        )
        assertNull(
            TripAiDecisions.tallies(state(listOf(polled), mode = TripAiMode.LOCAL, members = 1), polled),
            "a local draft has no poll",
        )
    }

    @Test
    fun `card accessibility says not confirmed`() {
        val timed = draft(1, start = "2027-03-01T09:00:00Z", end = "2027-03-01T10:00:00Z", name = "Tate Modern")
        val label = TripAiDraftText.accessibilityLabel(timed, london, en)
        assertTrue(label.startsWith("AI suggestion, Tate Modern, ") && label.endsWith(", not confirmed"), label)
        assertTrue("09:00" in label, label)
        assertEquals(
            "AI suggestion, Kew, Idea, not confirmed",
            TripAiDraftText.accessibilityLabel(draft(2, day = null, name = "Kew"), london),
        )
        assertTrue(TripAiText.OPENING_HOURS_NOT_CHECKED == "Opening hours not checked" && TripAiText.NEEDS_CHECKING == "Needs checking")
    }

    @Test
    fun `times show in the stops zone`() {
        val utc = draft(1, start = "2027-07-01T00:00:00Z", end = "2027-07-01T02:30:00Z")
        // The reader's short time (British English writes 24-hour times with a leading zero; iOS's no zero is its own).
        assertEquals("01:00 – 03:30", TripAiDraftText.timeRange(utc, london, en), "London is an hour ahead in July")
        assertEquals("09:00 – 11:30", TripAiDraftText.timeRange(utc, tokyo, en))
        assertNull(TripAiDraftText.timeRange(draft(2, day = null), london))
        assertEquals("09:00", TripAiDraftText.timeRange(draft(3, start = "2027-07-01T00:00:00Z"), tokyo, en))
        assertEquals("1:00 AM – 3:30 AM", TripAiDraftText.timeRange(utc, london, Locale.US).orEmpty().replace(' ', ' '), "a 12-hour reader")
        val routed =
            utc.copy(
                travelMinutes = 12,
                travelMode = "transit",
                routeCheckedAt = at("2027-06-30T23:00:00Z"),
                place = TripAiPlace("Tate", "Bankside", 51.5, -0.1, null, null),
            )
        val travel = TripAiDraftText.travel(routed, london, en).orEmpty()
        assertTrue(travel.startsWith("About 12 min by transit, estimated at ") && travel.endsWith(":00"), travel)
        assertEquals("About 12 min by transit, estimated at 00:00", travel)
        assertEquals("Tate, Bankside", TripAiDraftText.placeLine(routed))
    }

    // Who decides

    @Test
    fun `members see votes but no decisions`() {
        val open = draft(1, poll = true)
        val member = state(listOf(open), canManage = false)
        assertTrue(!TripAiDecisions.showsDecisions(member) && !TripAiDecisions.canPoll(member))
        assertTrue(TripAiDecisions.canVote(member, open), "viewers and editors vote while a poll is open")
        assertFalse(TripAiDecisions.canVote(member, draft(2)), "no poll, no vote")
        assertFalse(TripAiDecisions.canVote(member, draft(3, status = "discarded", poll = true)))
        val admin = state(listOf(open))
        assertTrue(TripAiDecisions.showsDecisions(admin) && TripAiDecisions.canPoll(admin) && TripAiDecisions.canVote(admin, open))
        val local = state(listOf(open), mode = TripAiMode.LOCAL)
        assertTrue(TripAiDecisions.showsDecisions(local) && !TripAiDecisions.canPoll(local) && !TripAiDecisions.canVote(local, open))
    }

    @Test
    fun `accept day asks first when any draft needs checking`() {
        val a = draft(1, start = "2027-03-01T09:00:00Z", end = "2027-03-01T10:00:00Z")
        val b = draft(2, start = "2027-03-01T11:00:00Z", end = "2027-03-01T12:00:00Z", validation = "needs_checking")
        val stale = draft(3, start = "2027-03-01T13:00:00Z", end = "2027-03-01T14:00:00Z", validation = "stale")
        val other = draft(4, day = "2027-03-02", start = "2027-03-02T13:00:00Z", end = "2027-03-02T14:00:00Z")
        val gone = draft(5, start = "2027-03-01T15:00:00Z", end = "2027-03-01T16:00:00Z", status = "discarded")
        val s = state(listOf(other, b, a, gone, stale))
        val day = TripAiDecisions.dayDrafts(s, stopA, "2027-03-01")
        assertEquals(listOf(a.id, b.id, stale.id), day.map { it.id }, "this day's suggested drafts, by time")
        assertEquals(listOf(gone.id), TripAiDecisions.discardedOn(s, stopA, "2027-03-01").map { it.id })
        assertTrue(TripAiDecisions.needsChecking(day))
        assertFalse(TripAiDecisions.needsChecking(listOf(a, other)))
        assertTrue(TripAiDecisions.needsChecking(listOf(stale)), "a stale draft asks too")
        // The batch is the server's: 24 to accept, 50 to discard, each with the revision seen.
        val many = (1..60).map { draft(it + 100, start = "2027-03-01T09:00:00Z", end = "2027-03-01T10:00:00Z") }
        assertEquals(24, TripAiDecisions.items(many, TripAiTaxonomy.MAX_ACCEPT_BATCH).size)
        assertEquals(50, TripAiDecisions.items(many, TripAiTaxonomy.MAX_DISCARD_BATCH).size)
        assertEquals(listOf(TripAiItem(a.id, 1)), TripAiDecisions.items(listOf(a), 24))
    }

    @Test
    fun `conflict reply names each draft`() {
        val a = draft(1, name = "Tate Modern")
        val b = draft(2, name = "Kew Gardens")
        val message =
            TripAiDecisions.conflictMessage(
                listOf(
                    TripAiConflict(a.id, "overlap"),
                    TripAiConflict(b.id, "outside_stop"),
                    TripAiConflict(UUID.randomUUID(), "revision_changed"),
                ),
                listOf(a, b),
            )
        val lines = message.split("\n")
        assertEquals(3, lines.size)
        assertEquals("Tate Modern overlaps another plan", lines[0])
        assertEquals("Kew Gardens falls outside the stop's days", lines[1])
        assertEquals("AI suggestion was changed by someone else", lines[2], "an unknown draft is still said")
        assertEquals(
            TripAiText.message(
                com.mwbm.clearlist.core.network.TripAiError
                    .Conflict(emptyList()),
            ),
            TripAiDecisions.conflictMessage(emptyList(), emptyList()),
        )
    }

    // The edit form

    @Test
    fun `the edit form sends only what changed`() {
        val original = draft(1, start = "2027-03-01T09:00:00Z", end = "2027-03-01T10:00:00Z", name = "Tate Modern")
        var form = TripAiEditForm.of(original, stops)
        assertTrue(form.problem == null && form.changes == null, "untouched: nothing to save")
        assertTrue(form.startMinute == 540 && form.endMinute == 600 && form.timed)
        form = form.copy(name = "  Tate Britain ")
        assertEquals(TripAiChanges(name = "Tate Britain"), form.changes, "a name alone is a name-only edit")
        form = form.copy(name = "Tate Modern", travelMode = "transit")
        assertEquals(TripAiChanges(travelMode = "transit"), form.changes)
        form = form.copy(travelMode = "walk", startMinute = 600, endMinute = 690)
        val moved = assertNotNull(form.changes?.time)
        assertEquals(
            TripAiChanges.Time("2027-03-01", at("2027-03-01T10:00:00Z"), at("2027-03-01T11:30:00Z")),
            moved,
            "the whole time group",
        )
        // Another day, in the stop's zone (an hour ahead in Paris).
        form = form.copy(stopId = stopB, day = "2027-03-03")
        val paris = assertNotNull(form.changes)
        assertEquals(stopB, paris.listId)
        assertEquals(TripAiChanges.Time("2027-03-03", at("2027-03-03T09:00:00Z"), at("2027-03-03T10:30:00Z")), paris.time)
        // An Idea, and a day without times.
        form = form.copy(timed = false)
        assertEquals(TripAiChanges.Time("2027-03-03", null, null), form.changes?.time)
        form = form.copy(day = null, timed = false)
        assertEquals(TripAiChanges.Time(null, null, null), form.changes?.time)
        assertFalse(TripAiEditForm.of(draft(2, day = null), stops).timed)
    }

    @Test
    fun `the edit form refuses what the server refuses`() {
        val original = draft(1, start = "2027-03-01T09:00:00Z", end = "2027-03-01T10:00:00Z")
        var form = TripAiEditForm.of(original, stops)
        form = form.copy(name = "   ")
        assertTrue(form.problem == TripAiEditForm.Problem.NAME && form.changes == null)
        form = form.copy(name = "x".repeat(201))
        assertEquals(TripAiEditForm.Problem.NAME, form.problem)
        form = form.copy(name = "ok")
        form = form.copy(endMinute = form.startMinute)
        assertEquals(TripAiEditForm.Problem.ENDS, form.problem)
        form = form.copy(endMinute = form.startMinute - 30)
        assertEquals(TripAiEditForm.Problem.ENDS, form.problem)
        form = form.copy(startMinute = 6 * 60, endMinute = 14 * 60 + 1)
        assertEquals(TripAiEditForm.Problem.TOO_LONG, form.problem)
        form = form.copy(endMinute = 14 * 60)
        assertNull(form.problem, "exactly 8 hours is allowed")
        form = form.copy(stopId = stopB)
        assertEquals(TripAiEditForm.Problem.DAY, form.problem, "the day isn't one of the new stop's")
        form = form.copy(day = null)
        assertEquals(TripAiEditForm.Problem.DAY, form.problem, "a timed draft needs a day")
        form = form.copy(timed = false)
        assertNull(form.problem)
        // The picker's behaviour: a new stop keeps the day only when it has it.
        val picked = TripAiEditForm.of(original, stops).withStop(stopB)
        assertEquals("2027-03-03", picked.day)
    }
}
