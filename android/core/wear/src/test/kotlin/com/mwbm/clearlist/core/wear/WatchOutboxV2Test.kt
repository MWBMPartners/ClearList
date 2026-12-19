package com.mwbm.clearlist.core.wear

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The outbox's three kinds (docs/widgets/DESIGN.md W39): ticks, adds and reviews, queued in order, replayed and receipted. */
class WatchOutboxV2Test {
    private val storage = InMemoryBlobStore()
    private val outbox = WatchOutbox(storage).also { it.activate("alice") }
    private val at = Instant.ofEpochSecond(1_000)

    @Test
    fun `the three kinds queue in the order made and survive a restart`() {
        outbox.enqueueOrderedToggle(WatchToggle("l", "i", true, at), "alice")
        val add = outbox.enqueueAdd("l", "milk and eggs", "alice", at)
        val review = outbox.enqueueReview("l", listOf("a", "b"), WatchReviewAction.CONFIRM, "alice", at)
        val restarted = WatchOutbox(storage)
        val entries = restarted.orderedEntries("alice")
        assertEquals(listOf("Toggle", "Add", "Review"), entries.map { it::class.simpleName })
        assertEquals(add, (entries[1] as OutboxEntry.Add).id)
        assertEquals("milk and eggs", (entries[1] as OutboxEntry.Add).text)
        assertEquals(review, entries[2].id)
        assertEquals(WatchReviewAction.CONFIRM, (entries[2] as OutboxEntry.Review).action)
        assertEquals(listOf("a", "b"), (entries[2] as OutboxEntry.Review).itemIds)
        // The tick API still sees only its own kind.
        assertEquals(1, restarted.toggles("alice").size)
    }

    @Test
    fun `an acknowledgement removes an entry of any kind, by id, and no other`() {
        val add = outbox.enqueueAdd("l", "milk", "alice", at)
        val review = outbox.enqueueReview("l", listOf("a"), WatchReviewAction.REJECT, "alice", at)
        outbox.acknowledge(setOf(add), "alice")
        assertEquals(listOf(review), outbox.entries("alice").map { it.id })
        outbox.acknowledge(setOf(UUID.randomUUID()), "alice")
        assertEquals(1, outbox.entries("alice").size)
    }

    @Test
    fun `a stale account cannot queue and a change of account drops the old one's entries`() {
        assertFailsWith<WatchInboxException> { outbox.enqueueAdd("l", "milk", "bob", at) }
        outbox.enqueueAdd("l", "milk", "alice", at)
        outbox.activate("bob")
        assertEquals(1, outbox.discardToggles(exceptScope = "bob"))
        assertTrue(outbox.entries("bob").isEmpty())
    }

    @Test
    fun `a replay keeps its operation id`() {
        val id = outbox.enqueueAdd("l", "milk", "alice", at)
        assertEquals(id, outbox.orderedEntries("alice").single().id)
        assertEquals(id, outbox.orderedEntries("alice").single().id)
    }

    @Test
    fun `add and review messages carry iOS's keys`() {
        val id = UUID.randomUUID()
        val add = WatchMessage.Add("l", "milk", "alice", id)
        assertEquals(add, WatchMessage.decode(WatchMessage.encode(add)))
        val review = WatchMessage.Review("l", listOf("a", "b"), WatchReviewAction.REJECT, "alice", id)
        val json = WatchMessage.encode(review).toString(Charsets.UTF_8)
        assertTrue(
            json.contains("\"type\":\"review\"") && json.contains("\"action\":\"reject\"") && json.contains("\"itemIDs\":[\"a\",\"b\"]"),
        )
        assertEquals(review, WatchMessage.decode(WatchMessage.encode(review)))
        // An unknown action is no message.
        assertEquals(
            null,
            WatchMessage.decode(
                """{"type":"review","listID":"l","itemIDs":[],"action":"burn","accountScope":"a","operationID":"$id"}""".toByteArray(),
            ),
        )
    }
}
