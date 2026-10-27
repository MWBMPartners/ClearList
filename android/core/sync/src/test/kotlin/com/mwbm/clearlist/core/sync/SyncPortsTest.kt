package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** Exact ports of iOS sync tests whose rules span several Kotlin types (SYNC_SPEC §9.3, §9.12). */
class SyncPortsTest {
    /** iOS Cycle1SyncEngineTests.nonFiniteLocalValuesCannotStopTheJournalPersisting. */
    @Test
    fun `non-finite local values cannot stop the journal persisting`() {
        val item = ListItem(name = "Milk", quantity = Double.NaN, estimatedPrice = Double.POSITIVE_INFINITY)
        val fields = SyncedItemFields.from(item.fitServerBounds())
        assertEquals(1.0, fields.quantity)
        assertNull(fields.price)
        // NaN no longer makes every comparison an "edit".
        assertEquals(fields, SyncedItemFields.from(item.fitServerBounds()))

        val journal = OfflineItemJournal()
        journal.record(item.id, UUID.randomUUID(), fields, baseline = null)
        val restored =
            SyncJson.decodeFromString(
                OfflineItemJournal.serializer(),
                SyncJson.encodeToString(OfflineItemJournal.serializer(), journal),
            )
        assertEquals(1.0, restored.entry(item.id)?.fields?.quantity)

        val list = ClearList(name = "Groceries", budget = Double.NEGATIVE_INFINITY)
        val metadata = ListMetadataJournal()
        metadata.record(SyncedListMetadata.from(list), list.id)
        val restoredMetadata =
            SyncJson.decodeFromString(ListMetadataJournal.serializer(), SyncJson.encodeToString(ListMetadataJournal.serializer(), metadata))
        assertNull(restoredMetadata.pending[list.id.toString()]?.fields?.budget)
    }

    /** iOS AccountLifecycleTests.sameRemoteIDsRemainSeparateAcrossSavedAccountCopies (the visibility and backup rules; Room keys copies by (scope, id)). */
    @Test
    fun `same remote ids remain separate across saved account copies`() {
        val remoteId = UUID.randomUUID()
        val a = ClearList(id = remoteId, name = "A private collaboration", isSharedRemotely = true, sharedAccountScope = "a")
        val b = ClearList(id = remoteId, name = "B collaboration", isSharedRemotely = true, sharedAccountScope = "b")
        val personalA = ClearList(name = "Device and iCloud personal", backupAccountScope = "a")
        val personalB = ClearList(name = "B backup", backupAccountScope = "b")
        val unknown = ClearList(name = "Unassigned", backupAccountScope = ClearList.UNASSIGNED_SCOPE)
        val legacy = ClearList(name = "Unknown legacy shared", isSharedRemotely = true, sharedAccountScope = null)
        val all = listOf(a, b, personalA, personalB, unknown, legacy)
        assertEquals(2, all.count { it.id == remoteId })
        assertEquals(
            listOf("B backup", "B collaboration", "Device and iCloud personal", "Unassigned").sorted(),
            all.filter { it.isVisible("b") }.map { it.name }.sorted(),
        )
        assertEquals(listOf("B backup"), all.filter { it.isEligibleForBackup("b") }.map { it.name })
        assertEquals(3, all.count { it.isVisible("guest") })
        assertFalse(legacy.isVisible("a"))
    }

    /** iOS ListAssignmentsTests.remoteRowsReadTheAssigneeAndOlderServersSendNone. */
    @Test
    fun `remote rows read the assignee and older servers send none`() {
        val base =
            """"id":"${UUID.randomUUID()}","list_id":"${UUID.randomUUID()}","name":"Cake","emoji":"🎂","quantity":1,""" +
                """"unit":"each","category":"bakery","sort_order":0,"is_checked":false,"updated_at":"2026-10-17T09:00:00Z""""
        val remote = SyncJson.decodeFromString<RemoteListItem>("{$base,\"assignee_id\":\"A-ID\",\"assignee_name\":\"Olive\"}")
        val fields = SyncedItemFields.from(remote, ListItem(name = "Cake"))
        assertEquals("a-id", fields.assigneeId)
        assertEquals("Olive", fields.assigneeName)
        val legacy = SyncJson.decodeFromString<RemoteListItem>("{$base}")
        assertNull(legacy.assigneeId)
        assertNull(legacy.assigneeName)
    }
}
