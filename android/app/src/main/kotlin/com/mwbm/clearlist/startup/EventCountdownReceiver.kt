package com.mwbm.clearlist.startup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mwbm.clearlist.core.data.EventCountdownNotices
import com.mwbm.clearlist.core.platform.AndroidEventCountdown
import com.mwbm.clearlist.di.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import javax.inject.Inject

/**
 * The inexact alarm an hour before a list's event going off: the final-hour countdown notification is posted for the
 * soonest event now inside its last hour (iOS starts its Live Activity only while the app runs; the alarm is Android's
 * way of not needing that).
 */
@AndroidEntryPoint
class EventCountdownReceiver : BroadcastReceiver() {
    @Inject lateinit var notices: EventCountdownNotices

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != AndroidEventCountdown.ACTION) return
        finishAsync(scope) { notices.refresh() }
    }
}
