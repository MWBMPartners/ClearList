package com.mwbm.clearlist.core.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Runs one pass at a time. Callers arriving mid-pass wait for it, and exactly
 * one further pass follows so work requested meanwhile isn't lost (iOS
 * `CoalescingRunner`). Passes run in [scope]; confine it to one dispatcher.
 */
public class CoalescingRunner(
    private val scope: CoroutineScope,
) {
    private var current: Job? = null
    private var generation = 0
    private var rerunRequested = false

    public suspend fun run(pass: suspend () -> Unit) {
        current?.let {
            rerunRequested = true
            it.join()
            return
        }
        val owner = ++generation
        val job =
            scope.launch {
                try {
                    do {
                        rerunRequested = false
                        pass()
                    } while (generation == owner && rerunRequested)
                } finally {
                    if (generation == owner) current = null
                }
            }
        current = job
        job.join()
    }

    /** Detaches the in-flight pass (account reset): it is cancelled and the next run starts at once. */
    public fun cancel() {
        generation++
        current?.cancel()
        current = null
        rerunRequested = false
    }
}
