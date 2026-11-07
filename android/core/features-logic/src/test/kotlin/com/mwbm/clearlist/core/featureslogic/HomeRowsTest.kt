package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * What Home's rows and top cards say and when they show (iOS `HomeListRow.Summary`, `HomeView`'s cards and greeting,
 * `RelativeDateTimeFormatter` as `relativeFormatted` uses it), and the gallery's sample lists.
 */
class HomeRowsTest {
    private val london: ZoneId = ZoneId.of("Europe/London")
    private val now: Instant = Instant.parse("2026-10-28T14:00:00Z")

    private fun minutes(n: Long): Instant = now.minusSeconds(n * 60)

    @Test
    fun `the age is the largest calendar unit that isn't zero, truncated`() {
        assertEquals(RelativeAge(RelativeAge.Field.MINUTE, -51), RelativeAge.of(minutes(51), now, london))
        // 1 h 51 min: an hour, not two.
        assertEquals(RelativeAge(RelativeAge.Field.HOUR, -1), RelativeAge.of(minutes(111), now, london))
        assertEquals(RelativeAge(RelativeAge.Field.SECOND, -5), RelativeAge.of(now.minusSeconds(5), now, london))
        // 180 days: five months and some days.
        assertEquals(RelativeAge(RelativeAge.Field.MONTH, -5), RelativeAge.of(minutes(60L * 24 * 180), now, london))
        assertEquals(RelativeAge(RelativeAge.Field.YEAR, -1), RelativeAge.of(minutes(60L * 24 * 400), now, london))
        // Exactly a week outside a clock change.
        val june = Instant.parse("2026-06-15T12:00:00Z")
        assertEquals(RelativeAge(RelativeAge.Field.WEEK, -1), RelativeAge.of(june.minusSeconds(7L * 24 * 3600), june, london))
        assertTrue(RelativeAge.of(minutes(1), now, london).isPast)
    }

    @Test
    fun `seven times 24 hours across the clocks going back is six days, as iOS's gallery shows`() {
        // British Summer Time ended on 25 October 2026: 168 h before 28 Oct 14:00 GMT is 21 Oct 15:00 BST.
        assertEquals(RelativeAge(RelativeAge.Field.DAY, -6), RelativeAge.of(minutes(60L * 24 * 7), now, london))
        // In a zone without the change it's a week.
        assertEquals(RelativeAge(RelativeAge.Field.WEEK, -1), RelativeAge.of(minutes(60L * 24 * 7), now, ZoneId.of("UTC")))
    }

    @Test
    fun `the same moment is in 0 seconds and a later one is in the future, as Foundation says them`() {
        assertEquals(RelativeAge(RelativeAge.Field.SECOND, 0), RelativeAge.of(now, now, london))
        assertEquals(RelativeAge(RelativeAge.Field.MINUTE, 3), RelativeAge.of(now.plusSeconds(200), now, london))
    }

    @Test
    fun `Soft greets by the hour`() {
        assertEquals(Greeting.NIGHT, Greeting.at(4))
        assertEquals(Greeting.MORNING, Greeting.at(5))
        assertEquals(Greeting.MORNING, Greeting.at(11))
        assertEquals(Greeting.AFTERNOON, Greeting.at(12))
        assertEquals(Greeting.AFTERNOON, Greeting.at(16))
        assertEquals(Greeting.EVENING, Greeting.at(17))
        assertEquals(Greeting.EVENING, Greeting.at(21))
        assertEquals(Greeting.NIGHT, Greeting.at(22))
        assertEquals(Greeting.NIGHT, Greeting.at(0))
    }

    private fun summary(
        type: ListType = ListType.GROCERY,
        total: Int = 0,
        checked: Int = 0,
        shared: Boolean = false,
    ) = HomeRowSummary(
        ClearList(name = "L", listType = type, isSharedRemotely = shared, shareRole = ShareRole.EDITOR.takeIf { shared }),
        total,
        checked,
        yours = 0,
        otherMember = null,
    )

    @Test
    fun `a row's verb follows what the list is for`() {
        assertEquals(HomeRowSummary.Verb.TO_GET, summary(ListType.GROCERY).verb)
        assertEquals(HomeRowSummary.Verb.TO_GET, summary(ListType.PACKING).verb)
        assertEquals(HomeRowSummary.Verb.TO_GET, summary(ListType.GIFT).verb)
        assertEquals(HomeRowSummary.Verb.TO_DO, summary(ListType.TODO).verb)
        assertEquals(HomeRowSummary.Verb.LEFT, summary(ListType.GENERAL).verb)
    }

    @Test
    fun `Tint and Soft say nothing yet, empty, all done or what's left`() {
        assertEquals(HomeRowSummary.Line.NOTHING_YET, summary(total = 0).tintLine)
        assertEquals(HomeRowSummary.Line.EMPTY, summary(total = 0).softLine)
        assertEquals(HomeRowSummary.Line.ALL_DONE, summary(total = 3, checked = 3).tintLine)
        assertEquals(HomeRowSummary.Line.ALL_DONE, summary(total = 3, checked = 3).softLine)
        assertEquals(HomeRowSummary.Line.REMAINING, summary(total = 4, checked = 3).tintLine)
        val partly = summary(total = 4, checked = 3)
        assertEquals(1, partly.remaining)
        assertEquals(0.75, partly.progress)
        assertEquals(0.0, summary().progress)
        assertTrue(summary(shared = true).isShared)
    }

    @Test
    fun `the other member is the first who isn't me, without looking further when they have no name`() {
        val me = "6F1C2B9E-0A4D-4C55-9B1E-2F3A4B5C6D7E"
        val members =
            listOf(
                ListMember(me.lowercase(), "owner", "Me"),
                ListMember("b", "editor", "Aleesha"),
                ListMember("c", "editor", "Sam"),
            )
        assertEquals("Aleesha", HomeRowSummary.otherMember(members, me))
        assertNull(HomeRowSummary.otherMember(listOf(ListMember("b", "editor", null), ListMember("c", "editor", "Sam")), me))
        assertNull(HomeRowSummary.otherMember(listOf(ListMember(me, "owner", "Me")), me))
        // Signed out, everyone is someone else.
        assertEquals("Me", HomeRowSummary.otherMember(members, null))
    }

    private val grocery = ClearList(name = "Groceries", listType = ListType.GROCERY)

    private fun receipt(daysAgo: Long) = Receipt(storeName = "Tesco", receiptDate = now.minusSeconds(daysAgo * 86_400), total = 10.0)

    @Test
    fun `Buy Again offers the newest receipt from the last 30 days until it's dismissed, when a list can take it`() {
        val recent = receipt(daysAgo = 29)
        assertSame(recent, HomeTopCards.buyAgain(recent, "", grocery, now, london))
        assertNull(HomeTopCards.buyAgain(receipt(daysAgo = 31), "", grocery, now, london))
        assertNull(HomeTopCards.buyAgain(null, "", grocery, now, london))
        assertNull(HomeTopCards.buyAgain(recent, "", null, now, london))
        // iOS keeps the dismissed id upper case.
        assertNull(HomeTopCards.buyAgain(recent, recent.id.toString().uppercase(Locale.ROOT), grocery, now, london))
        assertSame(recent, HomeTopCards.buyAgain(recent, UUID.randomUUID().toString(), grocery, now, london))
    }

    @Test
    fun `30 calendar days back is the cut-off, exactly`() {
        val cutoff = now.atZone(london).minusDays(30).toInstant()
        val onTheDay = Receipt(storeName = "Tesco", receiptDate = cutoff, total = 1.0)
        val justBefore = onTheDay.copy(receiptDate = cutoff.minusSeconds(1))
        assertSame(onTheDay, HomeTopCards.buyAgain(onTheDay, "", grocery, now, london))
        assertNull(HomeTopCards.buyAgain(justBefore, "", grocery, now, london))
    }

    @Test
    fun `finished lists are offered for archiving half an hour later, two at most, permanent ones never`() {
        fun done(
            name: String,
            completedMinutesAgo: Long?,
            permanent: Boolean = false,
        ) = ClearList(name = name, completedAt = completedMinutesAgo?.let(::minutes), isPermanent = permanent)
        val a = done("A", 30)
        val b = done("B", 45)
        val c = done("C", 60)
        val fresh = done("Fresh", 29)
        val locked = done("Locked", 90, permanent = true)
        val open = done("Open", 90)
        val empty = done("Empty", 90)
        val item = ListItem(name = "x", isChecked = true)
        val stats = { list: ClearList ->
            when (list) {
                open -> ListStats(listOf(item, item.copy(id = UUID.randomUUID(), isChecked = false)), null)
                empty -> ListStats(emptyList(), null)
                else -> ListStats(listOf(item), null)
            }
        }
        val lists = listOf(fresh, locked, open, empty, a, b, c, done("Never", null))
        assertEquals(listOf(a, b), HomeTopCards.completionNudges(lists, stats, emptySet(), now))
        assertEquals(listOf(b, c), HomeTopCards.completionNudges(lists, stats, setOf(a.id), now))
    }

    @Test
    fun `the gallery has the design's lists, with 13 left across 4 open lists`() {
        val seed = StyleGallery.home(now)
        assertEquals(
            listOf("Groceries", "Generic packing", StyleGallery.LOVED_NAME, "Example", "Weekend away"),
            seed.lists.map { it.name },
        )
        val open = seed.lists.filter { !it.isArchived }
        val content =
            HomeContent.of(
                open,
                emptyList(),
                seed.lists - open.toSet(),
                seed.lists.associate {
                    it.key to
                        seed.items.getValue(it.id)
                },
                "guest",
                emptySet(),
                "",
                null,
                null,
            )
        assertEquals(OpenTotals(remaining = 13, lists = 4), content.openTotals)
        assertEquals(listOf("Groceries", "Generic packing"), content.sections.pinned.map { it.name })
        assertEquals(listOf(StyleGallery.LOVED_NAME, "Example"), content.sections.regular.map { it.name })
        assertEquals(1, content.archivedCount)
        assertEquals(seed.groceries, content.primaryWritableList)
        assertEquals(minutes(51), seed.groceries.updatedAt)
        assertEquals(listOf("", "", "", "", StyleGallery.ENGAGED_EMOJI, "", "", ""), seed.items.getValue(open[2].id).map { it.emoji })
        assertEquals(3, seed.items.getValue(seed.groceries.id).count { it.isChecked })
    }
}
