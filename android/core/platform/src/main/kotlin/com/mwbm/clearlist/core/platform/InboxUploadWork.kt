package com.mwbm.clearlist.core.platform

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mwbm.clearlist.core.data.inbox.InboxDrainReport
import com.mwbm.clearlist.core.data.inbox.InboxUploader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Where the upload worker finds the app's [InboxUploader]. WorkManager makes workers by class name, so the application hands
 * the uploader over once, at start-up ([install]), before any worker can run; it is built on first use.
 */
public object InboxUploadRuntime {
    @Volatile
    private var provider: (() -> InboxUploader)? = null

    @Volatile
    private var afterDrain: suspend () -> Unit = {}

    public fun install(provider: () -> InboxUploader) {
        this.provider = provider
    }

    /** [block] runs once the worker has sent what it could: the inbox reads its state again (they may have been received). */
    public fun onDrained(block: suspend () -> Unit) {
        afterDrain = block
    }

    /** Forgets the uploader (tests). */
    public fun reset() {
        provider = null
        afterDrain = {}
    }

    internal suspend fun drained() = afterDrain()

    internal fun uploader(): InboxUploader? = provider?.invoke()
}

/**
 * Sends the Smart Inbox outbox in the background (iOS's background `URLSession`, ServicesInboxUploader.swift): for each account
 * with something waiting, [InboxUploader.drain]. It runs only with a network, and when something is still waiting afterwards (a
 * server error, an offline send, an item in its backoff) it asks WorkManager to try again, 30 s then doubling. Items a 401 flagged,
 * or an account with no key, wait for the app to register a key and call [InboxUploadScheduler.enqueue] again. After 24 hours of
 * failing an item becomes `failed` and stops being retried.
 */
public class InboxUploadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val uploader = InboxUploadRuntime.uploader() ?: return Result.retry()
        var again = false
        val scopes = withContext(Dispatchers.IO) { uploader.outbox.scopesWithPendingUpload() }
        for (scope in scopes) {
            val report = withContext(Dispatchers.IO) { uploader.drain(scope) }
            when (report.skipped) {
                null -> if (report.pending > 0 && !report.keyRejected) again = true
                InboxDrainReport.Skip.STORAGE_UNAVAILABLE -> again = true
                InboxDrainReport.Skip.NO_KEY, InboxDrainReport.Skip.NEEDS_REGISTRATION -> Unit
            }
        }
        // Whatever it sent, the inbox reads its state again; a failure there is the next poll's.
        runCatching { InboxUploadRuntime.drained() }
        return if (again) Result.retry() else Result.success()
    }
}

/** Starts the upload worker. */
public object InboxUploadScheduler {
    public const val WORK_NAME: String = "clearlist.inbox.upload"

    /**
     * Sends what is waiting as soon as there is a network. A worker already queued or retrying is replaced, so a new capture
     * never waits for an old backoff (each item keeps its own wait in the uploader).
     */
    public fun enqueue(context: Context) {
        val request =
            OneTimeWorkRequestBuilder<InboxUploadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }
}
