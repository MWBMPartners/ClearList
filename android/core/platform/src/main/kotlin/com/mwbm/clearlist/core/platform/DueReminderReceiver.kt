package com.mwbm.clearlist.core.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** A due reminder's alarm: posts "⏰ {emoji} {item}" / "Due now · {emoji} {list}" (iOS's due request firing). */
public class DueReminderReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val (id, notice) = AlarmManagerDueReminderAlarms.notice(intent) ?: return
        ClearlistNotifications.postDue(context, id, notice, AlarmManagerDueReminderAlarms.act(intent))
    }
}
