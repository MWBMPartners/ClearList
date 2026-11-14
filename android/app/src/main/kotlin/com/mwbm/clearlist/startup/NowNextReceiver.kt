package com.mwbm.clearlist.startup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mwbm.clearlist.core.data.NowNextNotices
import com.mwbm.clearlist.core.platform.AndroidNowNext
import com.mwbm.clearlist.di.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import javax.inject.Inject

/**
 * Now and next's alarms (holiday plan M9a §2.4, §2.6): the ongoing notification's "open", "leave" and "start" alarms look again, and a
 * leave reminder's alarm posts "Leave in N min for ..." (its minutes worked out now, since an inexact alarm may be late), remembers it
 * was delivered and arms the next.
 */
@AndroidEntryPoint
class NowNextReceiver : BroadcastReceiver() {
    @Inject lateinit var notices: NowNextNotices

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        when (intent.action) {
            AndroidNowNext.ACTION -> finishAsync(scope) { notices.refresh() }
            AndroidNowNext.LEAVE_ACTION -> {
                val alarm = AndroidNowNext.leaveAlarm(intent) ?: return
                AndroidNowNext.postLeave(context, alarm)
                finishAsync(scope) { notices.leaveDelivered(alarm.planId, alarm.start.epochSecond) }
            }
        }
    }
}
