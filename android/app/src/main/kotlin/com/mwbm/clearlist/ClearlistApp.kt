package com.mwbm.clearlist

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/** The application (iOS `ClearlistApp`). Hilt's component graph starts here. */
@HiltAndroidApp
class ClearlistApp : Application() {
    @Inject lateinit var restoreAtLaunch: RestoreAtLaunch

    override fun onCreate() {
        super.onCreate()
        // Before any screen or worker reads data restored from a backup or another phone.
        restoreAtLaunch.start()
    }
}
