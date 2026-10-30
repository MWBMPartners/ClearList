package com.mwbm.clearlist.startup

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppStartup
import com.mwbm.clearlist.core.data.StartupSteps
import com.mwbm.clearlist.core.network.AccountLease
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** iOS scenePhase on the process lifecycle: the launch once per account, then only real foreground and background changes. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class AppSessionTest {
    private class Steps : StartupSteps {
        val ran = mutableListOf<String>()

        override fun endStaleShoppingNotice() = Unit

        override suspend fun configureSync() {
            ran += "launch"
        }

        override suspend fun seedOrSettleStarterList() = true

        override suspend fun finishInterruptedItemDelete() = Unit

        override suspend fun runReceiptMaintenance() = Unit

        override suspend fun archiveEndedPermanentTrips() = Unit

        override suspend fun updateListCompletionDates() = Unit

        override suspend fun reconcileNotifications() = Unit

        override fun startPersonalBackup() {
            ran += "backup"
        }

        override suspend fun redeemPendingInvite() = Unit

        override suspend fun refreshPushToken() = Unit

        override fun reportListAlerts() = Unit

        override fun syncInForeground() {
            ran += "foreground"
        }

        override suspend fun saveBeforeSuspending() {
            ran += "background"
        }
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private val steps = Steps()
    private var lease = AccountLease("guest")
    private val startup = AppStartup(steps, CoroutineScope(dispatcher)) { lease }

    @Test
    fun `the state the app is in when the tabs appear is the launch's, not a change`() {
        val process = TestLifecycleOwner(Lifecycle.State.RESUMED, dispatcher)
        val session = AppSession(startup, process.lifecycle)
        session.mainShown(lease)
        assertEquals(listOf("launch", "backup"), steps.ran)

        process.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        process.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertEquals(listOf("launch", "backup", "background"), steps.ran)
        process.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertEquals(listOf("launch", "backup", "background", "foreground", "backup"), steps.ran)
    }

    @Test
    fun `tabs that appear before the app is active wait for the activation to back up`() {
        val process = TestLifecycleOwner(Lifecycle.State.CREATED, dispatcher)
        val session = AppSession(startup, process.lifecycle)
        session.mainShown(lease)
        assertEquals(listOf("launch"), steps.ran)
        process.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertEquals(listOf("launch", "foreground", "backup"), steps.ran)
    }

    @Test
    fun `a new account launches again, and changes are still followed once`() {
        val process = TestLifecycleOwner(Lifecycle.State.STARTED, dispatcher)
        val session = AppSession(startup, process.lifecycle)
        session.mainShown(lease)
        session.mainShown(lease)
        lease = AccountLease("user-a")
        session.mainShown(lease)
        assertEquals(listOf("launch", "backup", "launch", "backup"), steps.ran)
        steps.ran.clear()
        process.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        process.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertEquals(listOf("background", "foreground", "backup"), steps.ran)
    }
}
