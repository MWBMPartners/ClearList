package com.mwbm.clearlist.core.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Collapses any number of write requests into one write on the next turn of
 * [scope]'s dispatcher; [now] writes at once and absorbs a pending request
 * (iOS `CoalescedWrite`). Journals use [request] for bookkeeping and [now]
 * right before network I/O.
 */
public class CoalescedWrite(
    private val scope: CoroutineScope,
    private val write: () -> Unit,
) {
    private var isPending = false

    public fun request() {
        if (isPending) return
        isPending = true
        scope.launch { if (isPending) now() }
    }

    public fun now() {
        isPending = false
        write()
    }
}
