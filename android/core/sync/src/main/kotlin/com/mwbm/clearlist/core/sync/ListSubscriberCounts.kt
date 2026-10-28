package com.mwbm.clearlist.core.sync

import java.util.UUID

/**
 * Screens presenting each shared list (list detail, shopping mode, share
 * sheet), so its realtime channel closes only when the last one leaves (iOS
 * `ListSubscriberCounts`).
 */
public class ListSubscriberCounts {
    private val counts = HashMap<UUID, Int>()

    public fun add(listId: UUID) {
        counts[listId] = (counts[listId] ?: 0) + 1
    }

    /** Releases one presenter. True when none remain, including a channel no presenter counted (share/join). */
    public fun remove(listId: UUID): Boolean {
        val remaining = (counts[listId] ?: 0) - 1
        if (remaining <= 0) {
            counts.remove(listId)
            return true
        }
        counts[listId] = remaining
        return false
    }

    public fun forget(listId: UUID) {
        counts.remove(listId)
    }
}
