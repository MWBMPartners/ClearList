package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Start Shopping sheet's lists (iOS `CombineShoppingSheet`'s `combinableLists` and `selectedLists`) and combined
 * shopping mode's content (iOS `CombinedShoppingModeView`'s derived data: the sections, the collected rows, the
 * counts, `clearsCollected` and what the ongoing notification shows).
 */
class CombinedShoppingTest {
    private val t0: Instant = Instant.parse("2026-10-28T09:00:00Z")

    private fun list(
        name: String,
        type: ListType = ListType.GROCERY,
        minutesAgo: Long = 0,
        role: ShareRole? = null,
        permanent: Boolean = false,
    ) = ClearList(
        name = name,
        listType = type,
        emoji = if (name == "Groceries") "🛒" else "🎉",
        accentColorHex = if (name == "Groceries") "#34C759" else "#AF52DE",
        isSharedRemotely = role != null,
        shareRole = role,
        isPermanent = permanent,
        updatedAt = t0.minusSeconds(minutesAgo * 60),
    )

    private fun item(
        name: String,
        category: AisleCategory,
        checked: Boolean = false,
        unit: String = "each",
    ) = ListItem(name = name, category = category, unit = unit, isChecked = checked, checkedAt = if (checked) t0 else null)

    private val groceries = list("Groceries")
    private val party = list("Party", minutesAgo = 30)
    private val groceryItems = listOf(item("Milk", AisleCategory.DAIRY), item("Sourdough", AisleCategory.BAKERY, checked = true))
    private val partyItems =
        listOf(item("Milk", AisleCategory.DAIRY), item("Crisps", AisleCategory.SNACKS), item("Lemonade", AisleCategory.BEVERAGES))

    private fun snapshot(vararg lists: Pair<ClearList, List<ListItem>>) =
        ShoppingSnapshot(
            lists.map { it.first },
            lists.associate {
                it.first.id to
                    it.second
            },
        )

    // The sheet

    @Test
    fun `Combine With offers the other grocery lists this user can edit with something to get, newest first`() {
        val older = list("Weekly", minutesAgo = 90)
        val todo = list("Chores", ListType.TODO, minutesAgo = 5)
        val viewing = list("Their party", minutesAgo = 1, role = ShareRole.VIEWER)
        val editing = list("Flat", minutesAgo = 60, role = ShareRole.EDITOR)
        val done = list("Done", minutesAgo = 2)
        val all = listOf(groceries, older, todo, viewing, editing, done, party)
        val items =
            mapOf(
                groceries.key to groceryItems,
                older.key to listOf(item("Tea", AisleCategory.BEVERAGES), item("Rice", AisleCategory.CANNED_PANTRY)),
                todo.key to listOf(item("Hoover", AisleCategory.OTHER)),
                viewing.key to listOf(item("Cake", AisleCategory.BAKERY)),
                editing.key to listOf(item("Bin bags", AisleCategory.HOUSEHOLD)),
                done.key to listOf(item("Jam", AisleCategory.CANNED_PANTRY, checked = true)),
                party.key to partyItems,
            )

        val offered = CombineShopping.combinable(groceries.id, all, items)

        assertEquals(listOf("Party", "Flat", "Weekly"), offered.map { it.list.name })
        assertEquals(listOf(3, 1, 2), offered.map { it.uncheckedCount })
    }

    @Test
    fun `the lists a shop takes keep the current list first, in the sheet's order, and never a view-only one`() {
        val weekly = list("Weekly", minutesAgo = 90)
        val combinable = listOf(ShoppingChoice(party, 3), ShoppingChoice(weekly, 2))
        val primary = ShoppingChoice(groceries, 1)

        assertEquals(listOf(groceries), CombineShopping.selected(primary, combinable, setOf(groceries.id)).map { it.list })
        assertEquals(
            listOf(groceries, party, weekly),
            CombineShopping.selected(primary, combinable, setOf(weekly.id, party.id, groceries.id)).map { it.list },
        )
        // A list deselected or gone from the sheet drops out; a viewer's current list never takes part.
        assertEquals(
            listOf(
                groceries,
                weekly,
            ),
            CombineShopping.selected(primary, combinable.drop(1), setOf(groceries.id, party.id, weekly.id)).map {
                it.list
            },
        )
        val viewer = ShoppingChoice(list("Theirs", role = ShareRole.VIEWER), 2)
        assertEquals(listOf(party), CombineShopping.selected(viewer, combinable, setOf(viewer.list.id, party.id)).map { it.list })
    }

    // Combined shopping mode

    @Test
    fun `merged rows follow the default aisle order, by name within an aisle, with their sources named`() {
        val snap = snapshot(groceries to groceryItems, party to partyItems)
        val session = CombinedShoppingSession(snap.lists, snap.items)

        val content = CombinedShoppingContent.of(session, snap, locale = Locale.UK)!!

        assertEquals(
            listOf(
                AisleCategory.DAIRY to listOf("Milk"),
                AisleCategory.SNACKS to listOf("Crisps"),
                AisleCategory.BEVERAGES to listOf("Lemonade"),
            ),
            content.sections.map { section -> section.category to section.items.map { it.name } },
        )
        val milk = content.sections[0].items.single()
        assertEquals("Groceries, Party", milk.shoppingSubtitle)
        assertEquals("2 each", milk.quantityText(Locale.UK))
        assertNull(
            content.sections[2]
                .items
                .single()
                .shoppingSubtitle,
        )
        // Sourdough was collected before the shop: it isn't part of it.
        assertEquals(0 to 3, content.checkedCount to content.totalCount)
        assertEquals("🛒", content.displayEmoji)
        assertEquals("#34C759", content.accentColorHex)
        assertNull(content.singleListName)
        assertFalse(content.clearsCollected)
    }

    @Test
    fun `a confident route for the primary list's store orders the aisles`() {
        val snap = snapshot(groceries to groceryItems, party to partyItems)
        val session = CombinedShoppingSession(snap.lists, snap.items)
        val route = LearnedStoreLayout("groceries", listOf("beverages", "snacks", "dairy"), 0.9, 3, t0)
        val unsure = route.copy(confidence = 0.2)

        assertEquals(
            listOf(AisleCategory.BEVERAGES, AisleCategory.SNACKS, AisleCategory.DAIRY),
            CombinedShoppingContent.of(session, snap, learned = route)!!.sections.map { it.category },
        )
        assertEquals(
            listOf(AisleCategory.DAIRY, AisleCategory.SNACKS, AisleCategory.BEVERAGES),
            CombinedShoppingContent.of(session, snap, learned = unsure)!!.sections.map { it.category },
        )
    }

    @Test
    fun `a collected row leaves the aisles unless it's still flashing, and joins the collected rows`() {
        var snap = snapshot(groceries to groceryItems, party to partyItems)
        val session = CombinedShoppingSession(snap.lists, snap.items)
        val crisps = session.allItems(snap).first { it.name == "Crisps" }
        val ticked = session.check(crisps, snap).associateBy { it.id }
        snap = snapshot(groceries to groceryItems, party to partyItems.map { ticked[it.id] ?: it })

        val flashing = CombinedShoppingContent.of(session, snap, flashing = setOf(crisps.id))!!
        assertTrue("Crisps" in flashing.sections.flatMap { section -> section.items.map { it.name } })
        assertEquals(listOf("Crisps"), flashing.collected.map { it.name })

        val settled = CombinedShoppingContent.of(session, snap)!!
        assertEquals(listOf(AisleCategory.DAIRY, AisleCategory.BEVERAGES), settled.sections.map { it.category })
        assertEquals(1 to 3, settled.checkedCount to settled.totalCount)
        assertEquals(1.0 / 3, settled.progress, 1e-9)
    }

    @Test
    fun `Finish clears a permanent list only once something on it is collected, and one list left goes by its name`() {
        val weekly = groceries.copy(isPermanent = true)
        val fresh = snapshot(weekly to groceryItems.take(1), party to partyItems)
        val session = CombinedShoppingSession(fresh.lists, fresh.items)
        assertFalse(CombinedShoppingContent.of(session, fresh)!!.clearsCollected)
        // Collected before the shop still counts: Finish clears everything collected on a permanent list.
        val earlier = snapshot(weekly to groceryItems, party to partyItems)
        assertTrue(CombinedShoppingContent.of(CombinedShoppingSession(earlier.lists, earlier.items), earlier)!!.clearsCollected)

        val partyGone = snapshot(weekly to groceryItems.take(1))
        val alone = CombinedShoppingContent.of(session, partyGone)!!
        assertEquals("Groceries", alone.singleListName)
        assertEquals(listOf("Milk"), alone.rows.map { it.name })
        assertNull(alone.rows.single().shoppingSubtitle)

        assertNull(CombinedShoppingContent.of(session, snapshot()))
    }

    @Test
    fun `the ongoing notification shows the first aisle still to get, its rows pointing at a source to tick`() {
        var snap = snapshot(groceries to groceryItems, party to partyItems)
        val session = CombinedShoppingSession(snap.lists, snap.items)
        val start = CombinedShoppingContent.of(session, snap)!!.liveState()
        assertEquals("${AisleCategory.DAIRY.emoji} ${AisleCategory.DAIRY.displayName}", start.currentAisle)
        val milkRow = start.currentAisleItems!!.single()
        assertEquals("Milk", milkRow.name)
        assertEquals(groceries.id.toString().uppercase(), milkRow.listId)
        assertEquals(3, start.totalItems)
        assertEquals(3, start.totalAisles)

        // Milk ticked on both lists: the notification moves on at once, even while the row flashes on screen.
        val milk = session.allItems(snap).first { it.name == "Milk" }
        val ticked = session.check(milk, snap).associateBy { it.id }
        snap = snapshot(groceries to groceryItems.map { ticked[it.id] ?: it }, party to partyItems.map { ticked[it.id] ?: it })
        val moved = CombinedShoppingContent.of(session, snap, flashing = setOf(milk.id))!!.liveState()
        assertEquals(1, moved.checkedCount)
        assertEquals(1, moved.aisleProgress)
        assertEquals(listOf("Crisps"), moved.currentAisleItems?.map { it.name })
        assertEquals(party.id.toString().uppercase(), moved.currentAisleItems?.single()?.listId)
    }
}
