package com.mwbm.clearlist.startup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mwbm.clearlist.core.data.cooking.CookingEngine
import com.mwbm.clearlist.core.featureslogic.CookAlert
import com.mwbm.clearlist.core.featureslogic.CookControl
import com.mwbm.clearlist.core.platform.AlarmManagerCookingAlerts
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * A cooking timer's alarm going off. The engine reads the session: the alert is posted only if that timer has really run
 * out, for the account signed in, with V2 on; the other timers' alarms are set again. The cooking notifications' buttons
 * come here too.
 */
@AndroidEntryPoint
class CookingAlarmReceiver : BroadcastReceiver() {
    @Inject lateinit var cooking: CookingEngine

    @Inject lateinit var surface: CookingSurface

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        when (intent.action) {
            AlarmManagerCookingAlerts.ACTION -> {
                cooking.restore()
                // The state may not have changed, but the step's time is now up.
                surface.refresh()
            }
            AlarmManagerCookingAlerts.CONTROL -> {
                val action = CookControl.Action.fromRaw(intent.getStringExtra(AlarmManagerCookingAlerts.EXTRA_CONTROL)) ?: return
                val step = intent.getStringExtra(AlarmManagerCookingAlerts.EXTRA_STEP) ?: return
                cooking.restore()
                if (cooking.control(action, step) != null && action == CookControl.Action.DONE) {
                    ClearlistNotifications.cancelCookingTimer(context, CookAlert.PREFIX + step)
                }
            }
        }
    }
}
