package com.mwbm.clearlist.core.wear

import kotlin.test.Test
import kotlin.test.assertEquals

/** What the Tile shows for the lists the watch has. */
class WatchTileTest {
    private fun item(
        name: String,
        checked: Boolean = false,
    ) = WatchItemSnapshot(name, name, "", 1.0, "each", checked)

    private fun list(
        id: String,
        vararg items: WatchItemSnapshot,
        pinned: Boolean = false,
    ) = WatchListSnapshot(
        id,
        id.replaceFirstChar {
            it.uppercase()
        },
        "🛒",
        "#34C759",
        pinned,
        items = items.toList(),
        accountScope = "a",
        isReadOnly = false,
    )

    @Test
    fun `the featured list's count and its next items still to get, in its order`() {
        val groceries = list("groceries", item("Milk"), item("Bread", checked = true), item("Eggs"), item("Tea"), item("Jam"), item("Ham"))
        assertEquals(
            WatchTile.Progress(
                "groceries",
                "🛒",
                "Groceries",
                "#34C759",
                checked = 1,
                total = 6,
                next = listOf("Milk", "Eggs", "Tea"),
                more = 2,
            ),
            WatchTile.of(WatchState(lists = listOf(list("other", item("X")), groceries), groceryListId = "groceries")),
        )
        // No grocery list: the first pinned, else the first, as Home features it.
        assertEquals("other", (WatchTile.of(WatchState(lists = listOf(list("other", item("X")), groceries))) as WatchTile.Progress).listId)
        assertEquals(
            "groceries",
            (WatchTile.of(WatchState(lists = listOf(list("other"), groceries.copy(isPinned = true)))) as WatchTile.Progress).listId,
        )
    }

    @Test
    fun `every item ticked is All Done, an empty list is none of none, and no lists is the phone's prompt`() {
        assertEquals(
            WatchTile.AllDone("groceries", "🛒", "Groceries", "#34C759"),
            WatchTile.of(WatchState(lists = listOf(list("groceries", item("Milk", checked = true))), groceryListId = "groceries")),
        )
        assertEquals(
            WatchTile.Progress("packing", "🛒", "Packing", "#34C759", 0, 0, emptyList(), 0),
            WatchTile.of(WatchState(lists = listOf(list("packing")))),
        )
        assertEquals(WatchTile.NoLists, WatchTile.of(WatchState()))
    }
}
