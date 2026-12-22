package com.mwbm.clearlist.startup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mwbm.clearlist.core.data.cooking.CookingEngine
import com.mwbm.clearlist.core.platform.AlarmManagerCookingAlerts
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * A cooking timer's alarm going off. The engine reads the session: the alert is posted only if that timer has really run
 * out, for the account signed in, with V2 on; the other timers' alarms are set again.
 */
@AndroidEntryPoint
class CookingAlarmReceiver : BroadcastReceiver() {
    @Inject lateinit var cooking: CookingEngine

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action == AlarmManagerCookingAlerts.ACTION) cooking.restore()
    }
}
