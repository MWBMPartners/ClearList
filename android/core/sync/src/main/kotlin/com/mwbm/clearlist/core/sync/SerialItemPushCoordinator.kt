package com.mwbm.clearlist.core.sync

import kotlinx.coroutines.CompletableDeferred
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * One network request per item at a time (iOS `SerialItemPushCoordinator`). A
 * second caller leaves its durable entry for the active loop, which reads it
 * only after the prior acknowledgement. Confine to one dispatcher, as iOS
 * confines it to the main actor.
 */
public class SerialItemPushCoordinator {
    private val inFlight = HashSet<UUID>()
    private val sent = HashMap<UUID, SyncedItemFields>()
    private val idleWaiters = HashMap<UUID, MutableList<CompletableDeferred<Unit>>>()

    /** What each in-flight request is sending: the baseline for an edit queued meanwhile. */
    public val sentFields: Map<UUID, SyncedItemFields> get() = sent

    /** Returns once no request for [itemId] is in flight (a delete waits for a late insert). */
    public suspend fun waitUntilIdle(itemId: UUID) {
        if (itemId !in inFlight) return
        val waiter = CompletableDeferred<Unit>()
        idleWaiters.getOrPut(itemId) { mutableListOf() } += waiter
        waiter.await()
    }

    /**
     * Sends [next] entries one at a time until none is left or a send fails (the
     * entry stays durable for a later flush). Returns at once if a flush for the
     * item is already running.
     */
    public suspend fun flush(
        itemId: UUID,
        next: () -> OfflineItemJournal.Entry?,
        send: suspend (OfflineItemJournal.Entry) -> Unit,
        acknowledge: (OfflineItemJournal.Entry) -> Unit,
    ) {
        if (!inFlight.add(itemId)) return
        try {
            while (true) {
                val entry = next() ?: break
                sent[itemId] = entry.fields
                try {
                    send(entry)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return
                }
                acknowledge(entry)
            }
        } finally {
            inFlight.remove(itemId)
            sent.remove(itemId)
            idleWaiters.remove(itemId)?.forEach { it.complete(Unit) }
        }
    }
}
