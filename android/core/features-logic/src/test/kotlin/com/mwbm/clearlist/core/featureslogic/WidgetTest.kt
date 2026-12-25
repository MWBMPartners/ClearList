package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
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
    fun `with pictures next to items off, the widgets get neither emoji nor drawing`() {
        val groceries = list(1, "Groceries", ListType.GROCERY)
        val items = mapOf(groceries.key to listOf(ListItem(id = id(13), name = "Get engaged", emoji = "💍")))

        fun shown(pictures: Boolean) =
            WidgetSnapshots
                .of(listOf(groceries), items, mapOf("get engaged" to "💍"), scope, "", drawing = { _, _, _ -> "d" }, pictures = pictures)
                .lists
                .single()
                .items
                .single()
        assertEquals("💍", shown(true).emoji)
        assertEquals("", shown(false).emoji)
        assertNull(shown(false).drawing)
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
    }

    @Test
    fun `a row offers a tap only where its tick says a tap does something`() {
        fun row(tick: String?) =
            WidgetContent
                .large(
                    snapshot(items = listOf(WidgetItemSnapshot("1", "Milk", "", 1.0, "each", false, tick = tick))),
                    now,
                ).rows
                .single()
        assertEquals(WidgetRowState.UNTICKED, row("allowed").state)
        assertEquals(WidgetRowState.UNTICKED, row("pending").state)
        // A snapshot from before v2 has no tick and offers nothing; a refused row shows a bullet.
        assertEquals(WidgetRowState.REFUSED, row(null).state)
        assertEquals(WidgetRowState.REFUSED, row("refused").state)
        val waiting = WidgetItemSnapshot("1", "Milk", "", 1.0, "each", false, isPending = true, tick = "pending")
        assertEquals(WidgetRowState.PENDING, WidgetRow("l", "", waiting, "").state)
        assertEquals(false, WidgetRow("l", "", waiting, "").tapIsOffered)
        assertEquals(WidgetRowState.TICKED, WidgetRow("l", "", waiting.copy(isChecked = true, isPending = false), "").state)
    }

    @Test
    fun `the small widget's ring shows check-off progress, with the count left`() {
        val small = WidgetContent.small(snapshot())
        assertEquals(0.25, small.ring)
        assertEquals(WidgetRingColor.ACCENT, small.ringColor)
        assertNull(small.budgetPercent)
        assertEquals(6, small.left)
        assertEquals("6 left", small.leftText)
        assertFalse(small.isEmpty || small.isDone)
        val empty = WidgetContent.small(snapshot(items = emptyList()))
        assertEquals(0.0, empty.ring)
        assertTrue(empty.isEmpty)
        val done = WidgetContent.small(snapshot(items = snapshot().items.map { it.copy(isChecked = true) }))
        assertTrue(done.isDone)
        assertEquals("Done", done.leftText)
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
    fun `the medium widget lists up to four items, unticked first, three under a countdown`() {
        val medium = WidgetContent.medium(snapshot(), now, Locale.UK)
        assertEquals("6 left", medium.leftText)
        assertNull(medium.countdown)
        assertEquals(listOf("Milk", "Broccoli", "Cheddar", "Orange Juice"), medium.rows.map { it.item.name })
        assertEquals(listOf("2 L", "", "200 g", "1 L"), medium.rows.map { it.quantityText })
        // "+" shows where the person can add, and links to Quick Add.
        assertTrue(medium.offersAdd)
        assertEquals("clearlist://add?list=preview", medium.addLink)
        assertFalse(WidgetContent.medium(snapshot().copy(canAdd = false), now).offersAdd)
        assertFalse(WidgetContent.medium(snapshot().copy(canAdd = null), now).offersAdd)
        assertEquals("clearlist://list?id=preview", medium.link)

        val counting = WidgetContent.medium(snapshot(event = now.plus(Duration.ofDays(3))), now, Locale.UK)
        assertIs<WidgetCountdown.Relative>(counting.countdown)
        assertEquals(listOf("Milk", "Broccoli", "Cheddar"), counting.rows.map { it.item.name })
    }

    @Test
    fun `the large widget lists up to eight items, seven under a countdown, each with its list and account`() {
        val items = (1..10).map { WidgetItemSnapshot("$it", "Item $it", "", 1.0, "each", isChecked = it == 2) }
        val large = WidgetContent.large(snapshot(items = items), now, Locale.UK)
        assertEquals("9 left", large.leftText)
        assertEquals((1..10).filter { it != 2 }.take(8).map { "Item $it" }, large.rows.map { it.item.name })
        assertEquals(0.1, large.progress)
        assertTrue(large.rows.all { it.listId == "preview" && it.accountScope == scope })
        assertEquals(7, WidgetContent.large(snapshot(items = items, event = now.plusSeconds(60)), now, Locale.UK).rows.size)
        // Everything collected: "Done", and the ticked rows are still listed, after the ones to get.
        val done = WidgetContent.large(snapshot(items = items.map { it.copy(isChecked = true) }), now)
        assertEquals("Done", done.leftText)
        assertEquals(8, done.rows.size)
        // The ticked ones follow the unticked ones.
        val mixed = WidgetContent.large(snapshot(items = items.take(4).map { it.copy(isChecked = it.id in setOf("1", "3")) }), now).rows
        assertEquals(listOf("Item 2", "Item 4", "Item 1", "Item 3"), mixed.map { it.item.name })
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
        // The rows the large widget lists put the unticked ones first: the pending item is among them and keeps its mark, and still
        // counts as left (W12).
        val rows = WidgetContent.large(snapshot, Instant.parse("2026-12-18T10:00:00Z")).rows
        assertEquals(mapOf("Bins" to true, "Dishes" to false, "Floor" to false), rows.associate { it.item.name to it.item.isPending })
        // The snapshot's own order (the list's, with the waiting tick after the plain one), ticked ones last.
        assertEquals(setOf("Dishes", "Bins"), rows.take(2).map { it.item.name }.toSet())
        assertEquals("Floor", rows.last().item.name)
        assertEquals(2, ListWidgetModel.left(snapshot))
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
    // Snapshot v2 (docs/widgets/DESIGN.md §4.2, W10, W12): ports of iOS WidgetSnapshotV2Tests.

    private val me = "00000000-0000-4000-a000-000000000002"
    private val alex = "00000000-0000-4000-a000-000000000001"

    private fun shared(
        rules: ListRules = ListRules(),
        role: ShareRole = ShareRole.EDITOR,
    ) = ClearList(id = id(7), name = "Chores", isSharedRemotely = true, shareRole = role, sharedAccountScope = scope, rules = rules)

    private fun v2(
        list: ClearList,
        vararg items: ListItem,
        actor: ItemActor? = null,
    ): WidgetListSnapshot =
        WidgetSnapshots
            .of(
                listOf(list),
                mapOf(list.key to items.toList()),
                emptyMap(),
                scope,
                "",
                actor?.let { a ->
                    { _: ClearList -> a }
                },
                me,
            ).lists
            .single()

    @Test
    fun `a personal list offers everything`() {
        val list = list(1, "Groceries", ListType.GROCERY)
        val snapshot = v2(list, ListItem(name = "Milk"), ListItem(name = "Eggs", isChecked = true))
        assertEquals(true, snapshot.canAdd)
        assertEquals(true, snapshot.isAdmin)
        assertEquals(false, snapshot.isShared)
        assertEquals(false, snapshot.needsApproval)
        assertEquals("grocery", snapshot.listType)
        assertEquals(listOf("allowed", "allowed"), snapshot.items.map { it.tick })
    }

    @Test
    fun `approval lists hold a member's tick and allow an admin's`() {
        val list = shared(ListRules(tickApproval = true))
        val item = ListItem(name = "Bins", addedByUserId = alex)
        val member = v2(list, item, actor = ItemActor(me, ShareRole.EDITOR, isAdmin = false))
        assertEquals("pending", member.items.single().tick)
        assertEquals(true, member.needsApproval)
        assertEquals(false, member.isAdmin)
        val admin = v2(list, item, actor = ItemActor(me, ShareRole.EDITOR, isAdmin = true))
        assertEquals("allowed", admin.items.single().tick)
        assertEquals(true, admin.isAdmin)
    }

    @Test
    fun `rules that forbid a tick refuse it for others' items only`() {
        val list = shared(ListRules(membersTick = false))
        val actor = ItemActor(me, ShareRole.EDITOR, isAdmin = false)
        val snapshot = v2(list, ListItem(name = "Theirs", addedByUserId = alex), ListItem(name = "Mine", addedByUserId = me), actor = actor)
        assertEquals(mapOf("Theirs" to "refused", "Mine" to "allowed"), snapshot.items.associate { it.name to it.tick })
        // A ticked item the person may not untick is refused too.
        val ticked = v2(list, ListItem(name = "Done", addedByUserId = alex, isChecked = true), actor = actor)
        assertEquals("refused", ticked.items.single().tick)
    }

    @Test
    fun `pending ticks name the ticker only to admins and the ticker`() {
        val list = shared(ListRules(tickApproval = true))

        fun waiting(by: String) = ListItem(name = "Bins", tickPendingBy = by, tickPendingAt = now, tickPendingName = "Sam Jones")
        val member = ItemActor(me, ShareRole.EDITOR, isAdmin = false)
        val other = v2(list, waiting(alex), actor = member).items.single()
        assertNull(other.pendingBy)
        assertNull(other.pendingMine)
        assertEquals(true, other.isPending)
        assertEquals(now, other.pendingAt)
        val own = v2(list, waiting(me), actor = member).items.single()
        assertEquals("Sam Jones", own.pendingBy)
        assertEquals(true, own.pendingMine)
        val admin = v2(list, waiting(alex), actor = ItemActor(me, ShareRole.EDITOR, isAdmin = true)).items.single()
        assertEquals("Sam Jones", admin.pendingBy)
        assertNull(admin.pendingMine)
    }

    @Test
    fun `people are named only when known to be someone else`() {
        val list = shared()
        val snapshot =
            v2(
                list,
                ListItem(name = "A", addedBy = "Alex Smith", addedByUserId = alex, assignedTo = "Sam", assignedToUserId = me.uppercase()),
                ListItem(name = "B", addedBy = "Sam", addedByUserId = me.uppercase()),
                ListItem(name = "C", addedBy = "Someone"),
            ).items
        val byName = snapshot.associateBy { it.name }
        assertEquals("Alex Smith", byName.getValue("A").addedBy)
        assertEquals(true, byName.getValue("A").assignedToMe)
        assertEquals("Sam", byName.getValue("A").assignee)
        // The person's own, and an author this device hasn't read yet, stay unnamed.
        assertNull(byName.getValue("B").addedBy)
        assertNull(byName.getValue("C").addedBy)
        // A personal list never names an adder.
        assertNull(v2(list(1, "Mine"), ListItem(name = "D", addedBy = "Alex", addedByUserId = alex)).items.single().addedBy)
    }

    @Test
    fun `a viewer is refused everything`() {
        val snapshot = v2(shared(role = ShareRole.VIEWER), ListItem(name = "A"), ListItem(name = "B", isChecked = true))
        assertEquals(false, snapshot.canAdd)
        assertEquals(false, snapshot.isAdmin)
        assertEquals(listOf("refused", "refused"), snapshot.items.map { it.tick })
    }

    @Test
    fun `only readable live groups are listed, with their visible lists in order`() {
        fun group(
            n: Int,
            name: String,
            archived: Boolean = false,
        ) = ClearList(id = id(n), name = name, layout = GroupLayout.GROUP, isArchived = archived)

        val open = group(10, "Holiday")
        val gone = group(11, "Old", archived = true)
        val first = list(1, "Packing").copy(groupId = open.id)
        val second = list(2, "Tickets").copy(groupId = open.id)
        val outside = list(3, "Elsewhere")
        val all = listOf(open, gone, first, second, outside)
        val roots = WidgetSnapshots.visibleGroups(all, scope)
        assertEquals(listOf("Holiday"), roots.map { it.name })
        val data = WidgetSnapshots.of(all, emptyMap(), emptyMap(), scope, "")
        val groups = WidgetSnapshots.groups(roots, data)
        assertEquals(listOf(listOf(first.id.toString(), second.id.toString())), groups.map { it.listIDs })
        assertEquals(open.id.toString(), data.lists.first { it.name == "Packing" }.groupId)
        assertNull(data.lists.first { it.name == "Elsewhere" }.groupId)
    }

    @Test
    fun `a snapshot from before v2 offers nothing`() {
        // No snapshot file on Android: the v2 fields are read from Room, and a row without a tick offers nothing.
        val old = WidgetItemSnapshot("1", "Milk", "", 1.0, "each", false)
        assertNull(old.tick)
        assertEquals(false, ListWidgetModel.tapIsOffered(old))
        assertNull(WidgetListSnapshot.SAMPLE.copy(canAdd = null).canAdd)
    }

    @Test
    fun `timelines never run backwards`() {
        val zone = ZoneId.of("Europe/London")
        val dates = WidgetTimelines.listDates(now.plusSeconds(7_200), listOf(now), now, zone)
        assertEquals(dates.sorted(), dates)
        assertEquals(dates.size, dates.toSet().size)
        assertEquals(now, dates.first())
    }
}
