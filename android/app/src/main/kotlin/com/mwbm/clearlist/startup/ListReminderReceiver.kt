package com.mwbm.clearlist.startup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mwbm.clearlist.core.data.ListReminders
import com.mwbm.clearlist.core.platform.AlarmManagerDueReminderAlarms
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import com.mwbm.clearlist.di.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * A list's reset or completion reminder going off (iOS's repeating calendar request firing): posts "{emoji} {name}" /
 * "Your list has reset — …" or "Check you have everything …" on Reminders, then arms the list's notices again, as
 * Android's alarms fire once and iOS's repeat for ever.
 */
@AndroidEntryPoint
class ListReminderReceiver : BroadcastReceiver() {
    @Inject lateinit var reminders: ListReminders

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val (id, notice) = AlarmManagerDueReminderAlarms.notice(intent) ?: return
        ClearlistNotifications.postReminder(context, id, notice)
        val pending = goAsync()
        scope.launch {
            try {
                reminders.refresh()
            } finally {
                pending.finish()
            }
        }
    }
}
