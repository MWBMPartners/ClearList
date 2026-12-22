package com.mwbm.clearlist.startup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mwbm.clearlist.core.data.DueReminders
import com.mwbm.clearlist.core.data.ItemDateReminders
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.rowsOf
import com.mwbm.clearlist.core.featureslogic.ReminderAct
import com.mwbm.clearlist.core.featureslogic.SnoozeChoice
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.di.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import java.time.Clock
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject

/** A date reminder's Snooze or Dismiss button (iOS `ReminderResponse`): nothing opens, and the reminders are armed again. */
@AndroidEntryPoint
class ReminderAnswerReceiver : BroadcastReceiver() {
    @Inject lateinit var reminders: DueReminders

    @Inject lateinit var store: ListStore

    @Inject lateinit var auth: AuthClient

    @Inject lateinit var prefs: PreferenceStore

    @Inject lateinit var clock: Clock

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != ClearlistNotifications.ANSWER_ACTION) return
        val act = ReminderAct.read(intent.getStringExtra(ClearlistNotifications.ANSWER_ACT)) ?: return
        val id = intent.getStringExtra(ClearlistNotifications.ANSWER_ID) ?: return
        val choice = intent.getStringExtra(ClearlistNotifications.ANSWER_CHOICE)?.let(SnoozeChoice::valueOf)
        val thing = UUID.fromString(act.thing)
        ClearlistNotifications.cancelDue(context, id)
        finishAsync(scope) {
            // No words are needed to answer one.
            ItemDateReminders(prefs) { _, _ -> "" }
                .answer(
                    thing,
                    act.reminder,
                    choice,
                    store.rowsOf(thing, auth.accountScope),
                    auth.currentUserId,
                    clock.instant(),
                    ZoneId.systemDefault(),
                )
            reminders.refresh()
        }
    }
}
