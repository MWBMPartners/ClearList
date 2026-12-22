package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.AppIntentHelpers
import com.mwbm.clearlist.core.featureslogic.NowNextEntries
import com.mwbm.clearlist.core.featureslogic.NowNextEntry
import com.mwbm.clearlist.core.featureslogic.ToggleRequest
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.wear.CookingGlance
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.core.wear.WatchInboxError
import com.mwbm.clearlist.core.wear.WatchItemSnapshot
import com.mwbm.clearlist.core.wear.WatchListSnapshot
import com.mwbm.clearlist.core.wear.WatchMessage
import com.mwbm.clearlist.core.wear.WatchNowNext
import com.mwbm.clearlist.core.wear.WatchPayload
import com.mwbm.clearlist.core.wear.WatchReviewAction
import com.mwbm.clearlist.core.wear.WatchToggle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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

/** Adds the text a watch sent to a list by the List Rules (W32): throws the reason the watch shows when it can't. */
public fun interface WatchAddApplier {
    public suspend fun add(
        listId: String,
        text: String,
        accountScope: String,
    )
}

/** The watch's add can't be made (the rules, a list gone): [message] is what the watch shows. */
public class WatchAddRefused(
    message: String,
) : Exception(message)

/** Sends the review a watch asked for (W33): [CompanionReviews] in the app. */
public fun interface WatchReviewApplier {
    public suspend fun review(
        listId: String,
        itemIds: List<String>,
        action: WatchReviewAction,
        accountScope: String,
    ): CompanionReviews.Outcome
}

/**
 * Adds a watch's text through the same path as a shared item ([ShareImports.addItems]), after the rules: only to the list the
 * watch named, only where the person may add ([WidgetListSnapshot.canAdd]), the text split into names as spoken input is
 * ([AppIntentHelpers.splitItemNames], where iOS splits on the watch).
 */
public class StoreWatchAdds(
    private val lists: suspend () -> List<WidgetListSnapshot>,
    private val addItems: suspend (listId: String, scope: String, names: List<String>) -> ShareResult,
) : WatchAddApplier {
    public constructor(shares: ShareImports, lists: suspend () -> List<WidgetListSnapshot>) :
        this(lists, { listId, scope, names -> shares.addItems(listId, scope, names, null) })

    override suspend fun add(
        listId: String,
        text: String,
        accountScope: String,
    ) {
        val list = lists().firstOrNull { it.id.equals(listId, ignoreCase = true) && it.accountScope == accountScope }
        if (list == null) throw WatchAddRefused(WatchInboxError.ACCOUNT_CHANGED.message)
        if (list.canAdd != true) throw WatchAddRefused(NO_ADD)
        // At most 20 names of at most 200 characters, as the phone takes a watch's add (iOS `maxAddNames`, `maxAddNameLength`).
        val names = AppIntentHelpers.splitItemNames(text).take(MAX_NAMES).map { it.take(MAX_NAME_LENGTH) }
        if (names.isEmpty()) throw WatchAddRefused(NOTHING)
        when (addItems(list.id, accountScope, names)) {
            ShareResult.AccountChanged -> throw WatchAddRefused(WatchInboxError.ACCOUNT_CHANGED.message)
            ShareResult.NoList -> throw WatchAddRefused(NO_ADD)
            // The list went between the check and the add: the share path puts the items on the primary list, as it does for a share.
            is ShareResult.Redirected, is ShareResult.Added -> Unit
        }
    }

    private companion object {
        /** The phone's own words for it (`ItemRules.addRefusal`). */
        const val NO_ADD = "Only admins can add items to this list."

        /** iOS's "There was nothing to add." (OWNER REVIEW: the watch shows it). */
        const val NOTHING = "There was nothing to add."
        const val MAX_NAMES = 20
        const val MAX_NAME_LENGTH = 200
    }
}

/** What the watch's look needs from the phone besides its lists: the app's style and the next plans (W39). */
public data class WatchLook(
    val style: String? = null,
    val nowNext: List<WatchNowNext> = emptyList(),
) {
    public companion object {
        public val NONE: WatchLook = WatchLook()
    }
}

/** What the watch's look follows (W39): the app's style, and the next plans from the Now and Next feed, at most four. */
public object WatchLooks {
    public fun flow(
        settings: AppSettings,
        nowNext: Flow<NowNextData>,
        clock: () -> Instant = Instant::now,
    ): Flow<WatchLook> =
        combine(settings.flow(AppSetting.APP_STYLE), nowNext) { style, data ->
            val now = clock()
            WatchLook(style.raw, NowNextEntries.of(data.plans, data.trips, now.epochSecond).take(WatchNowNext.MAX).map(::watchNowNext))
        }

    /** A plan as the watch reads it. */
    public fun watchNowNext(e: NowNextEntry): WatchNowNext =
        WatchNowNext(
            e.tripID,
            e.tripName,
            e.tripEmoji,
            e.accentColorHex,
            e.stopID,
            e.day,
            e.planID,
            e.planName,
            e.start,
            e.leaveBy,
            e.caption,
            e.startText,
            e.journey,
            e.modeSymbol,
            e.directionsLink,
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
    /** Adds from the watch (W32); none: refused. */
    private val adds: WatchAddApplier? = null,
    /** Reviews from the watch (W33); none: refused. */
    private val reviews: WatchReviewApplier? = null,
    private val clock: () -> Instant = Instant::now,
) {
    private data class WatchContent(
        val lists: List<WatchListSnapshot>,
        val accountScope: String,
        val groceryListId: String,
        val style: String?,
        val nowNext: List<WatchNowNext>,
        val cooking: CookingGlance?,
    )

    private val publishing = Mutex()
    private val receiving = Mutex()

    /** What the watch last received, so an unchanged snapshot isn't sent again. */
    private var lastSent: WatchContent? = null

    private val latest = MutableStateFlow<ScopedWidgetData?>(null)

    /** The style and plans the watch last got (or will get next). */
    @Volatile private var look: WatchLook = WatchLook.NONE

    /** The cooking step the watch last got (or will get next). */
    @Volatile private var cooking: CookingGlance? = null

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
        looks: Flow<WatchLook> = flowOf(WatchLook.NONE),
        steps: Flow<CookingGlance?> = flowOf(null),
    ): Job =
        scope.launch {
            combine(lists, looks, steps) { data, current, step -> Triple(data, current, step) }
                .debounce(SETTLE)
                .collect { (data, current, step) ->
                    latest.value = data
                    look = current
                    cooking = step
                    publish(data)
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
            is WatchMessage.Add -> link.send(node, receiveAdd(message))
            is WatchMessage.Review -> link.send(node, receiveReview(message))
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

    /** An add from the watch (W32): taken once, by the rules; a refusal is the watch's to show. */
    internal suspend fun receiveAdd(message: WatchMessage.Add): WatchMessage.Receipt =
        receiving.withLock {
            val scope = message.accountScope
            val id = message.operationId
            if (scope != accountScope()) return@withLock WatchMessage.Receipt(false, id, scope, WatchInboxError.ACCOUNT_CHANGED.message)
            if (log.contains(scope, id)) return@withLock WatchMessage.Receipt(true, id, scope)
            val applier = adds ?: return@withLock WatchMessage.Receipt(false, id, scope, WatchInboxError.UNAVAILABLE.message)
            try {
                applier.add(message.listId, message.text, scope)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withLock WatchMessage.Receipt(false, id, scope, e.message ?: WatchInboxError.UNAVAILABLE.message)
            }
            log.record(scope, id)
            WatchMessage.Receipt(true, id, scope)
        }

    /**
     * A review from the watch (W33): the phone sends it with its own session ([CompanionReviews]). A review that is queued
     * because the phone is offline counts as taken; a refusal comes back with its notice for the watch to show.
     */
    internal suspend fun receiveReview(message: WatchMessage.Review): WatchMessage.Receipt =
        receiving
            .withLock {
                val scope = message.accountScope
                val id = message.operationId
                if (scope != accountScope()) return@withLock WatchMessage.Receipt(false, id, scope, WatchInboxError.ACCOUNT_CHANGED.message)
                if (log.contains(scope, id)) return@withLock WatchMessage.Receipt(true, id, scope)
                val applier = reviews ?: return@withLock WatchMessage.Receipt(false, id, scope, WatchInboxError.UNAVAILABLE.message)
                val outcome =
                    try {
                        applier.review(message.listId, message.itemIds, message.action, scope)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        return@withLock WatchMessage.Receipt(false, id, scope, e.message ?: WatchInboxError.UNAVAILABLE.message)
                    }
                when (outcome) {
                    CompanionReviews.Outcome.Approved, CompanionReviews.Outcome.Queued -> {
                        log.record(scope, id)
                        WatchMessage.Receipt(true, id, scope)
                    }
                    is CompanionReviews.Outcome.Refused ->
                        WatchMessage.Receipt(false, id, scope, outcome.notice.ifEmpty { WatchInboxError.ACCOUNT_CHANGED.message })
                }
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
            val look = look
            val cooking = cooking
            val content = WatchContent(lists, current.accountScope, current.data.groceryId, look.style, look.nowNext, cooking)
            if (!force && content == lastSent) return@withLock
            if (!link.canReachWatchApp()) return@withLock
            // The plans are encoded first: the lists fit in what they leave (W39).
            val nowNext = WatchNowNext.encode(look.nowNext)
            val step = cooking?.encode()
            val (_, bytes) =
                WatchPayload.fitting(lists, current.data.groceryId, WatchPayload.BYTE_LIMIT - (step?.size ?: 0), nowNext)
                    ?: return@withLock
            link.putLists(
                PhoneListsContext(
                    current.accountScope,
                    bytes,
                    current.data.groceryId,
                    WatchMessage.seconds(clock()),
                    version = 2,
                    style = look.style ?: AppStyle.NATIVE.raw,
                    nowNext = nowNext,
                    cooking = step,
                ),
            )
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
                        WatchItemSnapshot(
                            it.id,
                            it.name,
                            it.emoji,
                            it.quantity,
                            it.unit,
                            it.isChecked,
                            it.category,
                            isPending = it.isPending,
                            tick = it.tick,
                            pendingMine = it.pendingMine,
                            pendingBy = it.pendingBy,
                            pendingAt = it.pendingAt,
                            addedBy = it.addedBy,
                            assignee = it.assignee,
                            assignedToMe = it.assignedToMe,
                            dueAt = it.dueAt,
                        )
                    },
                accountScope = list.accountScope,
                isReadOnly = list.isReadOnly,
                groupName = list.groupName,
                listType = list.listType,
                isShared = list.isShared,
                canAdd = list.canAdd,
                isAdmin = list.isAdmin,
                needsApproval = list.needsApproval,
                isProject = list.isProject,
            )

        /** The empty lists of an account, as [publish] reads them. */
        public fun empty(scope: String): ScopedWidgetData = ScopedWidgetData(scope, WidgetData.EMPTY)

        private fun WatchToggle.request(): ToggleRequest =
            ToggleRequest(listId, itemId, targetChecked, requestedAt, sourceId, sourceSequence)
    }
}
