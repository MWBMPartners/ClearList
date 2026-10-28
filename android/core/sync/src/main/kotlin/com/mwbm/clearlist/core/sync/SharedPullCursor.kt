package com.mwbm.clearlist.core.sync

import java.time.Instant
import java.util.UUID

/**
 * Per-list pull position: the newest server `updated_at` a completed pull
 * applied, plus an optional window during which every pull is a full one
 * (iOS `SharedPullCursor`; SYNC_SPEC §2.10). Keys share the
 * `clearlist.sharedSync.<scope>.` prefix that account deletion sweeps.
 * Instants are stored exactly, keeping the server's microseconds.
 */
public class SharedPullCursor(
    private val store: PreferenceStore,
    private val scope: String,
) {
    private fun key(listId: UUID) = "clearlist.sharedSync.$scope.$listId"

    private fun fullPullKey(listId: UUID) = key(listId) + ".fullPullUntil"

    public fun lastSync(listId: UUID): Instant? = store.getString(key(listId))?.let(Instant::parse)

    /** Where the next pull starts: null (everything) while a full pull is forced, else the last applied server time. */
    public fun pullStart(
        listId: UUID,
        now: Instant = Instant.now(),
    ): Instant? {
        store.getString(fullPullKey(listId))?.let(Instant::parse)?.let { until ->
            if (until > now) return null
            store.remove(fullPullKey(listId))
        }
        return lastSync(listId)
    }

    public fun advance(
        listId: UUID,
        to: Instant,
    ) {
        store.putString(key(listId), to.toString())
    }

    public fun forceFullPull(
        listId: UUID,
        until: Instant,
    ) {
        store.putString(fullPullKey(listId), until.toString())
    }

    /** Drops the position so the next pull is a full one (any forced window stays). */
    public fun restart(listId: UUID) {
        store.remove(key(listId))
    }

    public fun forget(listId: UUID) {
        restart(listId)
        store.remove(fullPullKey(listId))
    }
}
