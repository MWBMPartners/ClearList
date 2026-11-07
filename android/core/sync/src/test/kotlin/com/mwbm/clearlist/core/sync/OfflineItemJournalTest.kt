package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Port of iOS `OfflineItemJournalTests` (all 9). */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineItemJournalTest {
    private fun OfflineItemJournal.roundTrip() = SyncJson.decodeFromString<OfflineItemJournal>(SyncJson.encodeToString(this))

    @Test
    fun `queued edit survives restart and merges unrelated remote change`() {
        val item = ListItem(name = "Milk", quantity = 1.0)
        val base = SyncedItemFields.from(item)
        val journal = OfflineItemJournal()
        journal.record(item.id, UUID.randomUUID(), SyncedItemFields.from(item.copy(quantity = 3.0)), base)
        val restored = journal.roundTrip()
        val remote = base.copy(name = "Oat milk")
        val merged = restored.merge(remote, item.id)!!
        assertEquals("Oat milk", merged.name)
        assertEquals(3.0, merged.quantity)
        val pending = restored.entry(item.id)!!
        assertEquals(remote, pending.baseline)
        assertEquals(setOf("quantity"), pending.fields.changes(remote).keys)
        restored.acknowledge(item.id, pending)
        assertTrue(restored.entries.isEmpty())
    }

    @Test
    fun `older request cannot acknowledge a newer edit`() {
        val item = ListItem(name = "Milk")
        val base = SyncedItemFields.from(item)
        val journal = OfflineItemJournal()
        journal.record(item.id, UUID.randomUUID(), base, base)
        val first = journal.entry(item.id)!!
        journal.record(item.id, UUID.randomUUID(), SyncedItemFields.from(item.copy(quantity = 2.0)), base)
        journal.acknowledge(item.id, first)
        assertEquals(2.0, journal.entry(item.id)?.fields?.quantity)
    }

    @Test
    fun `pending insert without baseline keeps its local fields`() {
        val item = ListItem(name = "Milk", quantity = 3.0)
        val journal = OfflineItemJournal()
        journal.record(item.id, UUID.randomUUID(), SyncedItemFields.from(item), null)
        assertEquals(3.0, journal.merge(SyncedItemFields.from(item).copy(quantity = 1.0), item.id)?.quantity)
    }

    @Test
    fun `acknowledged baseline survives restart before a new offline edit`() {
        val item = ListItem(name = "Milk", quantity = 1.0)
        val listId = UUID.randomUUID()
        val base = SyncedItemFields.from(item)
        val journal = OfflineItemJournal()
        journal.record(item.id, listId, base, null)
        journal.acknowledge(item.id, journal.entry(item.id)!!)
        assertTrue(journal.entries.isEmpty())
        val restored = journal.roundTrip()
        restored.record(item.id, listId, SyncedItemFields.from(item.copy(quantity = 3.0)), null)
        val remote = base.copy(name = "Oat milk")
        val merged = restored.merge(remote, item.id)!!
        assertEquals("Oat milk", merged.name)
        assertEquals(3.0, merged.quantity)
        assertEquals(
            setOf("quantity"),
            restored
                .entry(item.id)!!
                .fields
                .changes(remote)
                .keys,
        )
    }

    @Test
    fun `legacy journal without acknowledged key still decodes`() {
        val restored = SyncJson.decodeFromString<OfflineItemJournal>("""{"entries":{}}""")
        assertTrue(restored.entries.isEmpty())
        assertTrue(restored.acknowledged.isEmpty())
        assertTrue(restored.deletions.isEmpty())
    }

    /** iOS `ItemLinkTests.journalEntriesWithoutLinksStillDecode` (ItemLinkTests.swift:198-221). */
    @Test
    fun `journal entries without links still decode`() {
        val itemId = UUID.randomUUID()
        val listId = UUID.randomUUID()
        val revision = UUID.randomUUID()
        // A journal written by a build before links: no "link" key anywhere.
        val fields = """{"name":"Kettle","emoji":"","quantity":1,"unit":"each","category":"other","isChecked":false,"sortOrder":0}"""
        val json =
            """{"entries":{"$itemId":{"listId":"$listId","fields":$fields,"baseline":$fields,"revision":"$revision"}},""" +
                """"acknowledged":{"$itemId":{"listId":"$listId","fields":$fields}},"deletions":{}}"""
        val journal = SyncJson.decodeFromString<OfflineItemJournal>(json)
        val entry = journal.entry(itemId)!!
        assertEquals("Kettle", entry.fields.name)
        assertNull(entry.fields.link)
        assertNull(entry.baseline?.link)
        assertNull(journal.acknowledged[itemId.toString()]?.fields?.link)
        // A link survives the round trip, and the next PATCH carries it.
        journal.record(itemId, listId, entry.fields.copy(link = "https://example.com/kettle"), entry.baseline)
        val again = journal.roundTrip().entry(itemId)!!
        assertEquals("https://example.com/kettle", again.fields.link)
        assertEquals(
            "https://example.com/kettle",
            again.fields
                .changes(again.baseline!!)["link"]
                ?.jsonPrimitive
                ?.content,
        )
    }

    @Test
    fun `upgrade seeds only rows without pending edits before offline changes`() {
        val item = ListItem(name = "Milk", quantity = 1.0)
        val listId = UUID.randomUUID()
        val journal = OfflineItemJournal()
        val baseline = SyncedItemFields.from(item)
        assertFalse(journal.seedMissingBaseline(baseline, item.id, listId, hasLegacyPendingEdit = true))
        assertTrue(journal.acknowledged.isEmpty())
        assertTrue(journal.seedMissingBaseline(baseline, item.id, listId, hasLegacyPendingEdit = false))
        journal.record(item.id, listId, SyncedItemFields.from(item.copy(quantity = 3.0)), null)
        val merged = journal.merge(baseline.copy(name = "Oat milk"), item.id)!!
        assertEquals("Oat milk", merged.name)
        assertEquals(3.0, merged.quantity)
    }

    @Test
    fun `deleting a pending edit persists a tombstone instead of restoring the item`() {
        val item = ListItem(name = "Milk")
        val listId = UUID.randomUUID()
        val journal = OfflineItemJournal()
        journal.record(item.id, listId, SyncedItemFields.from(item), null)
        val sent = journal.entry(item.id)!!
        journal.recordDeletion(item.id, listId)
        // A write that started before the deletion can't acknowledge the tombstone away.
        journal.acknowledge(item.id, sent)
        val restored = journal.roundTrip()
        assertTrue(restored.entries.isEmpty())
        assertTrue(restored.acknowledged.isEmpty())
        assertEquals(listId.toString(), restored.deletions[item.id.toString()])
        restored.acknowledgeDeletion(item.id)
        assertTrue(restored.deletions.isEmpty())
    }

    @Test
    fun `serial sender sends a reversal after the suspended request completes`() =
        runTest {
            val item = ListItem(name = "Milk", quantity = 1.0)
            val listId = UUID.randomUUID()
            var server = SyncedItemFields.from(item)
            val journal = OfflineItemJournal()
            journal.remember(server, item.id, listId)
            val coordinator = SerialItemPushCoordinator()
            val suspended = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val requests = mutableListOf<Double>()
            journal.record(item.id, listId, SyncedItemFields.from(item.copy(quantity = 2.0)), null)

            val sending =
                launch {
                    coordinator.flush(item.id, next = { journal.entry(item.id) }, send = { entry ->
                        requests += entry.fields.quantity
                        if (requests.size == 1) {
                            suspended.complete(Unit)
                            gate.await()
                        }
                        val baseline = entry.baseline
                        if (baseline != null) {
                            entry.fields.changes(baseline)["quantity"]?.let { server = server.copy(quantity = it.jsonPrimitive.double) }
                        } else {
                            server = entry.fields
                        }
                    }, acknowledge = { journal.acknowledge(item.id, it) })
                }
            suspended.await()
            journal.record(item.id, listId, SyncedItemFields.from(item.copy(quantity = 1.0)), coordinator.sentFields[item.id])
            coordinator.flush(item.id, next = { journal.entry(item.id) }, send = {
                fail("A second request started before the first completed")
            }, acknowledge = { journal.acknowledge(item.id, it) })
            assertEquals(listOf(2.0), requests)
            assertFalse(journal.entries.isEmpty())
            gate.complete(Unit)
            sending.join()
            assertEquals(listOf(2.0, 1.0), requests)
            assertEquals(1.0, server.quantity)
            assertTrue(journal.entries.isEmpty())
            assertEquals(1.0, journal.acknowledged[item.id.toString()]?.fields?.quantity)
        }

    @Test
    fun `deletion waits for an in-flight insert before removing its tombstone`() =
        runTest {
            val item = ListItem(name = "Milk")
            val listId = UUID.randomUUID()
            val journal = OfflineItemJournal()
            journal.record(item.id, listId, SyncedItemFields.from(item), null)
            val coordinator = SerialItemPushCoordinator()
            val suspended = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            var serverHasItem = false
            val operations = mutableListOf<String>()
            val inserting =
                launch {
                    coordinator.flush(item.id, next = { journal.entry(item.id) }, send = {
                        suspended.complete(Unit)
                        gate.await()
                        serverHasItem = true
                        operations += "insert"
                    }, acknowledge = { journal.acknowledge(item.id, it) })
                }
            suspended.await()
            journal.recordDeletion(item.id, listId)
            val deleting =
                launch {
                    coordinator.waitUntilIdle(item.id)
                    serverHasItem = false
                    operations += "delete"
                    journal.acknowledgeDeletion(item.id)
                }
            runCurrent()
            assertTrue(operations.isEmpty())
            assertEquals(listId.toString(), journal.deletions[item.id.toString()])
            gate.complete(Unit)
            inserting.join()
            deleting.join()
            assertEquals(listOf("insert", "delete"), operations)
            assertFalse(serverHasItem)
            assertTrue(journal.entries.isEmpty())
            assertTrue(journal.deletions.isEmpty())
        }

    @Test
    fun `removing a list drops its entries, baselines and deletions only`() {
        val listA = UUID.randomUUID()
        val listB = UUID.randomUUID()
        val journal = OfflineItemJournal()
        val (a1, a2, b1) = listOf(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
        val fields = SyncedItemFields.from(ListItem(name = "x"))
        journal.record(a1, listA, fields, null)
        journal.remember(fields, a2, listA)
        journal.recordDeletion(UUID.randomUUID(), listA)
        journal.record(b1, listB, fields, null)
        journal.removeList(listA)
        assertEquals(setOf(b1.toString()), journal.entries.keys)
        assertTrue(journal.acknowledged.isEmpty())
        assertTrue(journal.deletions.isEmpty())
    }
}
