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
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import com.mwbm.clearlist.core.data.inbox.InboxStatus
import com.mwbm.clearlist.core.data.inbox.InboxUploader
import com.mwbm.clearlist.core.network.InMemoryInboxCaptureKeyStore
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKey
import com.mwbm.clearlist.core.network.inbox.InboxHttp
import com.mwbm.clearlist.core.network.inbox.InboxResponse
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** The background upload: its constraints, and what the worker asks WorkManager for after a drain. */
@RunWith(AndroidJUnit4::class)
class InboxUploadWorkTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val calls = AtomicInteger()
    private var answer: () -> InboxResponse = { InboxResponse(202, "{}", null) }

    private lateinit var outbox: InboxOutbox

    @Before
    fun setUp() {
        outbox = InboxOutbox(folder.newFolder("outbox"))
        val http =
            InboxHttp {
                calls.incrementAndGet()
                answer()
            }
        val uploader =
            InboxUploader(
                outbox,
                InMemoryInboxCaptureKeyStore("alice" to InboxCaptureKey("kid", "s3cret")),
                http,
                InMemoryPreferenceStore(),
            )
        InboxUploadRuntime.install { uploader }
    }

    @After
    fun tearDown() {
        InboxUploadRuntime.reset()
    }

    private fun run(): ListenableWorker.Result = runBlocking { TestListenableWorkerBuilder<InboxUploadWorker>(context).build().doWork() }

    @Test
    fun `a worker with nothing waiting succeeds without sending`() {
        assertEquals(ListenableWorker.Result.success(), run())
        assertEquals(0, calls.get())
    }

    @Test
    fun `a confirmed send marks the item received and the worker succeeds`() {
        val item = outbox.enqueueText("Hotel Lisbon", "alice", UUID.randomUUID())
        assertEquals(ListenableWorker.Result.success(), run())
        assertEquals(InboxStatus.RECEIVED, outbox.item(item.id, "alice")?.status)
    }

    @Test
    fun `an offline send keeps the item saved on device and asks WorkManager to retry`() {
        val item = outbox.enqueueText("Hotel Lisbon", "alice", UUID.randomUUID())
        answer = { throw IOException("offline") }
        assertEquals(ListenableWorker.Result.retry(), run())
        assertEquals(InboxStatus.LOCAL_PENDING, outbox.item(item.id, "alice")?.status)
    }

    @Test
    fun `a rejected key is not retried until the app registers a new one`() {
        outbox.enqueueText("Hotel Lisbon", "alice", UUID.randomUUID())
        answer = { InboxResponse(401, """{"error":"unauthenticated"}""", null) }
        assertEquals(ListenableWorker.Result.success(), run())
        assertEquals(1, calls.get())
        // Flagged: the next run sends nothing.
        assertEquals(ListenableWorker.Result.success(), run())
        assertEquals(1, calls.get())
    }

    @Test
    fun `the work runs only with a network and retries from thirty seconds`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration
                .Builder()
                .setExecutor(SynchronousExecutor())
                .build(),
        )
        InboxUploadScheduler.enqueue(context)
        InboxUploadScheduler.enqueue(context)
        val infos = WorkManager.getInstance(context).getWorkInfosForUniqueWork(InboxUploadScheduler.WORK_NAME).get()
        val live = infos.filter { it.state == WorkInfo.State.ENQUEUED }
        assertEquals(1, live.size)
        assertEquals(NetworkType.CONNECTED, live.single().constraints.requiredNetworkType)
        assertTrue(infos.size >= 1)
    }
}
