package com.mwbm.clearlist.core.wear

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The watch's queue of ticks, as iOS's `AppGroupInbox` keeps the Watch's toggles. Ports of AppGroupInboxTests
 * (`watchUpgradesOldPendingTogglesBeforeAllocatingNewSequence`, `acknowledgementDoesNotRemoveArrivalsAfterRead`,
 * `staleScopeCannotWriteReadOrAcknowledgeAnotherAccount`, `discardingKeepsOnlyTheActiveAccountsOperationsOfThatKind`,
 * `corruptionFailsClosedWithoutOverwritingInbox`), Cycle2PipelineTests `unchangedTransactionsDoNotRewriteTheInbox`, and
 * the watch's half of ExtensionItemMutationTests `reversedWatchDeliveryCannotUndoNewerIntentAfterStoreReload` (the
 * phone's half is `WatchCompanionTest`'s).
 */
class WatchOutboxTest {
    private val storage = InMemoryBlobStore()
    private val outbox = WatchOutbox(storage)

    private fun toggle(
        checked: Boolean,
        at: Instant = Instant.ofEpochSecond(100),
        item: String = "item",
    ) = WatchToggle("list", item, checked, at)

    /** AppGroupInboxTests `watchUpgradesOldPendingTogglesBeforeAllocatingNewSequence`. */
    @Test
    fun `watch upgrades old pending toggles before allocating new sequence`() {
        // A queue an older build wrote: one tick with no source or sequence.
        val oldId = "0A1B2C3D-0000-4000-8000-000000000001"
        storage.write(
            (
                """{"activeScope":"alice","operations":[{"accountScope":"alice","id":"$oldId","kind":"clearlist.toggleQueue",""" +
                    """"payload":{"itemID":"item","listID":"list","requestedAt":1767225600,"targetChecked":true}}],"version":1}"""
            ).toByteArray(),
        )
        outbox.enqueueOrderedToggle(toggle(false, Instant.EPOCH), "alice")
        val ordered = outbox.orderedToggles("alice")
        assertEquals(oldId, WatchMessage.uuidString(ordered[0].id))
        assertEquals(listOf(1L, 2L), ordered.map { it.toggle.sourceSequence })
        outbox.acknowledge(ordered.map { it.id }.toSet(), "alice")
        val restarted = WatchOutbox(storage)
        restarted.enqueueOrderedToggle(toggle(true), "alice")
        assertEquals(
            3L,
            restarted
                .orderedToggles("alice")
                .first()
                .toggle.sourceSequence,
        )
    }

    /** ExtensionItemMutationTests `reversedWatchDeliveryCannotUndoNewerIntentAfterStoreReload` (the watch's order). */
    @Test
    fun `identical clock times still get a strict durable order from one source across a restart`() {
        outbox.activate("alice")
        val sameClock = Instant.ofEpochSecond(100)
        outbox.enqueueOrderedToggle(toggle(true, sameClock), "alice")
        val restartedWatch = WatchOutbox(storage)
        restartedWatch.enqueueOrderedToggle(toggle(false, sameClock), "alice")
        val sent = restartedWatch.orderedToggles("alice")
        assertEquals(listOf(1L, 2L), sent.map { it.toggle.sourceSequence })
        assertEquals(sent[0].toggle.sourceId, sent[1].toggle.sourceId)
        assertNotEquals(sent[0].id, sent[1].id)
    }

    /** AppGroupInboxTests `acknowledgementDoesNotRemoveArrivalsAfterRead`. */
    @Test
    fun `acknowledgement does not remove arrivals after read`() {
        outbox.activate("alice")
        outbox.enqueueOrderedToggle(toggle(true, item = "first"), "alice")
        val batch = outbox.orderedToggles("alice")
        outbox.enqueueOrderedToggle(toggle(true, item = "second"), "alice")
        outbox.acknowledge(batch.map { it.id }.toSet(), "alice")
        assertEquals(listOf("second"), outbox.toggles("alice").map { it.toggle.itemId })
    }

    /** AppGroupInboxTests `staleScopeCannotWriteReadOrAcknowledgeAnotherAccount`. */
    @Test
    fun `stale scope cannot write read or acknowledge another account`() {
        outbox.activate("alice")
        outbox.enqueueOrderedToggle(toggle(true, item = "private"), "alice")
        val pending = outbox.toggles("alice")
        outbox.deactivate()
        assertFailsWith<WatchInboxException> { outbox.enqueueOrderedToggle(toggle(true, item = "stale"), "alice") }
        assertEquals(
            WatchInboxError.UNAVAILABLE,
            assertFailsWith<WatchInboxException> { outbox.activeScope() }.error,
        )
        outbox.activate("bob")
        assertEquals(WatchInboxError.ACCOUNT_CHANGED, assertFailsWith<WatchInboxException> { outbox.toggles("alice") }.error)
        assertFailsWith<WatchInboxException> { outbox.acknowledge(pending.map { it.id }.toSet(), "alice") }
        assertFailsWith<WatchInboxException> { outbox.orderedToggles("alice") }
        assertTrue(outbox.toggles("bob").isEmpty())
        outbox.activate("alice")
        assertEquals(listOf("private"), outbox.toggles("alice").map { it.toggle.itemId })
    }

    /** AppGroupInboxTests `discardingKeepsOnlyTheActiveAccountsOperationsOfThatKind` (R2-J4-17). */
    @Test
    fun `discarding keeps only the active account's toggles`() {
        outbox.activate("alice")
        outbox.enqueueOrderedToggle(toggle(true, item = "alice toggle"), "alice")
        outbox.activate("bob")
        outbox.enqueueOrderedToggle(toggle(true, item = "bob toggle"), "bob")

        assertEquals(1, outbox.discardToggles(exceptScope = "bob"))
        assertEquals(listOf("bob toggle"), outbox.toggles("bob").map { it.toggle.itemId })
        assertEquals(0, outbox.discardToggles(exceptScope = "bob"))
        outbox.activate("alice")
        assertTrue(outbox.toggles("alice").isEmpty())
    }

    /** AppGroupInboxTests `corruptionFailsClosedWithoutOverwritingInbox`. */
    @Test
    fun `corruption fails closed without overwriting the queue`() {
        outbox.activate("alice")
        val damaged = "not-json".toByteArray()
        storage.write(damaged)
        val error = assertFailsWith<WatchInboxException> { outbox.enqueueOrderedToggle(toggle(true), "alice") }
        assertEquals(WatchInboxError.CORRUPT, error.error)
        assertEquals("ClearList could not read its pending changes. The saved inbox has been preserved.", error.message)
        assertContentEquals(damaged, storage.read())
        storage.write("""{"version":2,"operations":[]}""".toByteArray())
        assertEquals(WatchInboxError.UNSUPPORTED_VERSION, assertFailsWith<WatchInboxException> { outbox.activeScope() }.error)
    }

    /** Cycle2PipelineTests `unchangedTransactionsDoNotRewriteTheInbox`. */
    @Test
    fun `unchanged transactions do not rewrite the queue`() {
        outbox.activate("alice")
        val written = storage.writes
        // The watch activates the same account with every snapshot from the phone.
        outbox.activate("alice")
        outbox.orderedToggles("alice")
        outbox.discardToggles(exceptScope = "alice")
        outbox.acknowledge(emptySet(), "alice")
        assertEquals(written, storage.writes)
        outbox.enqueueOrderedToggle(toggle(true), "alice")
        assertNotEquals(written, storage.writes)
    }

    @Test
    fun `the queue is bounded`() {
        val operations =
            (1..WatchOutbox.MAX_QUEUED_OPERATIONS).joinToString(",") {
                val id = "0A1B2C3D-0000-4000-8000-" + it.toString().padStart(12, '0')
                """{"accountScope":"alice","id":"$id","kind":"clearlist.toggleQueue","payload":""" +
                    """{"itemID":"$it","listID":"list","requestedAt":100,"sourceID":"S","sourceSequence":$it,"targetChecked":true}}"""
            }
        storage.write(
            """{"activeScope":"alice","lastToggleSequence":${WatchOutbox.MAX_QUEUED_OPERATIONS},""".toByteArray() +
                """"operations":[$operations],""".toByteArray() +
                """"toggleSourceID":"S","version":1}""".toByteArray(),
        )
        assertEquals(WatchOutbox.MAX_QUEUED_OPERATIONS, outbox.toggles("alice").size)
        assertEquals(
            WatchInboxError.UNAVAILABLE,
            assertFailsWith<WatchInboxException> { outbox.enqueueOrderedToggle(toggle(true), "alice") }.error,
        )
        outbox.acknowledge(setOf(outbox.toggles("alice").first().id), "alice")
        outbox.enqueueOrderedToggle(toggle(true), "alice")
        assertEquals(
            WatchOutbox.MAX_QUEUED_OPERATIONS + 1L,
            outbox
                .toggles("alice")
                .last()
                .toggle.sourceSequence,
        )
    }
}
