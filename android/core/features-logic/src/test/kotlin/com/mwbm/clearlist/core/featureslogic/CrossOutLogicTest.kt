package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS `CrossOutModelTests` and `CrossOutCountsTests` (ios/ClearlistTests/CrossOutTests.swift:405-866) that run on
 * the rules here: an item crossed out stays in place, a tick wins, and every count, companion and export leaves
 * crossed-out items out (docs/plans/designs/M2-cross-out.md §7, D3-D9). The pure model rules are `CrossOutModelTest`
 * (core/model); the widget snapshot's watch and intent readers are `CrossOutCompanionsTest` (core/data).
 */
class CrossOutLogicTest {
    private fun crossed(
        item: ListItem,
        by: String? = null,
    ) = item.withCrossedOut(true, by, NINE_AM)

    private fun item(
        name: String,
        category: AisleCategory = AisleCategory.OTHER,
        checked: Boolean = false,
        price: Double? = null,
        sortOrder: Int = 0,
    ) = ListItem(name = name, category = category, isChecked = checked, estimatedPrice = price, sortOrder = sortOrder)

    /** Items in the order given, numbered as iOS's helper numbers them (`sortOrder: list.items.count`). */
    private fun numbered(vararg items: ListItem) = items.mapIndexed { index, item -> item.copy(sortOrder = index) }

    // Model (design §1, §5, D5, D9)

    /** iOS `crossingOutKeepsTheItemInPlaceAndUnchecked` (CrossOutTests.swift:409-429). */
    @Test
    fun `crossing out keeps the item in place and unchecked`() {
        val list = ClearList(name = "Groceries", listType = ListType.GROCERY)
        val (milk, plainCheese, yogurt, bread) =
            numbered(
                item("Milk", AisleCategory.DAIRY),
                item("Cheese", AisleCategory.DAIRY),
                item("Yogurt", AisleCategory.DAIRY),
                item("Bread", AisleCategory.BAKERY),
            )
        val cheese = plainCheese.toggledCrossedOut(list, "Sam", NINE_AM)
        assertTrue(cheese.isCrossedOut && !cheese.isChecked && !cheese.isOpen)
        assertTrue(milk.isOpen && !milk.isCrossedOut)
        val items = listOf(milk, cheese, yogurt, bread)
        // Still in its aisle, in its place, never among the collected items.
        val sections = ListDetail.uncheckedSections(items, PersonFilter.Everyone, AisleCategory.defaultAisleOrder, ItemSortOrder.CATEGORY)
        val dairy = assertNotNull(sections.firstOrNull { it.category == AisleCategory.DAIRY })
        assertEquals(listOf(milk.id, cheese.id, yogurt.id), dairy.items.map { it.id })
        assertTrue(sections.any { it.category == AisleCategory.BAKERY && it.items.map { row -> row.id } == listOf(bread.id) })
        assertTrue(ListDetail.collected(items).isEmpty())
    }

    /** iOS `resetRestoresItemsCrossedOutBeforeTheReset` (CrossOutTests.swift:496-519). */
    @Test
    fun `reset restores items crossed out before the reset`() {
        val due = NINE_AM
        val list = ClearList(name = "Weekly")
        val before = ListItem(name = "Before").withCrossedOut(true, "Sam", due.minusSeconds(3_600))
        val after = ListItem(name = "After").withCrossedOut(true, "Sam", due.plusSeconds(60))
        // Ticked before the reset, with a cross-out an older build left.
        val ticked = ListItem(name = "Ticked", isChecked = true, checkedAt = due.minusSeconds(120), crossedOutAt = due.minusSeconds(60))

        val (_, reset) = ListSchedule.resetForNewCycle(list, listOf(before, after, ticked), due, now = due.plusSeconds(120))
        val (restored, kept, unticked) = reset
        assertFalse(restored.isCrossedOut)
        assertNull(restored.crossedOutAt)
        assertNull(restored.crossedOutBy)
        assertTrue(restored.isOpen)
        // Belongs to the new cycle.
        assertTrue(kept.isCrossedOut)
        assertEquals("Sam", kept.crossedOutBy)
        assertFalse(unticked.isChecked)
        assertNull(unticked.crossedOutAt)
        assertTrue(unticked.isOpen)
        // Running the same reset again (another of the owner's devices) changes nothing.
        val (_, again) = ListSchedule.resetForNewCycle(list, reset, due, now = due.plusSeconds(180))
        assertTrue(again[1].isCrossedOut)
        assertEquals(due.plusSeconds(60), again[1].crossedOutAt)
        assertEquals(reset, again)
    }

    /** iOS `copiesNeverCarryACrossOut` (CrossOutTests.swift:521-552). */
    @Test
    fun `copies never carry a cross out`() {
        val list = ClearList(name = "Weekly", listType = ListType.GROCERY, isPermanent = true)
        val crossedMilk = crossed(item("Milk", sortOrder = 0), by = "Sam")
        // Bought, with a cross-out an older build left.
        val bought = item("Bread", sortOrder = 1).withChecked(true, null, NINE_AM).copy(crossedOutAt = NINE_AM)

        assertNull(PermanentListCycle.copyOf(crossedMilk).crossedOutAt)
        assertNull(PermanentListCycle.copyOf(crossedMilk).crossedOutBy)
        assertNull(PermanentListCycle.copyOf(bought, keepChecked = true).crossedOutAt)
        val (template, templateItems) = ListTemplates.saveAsTemplate(list, listOf(crossedMilk, bought))
        assertTrue(templateItems.all { it.crossedOutAt == null && it.crossedOutBy == null })
        val (_, started) = ListTemplates.startList(template, templateItems)
        assertTrue(started.size == 2 && started.all { it.isOpen })

        // Finish archives what was bought; the crossed-out item stays, still crossed out.
        val trip = assertNotNull(PermanentListCycle.archiveTripAndClear(list, listOf(crossedMilk, bought), NINE_AM, "user-1"))
        assertEquals(listOf("Bread"), trip.archivedItems.map { it.name })
        assertTrue(trip.archivedItems.all { it.crossedOutAt == null })
        assertEquals(listOf(bought.id), trip.clearedItemIds)
        assertTrue(crossedMilk.isCrossedOut)
    }

    /** iOS `companionCheckOffClearsACrossOut` (CrossOutTests.swift:554-570): ExtensionItemMutation's port. */
    @Test
    fun `companion check off clears a cross out`() {
        val list = ClearList(name = "Shared", isSharedRemotely = true, shareRole = ShareRole.OWNER)
        val milk = ListItem(name = "Milk").toggledCrossedOut(list, "Sam", NINE_AM)

        fun toggle(checked: Boolean) = ToggleRequest(list.id.toString(), milk.id.toString(), checked, NINE_AM.plusSeconds(60))
        val (ticked, _) = assertNotNull(CompanionToggle.apply(toggle(true), milk, list, "Sam"))
        assertTrue(ticked.isChecked)
        assertNull(ticked.crossedOutAt)
        assertNull(ticked.crossedOutBy)
        // An untick also clears one an older build left.
        val (unticked, _) = assertNotNull(CompanionToggle.apply(toggle(false), ticked.copy(crossedOutAt = NINE_AM), list, "Sam"))
        assertFalse(unticked.isChecked)
        assertNull(unticked.crossedOutAt)
        assertTrue(unticked.isOpen)
    }

    /** iOS `aChipForACrossedOutItemRestoresItInsteadOfBumping` (CrossOutTests.swift:572-589). */
    @Test
    fun `a chip for a crossed out item restores it instead of bumping`() {
        val milk = crossed(item("Milk"))
        val target = assertNotNull(ListAdd.incrementTarget(" milk ", listOf(milk)))
        assertEquals(milk.id, target.id)
        val restored = ListAdd.bumped(target)
        assertFalse(restored.isCrossedOut)
        assertEquals(1.0, restored.quantity)
        // Once it's back, another tap adds one more.
        assertEquals(2.0, ListAdd.bumped(restored).quantity)
        // A collected one is still left alone.
        assertNull(ListAdd.incrementTarget("Milk", listOf(restored.withChecked(true, null, NINE_AM))))
    }

    // Counts (design §7, D3, D4, D7)

    /** iOS `countsIgnoreCrossedOutItems` (CrossOutTests.swift:661-682). */
    @Test
    fun `counts ignore crossed out items`() {
        val items =
            listOf(
                item("Apples", price = 1.0),
                item("Bread", checked = true, price = 2.0),
                crossed(item("Cheese", price = 4.0)),
                item("Dates"),
            )
        val stats = ListStats(items, null)
        // Templates' "N items": every item.
        assertEquals(4, stats.totalCount)
        assertEquals(3, stats.countedCount)
        assertEquals(2, stats.uncheckedCount)
        assertEquals(1, stats.checkedCount)
        assertEquals(1.0 / 3.0, stats.progress, 1e-9)
        assertEquals(3.0, stats.estimatedTotal)
        assertFalse(stats.allCollected)
        // Only crossed-out prices: no estimate.
        val party = ListStats(listOf(crossed(item("Cake", price = 10.0))), 20.0)
        assertNull(party.estimatedTotal)
        assertNull(party.budgetUsageRatio)
    }

    /** iOS `aListWhoseOnlyOpenItemsAreCrossedOutIsComplete` (CrossOutTests.swift:684-702). */
    @Test
    fun `a list whose only open items are crossed out is complete`() {
        val ticked = listOf(item("Apples", checked = true), item("Bread", checked = true))
        val open = ListStats(ticked + item("Cheese"), null)
        assertFalse(open.allCollected)
        assertTrue(open.progress < 1.0)
        val done = ListStats(ticked + crossed(item("Cheese")), null)
        assertTrue(done.allCollected)
        assertEquals(1.0, done.progress)
        assertEquals(0, done.uncheckedCount)
        // Everything crossed out: nothing to get, but nothing collected either.
        val all = ListStats(listOf(crossed(item("Hat"))), null)
        assertTrue(all.allCollected)
        assertEquals(0, all.countedCount)
        assertEquals(0.0, all.progress)
        // Launch's completion date follows (iOS `completedAt` via `progress`), and Home's nudge with it.
        val list = ClearList(name = "Groceries", listType = ListType.GROCERY)
        assertEquals(NINE_AM, ListCompletion.completedAt(list, ticked + crossed(item("Cheese")), NINE_AM))
        assertNull(ListCompletion.completedAt(list, listOf(crossed(item("Hat"))), NINE_AM))
    }

    /** iOS `widgetSnapshotsLeaveCrossedOutItemsOut` (CrossOutTests.swift:704-721): the snapshot part; the watch's is core/data's. */
    @Test
    fun `widget snapshots leave crossed out items out`() {
        val list = ClearList(name = "Groceries", listType = ListType.GROCERY)
        val (apples, bread, cheese) =
            numbered(item("Apples", price = 1.0), item("Bread", checked = true, price = 2.0), crossed(item("Cheese", price = 4.0)))
        val data = WidgetSnapshots.of(listOf(list), mapOf(list.key to listOf(apples, bread, cheese)), emptyMap(), "alice", "")
        val snapshot = data.lists.single()
        assertEquals(listOf(apples.id.toString(), bread.id.toString()), snapshot.items.map { it.id })
        assertEquals(2, snapshot.totalCount)
        assertEquals(1, snapshot.checkedCount)
        assertEquals(0.5, snapshot.progress)
        assertEquals(3.0, snapshot.estimatedSpend)
        assertEquals("alice", snapshot.accountScope)
        // Siri's check-off never finds it.
        assertNull(AppIntentHelpers.checkOffMatches(listOf("Cheese"), snapshot.copy(isReadOnly = false)).single())
    }

    /** iOS `shoppingCountsAndLiveActivitySkipCrossedOutItemsButTheListShowsThem` (CrossOutTests.swift:723-756). */
    @Test
    fun `shopping counts and live activity skip crossed out items but the list shows them`() {
        val list = ClearList(name = "Groceries", listType = ListType.GROCERY)
        val (milk, cheese, plainBread, peas) =
            numbered(
                item("Milk", AisleCategory.DAIRY, checked = true),
                crossed(item("Cheese", AisleCategory.DAIRY)),
                item("Bread", AisleCategory.BAKERY),
                crossed(item("Peas", AisleCategory.FROZEN)),
            )
        val items = listOf(milk, cheese, plainBread, peas)

        // The list shows crossed-out rows (dimmed), in their aisles.
        val visible = ShoppingItemOrdering.visibleItems(items, emptySet())
        assertEquals(setOf(cheese.id, plainBread.id, peas.id), visible.map { it.id }.toSet())
        val preferred = listOf(AisleCategory.FROZEN, AisleCategory.DAIRY, AisleCategory.BAKERY)
        val sections = ShoppingItemOrdering.sections(items, emptySet(), preferred, ShoppingModeContent.BY_LIST_ORDER)
        assertEquals(preferred, sections.map { it.category })
        val content = ShoppingModeContent.of(list, items, storeLayout = StoreLayout("Corner Shop", preferred))
        assertEquals(preferred, content.sections.map { it.category })
        // …but the ongoing notification's focus skips them (Android's counterpart of iOS `focus`),
        val live = content.liveState()
        assertEquals("${AisleCategory.BAKERY.emoji} ${AisleCategory.BAKERY.displayName}", live.currentAisle)
        assertEquals("Bread", live.nextItem?.name)
        // and so do its aisles: dairy is done (Milk), frozen isn't one.
        assertEquals(1, ShoppingItemOrdering.completedAisles(items))
        assertEquals(1, live.aisleProgress)
        assertEquals(2, live.totalAisles)
        assertEquals(2, live.totalItems)
        val bread = plainBread.withChecked(true, null, NINE_AM)
        val shopped = listOf(milk, cheese, bread, peas)
        assertEquals(2, ShoppingItemOrdering.completedAisles(shopped))
        assertNull(ShoppingModeContent.of(list, shopped).liveState().currentAisle)
        // Shopping's "c of t", its summary and the notification's total.
        val after = ShoppingModeContent.of(list, shopped)
        assertEquals(2, after.checkedCount)
        assertEquals(2, after.totalCount)
        assertEquals(1.0, after.progress)
        assertEquals(2, ShoppingSummary.of(list, shopped).totalCount)
        assertEquals(2, ShoppingLiveStart.solo(list, after.totalCount).totalItems)
        assertTrue(cheese.isCrossedOut && !milk.isCrossedOut)
        assertTrue(SoloRow(cheese, list.id).isCrossedOut)
        // A combined row is never crossed out.
        assertFalse(CombinedItem("k", "Milk", "", 1.0, "each", AisleCategory.DAIRY, listOf(milk to list), setOf("Groceries")).isCrossedOut)
    }

    /** iOS `combinedShoppingLeavesCrossedOutItemsOut` (CrossOutTests.swift:758-790). */
    @Test
    fun `combined shopping leaves crossed out items out`() {
        val weekly = ClearList(name = "Weekly", listType = ListType.GROCERY)
        val party = ClearList(name = "Party", listType = ListType.GROCERY)
        val weeklyMilk = item("Milk", sortOrder = 0)
        val eggs = crossed(item("Eggs", sortOrder = 1))
        val partyMilk = crossed(item("Milk", sortOrder = 0))
        val cake = item("Cake", sortOrder = 1)
        val stored = mutableMapOf(weekly.id to listOf(weeklyMilk, eggs), party.id to listOf(partyMilk, cake))

        fun snapshot() = ShoppingSnapshot(listOf(weekly, party), stored.toMap())

        fun save(changed: List<ListItem>) {
            for (item in changed) stored.replaceAll { _, items -> items.map { if (it.id == item.id) item else it } }
        }

        val session = CombinedShoppingSession(listOf(weekly, party), stored.toMap())
        assertEquals(setOf("Milk", "Cake"), session.allItems(snapshot(), Locale.UK).map { it.name }.toSet())
        val milk = assertNotNull(session.allItems(snapshot(), Locale.UK).firstOrNull { it.name == "Milk" })
        assertEquals(listOf(weeklyMilk.id), milk.sources.map { it.first.id })
        assertEquals(1.0, milk.quantity)
        assertEquals(2, session.totalCount(snapshot()))
        save(session.check(milk, snapshot(), now = NINE_AM))
        val items = stored.values.flatten().associateBy { it.id }
        assertTrue(items.getValue(weeklyMilk.id).isChecked)
        assertTrue(items.getValue(partyMilk.id).isCrossedOut && !items.getValue(partyMilk.id).isChecked)
        assertEquals(1, session.checkedCount(snapshot()))
        assertFalse(session.isComplete(snapshot()))

        // Restored mid-trip: it joins; crossed out mid-trip: it leaves.
        save(listOf(eggs.withCrossOutCleared()))
        session.refreshMembership(snapshot())
        assertTrue(session.allItems(snapshot(), Locale.UK).any { it.name == "Eggs" })
        save(listOf(crossed(cake)))
        assertFalse(session.allItems(snapshot(), Locale.UK).any { it.name == "Cake" })
        // The Start Shopping sheet counts only what's still to get.
        val choices = CombineShopping.combinable(weekly.id, listOf(weekly, party), mapOf(party.key to stored.getValue(party.id)))
        assertTrue(choices.isEmpty())
    }

    /** iOS `assignmentsAndShareOutIgnoreCrossedOutItems` (CrossOutTests.swift:792-818). */
    @Test
    fun `assignments and share out ignore crossed out items`() {
        val lily = AssignablePerson("Lily", null, "#FF6B6B", isMe = true)
        val list = ClearList(name = "Chores", listType = ListType.TODO)
        val dishes = item("Dishes", sortOrder = 0).assigned(lily).withChecked(true, null, NINE_AM)
        var bins = item("Bins", sortOrder = 1).assigned(lily)
        val lawn = crossed(item("Lawn", sortOrder = 2).assigned(lily))
        var spare = crossed(item("Spare", sortOrder = 3))

        fun items() = listOf(dishes, bins, lawn, spare)
        assertEquals(1, ListAssignments.openItemsForMe(list, items(), null, "Lily"))
        assertEquals(AssigneeProgress(1, 2), ListAssignments.progress(lily.id, items()))
        assertEquals(AssigneeProgress(0, 0), ListAssignments.progress(null, items()))
        assertEquals(1 to 2, ListDetail.progress(lily.id, items()))
        bins = bins.withChecked(true, null, NINE_AM)
        assertEquals(setOf(lily.id), ListAssignments.finished(listOf(lily), items()))
        // The people filter's "Everyone" counts open items.
        assertEquals(0, (PeopleFilterChip.of(listOf(lily), items(), isChores = true).first() as PeopleFilterChip.Everyone).open)
        // Share Out divides only what's still to get.
        bins = bins.withChecked(false, null, NINE_AM)
        assertEquals(listOf(bins.id), ShareOut.of(items(), listOf(lily)).openItems.map { it.id })
        spare = spare.withCrossOutCleared()
        assertEquals(
            setOf(bins.id, spare.id),
            ShareOut
                .of(items(), listOf(lily))
                .openItems
                .map { it.id }
                .toSet(),
        )
    }

    /** iOS `dueRemindersSkipCrossedOutItems` (CrossOutTests.swift:820-830), with the list reminder's count. */
    @Test
    fun `due reminders skip crossed out items`() {
        val list = ClearList(name = "Chores", listType = ListType.TODO)
        val bins = ListItem(name = "Bins", dueDate = NINE_AM)
        assertTrue(ListNotifications.remindsHere(bins, list, null))
        val crossedBins = crossed(bins)
        assertFalse(ListNotifications.remindsHere(crossedBins, list, null))
        assertTrue(ListNotifications.remindsHere(crossedBins.withCrossOutCleared(), list, null))
        // The list's own reminder doesn't nag about crossed-out items (iOS `NotificationService.scheduleReminder` counts `uncheckedCount`, the open items).
        val reminding = list.copy(reminderEnabled = true, reminderDate = NINE_AM.plusSeconds(3_600))
        assertNull(ListNotifications.reminder(reminding, listOf(crossedBins, item("Done", checked = true)), NINE_AM))
        val (notice, _) = assertNotNull(ListNotifications.reminder(reminding, listOf(crossedBins, item("Mop")), NINE_AM))
        assertEquals("1 item still to collect. Check you have everything.", notice.body)
    }

    /** iOS `exportMarksCrossedOutItems` (CrossOutTests.swift:832-852). */
    @Test
    fun `export marks crossed out items`() {
        val list = ClearList(name = "Groceries", emoji = "🛒", listType = ListType.GROCERY)
        val milk = ListItem(name = "Milk", emoji = "🥛", quantity = 2.0, unit = "L", sortOrder = 0)
        val cheese = crossed(ListItem(name = "Cheese", emoji = "🧀", sortOrder = 1))
        val bread = ListItem(name = "Bread", emoji = "🍞", sortOrder = 2).withChecked(true, null, NINE_AM)
        val text = ListsTextExport.text(listOf(list to listOf(milk, cheese, bread)), Locale.UK)
        val lines = text.split("\n")
        val milkLine = lines.indexOfFirst { it.startsWith("☐ 🥛 Milk (") }
        assertTrue(milkLine >= 0, text)
        // In place among the items to get (a single "each" shows no amount), then what's collected.
        assertEquals("✗ 🧀 Cheese", lines[milkLine + 1])
        assertEquals("☑ 🍞 Bread", lines[milkLine + 2])
        assertFalse("☐ 🧀 Cheese" in text)
        val more = ListsTextExport.text(listOf(list to listOf(milk, cheese.copy(quantity = 3.0), bread)), Locale.UK)
        assertTrue("✗ 🧀 Cheese (3 each)" in more, more)
    }

    /** iOS `aiExportLeavesCrossedOutItemsOut` (CrossOutTests.swift:854-865). */
    @Test
    fun `ai export leaves crossed out items out`() {
        val list = ClearList(name = "Groceries", listType = ListType.GROCERY)
        val items = listOf(item("Apples"), item("Bread", checked = true), crossed(item("Cheese")))
        val export =
            AiExport
                .blob(listOf(list to items), null, NINE_AM)
                .getValue("lists")
                .jsonArray
                .single()
                .jsonObject
        assertEquals(2, export.getValue("totalItems").jsonPrimitive.int)
        assertEquals(1, export.getValue("checkedItems").jsonPrimitive.int)
        assertEquals(
            setOf("Apples", "Bread"),
            export
                .getValue("items")
                .jsonArray
                .map {
                    it.jsonObject
                        .getValue("name")
                        .jsonPrimitive.content
                }.toSet(),
        )
    }

    /** Design §7: Home's list cards and "N to get", the archive summary, and the list header count only what counts. */
    @Test
    fun `home and the archive count only what counts`() {
        val list = ClearList(name = "Groceries", listType = ListType.GROCERY)
        val items = listOf(item("Apples", price = 1.0), item("Bread", checked = true), crossed(item("Cheese", price = 4.0)))
        val stats = ListStats(items, null)
        val row = HomeRowSummary.of(list, stats, yours = 0, otherMember = null)
        assertEquals(2, row.total)
        assertEquals(1, row.checked)
        assertEquals("2 items · 1 collected · £1.00 estimated", ArchivedListDetail.summary(stats, "GBP", Locale.UK))
        // An archive holding only crossed-out items still has a summary (it isn't empty).
        assertEquals("0 items · 0 collected", ArchivedListDetail.summary(ListStats(listOf(crossed(item("Hat"))), null), "GBP", Locale.UK))
    }

    private companion object {
        /** 2026-11-07T09:00:00Z. */
        val NINE_AM: Instant = Instant.ofEpochSecond(1_794_042_000)
    }
}
