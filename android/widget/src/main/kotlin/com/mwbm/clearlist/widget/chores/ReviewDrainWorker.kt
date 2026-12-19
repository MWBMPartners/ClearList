package com.mwbm.clearlist.widget.chores

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.mwbm.clearlist.widget.WidgetEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Sends the queued reviews once the device is online (docs/widgets/DESIGN.md W19, "on reconnect"); retried while any is still kept. */
public class ReviewDrainWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val reviews = EntryPointAccessors.fromApplication(applicationContext, WidgetEntryPoint::class.java).companionReviews()
        withContext(Dispatchers.Main.immediate) { reviews.drain() }
        return if (reviews.hasQueued()) Result.retry() else Result.success()
    }
}
