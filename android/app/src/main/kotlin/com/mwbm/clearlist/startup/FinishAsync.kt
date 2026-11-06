package com.mwbm.clearlist.startup

import android.content.BroadcastReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Runs [work] in [scope] past `onReceive`, keeping the broadcast alive (`goAsync`) until it finishes. */
internal fun BroadcastReceiver.finishAsync(
    scope: CoroutineScope,
    work: suspend () -> Unit,
) {
    val pending = goAsync()
    scope.launch {
        try {
            work()
        } finally {
            pending.finish()
        }
    }
}
