package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The home-screen widget's data and what each size shows (iOS ContentView `syncListsToAppGroup`, `WidgetListSnapshot`,
 * ClearlistWidget's provider and views; the countdown row from ClearList PR #3).
 */
class WidgetTest {
    private val now = Instant.parse("2026-10-30T09:41:00Z")
    private val scope = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

    private fun id(n: Int) = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    private fun list(
        n: Int,
        name: String,
        type: ListType = ListType.GENERAL,
        pinned: Boolean = false,
        minutesAgo: Long = 0,
        budget: Double? = null,
    ) = ClearList(
        id = id(n),
        name = name,
        listType = type,
        isPinned = pinned,
        budget = budget,
        createdAt = now,
        updatedAt = now.minusSeconds(minutesAgo * 60),
    )

    private fun snapshot(
        items: List<WidgetItemSnapshot> = WidgetListSnapshot.SAMPLE.items,
        budget: Double? = null,
        spend: Double? = null,
        event: Instant? = null,
        readOnly: Boolean? = false,
    ) = WidgetListSnapshot.SAMPLE.copy(
        items = items,
        budget = budget,
        estimatedSpend = spend,
        eventDate = event,
        isReadOnly = readOnly,
        accountScope = scope,
    )

    @Test
    fun `the widget's data is the account's open lists in Home's order, each item as the list orders it`() {
        val groceries = list(1, "Groceries", ListType.GROCERY, pinned = true, budget = 40.0)
        val party = list(2, "Party", minutesAgo = 5)
        val items =
            listOf(
                ListItem(id = id(11), name = "Milk", sortOrder = 1, estimatedPrice = 1.15, quantity = 2.0, unit = "L"),
                // The catalog's own emoji was never chosen, so it isn't shown; a chosen one is.
                ListItem(id = id(10), name = "Bananas", emoji = "🍌", sortOrder = 0, estimatedPrice = 0.95, isChecked = true),
                ListItem(id = id(12), name = "Get engaged", emoji = "💍", sortOrder = 2, category = AisleCategory.OTHER),
                // A synced amount out of bounds is shown within them.
                ListItem(id = id(13), name = "Rice", sortOrder = 3, quantity = Double.NaN),
            )
        val data =
            WidgetSnapshots.of(
                lists = listOf(groceries, party),
                items = mapOf(groceries.key to items),
                remembered = mapOf("get engaged" to "💍"),
                accountScope = scope,
                nativeGroceryListId = "",
            )
        assertEquals(listOf("Groceries", "Party"), data.lists.map { it.name })
        val shown = data.lists.first()
        assertEquals(groceries.id.toString(), shown.id)
        assertEquals(listOf("Bananas", "Milk", "Get engaged", "Rice"), shown.items.map { it.name })
        assertEquals(listOf("", "", "💍", ""), shown.items.map { it.emoji })
        assertEquals(listOf(1.0, 2.0, 1.0, 1.0), shown.items.map { it.quantity })
        assertEquals(
            "dairy",
            WidgetSnapshots
                .of(
                    listOf(groceries),
                    mapOf(
                        groceries.key to listOf(items[0].copy(category = AisleCategory.DAIRY)),
                    ),
                    emptyMap(),
                    scope,
                    "",
                ).lists[0]
                .items[0]
                .category,
        )
        assertEquals(40.0, shown.budget)
        assertEquals(2.10, shown.estimatedSpend)
        assertEquals(scope, shown.accountScope)
        assertEquals(false, shown.isReadOnly)
        assertTrue(shown.allowsChanges)
        // A list with nothing priced has no spend.
        assertNull(data.lists[1].estimatedSpend)
        assertTrue(data.lists[1].items.isEmpty())
    }

    @Test
    fun `a view-only copy is listed but can't be changed, and amounts stay within the server's bounds`() {
        val viewer =
            list(3, "Their list", ListType.GROCERY, budget = Double.POSITIVE_INFINITY)
                .copy(isSharedRemotely = true, sharedAccountScope = scope, shareRole = ShareRole.VIEWER, eventDate = now.plusSeconds(60))
        val shown = WidgetSnapshots.of(listOf(viewer), emptyMap(), emptyMap(), scope, "").lists.single()
        assertEquals(true, shown.isReadOnly)
        assertFalse(shown.allowsChanges)
        assertNull(shown.budget)
        assertEquals(now.plusSeconds(60), shown.eventDate)
        // A view-only grocery list is never the grocery list.
        assertEquals("", WidgetSnapshots.of(listOf(viewer), emptyMap(), emptyMap(), scope, "").groceryId)
    }

    @Test
    fun `the grocery list is the primary writable list when that is a grocery list`() {
        val todo = list(1, "Jobs", ListType.TODO, pinned = true)
        val first = list(2, "Groceries", ListType.GROCERY)
        val mine = list(3, "My groceries", ListType.GROCERY)

        fun grocery(
            lists: List<ClearList>,
            preferred: String,
        ) = WidgetSnapshots.of(lists, emptyMap(), emptyMap(), scope, preferred).groceryId
        assertEquals(id(3).toString(), grocery(listOf(todo, first, mine), id(3).toString().uppercase(Locale.ROOT)))
        assertEquals(id(2).toString(), grocery(listOf(todo, first, mine), ""))
        // The first writable list isn't a grocery list: no grocery list.
        assertEquals("", grocery(listOf(todo), ""))
    }

    @Test
    fun `with no list chosen, or the chosen one gone, the widget shows the primary list`() {
        val a = snapshot().copy(id = "a", isPinned = false)
        val b = snapshot().copy(id = "b", isPinned = true)
        val c = snapshot().copy(id = "c", isPinned = false)
        assertEquals("c", WidgetListSnapshot.primary(listOf(a, b, c), "C")?.id)
        assertEquals("b", WidgetListSnapshot.primary(listOf(a, b, c), "")?.id)
        assertEquals("a", WidgetListSnapshot.primary(listOf(a, c), null)?.id)
        assertNull(WidgetListSnapshot.primary(emptyList(), "a"))
        // Writes skip what can't be changed.
        val readOnly = b.copy(isReadOnly = true)
        assertEquals("a", WidgetListSnapshot.primary(listOf(a, readOnly), "b", writable = true)?.id)

        val data = WidgetData(listOf(a, b, c), groceryId = "")
        assertEquals("c", data.resolve("C")?.id)
        assertEquals("b", data.resolve("deleted")?.id)
        assertEquals("b", data.resolve(null)?.id)
        assertNull(WidgetData.EMPTY.resolve("a"))
    }

    @Test
    fun `a snapshot that doesn't say it can be changed can't be, as old iOS snapshots`() {
        assertFalse(snapshot(readOnly = null).allowsChanges)
        assertFalse(WidgetListSnapshot.SAMPLE.allowsChanges)
        assertFalse(WidgetContent.large(snapshot(readOnly = null), now).interactive)
        assertTrue(WidgetContent.large(snapshot(readOnly = false), now).interactive)
    }

    @Test
    fun `the small widget's ring shows check-off progress, with the count`() {
        val small = WidgetContent.small(snapshot())
        assertEquals(0.25, small.ring)
        assertEquals(WidgetRingColor.ACCENT, small.ringColor)
        assertNull(small.budgetPercent)
        assertEquals("2" to "of 8", small.checkedText to small.totalText)
        assertEquals(0.0, WidgetContent.small(snapshot(items = emptyList())).ring)
    }

    @Test
    fun `with a budget the ring shows the spend, orange from 80 percent and red past it`() {
        fun small(
            budget: Double?,
            spend: Double?,
        ) = WidgetContent.small(snapshot(budget = budget, spend = spend))
        small(40.0, 20.0).let {
            assertEquals(0.5, it.ring)
            assertEquals("50%", it.budgetPercent)
            assertEquals(WidgetRingColor.ACCENT, it.ringColor)
        }
        small(40.0, 34.0).let {
            assertEquals("85%", it.budgetPercent)
            assertEquals(WidgetRingColor.ORANGE, it.ringColor)
        }
        assertEquals(WidgetRingColor.ORANGE, small(40.0, 32.0).ringColor)
        small(30.0, 36.6).let {
            assertEquals(1.0, it.ring)
            assertEquals("122%", it.budgetPercent)
            assertEquals(WidgetRingColor.RED, it.ringColor)
        }
        assertEquals(WidgetRingColor.RED, small(30.0, 30.0).ringColor)
        // Rounded half away from zero, as Swift's `rounded()`; held at 999%.
        assertEquals("13%", small(8.0, 1.0).budgetPercent)
        assertEquals("999%", small(1.0, 50.0).budgetPercent)
        // No budget, a zero or non-finite one, or no spend: the count.
        listOf(null to 5.0, 0.0 to 5.0, Double.NaN to 5.0, Double.POSITIVE_INFINITY to 5.0, 40.0 to null, 40.0 to Double.NaN)
            .forEach { (budget, spend) ->
                assertNull(small(budget, spend).budgetPercent, "$budget, $spend")
                assertEquals(WidgetRingColor.ACCENT, small(budget, spend).ringColor)
            }
    }

    @Test
    fun `the medium widget lists up to four items still to get, three under a countdown`() {
        val medium = WidgetContent.medium(snapshot(), now, Locale.UK)
        assertEquals("2 of 8", medium.countText)
        assertNull(medium.countdown)
        assertEquals(listOf("Milk", "Broccoli", "Cheddar", "Orange Juice"), medium.rows.map { it.item.name })
        assertEquals(listOf("2 L", "", "200 g", "1 L"), medium.rows.map { it.quantityText })
        assertEquals("clearlist://list?id=preview", medium.link)

        val counting = WidgetContent.medium(snapshot(event = now.plus(Duration.ofDays(3))), now, Locale.UK)
        assertIs<WidgetCountdown.Relative>(counting.countdown)
        assertEquals(listOf("Milk", "Broccoli", "Cheddar"), counting.rows.map { it.item.name })
    }

    @Test
    fun `the large widget lists up to eight items, seven under a countdown, each with its list and account`() {
        val items = (1..10).map { WidgetItemSnapshot("$it", "Item $it", "", 1.0, "each", isChecked = it == 2) }
        val large = WidgetContent.large(snapshot(items = items), now, Locale.UK)
        assertEquals("1 of 10", large.countText)
        assertEquals((1..10).filter { it != 2 }.take(8).map { "Item $it" }, large.rows.map { it.item.name })
        assertEquals(0.1, large.progress)
        assertTrue(large.rows.all { it.listId == "preview" && it.accountScope == scope })
        assertEquals(7, WidgetContent.large(snapshot(items = items, event = now.plusSeconds(60)), now, Locale.UK).rows.size)
        // Everything collected: no rows.
        assertTrue(WidgetContent.large(snapshot(items = items.map { it.copy(isChecked = true) }), now).rows.isEmpty())
    }

    @Test
    fun `the countdown reads the time to go far out, ticks through the final day, then says it's time for an hour`() {
        assertNull(WidgetCountdown.of(null, now))
        assertIs<WidgetCountdown.Relative>(WidgetCountdown.of(now.plus(Duration.ofDays(1)).plusSeconds(1), now))
        assertEquals(WidgetCountdown.Timer(now.plus(Duration.ofDays(1))), WidgetCountdown.of(now.plus(Duration.ofDays(1)), now))
        assertEquals(WidgetCountdown.Timer(now.plusSeconds(1)), WidgetCountdown.of(now.plusSeconds(1), now))
        assertEquals(WidgetCountdown.ItsTime, WidgetCountdown.of(now, now))
        assertEquals(WidgetCountdown.ItsTime, WidgetCountdown.of(now.minusSeconds(3_599), now))
        assertNull(WidgetCountdown.of(now.minusSeconds(3_600), now))
        // Gone, the countdown gives its place back to an item.
        assertEquals(4, WidgetContent.medium(snapshot(event = now.minusSeconds(3_600)), now).rows.size)
    }

    @Test
    fun `far out the countdown reads as iOS's relative date text`() {
        // docs/ios-reference/widget/widget-texts-*: each offset from now, as iOS 26.5 wrote it a few seconds later.
        val london = ZoneId.of("Europe/London")

        fun text(offset: Duration) = RelativeText.of(now.plus(offset).plusSeconds(25), now, london)

        fun days(
            d: Long,
            h: Long = 0,
            m: Long = 0,
        ) = Duration.ofDays(d).plusHours(h).plusMinutes(m)
        assertEquals("1 day", text(days(1)))
        assertEquals("1 day, 1 hr", text(days(1, 1)))
        assertEquals("1 day, 23 hrs", text(days(1, 23, 59)))
        assertEquals("2 days", text(days(2)))
        assertEquals("2 days, 14 hrs", text(days(2, 14, 30)))
        assertEquals("6 days, 23 hrs", text(days(6, 23)))
        assertEquals("7 days", text(days(7)))
        assertEquals("13 days, 5 hrs", text(days(13, 5)))
        assertEquals("30 days", text(days(30)))
        // Counted back from the date: 14 December less a month is 14 November, 15 days after now.
        assertEquals("1 mth, 15 days", text(days(45)))
        assertEquals("1 yr, 1 mth", text(days(400)))
        assertEquals("2 mths", RelativeText.of(Instant.parse("2026-12-30T09:41:00Z"), now, london))
        assertEquals("2 yrs", RelativeText.of(Instant.parse("2028-10-30T09:41:00Z"), now, london))
        assertEquals(
            WidgetCountdown.Relative("2 days, 14 hrs"),
            WidgetCountdown.of(now.plus(days(2, 14, 30)), now, london),
        )
    }

    @Test
    fun `the relative text moves on at the next whole hour left`() {
        val london = ZoneId.of("Europe/London")
        val event = now.plus(Duration.ofDays(2).plusHours(14).plusMinutes(30))
        val next = RelativeText.nextChange(event, now, london)
        assertEquals(now.plusSeconds(30 * 60 + 1), next)
        assertEquals("2 days, 14 hrs", RelativeText.of(event, next!!.minusSeconds(2), london))
        assertEquals("2 days, 13 hrs", RelativeText.of(event, next, london))
        // On the hour itself, the next is an hour on.
        assertEquals(next.plusSeconds(3_600), RelativeText.nextChange(event, next, london))
        assertNull(RelativeText.nextChange(event, event, london))
        // The widget redraws then, before the final day's boundary.
        assertEquals(next, WidgetContent.nextRedraw(snapshot(event = event), now, london))
    }

    @Test
    fun `the widget is drawn again as the countdown changes shape`() {
        val event = now.plus(Duration.ofDays(3))
        assertEquals(listOf(event.minus(Duration.ofDays(1)), event, event.plusSeconds(3_600)), WidgetCountdown.boundaries(event, now))
        assertEquals(listOf(event.plusSeconds(3_600)), WidgetCountdown.boundaries(event, event))
        assertTrue(WidgetCountdown.boundaries(event, event.plusSeconds(3_600)).isEmpty())
        assertTrue(WidgetCountdown.boundaries(null, now).isEmpty())

        // In the final day the timer ticks by itself: next, the event.
        val soon = now.plus(Duration.ofHours(5))
        assertEquals(soon, WidgetContent.nextRedraw(snapshot(event = soon), now))
        assertEquals(soon.plusSeconds(3_600), WidgetContent.nextRedraw(snapshot(event = soon), soon.plusSeconds(10)))
        assertNull(WidgetContent.nextRedraw(snapshot(event = soon), soon.plusSeconds(3_600)))
        assertNull(WidgetContent.nextRedraw(snapshot(), now))
        assertNull(WidgetContent.nextRedraw(null, now))
    }

    /** A tick waiting for an admin shows unticked, marked pending, in the widget's snapshot (docs/groups/DESIGN.md D40). */
    @Test
    fun `a pending tick is an unticked row marked pending in the snapshot`() {
        val list = ClearList(name = "Chores", listType = ListType.TODO)
        val pending =
            ListItem(
                name = "Bins",
                tickPendingBy = "user-b",
                tickPendingAt = Instant.parse("2026-12-18T09:00:00Z"),
                tickPendingName = "Sam",
            )
        val plain = ListItem(name = "Dishes")
        val done = ListItem(name = "Floor", isChecked = true)
        val snapshot =
            WidgetSnapshots
                .of(
                    listOf(list),
                    mapOf(list.key to listOf(pending, plain, done)),
                    emptyMap(),
                    "alice",
                    "",
                ).lists
                .single()
        assertEquals(
            setOf(pending.id.toString()),
            snapshot.items
                .filter { it.isPending }
                .map { it.id }
                .toSet(),
        )
        assertFalse(snapshot.items.first { it.id == pending.id.toString() }.isChecked)
        // The rows the large widget lists are the unticked ones: the pending item is among them and keeps its mark.
        val rows = WidgetContent.large(snapshot, Instant.parse("2026-12-18T10:00:00Z")).rows
        assertEquals(mapOf("Bins" to true, "Dishes" to false), rows.associate { it.item.name to it.item.isPending })
    }

    /** The widget's picker and the watch leave a group root out: it holds no items (docs/groups/DESIGN.md D40). */
    @Test
    fun `a group root is not a list the widget can show`() {
        val group = ClearList(name = "Holiday", layout = com.mwbm.clearlist.core.model.GroupLayout.GROUP)
        val inside = ClearList(name = "Packing", groupId = group.id)
        val data = WidgetSnapshots.of(listOf(group, inside), emptyMap(), emptyMap(), "alice", "")
        assertEquals(listOf("Packing"), data.lists.map { it.name })
    }

    /** iOS `ContentView.widgetSnapshots` carries the group's name for the picker's "in {group}" (D40); a list outside one has none. */
    @Test
    fun `a list in a group carries the group's name`() {
        val group = ClearList(name = "Holiday", layout = com.mwbm.clearlist.core.model.GroupLayout.GROUP)
        val inside = ClearList(name = "Packing", groupId = group.id)
        val outside = ClearList(name = "Groceries")
        val data = WidgetSnapshots.of(listOf(group, inside, outside), emptyMap(), emptyMap(), "alice", "")
        assertEquals(mapOf("Packing" to "Holiday", "Groceries" to null), data.lists.associate { it.name to it.groupName })
    }
}
