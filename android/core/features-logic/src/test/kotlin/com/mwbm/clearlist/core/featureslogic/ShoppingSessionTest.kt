package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS CombinedSessionTests, LiveActivityPresentationTests,
 * ExtensionItemMutationTests, Round2CompanionTests' live-update taps,
 * Round2ShoppingTests' merged-row and aisle-progress tests, Cycle2's
 * shopping-row tests and Cycle1CompanionTests' companion attribution.
 */
class ShoppingSessionTest {
    /** The lists and items as Room would hold them; tests change them as collaborators would. */
    private class World {
        val lists = mutableListOf<ClearList>()
        val items = mutableMapOf<UUID, MutableList<ListItem>>()

        fun list(
            name: String,
            role: ShareRole? = null,
        ): ClearList {
            val list = ClearList(name = name, isSharedRemotely = role != null, shareRole = role, updatedAt = Instant.EPOCH)
            lists += list
            items[list.id] = mutableListOf()
            return list
        }

        fun add(
            name: String,
            to: ClearList,
            quantity: Double = 1.0,
            unit: String = "each",
            checked: Boolean = false,
        ): ListItem {
            val item = ListItem(name = name, quantity = quantity, unit = unit, isChecked = checked)
            items.getValue(to.id) += item
            return item
        }

        fun item(id: UUID) = items.values.flatten().first { it.id == id }

        fun save(changed: List<ListItem>) =
            changed.forEach { item ->
                items.values.forEach { list -> list.replaceAll { if (it.id == item.id) item else it } }
            }

        fun set(
            id: UUID,
            checked: Boolean,
        ) = save(listOf(item(id).withChecked(checked, null, Instant.EPOCH)))

        fun update(list: ClearList) = lists.replaceAll { if (it.id == list.id) list else it }

        fun delete(item: ListItem) = items.values.forEach { list -> list.removeAll { it.id == item.id } }

        val snapshot get() = ShoppingSnapshot(lists.toList(), items.mapValues { it.value.toList() })
    }

    private val world = World()

    private fun session(vararg lists: ClearList) = CombinedShoppingSession(lists.toList(), world.snapshot.items)

    // Combined sessions

    @Test
    fun `viewer lists cannot enter a combined session`() {
        val editable = world.list("Mine")
        val viewer = world.list("Shared", ShareRole.VIEWER)
        world.add("Milk", editable)
        val sharedMilk = world.add("Milk", viewer)
        val session = session(editable, viewer)
        val merged = session.allItems(world.snapshot).first()
        world.save(session.check(merged, world.snapshot))
        assertEquals(listOf(editable.id), session.sourceLists(world.snapshot).map { it.id })
        assertEquals(1, merged.sources.size)
        assertFalse(world.item(sharedMilk.id).isChecked)
    }

    @Test
    fun `losing edit access during a session prevents changes`() {
        val list = world.list("Shared", ShareRole.EDITOR)
        val milk = world.add("Milk", list)
        val session = session(list)
        val merged = session.allItems(world.snapshot).first()
        world.update(list.copy(shareRole = ShareRole.VIEWER))
        assertTrue(session.check(merged, world.snapshot).isEmpty())
        assertFalse(world.item(milk.id).isChecked)
        assertEquals(0, session.checkedCount(world.snapshot))
        world.set(milk.id, true)
        assertTrue(session.uncheck(merged, world.snapshot).isEmpty())
        assertTrue(world.item(milk.id).isChecked)
    }

    @Test
    fun `combined progress reflects a remote check and uncheck`() {
        val list = world.list("Shared")
        val milk = world.add("Milk", list)
        val session = session(list)
        world.save(session.check(session.allItems(world.snapshot).first(), world.snapshot))
        world.set(milk.id, false)
        assertEquals(0, session.checkedCount(world.snapshot))
        assertFalse(session.allItems(world.snapshot)[0].isChecked)
        world.set(milk.id, true)
        assertEquals(1, session.checkedCount(world.snapshot))
    }

    @Test
    fun `merge combines the same name and unit by quantity`() {
        val weekly = world.list("Weekly")
        val party = world.list("Party")
        world.add("Milk", weekly, quantity = 1.0)
        world.add("milk", party, quantity = 2.0) // case-insensitive match
        val merged = session(weekly, party).allItems(world.snapshot).single()
        assertEquals(3.0, merged.quantity)
        assertEquals(2, merged.sources.size)
        assertEquals(setOf("Weekly", "Party"), merged.sourceListNames)
    }

    @Test
    fun `merge keeps different units as separate entries`() {
        val a = world.list("A")
        val b = world.list("B")
        world.add("Flour", a, quantity = 500.0, unit = "g")
        world.add("Flour", b, quantity = 1.0, unit = "bag")
        assertEquals(2, session(a, b).allItems(world.snapshot).size)
    }

    @Test
    fun `merge excludes already checked items`() {
        val list = world.list("Weekly")
        world.add("Milk", list, checked = true)
        world.add("Bread", list)
        val session = session(list)
        assertEquals(listOf("Bread"), session.allItems(world.snapshot).map { it.name })
        assertEquals(1, session.totalCount(world.snapshot))
    }

    @Test
    fun `check item propagates to all source items`() {
        val weekly = world.list("Weekly")
        val party = world.list("Party")
        val milkA = world.add("Milk", weekly)
        val milkB = world.add("Milk", party)
        val session = session(weekly, party)
        val now = Instant.parse("2026-10-27T12:00:00Z")
        val changed = session.check(session.allItems(world.snapshot).first(), world.snapshot, userName = "Xavi", now = now)
        assertEquals(setOf(milkA.id, milkB.id), changed.map { it.id }.toSet())
        world.save(changed)
        assertTrue(world.item(milkA.id).isChecked && world.item(milkB.id).isChecked)
        assertEquals("Xavi", world.item(milkA.id).checkedBy)
        assertEquals(now, world.item(milkA.id).checkedAt)
        assertEquals(1, session.checkedCount(world.snapshot))
        assertTrue(session.isComplete(world.snapshot))
        // Ticking again changes nothing.
        assertTrue(session.check(session.allItems(world.snapshot).first(), world.snapshot).isEmpty())
    }

    @Test
    fun `uncheck item reverts all source items`() {
        val list = world.list("Weekly")
        val milk = world.add("Milk", list)
        val session = session(list)
        world.save(session.check(session.allItems(world.snapshot).first(), world.snapshot))
        assertTrue(world.item(milk.id).isChecked)
        world.save(session.uncheck(session.allItems(world.snapshot).first(), world.snapshot))
        assertFalse(world.item(milk.id).isChecked)
        assertNull(world.item(milk.id).checkedBy)
        assertEquals(0, session.checkedCount(world.snapshot))
    }

    @Test
    fun `display name, emoji and colour reflect the source lists`() {
        val a = world.list("Solo")
        assertEquals("Solo", session(a).displayName(world.snapshot))
        val b = world.list("Other")
        val both = session(a, b)
        assertEquals("2 lists combined", both.displayName(world.snapshot))
        assertEquals(a.emoji, both.displayEmoji(world.snapshot))
        world.lists.clear()
        assertEquals("🛒", both.displayEmoji(world.snapshot))
        assertEquals("#007AFF", both.accentColorHex(world.snapshot))
        assertEquals(0.0, both.progress(world.snapshot))
    }

    @Test
    fun `added items join a live session without losing collected progress`() {
        val list = world.list("Shop")
        world.add("Milk", list)
        val session = session(list)
        val milk = session.allItems(world.snapshot).first()
        world.save(session.check(milk, world.snapshot))
        val bread = world.add("Bread", list)
        session.refreshMembership(world.snapshot)
        assertEquals(2, session.totalCount(world.snapshot))
        assertEquals(1, session.checkedCount(world.snapshot))
        world.set(bread.id, true)
        assertEquals(2, session.checkedCount(world.snapshot))
        world.set(bread.id, false)
        assertEquals(1, session.checkedCount(world.snapshot))
        assertEquals(milk.id, session.allItems(world.snapshot).first { it.name == "Milk" }.id)
    }

    @Test
    fun `a deleted source is removed and the merged quantity and identity stay correct`() {
        val a = world.list("A")
        val b = world.list("B")
        val first = world.add("Milk", a, quantity = 2.0)
        world.add("milk", b, quantity = 3.0)
        val session = session(a, b)
        val id = session.allItems(world.snapshot).first().id
        world.delete(first)
        session.refreshMembership(world.snapshot)
        val remaining = session.allItems(world.snapshot).single()
        assertEquals(3.0, remaining.quantity)
        assertEquals(1, remaining.sources.size)
        assertEquals(setOf("B"), remaining.sourceListNames)
        assertEquals(id, remaining.id)
    }

    @Test
    fun `revocation removes only that list's contributions`() {
        val mine = world.list("Mine")
        val shared = world.list("Shared", ShareRole.EDITOR)
        val ownMilk = world.add("Milk", mine)
        val sharedMilk = world.add("Milk", shared, quantity = 3.0)
        val session = session(mine, shared)
        val oldRow = session.allItems(world.snapshot).first()
        world.update(shared.copy(shareRole = ShareRole.VIEWER))
        session.refreshMembership(world.snapshot)
        assertEquals(listOf(mine.id), session.sourceLists(world.snapshot).map { it.id })
        assertEquals(1.0, session.allItems(world.snapshot).first().quantity)
        world.save(session.check(oldRow, world.snapshot))
        assertTrue(world.item(ownMilk.id).isChecked)
        assertFalse(world.item(sharedMilk.id).isChecked)
        // Back to a personal copy (stop sharing): still out of the session.
        world.update(shared.copy(shareRole = null, isSharedRemotely = false))
        session.refreshMembership(world.snapshot)
        assertEquals(listOf(mine.id), session.sourceLists(world.snapshot).map { it.id })
    }

    @Test
    fun `an item collected at the start can join after a remote uncheck and keep later progress`() {
        val list = world.list("Shop")
        val milk = world.add("Milk", list, checked = true)
        val session = session(list)
        assertTrue(session.allItems(world.snapshot).isEmpty())
        world.set(milk.id, false)
        session.refreshMembership(world.snapshot)
        assertEquals(1, session.totalCount(world.snapshot))
        world.set(milk.id, true)
        assertEquals(1, session.checkedCount(world.snapshot))
    }

    @Test
    fun `rows sort by aisle then name and an archived list leaves`() {
        val list = world.list("Weekly")
        world.items.getValue(list.id) +=
            listOf(
                ListItem(name = "bread", category = AisleCategory.BAKERY),
                ListItem(name = "Apples", category = AisleCategory.PRODUCE),
                ListItem(name = "apricots", category = AisleCategory.PRODUCE),
            )
        val session = session(list)
        assertEquals(listOf("bread", "Apples", "apricots"), session.allItems(world.snapshot).map { it.name })
        world.update(list.copy(isArchived = true))
        assertTrue(session.allItems(world.snapshot).isEmpty())
    }

    @Test
    fun `an item deleted and restored ticked stays out, like one collected before the shop`() {
        val list = world.list("Shop")
        val milk = world.add("Milk", list)
        world.add("Bread", list)
        val session = session(list)
        world.save(session.check(session.allItems(world.snapshot).first { it.name == "Milk" }, world.snapshot))
        world.delete(milk)
        session.refreshMembership(world.snapshot)
        // Undo brings the same row back, ticked: it isn't part of this shop any more.
        world.items.getValue(list.id) += milk.withChecked(true, null, Instant.EPOCH)
        session.refreshMembership(world.snapshot)
        assertEquals(listOf("Bread"), session.allItems(world.snapshot).map { it.name })
    }

    @Test
    fun `names that differ only in case sort together and keep list order`() {
        val a = world.list("A")
        world.add("Flour", a, unit = "g")
        world.add("flour", a, unit = "bag")
        world.add("FLOUR", a, unit = "kg")
        assertEquals(listOf("Flour", "flour", "FLOUR"), session(a).allItems(world.snapshot).map { it.name })
    }

    // Shopping rows

    @Test
    fun `solo rows expose notes, price and the live-update target`() {
        val list = world.list("Weekly")
        val milk = ListItem(name = "Milk", notes = "Semi-skimmed", estimatedPrice = 1.45)
        val row = SoloRow(milk, list.id)
        assertEquals("Semi-skimmed", row.shoppingSubtitle)
        assertEquals(listOf(1.45), row.basketPrices)
        assertTrue(SoloRow(ListItem(name = "Bread"), list.id).basketPrices.isEmpty())
        assertEquals(milk.id to list.id, row.liveTarget)
    }

    @Test
    fun `merged rows sum every price and name their source lists`() {
        val weekly = world.list("Weekly")
        val party = world.list("Party")
        world.items.getValue(weekly.id) += ListItem(name = "Milk", estimatedPrice = 1.00)
        world.items.getValue(party.id) += ListItem(name = "Milk", estimatedPrice = 1.20)
        world.add("Crisps", party)
        val rows = session(weekly, party).allItems(world.snapshot)
        val milk = rows.first { it.name == "Milk" }
        val crisps = rows.first { it.name == "Crisps" }
        assertEquals("Party, Weekly", milk.shoppingSubtitle)
        assertEquals(listOf(1.00, 1.20), milk.basketPrices.sorted())
        assertNull(crisps.shoppingSubtitle)
        assertTrue(crisps.basketPrices.isEmpty())
        assertEquals(party.id, crisps.liveTarget.second)
    }

    @Test
    fun `a merged row completes after one live-update tap per source`() {
        val weekly = world.list("Weekly").copy(listType = ListType.GROCERY).also(world::update)
        val party = world.list("Party").copy(listType = ListType.GROCERY).also(world::update)
        world.add("Milk", weekly)
        world.add("Milk", party)
        val session = session(weekly, party)

        fun milkRow() = session.allItems(world.snapshot).first { it.name == "Milk" }

        fun tapIsland() {
            val row = milkRow()
            val (itemId, listId) = row.liveTarget
            val (target, list) = row.sources.first { it.first.id == itemId }
            assertEquals(listId, list.id)
            val toggle = ToggleRequest(listId.toString().uppercase(), itemId.toString().uppercase(), !row.isChecked, Instant.EPOCH)
            val (updated, _) = assertNotNull(CompanionToggle.apply(toggle, target, list, null))
            world.save(listOf(updated))
        }
        tapIsland()
        assertFalse(milkRow().isChecked)
        assertEquals(1, milkRow().sources.count { it.first.isChecked })
        tapIsland()
        assertTrue(milkRow().isChecked)
        // Ticked rows untick one source per tap, the reverse way.
        tapIsland()
        assertFalse(milkRow().isChecked)
    }

    @Test
    fun `aisle progress counts only finished aisles`() {
        val rows =
            listOf(
                ListItem(name = "Milk", category = AisleCategory.DAIRY, isChecked = true),
                ListItem(name = "Cheese", category = AisleCategory.DAIRY),
                ListItem(name = "Bread", category = AisleCategory.BAKERY, isChecked = true),
                ListItem(name = "Peas", category = AisleCategory.FROZEN),
            ).map { SoloRow(it, UUID.randomUUID()) }
        assertEquals(1, ShoppingLiveState.completedAisles(rows))
        assertEquals(0, ShoppingLiveState.completedAisles(emptyList()))
    }

    @Test
    fun `the live state carries progress, basket, aisle and the first five rows`() {
        val listId = UUID.randomUUID()
        val dairy = (1..7).map { ListItem(name = "D$it", category = AisleCategory.DAIRY, estimatedPrice = 1.10, isChecked = it == 1) }
        val rows =
            dairy.map { SoloRow(it, listId) } +
                SoloRow(ListItem(name = "Peas", category = AisleCategory.FROZEN, isChecked = true, estimatedPrice = 2.0), listId)
        val state = ShoppingLiveState.of(rows, AisleCategory.DAIRY to rows.take(7))
        assertEquals(2, state.checkedCount)
        assertEquals("${AisleCategory.DAIRY.emoji} ${AisleCategory.DAIRY.displayName}", state.currentAisle)
        assertEquals(3.10, state.estimatedTotal)
        assertEquals(1, state.aisleProgress)
        assertEquals(2, state.totalAisles)
        assertEquals(8, state.totalItems)
        assertEquals(5, state.currentAisleItems?.size)
        assertEquals(dairy[0].id.toString().uppercase(), state.currentAisleItems?.first()?.id)
        // Nothing priced: no basket line.
        assertNull(ShoppingLiveState.of(listOf(SoloRow(ListItem(name = "x", isChecked = true), listId)), null).estimatedTotal)
    }

    // Companion taps

    private fun toggle(
        list: ClearList,
        item: ListItem,
        checked: Boolean,
        at: Instant = Instant.EPOCH,
        source: String? = null,
        sequence: Long? = null,
    ) = ToggleRequest(list.id.toString(), item.id.toString(), checked, at, source, sequence)

    @Test
    fun `reversed watch delivery cannot undo a newer intent`() {
        val list = world.list("Groceries")
        val item = world.add("Milk", list)
        val same = Instant.ofEpochSecond(100)
        val first = toggle(list, item, true, same, "watch", 1)
        val second = toggle(list, item, false, same, "watch", 2)
        // Message 2 arrives before the delayed message 1.
        val (afterSecond, _) = assertNotNull(CompanionToggle.apply(second, item, list, null))
        assertNull(CompanionToggle.apply(first, afterSecond, list, null))
        assertFalse(afterSecond.isChecked)
        assertNull(CompanionToggle.apply(second, afterSecond, list, null))
        assertNull(afterSecond.checkedAt)
    }

    @Test
    fun `independent sources keep their own sequence and phone edits remain usable`() {
        val list = world.list("Groceries")
        var item = world.add("Milk", list)
        item = assertNotNull(CompanionToggle.apply(toggle(list, item, true, source = "watch-a", sequence = 10), item, list, null)).first
        item = item.withChecked(false, null, Instant.EPOCH) // A phone edit doesn't reset the watch's high-water mark.
        assertFalse(item.isChecked)
        assertNull(CompanionToggle.apply(toggle(list, item, true, source = "watch-a", sequence = 9), item, list, null))
        item = assertNotNull(CompanionToggle.apply(toggle(list, item, true, source = "watch-b", sequence = 1), item, list, null)).first
        item = assertNotNull(CompanionToggle.apply(toggle(list, item, false, source = "watch-a", sequence = 11), item, list, null)).first
        assertFalse(item.isChecked)
        assertNull(CompanionToggle.apply(toggle(list, item, true, source = "", sequence = 12), item, list, null))
        assertNull(CompanionToggle.apply(toggle(list, item, true, source = "watch-c", sequence = 0), item, list, null))
    }

    @Test
    fun `a viewer cannot check off through a companion`() {
        val list = world.list("Shared", ShareRole.VIEWER)
        val item = world.add("Milk", list)
        assertNull(CompanionToggle.apply(toggle(list, item, true), item, list, "Sam"))
    }

    @Test
    fun `a toggle must match the owning list and item`() {
        val list = world.list("Groceries")
        val item = world.add("Milk", list)
        assertNull(
            CompanionToggle.apply(ToggleRequest(UUID.randomUUID().toString(), item.id.toString(), true, Instant.EPOCH), item, list, null),
        )
        assertNull(
            CompanionToggle.apply(ToggleRequest(list.id.toString(), UUID.randomUUID().toString(), true, Instant.EPOCH), item, list, null),
        )
        assertNull(CompanionToggle.apply(ToggleRequest("not-a-uuid", item.id.toString(), true, Instant.EPOCH), item, list, null))
    }

    @Test
    fun `check and uncheck keep metadata consistent`() {
        val list = world.list("Groceries")
        val item = ListItem(name = "Milk", checkedBy = "Previous shopper")
        val date = Instant.ofEpochSecond(123_456)
        val now = Instant.parse("2026-10-27T12:00:00Z")
        val (checked, touched) =
            assertNotNull(
                CompanionToggle.apply(
                    ToggleRequest(list.id.toString().lowercase(), item.id.toString().uppercase(), true, date),
                    item,
                    list,
                    null,
                    now,
                ),
            )
        assertTrue(checked.isChecked)
        assertEquals(date, checked.checkedAt)
        assertNull(checked.checkedBy)
        assertEquals(now, touched.updatedAt)
        val (unchecked, _) = assertNotNull(CompanionToggle.apply(toggle(list, checked, false, date), checked, list, null))
        assertFalse(unchecked.isChecked)
        assertNull(unchecked.checkedAt)
    }

    @Test
    fun `companion check-off on a shared list is attributed like an in-app check`() {
        val list = world.list("Shared", ShareRole.OWNER)
        val item = world.add("Milk", list)
        val (checked, _) = assertNotNull(CompanionToggle.apply(toggle(list, item, true), item, list, "Xavi"))
        assertEquals("Xavi", checked.checkedBy)
        // Not loaded yet: no placeholder name is stamped.
        assertNull(assertNotNull(CompanionToggle.apply(toggle(list, item, true), item, list, null)).first.checkedBy)
        val (unchecked, _) = assertNotNull(CompanionToggle.apply(toggle(list, checked, false), checked, list, "Xavi"))
        assertNull(unchecked.checkedBy)
        // Personal lists never show "checked by".
        val personal = list.copy(isSharedRemotely = false, shareRole = null)
        val (mine, _) = assertNotNull(CompanionToggle.apply(toggle(personal, item, true), item, personal, "Xavi"))
        assertTrue(mine.isChecked && mine.checkedBy == null)
    }

    // Live update

    private val start = ShoppingLiveStart("list", "Groceries", "🛒", 12, "#34C759", ShoppingMode.SOLO)

    private fun live(
        name: String,
        emoji: String = "🥭",
        checked: Boolean = false,
    ) = LiveItem(name, "list", name, emoji, checked)

    private fun state(
        checked: Int = 3,
        items: List<LiveItem>?,
        total: Int? = 12,
    ) = ShoppingLiveState(checkedCount = checked, currentAisle = "🍎 Produce", currentAisleItems = items, totalItems = total)

    @Test
    fun `next item is the first unchecked row`() {
        val rows = listOf(live("Apples", checked = true), live("Mango"), live("Bananas"))
        assertEquals(1, state(items = rows).nextItemIndex)
        assertEquals("Mango", state(items = rows).nextItem?.name)
        assertNull(state(items = listOf(live("Apples", checked = true), live("Mango", checked = true))).nextItem)
        assertNull(state(items = emptyList()).nextItem)
        assertNull(state(items = null).nextItemIndex)
    }

    @Test
    fun `expanded rows move along to keep the next item tappable`() {
        val rows = listOf(live("A"), live("B"), live("C"), live("D"), live("E"))
        assertEquals(listOf(0, 1, 2), state(items = rows).islandRows(3).map { it.first })
        assertEquals(listOf("A", "B"), state(items = rows.take(2)).islandRows(3).map { it.second.name })
        val ticked = listOf(live("A", checked = true), live("B", checked = true), live("C", checked = true), live("D"), live("E"))
        assertEquals(listOf(1, 2, 3), state(items = ticked).islandRows(3).map { it.first })
        assertEquals(listOf(0, 1, 2), state(items = rows.map { it.copy(isChecked = true) }).islandRows(3).map { it.first })
        assertTrue(state(items = null).islandRows(3).isEmpty())
        assertTrue(state(items = listOf(live("A"))).islandRows(0).isEmpty())
        assertTrue(state(items = listOf(live("A"))).islandRows(-1).isEmpty())
    }

    @Test
    fun `the presentation shows the next item, then done`() {
        val shown = ShoppingPresentation(start, state(items = listOf(live("Apples", "🍎", checked = true), live("Mango"))))
        assertEquals(listOf("🥭", "Mango", "Next: Mango", "3/12"), listOf(shown.emoji, shown.title, shown.headline, shown.countText))
        assertEquals("Next item: Mango, 3 of 12 collected", shown.accessibilityLabel)
        val done = ShoppingPresentation(start, state(checked = 12, items = null))
        assertTrue(done.isComplete)
        assertEquals(listOf("✅", "All collected", "All collected", "12/12"), listOf(done.emoji, done.title, done.headline, done.countText))
        assertEquals("All 12 items collected", done.accessibilityLabel)
        // One item says so in the singular, as iOS (ModelsShoppingActivity: "All 1 item collected").
        assertEquals("All 1 item collected", ShoppingPresentation(start, state(checked = 1, items = null, total = 1)).accessibilityLabel)
        val waiting = ShoppingPresentation(start, state(items = listOf(live("Mango", checked = true))))
        assertFalse(waiting.isComplete)
        assertEquals(listOf("🛒", "Groceries"), listOf(waiting.emoji, waiting.headline))
        assertEquals("Groceries, 3 of 12 collected", waiting.accessibilityLabel)
        val blank = ShoppingPresentation(start, state(items = listOf(live("Mango", " "))))
        assertEquals("🛒", blank.emoji)
        assertEquals("Mango", blank.title)
    }

    @Test
    fun `the count is clamped and prefers the live total`() {
        val over = ShoppingPresentation(start, state(checked = 15, items = null, total = 10))
        assertEquals("10/10", over.countText)
        assertEquals(1.0, over.fraction)
        val startTotal = ShoppingPresentation(start, state(checked = -2, items = null, total = null))
        assertEquals("0/12", startTotal.countText)
        assertEquals(0.0, startTotal.fraction)
        val empty = ShoppingPresentation(start, state(checked = 0, items = null, total = 0))
        assertFalse(empty.isComplete)
        assertEquals(0.0, empty.fraction)
    }

    private fun tapState(
        checked: Int,
        items: List<LiveItem>?,
    ) = ShoppingLiveState(checkedCount = checked, currentAisle = "🥛 Dairy", currentAisleItems = items)

    private fun liveDairy(
        id: String,
        checked: Boolean = false,
    ) = LiveItem(id, "list", id, "🥛", checked)

    @Test
    fun `a tapped island item flips and the count follows`() {
        val before = tapState(2, listOf(liveDairy("milk"), liveDairy("eggs", checked = true)))
        val after = assertNotNull(before.reflectingTap("milk", "list", true, 5, false))
        assertEquals(3, after.checkedCount)
        assertEquals(listOf(true, true), after.currentAisleItems?.map { it.isChecked })
        assertEquals("🥛 Dairy", after.currentAisle)
        assertEquals(2, assertNotNull(after.reflectingTap("eggs", "list", false, 5, false)).checkedCount)
        // Already shown in that state (a repeated tap): nothing changes.
        assertNull(before.reflectingTap("eggs", "list", true, 5, true))
        // The same item id in another list is a different row.
        assertNull(before.reflectingTap("milk", "other", true, 5, false))
    }

    @Test
    fun `an unshown item only moves the count of its own list`() {
        val before = tapState(1, listOf(liveDairy("milk")))
        assertNull(before.reflectingTap("bread", "list", true, 5, false))
        val counted = assertNotNull(before.reflectingTap("bread", "list", true, 5, true))
        assertEquals(2, counted.checkedCount)
        assertEquals(before.currentAisleItems, counted.currentAisleItems)
    }

    @Test
    fun `the tap count stays within zero and the total`() {
        assertEquals(5, assertNotNull(tapState(5, null).reflectingTap("x", "list", true, 5, true)).checkedCount)
        assertEquals(0, assertNotNull(tapState(0, null).reflectingTap("x", "list", false, 5, true)).checkedCount)
        assertEquals(
            Int.MAX_VALUE,
            assertNotNull(tapState(Int.MAX_VALUE, null).reflectingTap("x", "list", true, Int.MAX_VALUE, true)).checkedCount,
        )
        assertEquals(0, assertNotNull(tapState(-4, null).reflectingTap("x", "list", true, -1, true)).checkedCount)
    }
}
