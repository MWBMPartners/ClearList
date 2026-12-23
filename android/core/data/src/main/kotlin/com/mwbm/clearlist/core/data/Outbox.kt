package com.mwbm.clearlist.core.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.cancellation.CancellationException

/** A call whose failure (offline, the account changed) reads as no answer; this coroutine's own cancellation still ends it. */
internal suspend fun <T> attempt(call: suspend () -> T): T? =
    try {
        call()
    } catch (_: CancellationException) {
        currentCoroutineContext().ensureActive()
        null
    } catch (_: Exception) {
        null
    }
