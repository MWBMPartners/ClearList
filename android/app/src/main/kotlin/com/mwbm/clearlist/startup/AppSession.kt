package com.mwbm.clearlist.startup

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.mwbm.clearlist.core.data.AppStartup
import com.mwbm.clearlist.core.network.AccountLease
import com.mwbm.clearlist.di.ProcessLifecycle
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runs the start-up pipeline when the tabs appear for an account, and follows the app between foreground and
 * background (iOS `scenePhase`, here the process lifecycle: started is active, stopped is background). Like iOS's
 * `.onChange(of: scenePhase)`, only real changes count: the state the app is already in when the tabs first appear
 * is the launch's, not a foreground. Use from the main thread.
 */
@Singleton
class AppSession
    @Inject
    constructor(
        private val startup: AppStartup,
        @param:ProcessLifecycle private val lifecycle: Lifecycle,
    ) {
        private var observing = false
        private var registering = false

        private val observer =
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    if (!registering) startup.foreground()
                }

                override fun onStop(owner: LifecycleOwner) {
                    if (!registering) startup.background()
                }
            }

        /** The tabs appeared for [lease] (iOS ContentView's `.task`): once per account. */
        fun mainShown(lease: AccountLease) {
            startup.launch(lease, isActive = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            if (observing) return
            observing = true
            // Adding an observer replays the states already reached; those aren't changes.
            registering = true
            lifecycle.addObserver(observer)
            registering = false
        }
    }
