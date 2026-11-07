package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS ListMetadataJournalTests, StaleSharedMetadataTests and the list parts of the row, bounds and event tests. */
class ListMetadataTest {
    private val stale = SyncedListMetadata(name = "Weekly shop", emoji = "🛒", accentColorHex = "#007AFF", budget = null)
    private val server = SyncedListMetadata(name = "Xmas shop", emoji = "🎄", accentColorHex = "#FF0000", budget = 150.0)

    private fun utc(text: String) = Instant.parse(text)

    private fun ListMetadataJournal.roundTrip() = SyncJson.decodeFromString<ListMetadataJournal>(SyncJson.encodeToString(this))

    @Test
    fun `offline rename survives restart without overwriting remote budget`() {
        var list = ClearList(name = "Groceries", budget = 20.0)
        val baseline = SyncedListMetadata.from(list)
        val journal = ListMetadataJournal()
        journal.receive(baseline, baseline, list.id)
        list = list.copy(name = "Weekend shop")
        journal.record(SyncedListMetadata.from(list), list.id)
        val restored = journal.roundTrip()
        val merged = restored.receive(baseline.copy(budget = 40.0), SyncedListMetadata.from(list), list.id)
        assertEquals("Weekend shop", merged.name)
        assertEquals(40.0, merged.budget)
        val entry = restored.pending.getValue(list.id.toString())
        assertEquals(setOf("name"), entry.fields.changes(entry.baseline).keys)
        restored.acknowledge(entry, list.id)
        assertTrue(restored.pending.isEmpty())
    }

    @Test
    fun `clearing budget writes explicit null`() {
        val list = ClearList(name = "Groceries", budget = 20.0)
        val patch = SyncedListMetadata.from(list.copy(budget = null)).changes(SyncedListMetadata.from(list))
        assertEquals(setOf("budget"), patch.keys)
        assertEquals(JsonNull, patch["budget"])
    }

    @Test
    fun `acknowledgement of older request retains a reversal`() {
        val list = ClearList(name = "Groceries")
        val baseline = SyncedListMetadata.from(list)
        val journal = ListMetadataJournal()
        journal.receive(baseline, baseline, list.id)
        journal.record(SyncedListMetadata.from(list.copy(name = "Weekend shop")), list.id)
        val sent = journal.pending.getValue(list.id.toString())
        journal.record(baseline, list.id)
        journal.acknowledge(sent, list.id)
        val reversal = journal.pending.getValue(list.id.toString())
        assertEquals(JsonPrimitive("Groceries"), reversal.fields.changes(reversal.baseline)["name"])
        journal.acknowledge(reversal, list.id)
        assertTrue(journal.pending.isEmpty())
    }

    @Test
    fun `unchanged remote pull does not create an outbound echo`() {
        val list = ClearList(name = "Groceries")
        val fields = SyncedListMetadata.from(list)
        val journal = ListMetadataJournal()
        journal.receive(fields, fields, list.id)
        journal.record(fields, list.id)
        assertTrue(journal.pending.isEmpty())
    }

    @Test
    fun `a stale copy recorded without baseline loses to the server`() {
        val journal = ListMetadataJournal()
        val listId = UUID.randomUUID()
        journal.record(stale, listId)
        assertEquals(server, journal.receive(server, stale, listId))
        assertTrue(journal.pending.isEmpty())
        assertEquals(server, server.merging(stale, baseline = null))
    }

    @Test
    fun `adopting the server's copy leaves the activation save nothing to send`() {
        val journal = ListMetadataJournal()
        var list = server.applyTo(ClearList(name = "Weekly shop", emoji = "🛒"))
        journal.adopt(SyncedListMetadata.from(list), list.id)
        journal.record(SyncedListMetadata.from(list), list.id)
        assertTrue(journal.pending.isEmpty())
        list = list.copy(name = "Christmas food")
        journal.record(SyncedListMetadata.from(list), list.id)
        val entry = journal.pending.getValue(list.id.toString())
        assertEquals(setOf("name"), entry.fields.changes(entry.baseline).keys)
    }

    @Test
    fun `adoption discards a stale unsent edit`() {
        val journal = ListMetadataJournal()
        val listId = UUID.randomUUID()
        journal.record(stale, listId)
        journal.adopt(server, listId)
        assertTrue(journal.pending.isEmpty())
        assertEquals(server, journal.receive(server, server, listId))
        assertTrue(journal.pending.isEmpty())
    }

    @Test
    fun `a seeded baseline sends only real edits and takes the server for the rest`() {
        val journal = ListMetadataJournal()
        var list = ClearList(name = "Weekly shop", emoji = "🛒")
        assertTrue(journal.seedMissingBaseline(SyncedListMetadata.from(list), list.id))
        assertFalse(journal.seedMissingBaseline(server, list.id))
        list = list.copy(emoji = "🥕")
        journal.record(SyncedListMetadata.from(list), list.id)
        val sent = journal.pending.getValue(list.id.toString())
        assertEquals(setOf("emoji"), sent.fields.changes(sent.baseline).keys)
        val merged = journal.receive(server, SyncedListMetadata.from(list), list.id)
        assertEquals("Xmas shop", merged.name)
        assertEquals("#FF0000", merged.accentColorHex)
        assertEquals(150.0, merged.budget)
        assertEquals("🥕", merged.emoji)
        val next = journal.pending.getValue(list.id.toString())
        assertEquals(setOf("emoji"), next.fields.changes(next.baseline).keys)
    }

    @Test
    fun `a seed never overrides a pending edit`() {
        val journal = ListMetadataJournal()
        val listId = UUID.randomUUID()
        journal.record(stale, listId)
        assertFalse(journal.seedMissingBaseline(server, listId))
        assertTrue(journal.acknowledged.isEmpty())
    }

    /** iOS CollaborationExtrasTests.eventDetailsSyncWithTheListAndStayOutOfFirstPushesUntilSet. */
    @Test
    fun `event details sync with the list and stay out of first pushes until set`() {
        val party = ClearList(name = "Party", emoji = "🎉", listType = ListType.GROCERY, accentColorHex = "#FF2D55")
        val plain = SyncedListMetadata.from(party)
        assertFalse("event_at" in plain.changes(null))
        assertTrue(plain.eventFields().isEmpty())
        val withEvent = party.copy(eventDate = utc("2026-10-25T19:00:00Z"), eventPlace = "12 High St")
        val event = SyncedListMetadata.from(withEvent)
        assertEquals(JsonPrimitive("12 High St"), event.changes(null)["event_place"])
        assertEquals(JsonPrimitive("2026-10-25T19:00:00Z"), event.changes(plain)["event_at"])
        assertEquals(JsonNull, plain.changes(event)["event_place"])
        assertEquals(setOf("event_at", "event_place"), event.eventFields().keys)
        val other = event.applyTo(ClearList(name = "Party", emoji = "🎉", listType = ListType.GROCERY, accentColorHex = "#FF2D55"))
        assertEquals(withEvent.eventDate, other.eventDate)
        assertEquals("12 High St", other.eventPlace)
        val remote =
            SyncJson.decodeFromString<RemoteList>(
                """{"id":"${UUID.randomUUID()}","user_id":"${UUID.randomUUID()}","name":"Party","emoji":"🎉","list_type":"grocery",""" +
                    """"accent_color_hex":"#FF2D55","updated_at":"2026-10-17T09:00:00Z","event_at":"2026-10-25T19:00:00Z","event_place":"Hall"}""",
            )
        assertEquals("Hall", SyncedListMetadata.from(remote).eventPlace)
        assertEquals(1_792_954_800L, SyncedListMetadata.from(remote).eventAt)
    }

    /** iOS Cycle1 ServerBoundsClampTests.remoteBudgetIsClampedWhenMergedIntoTheList. */
    @Test
    fun `remote budget is clamped when merged into the list`() {
        fun remote(budget: Double?) =
            RemoteList("id", "user", "Groceries", "🛒", "grocery", "#34C759", budget, updatedAt = "2026-09-27T10:00:00Z")
        assertEquals(0.0, SyncedListMetadata.from(remote(-20.0)).budget)
        assertEquals(80.0, SyncedListMetadata.from(remote(80.0)).budget)
        assertEquals(ServerBounds.MAX_AMOUNT, SyncedListMetadata.from(remote(1e12)).budget)
        val list = ClearList(name = "Groceries", budget = 50.0)
        val journal = ListMetadataJournal()
        val merged = journal.receive(SyncedListMetadata.from(remote(null)), SyncedListMetadata.from(list), list.id)
        assertNull(merged.applyTo(list).budget)
        assertTrue(journal.pending.isEmpty())
    }

    /** iOS SupabaseRowsTests.listRowCoversBothFormerShapesAndKeepsPinAndArchivePersonal. */
    @Test
    fun `list row keeps pin and archive personal`() {
        val row = SupabaseRows.list(ClearList(name = "Groceries", isPinned = true), "user-1")
        assertEquals(
            setOf("id", "name", "emoji", "list_type", "accent_color_hex", "is_permanent", "budget", "is_pinned", "is_archived", "user_id"),
            row.keys,
        )
        assertEquals(JsonNull, row["budget"])
        assertEquals(JsonPrimitive(true), row["is_pinned"])
        val memberRow =
            SupabaseRows.list(
                ClearList(name = "Shared", isSharedRemotely = true, shareRole = ShareRole.EDITOR, budget = 40.0),
                null,
            )
        assertFalse("is_pinned" in memberRow || "is_archived" in memberRow || "user_id" in memberRow)
        assertEquals(JsonPrimitive(40.0), memberRow["budget"])
    }

    /** iOS Cycle2 modelsAreBroughtWithinTheServersColumns (list part) and JournalNumberSanitising (list part). */
    @Test
    fun `lists are brought within the server's columns and odd budgets never stop the journal`() {
        val fitted = ClearList(name = "L".repeat(1001), budget = -5.0).fitServerBounds()
        assertEquals(ServerBounds.NAME_LENGTH, fitted.name.length)
        assertEquals(0.0, fitted.budget)
        val list = ClearList(name = "Groceries", budget = Double.NEGATIVE_INFINITY)
        val journal = ListMetadataJournal()
        journal.record(SyncedListMetadata.from(list), list.id)
        assertNull(
            journal
                .roundTrip()
                .pending
                .getValue(list.id.toString())
                .fields.budget,
        )
    }

    @Test
    fun `visibility follows the account that owns a shared copy`() {
        val personal = ClearList(name = "Mine")
        val shared = ClearList(name = "Ours", isSharedRemotely = true, sharedAccountScope = "account-a")
        assertTrue(personal.isVisible("guest") && personal.isVisible("account-b"))
        assertTrue(shared.isVisible("account-a"))
        assertFalse(shared.isVisible("account-b") || shared.isVisible("guest"))
        assertTrue(ClearList(name = "x", backupAccountScope = "account-a").isEligibleForBackup("account-a"))
        assertFalse(shared.copy(backupAccountScope = "account-a").isEligibleForBackup("account-a"))
        assertTrue(ClearList(name = "v", isSharedRemotely = true, shareRole = ShareRole.REVOKED).isSharedViewer)
        // A role alone, on a list that isn't shared, writes like any personal list (ModelsList.swift:318-320).
        assertFalse(ClearList(name = "v", shareRole = ShareRole.REVOKED).isSharedViewer)
    }
}
