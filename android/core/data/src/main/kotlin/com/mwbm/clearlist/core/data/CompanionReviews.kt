package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.featureslogic.ReviewQueueItem
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.GroupError
import com.mwbm.clearlist.core.network.ReviewAction
import com.mwbm.clearlist.core.network.ReviewReply
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What [CompanionReviews] needs from the server; the app uses [SyncEngineReviewBackend] and the tests a fake. */
public interface ReviewBackend {
    /** Whether the app has a session to send with (iOS `hasSession`). */
    public val hasSession: Boolean

    /** One `clearlist_review_ticks` call, followed by what the app does after one: tells the ticker, pulls the list. */
    public suspend fun review(
        listId: UUID,
        items: List<UUID>,
        action: ReviewAction,
    ): ReviewReply
}

/** The app's own session and sync engine ([SharedListSyncEngine.reviewTicks] sends it, tells the ticker and pulls the list). */
public class SyncEngineReviewBackend(
    private val engine: SharedListSyncEngine,
    private val auth: AuthClient,
) : ReviewBackend {
    override val hasSession: Boolean get() = auth.isAuthenticated

    override suspend fun review(
        listId: UUID,
        items: List<UUID>,
        action: ReviewAction,
    ): ReviewReply = engine.reviewTicks(listId, items, action)
}

/** Where a failure line is kept for the Chores widget (iOS `clearlist.widgetNotices`; Android: the widget module's DataStore). */
public interface ReviewNotices {
    public suspend fun write(
        accountScope: String,
        text: String,
        now: Instant,
    )

    /** A later success clears notices of the same kind (W18). */
    public suspend fun clear(accountScope: String)
}

/** The failure lines (W18; OWNER REVIEW, words in the widget's strings.xml). */
public interface ReviewTexts {
    public fun notAdmin(list: String?): String

    public val signIn: String
    public val failed: String
}

/** How a failed call reads (W18). */
public enum class ReviewFailure {
    /** No connection, or no answer within the limit: queue it. */
    NETWORK,

    /** 401, or no session. */
    SIGNED_OUT,

    /** 400, 403 or 42501: the server refuses, and will every time. */
    REFUSED,
    OTHER,
    ;

    public companion object {
        public fun classify(error: Throwable): ReviewFailure =
            when (error) {
                is TimeoutCancellationException, is IOException -> NETWORK
                is SupabaseError.NotAuthenticated, is SharedListError.NotAuthenticated, is SharedListError.NotConfigured -> SIGNED_OUT
                is GroupError ->
                    when (error.reason) {
                        GroupError.Reason.NOT_ADMIN, GroupError.Reason.FORBIDDEN, GroupError.Reason.OWNER_ONLY -> REFUSED
                        GroupError.Reason.ACCOUNT_UNAVAILABLE -> SIGNED_OUT
                        else -> status(error.status)
                    }
                is SupabaseError.Http -> status(error.status)
                else -> OTHER
            }

        private fun status(status: Int): ReviewFailure =
            when (status) {
                401 -> SIGNED_OUT
                400, 403 -> REFUSED
                408, 429, in 500..599 -> NETWORK
                else -> OTHER
            }
    }
}

/**
 * The app's half of a Chores-widget approval (iOS `CompanionReview`, ServicesCompanionReview.swift; docs/widgets/DESIGN.md W17 to
 * W19). The widget's Approve button runs in the app's own process (Glance's action callback), so the review is sent with the app's
 * session and the widget never holds one. [perform] checks the lists, shows the approval at once ([approved], which
 * [WidgetLists] lays over what Room holds), sends `clearlist_review_ticks` and, on a network failure, queues the review
 * under `clearlist.sharedSync.<scope>.reviewQueue` and keeps showing it approved; [drain] sends the queue when the app is online.
 * A refusal puts the item back and writes a notice.
 */
public class CompanionReviews(
    private val prefs: PreferenceStore,
    private val backend: ReviewBackend,
    private val notices: ReviewNotices,
    private val texts: ReviewTexts,
    /** The lists as the widget sees them now, for the admin check (iOS `readWidgetData`). */
    private val lists: suspend () -> List<WidgetListSnapshot>,
    /** The signed-in account's scope now. */
    private val accountScope: () -> String,
    private val clock: () -> Instant = Instant::now,
    private val timeout: Duration = TIMEOUT,
) {
    /** What `perform` did. */
    public sealed interface Outcome {
        /** The server approved them. */
        public data object Approved : Outcome

        /** It couldn't be reached: queued, and shown as approved until the app sends it. */
        public data object Queued : Outcome

        /** Nothing was sent; [notice] says why (empty when the request named no items). */
        public data class Refused(
            val notice: String,
        ) : Outcome
    }

    private val inFlight = MutableStateFlow<Set<String>>(emptySet())
    private val queuedIds = MutableStateFlow<Set<String>>(emptySet())
    private val shown = MutableStateFlow<Set<String>>(emptySet())
    private val draining = Mutex()

    /** Lowercase ids of items the person approved that the server hasn't answered for yet ([WidgetLists] shows them approved). */
    public val approved: StateFlow<Set<String>> = shown.asStateFlow()

    /** Reads the queue for the account now (a launch, or an account change): what it holds is shown approved. */
    public fun restore() {
        queuedIds.value =
            readQueue(accountScope())
                .filter { it.action != "reject" }
                .flatMap { it.itemIds }
                .map { it.lowercase() }
                .toSet()
        publish()
    }

    private fun publish() {
        shown.value = inFlight.value + queuedIds.value
    }

    /** W18. [listId] and [itemIds] are lowercase; [scope] is the account the widget drew them for. */
    public suspend fun perform(
        listId: String,
        itemIds: List<String>,
        scope: String,
        action: ReviewAction = ReviewAction.CONFIRM,
    ): Outcome {
        val now = clock()
        // 0. Only for the account the widget was drawn for (a stale widget after an account change does nothing).
        if (scope != accountScope()) return Outcome.Refused("")
        // 1. The lists must show this person approving on the list.
        val list = lists().firstOrNull { it.id.equals(listId, ignoreCase = true) && it.accountScope == scope }
        val listUuid = Ids.parse(listId)
        if (list == null || list.isAdmin != true || listUuid == null) return stop(texts.notAdmin(list?.name), scope, now)
        // Valid and unique, then at most MAX_ITEMS (iOS `CompanionReviewSupport.parse`).
        val items = itemIds.mapNotNull(Ids::parse).distinct().take(MAX_ITEMS)
        if (items.isEmpty()) return Outcome.Refused("")
        val keys = items.map { Ids.wire(it) }.toSet()

        // 2. Show the approval at once (a rejection has nothing to show: the item just stops waiting once the server says so).
        if (action == ReviewAction.CONFIRM) {
            inFlight.value += keys
            publish()
        }

        // 3. Send it.
        if (!backend.hasSession) return revert(keys, texts.signIn, scope, now)
        return try {
            withTimeout(timeout) { backend.review(listUuid, items, action) }
            inFlight.value -= keys
            publish()
            notices.clear(scope)
            Outcome.Approved
        } catch (error: Throwable) {
            if (error is CancellationException && error !is TimeoutCancellationException) {
                inFlight.value -= keys
                publish()
                throw error
            }
            when (ReviewFailure.classify(error)) {
                ReviewFailure.NETWORK -> {
                    enqueue(
                        ReviewQueueItem(
                            listId.lowercase(),
                            keys.toList(),
                            if (action ==
                                ReviewAction.REJECT
                            ) {
                                "reject"
                            } else {
                                "confirm"
                            },
                            now,
                        ),
                        scope,
                    )
                    inFlight.value -= keys
                    publish()
                    Outcome.Queued
                }
                ReviewFailure.SIGNED_OUT -> revert(keys, texts.signIn, scope, now)
                ReviewFailure.REFUSED -> revert(keys, texts.notAdmin(list.name), scope, now)
                ReviewFailure.OTHER -> revert(keys, texts.failed, scope, now)
            }
        }
    }

    /**
     * W19. Sends each queued review in order. A success or a definite refusal acknowledges it (a refusal also writes a notice); a
     * network error or a missing session keeps it, and stops: the rest would fail the same way.
     */
    public suspend fun drain(scope: String = accountScope()) {
        if (scope != accountScope() || !backend.hasSession || !draining.tryLock()) return
        try {
            val entries = readQueue(scope)
            if (entries.isEmpty()) return
            val processed = mutableListOf<ReviewQueueItem>()
            var notice: String? = null
            for (entry in entries) {
                val list = Ids.parse(entry.listId)
                val items = entry.itemIds.mapNotNull(Ids::parse)
                if (list == null || items.isEmpty()) {
                    processed += entry
                    continue
                }
                val action = if (entry.action == "reject") ReviewAction.REJECT else ReviewAction.CONFIRM
                try {
                    withTimeout(timeout) { backend.review(list, items, action) }
                    processed += entry
                } catch (error: Throwable) {
                    if (error is CancellationException && error !is TimeoutCancellationException) throw error
                    when (ReviewFailure.classify(error)) {
                        ReviewFailure.NETWORK, ReviewFailure.SIGNED_OUT -> break
                        ReviewFailure.REFUSED -> {
                            processed += entry
                            val name = lists().firstOrNull { it.id.equals(entry.listId, ignoreCase = true) }?.name
                            notice = texts.notAdmin(name)
                        }
                        // Not a refusal and not the network: waiting won't change it. Drop it with a notice.
                        ReviewFailure.OTHER -> {
                            processed += entry
                            notice = texts.failed
                        }
                    }
                }
            }
            if (processed.isEmpty()) return
            writeQueue(scope, entries - processed.toSet())
            if (notice != null) notices.write(scope, notice, clock()) else notices.clear(scope)
        } finally {
            draining.unlock()
        }
    }

    /** Whether any review waits to be sent for the account now. */
    public fun hasQueued(): Boolean = readQueue(accountScope()).isNotEmpty()

    private suspend fun stop(
        text: String,
        scope: String,
        now: Instant,
    ): Outcome {
        notices.write(scope, text, now)
        return Outcome.Refused(text)
    }

    private suspend fun revert(
        keys: Set<String>,
        text: String,
        scope: String,
        now: Instant,
    ): Outcome {
        inFlight.value -= keys
        publish()
        return stop(text, scope, now)
    }

    private fun enqueue(
        item: ReviewQueueItem,
        scope: String,
    ) {
        writeQueue(scope, readQueue(scope) + item)
    }

    private fun readQueue(scope: String): List<ReviewQueueItem> =
        prefs
            .getString(key(scope))
            .orEmpty()
            .lineSequence()
            .mapNotNull { line ->
                val parts = line.split('|')
                if (parts.size != 4) return@mapNotNull null
                val at = parts[3].toLongOrNull() ?: return@mapNotNull null
                ReviewQueueItem(parts[0], parts[1].split(',').filter { it.isNotEmpty() }, parts[2], Instant.ofEpochMilli(at))
            }.toList()

    private fun writeQueue(
        scope: String,
        entries: List<ReviewQueueItem>,
    ) {
        if (entries.isEmpty()) {
            prefs.remove(key(scope))
        } else {
            prefs.putString(
                key(scope),
                entries.joinToString("\n") { "${it.listId}|${it.itemIds.joinToString(",")}|${it.action}|${it.requestedAt.toEpochMilli()}" },
            )
        }
        if (scope == accountScope()) {
            queuedIds.value =
                entries
                    .filter { it.action != "reject" }
                    .flatMap { it.itemIds }
                    .map { it.lowercase() }
                    .toSet()
            publish()
        }
    }

    public companion object {
        /** How long a call waits before it is queued (W18). */
        public val TIMEOUT: Duration = 10.seconds

        /** The most items one review names (W17). */
        public const val MAX_ITEMS: Int = 50

        // Under the engine's own prefix, so deleting the account sweeps it with the rest.
        private fun key(scope: String): String = "clearlist.sharedSync.$scope.reviewQueue"
    }
}
