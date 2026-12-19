package com.mwbm.clearlist.widget.chores

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.mwbm.clearlist.core.data.CompanionReviews
import com.mwbm.clearlist.widget.WidgetEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A tap on the Chores widget's Approve or Approve All (iOS `ApproveTicksIntent`, docs/widgets/DESIGN.md W17): the ticks are approved
 * with [CompanionReviews], which runs here, in the app's own process (Glance starts it if it isn't running), with the app's own
 * session. The widget holds none and nothing it draws can send a review by itself. The approval shows at once (the widget reads the
 * app's store with the approved items laid over it), a network failure queues it and a refusal writes a notice
 * ([com.mwbm.clearlist.widget.WidgetNotices]). "Approve All" shows only when every waiting tick is on one list, so it is one review (at most 50 items), as on iOS.
 */
public class ApproveTicksAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val requests = parse(parameters[REQUESTS])
        val accountScope = parameters[ACCOUNT_SCOPE] ?: return
        if (requests.isEmpty() || accountScope.isEmpty()) return
        val reviews = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java).companionReviews()
        // The sync engine is confined to the main thread.
        withContext(Dispatchers.Main.immediate) {
            for ((listId, itemIds) in requests) approve(reviews, listId, itemIds, accountScope)
        }
        if (reviews.hasQueued()) planDrain(context)
    }

    public companion object {
        /** `<list id>=<item id>,<item id>;<list id>=…`, lowercase: what to approve, by list. */
        public val REQUESTS: ActionParameters.Key<String> = ActionParameters.Key("clearlist.approveRequests")
        public val ACCOUNT_SCOPE: ActionParameters.Key<String> = ActionParameters.Key("clearlist.accountScope")

        internal const val DRAIN_WORK: String = "clearlist.widget.reviewDrain"

        /** Approves [itemIds] on [listId]; what the app did with them. */
        public suspend fun approve(
            reviews: CompanionReviews,
            listId: String,
            itemIds: List<String>,
            accountScope: String,
        ): CompanionReviews.Outcome = reviews.perform(listId, itemIds, accountScope)

        /** [requests] as a parameter value, at most [CompanionReviews.MAX_ITEMS] items for each list. */
        public fun encode(requests: Map<String, List<String>>): String =
            requests.entries.joinToString(
                ";",
            ) { (list, ids) -> "${list.lowercase()}=${ids.take(CompanionReviews.MAX_ITEMS).joinToString(",") { it.lowercase() }}" }

        public fun parse(value: String?): List<Pair<String, List<String>>> =
            value
                .orEmpty()
                .split(';')
                .mapNotNull { part ->
                    val list = part.substringBefore('=', "")
                    val ids = part.substringAfter('=', "").split(',').filter { it.isNotEmpty() }
                    if (list.isEmpty() || ids.isEmpty()) null else list to ids
                }

        /** The app sends a queued review as soon as it is online (W19: on reconnect). */
        public fun planDrain(context: Context) {
            val request =
                OneTimeWorkRequestBuilder<ReviewDrainWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build()
            WorkManager.getInstance(context).enqueueUniqueWork(DRAIN_WORK, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
