package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.ListActivityRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The activity feed's ownership rows (client spec §5; iOS `ActivityEntryTests`/`CollaborationTests`, under the same names): the actor's
 * name shows apart, then the phrase the server's `owner_changed` and `became_owner` rows read as.
 */
class ActivityEntryTests {
    private fun row(
        action: String,
        user: String,
        target: String? = null,
    ) = ListActivityRow("a", "00000000-0000-0000-0000-000000000001", user, action, null, null, "2026-12-17T10:00:00Z", target)

    @Test
    fun ownerChangedReadsMadeTargetTheOwner() {
        val entry = assertNotNull(ActivityEntry.from(row("owner_changed", "Olive", "Ada")))
        assertEquals("Olive", entry.collaboratorName)
        assertEquals(ActivityEntry.Kind.OwnerChanged("Ada"), entry.kind)
        assertEquals("made Ada the owner", entry.description)
        // A row naming nobody still reads.
        assertEquals("made someone the owner", ActivityEntry.from(row("owner_changed", "Olive"))?.description)
    }

    @Test
    fun becameOwnerReadsIsNowTheOwner() {
        val entry = assertNotNull(ActivityEntry.from(row("became_owner", "Ada")))
        assertEquals("Ada", entry.collaboratorName)
        assertEquals(ActivityEntry.Kind.BecameOwner, entry.kind)
        assertEquals("is now the owner", entry.description)
        // The owner's leave writes `left` just before it.
        assertEquals("left the list", ActivityEntry.from(row("left", "Olive"))?.description)
    }

    @Test
    fun unknownActionsStillDropped() {
        assertNull(ActivityEntry.from(row("transferred", "Olive", "Ada")))
        assertNull(ActivityEntry.from(row("", "Olive")))
    }

    private fun <T : Any> assertNotNull(value: T?): T = value ?: error("expected a feed row")
}
