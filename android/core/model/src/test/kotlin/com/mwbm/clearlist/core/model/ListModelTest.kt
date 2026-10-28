package com.mwbm.clearlist.core.model

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS ModelLogicTests' model rules (`ClearList.isSharedViewer`, `ListItem.toggleChecked`). */
class ListModelTest {
    /** iOS ModelLogicTests `sharedViewerFlagRequiresBothConditions`. */
    @Test
    fun `shared viewer flag requires both conditions`() {
        var list = ClearList(name = "Shared")
        assertFalse(list.isSharedViewer)

        list = list.copy(shareRole = ShareRole.VIEWER)
        assertFalse(list.isSharedViewer)

        list = list.copy(isSharedRemotely = true)
        assertTrue(list.isSharedViewer)

        list = list.copy(shareRole = ShareRole.EDITOR)
        assertFalse(list.isSharedViewer)

        assertTrue(list.copy(shareRole = ShareRole.REVOKED).isSharedViewer)
        assertFalse(list.copy(shareRole = ShareRole.OWNER).isSharedViewer)
    }

    /** iOS ModelLogicTests `toggleCheckedStampsAndClearsAttribution`. */
    @Test
    fun `toggle checked stamps and clears attribution`() {
        val now = Instant.parse("2026-10-28T12:00:00Z")
        val checked = ListItem(name = "Milk").withChecked(true, "Xavi", now)
        assertTrue(checked.isChecked)
        assertEquals("Xavi", checked.checkedBy)
        assertNotNull(checked.checkedAt)

        val unchecked = checked.withChecked(false, "Xavi", now)
        assertFalse(unchecked.isChecked)
        assertNull(unchecked.checkedBy)
        assertNull(unchecked.checkedAt)
    }

    @Test
    fun `a list's key is its id and the account whose copy it is`() {
        val personal = ClearList(name = "Mine")
        assertEquals(ListKey(personal.id, null), personal.key)
        val shared = personal.copy(isSharedRemotely = true, sharedAccountScope = "account-a")
        assertEquals(ListKey(personal.id, "account-a"), shared.key)
        assertNotEquals(shared.key, shared.copy(sharedAccountScope = "account-b").key)
    }
}
