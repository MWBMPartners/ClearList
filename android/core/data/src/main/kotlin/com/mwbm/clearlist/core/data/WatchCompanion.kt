package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ToggleRequest
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.core.wear.WatchInboxError
import com.mwbm.clearlist.core.wear.WatchItemSnapshot
import com.mwbm.clearlist.core.wear.WatchListSnapshot
import com.mwbm.clearlist.core.wear.WatchMessage
import com.mwbm.clearlist.core.wear.WatchPayload
import com.mwbm.clearlist.core.wear.WatchToggle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

/** The watches as the phone reaches them: the Wear OS Data Layer in the app, a fake in tests. */
public interface WatchLink {
    /** A watch with Clearlist on it is paired and connected (iOS `isPaired && isWatchAppInstalled`). */
    public suspend fun canReachWatchApp(): Boolean

    /** Replaces the lists every watch has (iOS `updateApplicationContext`). */
    public suspend fun putLists(context: PhoneListsContext)

    /** Answers the watch [node]; false when it couldn't be sent (it asks again, iOS `deliver`'s fallback). */
    public suspend fun send(
        node: String,
        message: WatchMessage,
    ): Boolean
}

/** Applies one tick from the watch: [CompanionToggles] in the app, as the widget's and the shopping notification's are. */
public fun interface WatchToggleApplier {
    public suspend fun apply(
        request: ToggleRequest,
        accountScope: String,
    )
}

/**
 * The watch operations this phone has taken, by account (iOS `AppGroupInbox.State.completedIDs`, its record of
 * redeliverable operations, UtilitiesAppGroup.swift:734-740): the newest [LIMIT] ids, oldest first. Retries arrive long
 * before a thousand later ticks, and each watch's sequence still refuses anything older. Swept with the account's
 * other queues ([SharedListSyncEngine]'s `clearlist.coopQueue.<scope>.` keys).
 */
public class WatchOperationLog(
    private val prefs: PreferenceStore,
) {
    public fun contains(
        scope: String,
        id: UUID,
    ): Boolean = id in ids(scope)

    /** Records [id] as taken; true when it's new. */
    public fun record(
        scope: String,
        id: UUID,
    ): Boolean {
        val ids = ids(scope)
        if (id in ids) return false
        prefs.putString(key(scope), (ids + id).takeLast(LIMIT).joinToString(",") { WatchMessage.uuidString(it) })
        return true
    }

    public fun ids(scope: String): List<UUID> =
        prefs
            .getString(key(scope))
            .orEmpty()
            .split(',')
            .mapNotNull { WatchMessage.parseUuid(it) }

    public companion object {
        /** iOS `completedIDLimit`. */
        public const val LIMIT: Int = 1000

        public fun key(scope: String): String = "${SharedListSyncEngine.QUEUE_PREFIX}.$scope.watchCompletedIDs"
    }
}

/**
 * The phone's side of the watch link (iOS `WatchConnectivityService`, ServicesWatchConnectivityService.swift): it sends
 * the watch the lists the widget shows ([WidgetLists], iOS's App Group snapshot) whenever they change, as a snapshot
 * that fits ([WatchPayload]), and applies the watch's ticks.
 *
 * A tick comes as a queued operation with its id ([WatchMessage.Toggle]). One for another account is refused with iOS's
 * words, so the watch drops it. Any other is applied once, through [WatchToggleApplier] (a view-only copy's, or one not
 * newer than the last from that watch, changes nothing), recorded ([WatchOperationLog]) and acknowledged; a redelivery
 * of one already taken is acknowledged again without being applied, since the watch keeps a tick until it hears back.
 * Where iOS queues the tick for the app, Android applies it at once in the app's process.
 */
public class WatchCompanion(
    private val link: WatchLink,
    private val log: WatchOperationLog,
    private val applier: WatchToggleApplier,
    /** The account signed in now (or the guest's). */
    private val accountScope: () -> String,
    private val clock: () -> Instant = Instant::now,
) {
    private data class WatchContent(
        val lists: List<WatchListSnapshot>,
        val accountScope: String,
        val groceryListId: String,
    )

    private val publishing = Mutex()
    private val receiving = Mutex()

    /** What the watch last received, so an unchanged snapshot isn't sent again. */
    private var lastSent: WatchContent? = null

    private val latest = MutableStateFlow<ScopedWidgetData?>(null)

    private val refused = MutableStateFlow<String?>(null)

    /**
     * Why the phone last refused a watch's tick, which the phone shows too ("Couldn't Save Changes": iOS posts
     * `appGroupQueueFailure` for every refusal, ServicesWatchConnectivityService.swift `receiveToggle`, and ContentView shows
     * it, ContentView.swift:222-224, :248-254); null once seen ([refusalSeen]).
     */
    public val refusal: StateFlow<String?> = refused.asStateFlow()

    /** The phone's alert for [refusal] was dismissed. */
    public fun refusalSeen() {
        refused.value = null
    }

    /** Follows the lists from now on, sending each change (iOS republishes as the App Group's snapshot changes). */
    @OptIn(FlowPreview::class)
    public fun follow(
        lists: Flow<ScopedWidgetData>,
        scope: CoroutineScope,
    ): Job =
        scope.launch {
            lists.debounce(SETTLE).collect {
                latest.value = it
                publish(it)
            }
        }

    /**
     * A watch with Clearlist connected (iOS's session activating, which can mean another watch): it gets the lists now
     * rather than at their next change.
     */
    public suspend fun watchConnected() {
        publishing.withLock { lastSent = null }
        publish(latest.filterNotNull().first())
    }

    /** A message from the watch [node]: a tick, or a request for the lists (iOS `handle(_:)`). */
    public suspend fun receive(
        node: String,
        message: WatchMessage,
    ) {
        when (message) {
            is WatchMessage.Toggle -> link.send(node, receiveToggle(message))
            WatchMessage.RequestSync -> publish(latest.filterNotNull().first(), force = true)
            is WatchMessage.Receipt -> Unit
        }
    }

    /** iOS `receiveToggle`: the answer the watch gets; a refusal is the phone's to show too ([refusal]). */
    internal suspend fun receiveToggle(message: WatchMessage.Toggle): WatchMessage.Receipt =
        receiving
            .withLock {
                val scope = message.accountScope
                val id = message.operationId
                if (scope != accountScope()) {
                    return@withLock WatchMessage.Receipt(false, id, scope, WatchInboxError.ACCOUNT_CHANGED.message)
                }
                // Taken already: acknowledged again, since the watch keeps a tick until it hears back.
                if (log.contains(scope, id)) return@withLock WatchMessage.Receipt(true, id, scope)
                try {
                    applier.apply(message.toggle.request(), scope)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Not taken: the watch keeps it and shows why, and sends it again.
                    return@withLock WatchMessage.Receipt(false, id, scope, e.message ?: WatchInboxError.UNAVAILABLE.message)
                }
                log.record(scope, id)
                WatchMessage.Receipt(true, id, scope)
            }.also { receipt -> if (!receipt.accepted) refused.value = receipt.message }

    /**
     * Sends the watch [current] when it changed (or [force], when the watch asks), as the largest snapshot that fits
     * (iOS `sendListsToWatch`). The timestamp only makes a forced resend a change the Data Layer delivers.
     */
    public suspend fun publish(
        current: ScopedWidgetData,
        force: Boolean = false,
    ): Unit =
        publishing.withLock {
            val lists = current.data.lists.map(::watchSnapshot)
            val content = WatchContent(lists, current.accountScope, current.data.groceryId)
            if (!force && content == lastSent) return@withLock
            if (!link.canReachWatchApp()) return@withLock
            val (_, bytes) = WatchPayload.fitting(lists, current.data.groceryId) ?: return@withLock
            link.putLists(PhoneListsContext(current.accountScope, bytes, current.data.groceryId, WatchMessage.seconds(clock())))
            lastSent = content
        }

    public companion object {
        /** Ticks in a row settle before the lists go (the widget waits as long, `WidgetUpdates`). */
        public val SETTLE: kotlin.time.Duration = 300.milliseconds

        /** A list as the watch reads it: iOS sends its App Group snapshot as is (the widget's countdown stays on the phone). */
        public fun watchSnapshot(list: WidgetListSnapshot): WatchListSnapshot =
            WatchListSnapshot(
                id = list.id,
                name = list.name,
                emoji = list.emoji,
                accentColorHex = list.accentColorHex,
                isPinned = list.isPinned,
                budget = list.budget,
                estimatedSpend = list.estimatedSpend,
                items =
                    list.items.map {
                        WatchItemSnapshot(it.id, it.name, it.emoji, it.quantity, it.unit, it.isChecked, it.category)
                    },
                accountScope = list.accountScope,
                isReadOnly = list.isReadOnly,
                groupName = list.groupName,
            )

        /** The empty lists of an account, as [publish] reads them. */
        public fun empty(scope: String): ScopedWidgetData = ScopedWidgetData(scope, WidgetData.EMPTY)

        private fun WatchToggle.request(): ToggleRequest =
            ToggleRequest(listId, itemId, targetChecked, requestedAt, sourceId, sourceSequence)
    }
}
