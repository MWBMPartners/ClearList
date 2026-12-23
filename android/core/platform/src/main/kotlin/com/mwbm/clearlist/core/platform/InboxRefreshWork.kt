package com.mwbm.clearlist.core.platform

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mwbm.clearlist.core.data.inbox.InboxBackgroundRefresh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Where the refresh worker finds the app's inbox. WorkManager makes workers by class name, so the application hands it over
 * once, at start-up ([install]), before any worker can run.
 */
public object InboxRefreshRuntime {
    internal class Inbox(
        val enabled: () -> Boolean,
        val scope: () -> String?,
        val refresh: suspend (String) -> Unit,
    )

    @Volatile
    internal var inbox: Inbox? = null
        private set

    /**
     * [enabled] is smart filing's switch, [scope] the signed-in account's (null for a guest), and [refresh] sends what that
     * account has waiting, then reads the inbox's state and applies what is approved.
     */
    public fun install(
        enabled: () -> Boolean,
        scope: () -> String?,
        refresh: suspend (scope: String) -> Unit,
    ) {
        inbox = Inbox(enabled, scope, refresh)
    }

    /** Forgets the inbox (tests). */
    public fun reset() {
        inbox = null
    }
}

/**
 * Reads the Smart Inbox's state while the app is closed, so approved items are applied (iOS `InboxBackgroundRefresh`,
 * ServicesInboxNotify.swift). [InboxBackgroundRefresh.pull] holds iOS's guards. A failure is the next run's, or the app's when
 * it is next opened.
 */
public class InboxRefreshWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val inbox = InboxRefreshRuntime.inbox ?: return Result.retry()
        try {
            val scope = inbox.scope()
            // `pull` runs the block only with a scope.
            InboxBackgroundRefresh.pull(inbox.enabled(), scope) { inbox.refresh(scope.orEmpty()) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // As iOS's task, which only reports that it didn't finish: the next one is already due.
        }
        return Result.success()
    }
}

/** Starts and stops the refresh. */
public object InboxRefreshScheduler {
    public const val WORK_NAME: String = "clearlist.inbox.refresh"

    /**
     * Runs the refresh while [wanted] (smart filing on and an account signed in) and cancels it when not. Android holds no
     * unread files, so iOS's 15-minute case has no counterpart.
     */
    public fun follow(
        context: Context,
        wanted: Flow<Boolean>,
        scope: CoroutineScope,
    ) {
        scope.launch {
            wanted.distinctUntilChanged().collect {
                // androidx.startup has it ready before the application starts; a JVM test of the whole app has none.
                if (!WorkManager.isInitialized()) return@collect
                if (it) schedule(context) else cancel(context)
            }
        }
    }

    /**
     * Every [InboxBackgroundRefresh.INTERVAL_SECONDS] with a network, the first run one interval from now (iOS's
     * `earliestBeginDate`). One already scheduled is kept, so opening the app never puts the next run off.
     */
    private fun schedule(context: Context) {
        val request =
            PeriodicWorkRequestBuilder<InboxRefreshWorker>(InboxBackgroundRefresh.INTERVAL_SECONDS, TimeUnit.SECONDS)
                .setInitialDelay(InboxBackgroundRefresh.INTERVAL_SECONDS, TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
        WorkManager
            .getInstance(context.applicationContext)
            .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private fun cancel(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
    }
}
