package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.WidgetSnapshots
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.wear.WatchPayload
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * iOS `CrossOutCountsTests.widgetSnapshotsLeaveCrossedOutItemsOut` (ios/ClearlistTests/CrossOutTests.swift:704-721), the
 * watch's part: the Wear OS data layer is sent the widget's snapshot ([WatchCompanion.watchSnapshot]), so crossed-out items
 * never reach the watch, at any of the payload's sizes (decision D3). The snapshot itself is `CrossOutLogicTest`'s.
 */
class CrossOutCompanionsTest {
    @Test
    fun `the watch never sees a crossed-out item`() {
        val at = Instant.parse("2026-11-07T09:00:00Z")
        val list = ClearList(name = "Groceries", listType = ListType.GROCERY)
        val items =
            listOf(
                ListItem(name = "Apples", sortOrder = 0),
                ListItem(name = "Bread", sortOrder = 1, isChecked = true),
                ListItem(name = "Cheese", sortOrder = 2).withCrossedOut(true, null, at),
            )
        val data = WidgetSnapshots.of(listOf(list), mapOf(list.key to items), emptyMap(), "alice", list.id.toString())
        val watch = data.lists.map(WatchCompanion::watchSnapshot)
        assertEquals(listOf("Apples", "Bread"), watch.single().items.map { it.name })
        assertEquals(1, watch.single().checkedCount)
        assertEquals(1, watch.single().uncheckedCount)
        val levels = WatchPayload.candidates(watch, data.groceryId)
        assertTrue(levels.isNotEmpty())
        assertTrue(levels.all { lists -> lists.all { snapshot -> snapshot.items.none { it.name == "Cheese" } } })
    }
}
