package com.mwbm.clearlist.core.platform

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The inbox's background refresh: when it is scheduled, its constraints, and what one run does. */
@RunWith(AndroidJUnit4::class)
class InboxRefreshWorkTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val pulls = mutableListOf<String>()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private var enabled = true
    private var account: String? = "alice"
    private var failure: Exception? = null

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        InboxRefreshRuntime.install({ enabled }, { account }) { pulled ->
            pulls += pulled
            failure?.let { throw it }
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
        InboxRefreshRuntime.reset()
        WorkManagerTestInitHelper.closeWorkDatabase()
    }

    private fun run(): ListenableWorker.Result = runBlocking { TestListenableWorkerBuilder<InboxRefreshWorker>(context).build().doWork() }

    private fun scheduled(): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(InboxRefreshScheduler.WORK_NAME).get()

    @Test
    fun `it is scheduled every four hours with a network only while wanted`() {
        val wanted = MutableStateFlow(false)
        InboxRefreshScheduler.follow(context, wanted, scope)
        assertEquals(emptyList<WorkInfo>(), scheduled())

        wanted.value = true
        val work = scheduled().single()
        assertEquals(WorkInfo.State.ENQUEUED, work.state)
        assertEquals(NetworkType.CONNECTED, work.constraints.requiredNetworkType)
        assertEquals(TimeUnit.HOURS.toMillis(4), work.periodicityInfo?.repeatIntervalMillis)
        assertEquals(TimeUnit.HOURS.toMillis(4), work.initialDelayMillis)

        wanted.value = false
        assertEquals(WorkInfo.State.CANCELLED, scheduled().single().state)
    }

    @Test
    fun `a later launch keeps the run already scheduled`() {
        InboxRefreshScheduler.follow(context, MutableStateFlow(true), scope)
        val first = scheduled().single().id
        InboxRefreshScheduler.follow(context, MutableStateFlow(true), scope)
        assertEquals(first, scheduled().single().id)
    }

    @Test
    fun `an allowed run pulls once for the signed in account`() {
        assertEquals(ListenableWorker.Result.success(), run())
        assertEquals(listOf("alice"), pulls)
    }

    @Test
    fun `nothing is pulled for a guest, with smart filing off or signed out`() {
        account = "guest"
        assertEquals(ListenableWorker.Result.success(), run())
        account = null
        assertEquals(ListenableWorker.Result.success(), run())
        account = "alice"
        enabled = false
        assertEquals(ListenableWorker.Result.success(), run())
        assertEquals(emptyList<String>(), pulls)
    }

    @Test
    fun `a failed pull is left for the next run`() {
        failure = IOException("offline")
        assertEquals(ListenableWorker.Result.success(), run())
        failure = IllegalStateException("broken")
        assertEquals(ListenableWorker.Result.success(), run())
        assertEquals(2, pulls.size)
    }

    @Test
    fun `a run before the app has handed the inbox over is tried again`() {
        InboxRefreshRuntime.reset()
        assertEquals(ListenableWorker.Result.retry(), run())
    }
}
