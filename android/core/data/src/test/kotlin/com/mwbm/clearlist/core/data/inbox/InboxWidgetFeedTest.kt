package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.InboxWidgetModel
import com.mwbm.clearlist.core.featureslogic.WidgetInboxSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The Smart Inbox widget's one fact (docs/widgets/DESIGN.md §5.5, W26): the toolbar badge's count, and whether the toolbar icon
 * shows. Nothing of what is in the inbox reaches it.
 */
class InboxWidgetFeedTest {
    private fun state(
        unresolved: Int,
        rows: Int = unresolved,
    ) = InboxStoreState(rows = List(rows) { InboxRow(id = "row-$it") }, unresolvedCount = unresolved)

    @Test
    fun `the count is the badge's and the inbox is on once smart filing is`() {
        assertEquals(WidgetInboxSnapshot(3, true), InboxWidgetFeed.snapshot(smartFiling = true, state = state(3)))
        assertEquals(WidgetInboxSnapshot(0, true), InboxWidgetFeed.snapshot(smartFiling = true, state = state(0, rows = 0)))
    }

    @Test
    fun `an account that never turned it on and has nothing in it has no inbox`() {
        assertEquals(WidgetInboxSnapshot(0, false), InboxWidgetFeed.snapshot(smartFiling = false, state = state(0, rows = 0)))
        assertEquals("Smart Inbox is off", InboxWidgetModel.text(InboxWidgetFeed.snapshot(false, state(0, rows = 0))))
    }

    @Test
    fun `an inbox that holds something stays reachable with smart filing off`() {
        assertEquals(WidgetInboxSnapshot(2, true), InboxWidgetFeed.snapshot(smartFiling = false, state = state(2)))
    }

    @Test
    fun `a negative count is none`() {
        assertEquals(0, InboxWidgetFeed.snapshot(true, InboxStoreState(unresolvedCount = -4)).count)
    }
}
