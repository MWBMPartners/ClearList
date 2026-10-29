package com.mwbm.clearlist

import android.app.Application
import com.mwbm.clearlist.core.data.DueReminders
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import com.mwbm.clearlist.di.ApplicationScope
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import javax.inject.Inject

/** The application (iOS `ClearlistApp`). Hilt's component graph starts here. */
@HiltAndroidApp
class ClearlistApp : Application() {
    @Inject lateinit var restoreAtLaunch: RestoreAtLaunch

    @Inject lateinit var dueReminders: DueReminders

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    override fun onCreate() {
        super.onCreate()
        // Before any screen or worker reads data restored from a backup or another phone.
        restoreAtLaunch.start()
        // The kinds of notification, each with its own switch in Android's settings.
        ClearlistNotifications.createChannels(this)
        // Due reminders follow the lists from now on: a ticked, deleted or given-away item's goes.
        dueReminders.follow(scope)
    }
}
