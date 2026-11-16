package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AccountLease
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** iOS ContentView's start-up and scene-phase pipelines (ContentView.swift:78-159): order, once per account, no interleaving. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppStartupTest {
    private class RecordingSteps : StartupSteps {
        val ran = mutableListOf<String>()
        var settles = true
        var holdSeed: CompletableDeferred<Unit>? = null
        var failing: String? = null

        /** When the stale shopping notice was ended, by how many steps had run then. */
        val staleEnds = mutableListOf<Int>()

        override fun endStaleShoppingNotice() {
            staleEnds += ran.size
        }

        private fun record(step: String) {
            ran += step
            if (failing == step) throw IOException("$step failed")
        }

        override suspend fun configureSync() {
            record("configure")
        }

        override suspend fun seedOrSettleStarterList(): Boolean {
            ran += "starter"
            holdSeed?.await()
            return settles
        }

        override suspend fun finishInterruptedItemDelete() {
            record("pendingDelete")
        }

        override suspend fun runReceiptMaintenance() {
            record("receipts")
        }

        override suspend fun archiveEndedPermanentTrips() {
            record("trips")
        }

        override suspend fun updateListCompletionDates() {
            record("completion")
        }

        override suspend fun reconcileNotifications() {
            record("reminders")
        }

        override fun startPersonalBackup() {
            record("backup")
        }

        override suspend fun redeemPendingInvite() {
            record("invite")
        }

        override suspend fun refreshPushToken() {
            record("pushToken")
        }

        override fun reportListAlerts() {
            record("alerts")
        }

        override fun syncInForeground() {
            record("foregroundSync")
        }

        override suspend fun saveBeforeSuspending() {
            record("save")
        }
    }

    private val steps = RecordingSteps()

    /** Everything the launch runs, in iOS's order (ContentView.swift:78-114), and the reminders re-armed (alarms don't outlive a force-stop). */
    private val launchSteps =
        listOf(
            "configure",
            "starter",
            "pendingDelete",
            "receipts",
            "trips",
            "reminders",
            "completion",
            "backup",
            "invite",
            "pushToken",
            "alerts",
        )
    private var current = AccountLease("guest")

    @Test
    fun `launch runs iOS's steps in iOS's order`() =
        runTest {
            val startup = AppStartup(steps, this) { current }
            startup.launch(current, isActive = true)
            runCurrent()
            assertEquals(launchSteps, steps.ran)
        }

    @Test
    fun `a stale shopping notice is ended first whenever the app is active, not at a launch in the background`() =
        runTest {
            val startup = AppStartup(steps, this) { current }
            startup.launch(current, isActive = false)
            runCurrent()
            assertEquals(emptyList(), steps.staleEnds)
            startup.foreground()
            runCurrent()
            // Before the foreground's own steps (iOS ends them before anything else, ContentView.swift:105, :159).
            assertEquals(listOf(launchSteps.size - 1), steps.staleEnds)
            steps.ran.clear()
            steps.staleEnds.clear()
            current = AccountLease("user-b")
            startup.launch(current, isActive = true)
            runCurrent()
            assertEquals(listOf(0), steps.staleEnds)
        }

    @Test
    fun `a launch before the app is active leaves the backup to the activation that follows`() =
        runTest {
            val startup = AppStartup(steps, this) { current }
            startup.launch(current, isActive = false)
            runCurrent()
            assertEquals(launchSteps - "backup", steps.ran)
            steps.ran.clear()
            startup.foreground()
            runCurrent()
            assertEquals(listOf("foregroundSync", "trips", "reminders", "completion", "backup"), steps.ran)
        }

    @Test
    fun `launch runs once per account, and again for the next account`() =
        runTest {
            val startup = AppStartup(steps, this) { current }
            startup.launch(current, isActive = true)
            runCurrent()
            steps.ran.clear()
            assertNull(startup.launch(current, isActive = true))
            runCurrent()
            assertEquals(emptyList(), steps.ran)

            current = AccountLease("user-a")
            startup.launch(current, isActive = true)
            runCurrent()
            assertEquals("configure", steps.ran.first())
            assertEquals(1, steps.ran.count { it == "starter" })
        }

    @Test
    fun `foreground and background follow iOS's scene-phase steps`() =
        runTest {
            val startup = AppStartup(steps, this) { current }
            // Nothing runs before the main screens have appeared.
            assertNull(startup.foreground())
            assertNull(startup.background())
            steps.settles = false
            startup.launch(current, isActive = true)
            runCurrent()
            steps.ran.clear()

            startup.background()
            runCurrent()
            assertEquals(listOf("save", "alerts"), steps.ran)
            steps.ran.clear()

            // The starter list was undecided at launch, so the foreground asks again.
            startup.foreground()
            runCurrent()
            assertEquals(listOf("foregroundSync", "starter", "trips", "reminders", "completion", "backup"), steps.ran)
        }

    @Test
    fun `a settled starter list isn't checked again until the account changes`() =
        runTest {
            val startup = AppStartup(steps, this) { current }
            startup.launch(current, isActive = true)
            runCurrent()
            steps.ran.clear()
            startup.foreground()
            runCurrent()
            assertEquals(listOf("foregroundSync", "trips", "reminders", "completion", "backup"), steps.ran)
        }

    @Test
    fun `an old account's pipelines do nothing`() =
        runTest {
            val startup = AppStartup(steps, this) { current }
            val old = current
            startup.launch(old, isActive = true)
            runCurrent()
            steps.ran.clear()
            current = AccountLease("user-a")
            startup.foreground()
            startup.background()
            runCurrent()
            assertEquals(emptyList(), steps.ran)
            // A launch whose account changes part way stops at the next step.
            steps.holdSeed = CompletableDeferred()
            current = AccountLease("user-b")
            startup.launch(current, isActive = true)
            runCurrent()
            current = AccountLease("user-c")
            steps.holdSeed?.complete(Unit)
            runCurrent()
            assertEquals(listOf("configure", "starter"), steps.ran)
        }

    @Test
    fun `a foreground waits for the launch's local steps instead of interleaving with them`() =
        runTest {
            val startup = AppStartup(steps, this) { current }
            steps.settles = false
            steps.holdSeed = CompletableDeferred()
            startup.launch(current, isActive = false)
            runCurrent()
            startup.foreground()
            runCurrent()
            assertEquals(listOf("configure", "starter"), steps.ran)
            val held = steps.holdSeed!!
            steps.holdSeed = null
            held.complete(Unit)
            runCurrent()
            assertEquals(
                listOf(
                    "configure",
                    "starter",
                    "pendingDelete",
                    "receipts",
                    "trips",
                    "reminders",
                    "completion",
                    "invite",
                    "pushToken",
                    "alerts",
                    "foregroundSync",
                    "starter",
                    "trips",
                    "reminders",
                    "completion",
                    "backup",
                ),
                steps.ran,
            )
        }

    @Test
    fun `a step that fails doesn't stop the ones after it`() =
        runTest {
            val failures = mutableListOf<String>()
            val startup = AppStartup(steps, this, onStepFailed = { failures += it.message.orEmpty() }) { current }
            steps.failing = "trips"
            startup.launch(current, isActive = true)
            runCurrent()
            assertEquals(launchSteps, steps.ran)
            assertEquals(listOf("trips failed"), failures)
        }
}
