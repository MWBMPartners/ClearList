package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.data.inbox.RecipeStore
import com.mwbm.clearlist.core.data.inbox.isKeptPrivate
import com.mwbm.clearlist.core.featureslogic.AttentionInvites
import com.mwbm.clearlist.core.featureslogic.GroupLogic
import com.mwbm.clearlist.core.featureslogic.ItemActor
import com.mwbm.clearlist.core.featureslogic.ItemRuleText
import com.mwbm.clearlist.core.featureslogic.ItemRules
import com.mwbm.clearlist.core.featureslogic.ListStats
import com.mwbm.clearlist.core.featureslogic.MealLinks
import com.mwbm.clearlist.core.featureslogic.TickReply
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.TripTreeEdits
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AccountLease
import com.mwbm.clearlist.core.network.AccountOperation
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.GroupMoveReply
import com.mwbm.clearlist.core.network.HistoryPage
import com.mwbm.clearlist.core.network.ItemRemoval
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.MembersState
import com.mwbm.clearlist.core.network.MembershipError
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimePostgresBinding
import com.mwbm.clearlist.core.network.RealtimePostgresChange
import com.mwbm.clearlist.core.network.RestoreReply
import com.mwbm.clearlist.core.network.ReviewAction
import com.mwbm.clearlist.core.network.ReviewReply
import com.mwbm.clearlist.core.network.RulesReply
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.network.StoredTick
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.VoteRows
import com.mwbm.clearlist.core.network.isHasBillsRefusal
import com.mwbm.clearlist.core.network.isTreeRefusal
import com.mwbm.clearlist.core.sync.CoalescedWrite
import com.mwbm.clearlist.core.sync.CoalescingRunner
import com.mwbm.clearlist.core.sync.ItemAttribution
import com.mwbm.clearlist.core.sync.ItemFactsWire
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.ListMetadataJournal
import com.mwbm.clearlist.core.sync.ListSubscriberCounts
import com.mwbm.clearlist.core.sync.OfflineItemJournal
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.RemoteListShape
import com.mwbm.clearlist.core.sync.SerialItemPushCoordinator
import com.mwbm.clearlist.core.sync.ServerRules
import com.mwbm.clearlist.core.sync.SharedPullCursor
import com.mwbm.clearlist.core.sync.SupabaseRows
import com.mwbm.clearlist.core.sync.SyncJson
import com.mwbm.clearlist.core.sync.SyncedItemFields
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import com.mwbm.clearlist.core.sync.UniversalColumns
import com.mwbm.clearlist.core.sync.fitServerBounds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps shared lists in step with the server and every other member's
 * device (iOS `SharedListSyncEngine`, `ServicesSharedListSyncEngine.swift`;
 * SYNC_SPEC). This file holds the outbound half: every local edit is
 * journalled durably before any request, each item has one request in flight
 * at a time, and queues replay after a restart or reconnect in the order
 * metadata → deletes → upserts.
 *
 * Android has no save observer: the repositories call the engine right after
 * each local write ([itemAdded], [itemToggled], [itemEdited] …). Changes the
 * engine itself applies from the server must not be reported back.
 *
 * Confine [scope] to one dispatcher, as iOS keeps the engine on the main actor.
 */
public class SharedListSyncEngine(
    private val auth: AuthClient,
    internal val backend: SharedListBackend,
    private val store: SharedListStore,
    private val prefs: PreferenceStore,
    private val scope: CoroutineScope,
    private val alerts: ListAlerts? = null,
    /** Live updates; without one the engine still syncs by pulling. */
    private val realtime: RealtimeClient? = null,
    /** Now, for the instants the engine stamps (a stop delete's `deleted_at`, a detach's `updatedAt`). */
    private val clock: () -> Instant = Instant::now,
    /**
     * Shared-list bills (holiday plan M7 §7): their bindings ride on each list's channel once the server has bills, and
     * their rows go to [SharedBills.apply]. Null for an engine that doesn't exercise them (iOS `bills`,
     * ServicesSharedListSyncEngine.swift:94-96).
     */
    private val bills: SharedBills? = null,
    /**
     * Co-members' payment links (M8 §5.2, memory only) and the exchange rates' back-off (§4.4): forgotten with the account (and a
     * list's links with the list). Null for a test engine (iOS `paymentLinks`, `fxRates`, ServicesSharedListSyncEngine.swift:97-100).
     */
    private val paymentLinks: PaymentLinksRepository? = null,
    private val fxRates: FxRates? = null,
    /**
     * Ideas board votes (M9c §A4): their binding rides on each trip's channel once the server has votes, and their rows go to
     * [SharedVotes.apply]. Null for an engine that doesn't exercise them (iOS `votes`, ServicesSharedListSyncEngine.swift:101-103).
     */
    private val votes: SharedVotes? = null,
    /**
     * AI trip suggestions (AI trips A1): their state cache and applied ledgers go with the account. Null for an engine that doesn't
     * exercise them (iOS `tripAI`, ServicesSharedListSyncEngine.swift:106).
     */
    private val tripAi: TripAiStore? = null,
    /** The recipe library, for what a shared plan's recipe links send and read. Null: recipe links stay on the device. */
    recipes: RecipeStore? = null,
) {
    /** Shared projects' links (ProjectLinkStore.kt). */
    public val projectLinks: ProjectLinkStore =
        ProjectLinkStore(auth, backend, store, clock, RecipeShareStore(auth, backend, recipes, clock))
            .also { it.moveLinks = ::moveMealLinks }

    private var configuredLease: AccountLease? = null

    /** Completes once [configure] has loaded the configured account's queues and lists. */
    private var configuring: CompletableDeferred<Unit>? = null
    private val operations = HashSet<Job>()

    private val sharedListIds = HashSet<UUID>()

    /** Lists that stopped sharing here, old id → new id ([rekeyedId]). */
    private val rekeyedLists = HashMap<UUID, UUID>()

    /** The last field values the server is known to hold, per item: the ancestor for merges and field-level pushes. */
    private val serverFields = HashMap<UUID, SyncedItemFields>()

    // Outbound debounce for edits reported with [itemEdited] / [listEdited].
    private val pendingPushItemIds = LinkedHashSet<UUID>()
    private val pendingPushListIds = LinkedHashSet<UUID>()
    private var pushFlushJob: Job? = null

    // Offline replay queues (persisted).
    private val queuedDeletes = ArrayList<QueuedDelete>()
    private val queuedUpsertItemIds = ArrayList<String>()
    private var itemJournal = OfflineItemJournal()
    private var itemPushCoordinator = SerialItemPushCoordinator()
    private val deletesInFlight = HashSet<String>()
    private var listMetadataJournal = ListMetadataJournal()
    private val metadataPushesInFlight = HashSet<UUID>()
    private val queueWriter = CoalescedWrite(scope) { writeQueues() }

    private var cachedDisplayName: String? = null
    private val membersByList = MutableStateFlow<Map<UUID, List<ListShareMember>>>(emptyMap())
    private val membersStateByList = MutableStateFlow<Map<UUID, MembersState>>(emptyMap())
    private val membershipPresent = MutableStateFlow<Boolean?>(null)

    private val reconcileAllRunner = CoalescingRunner(scope)
    private val recentlyChanged = MutableStateFlow<Set<UUID>>(emptySet())

    /** Items a collaborator just changed, for three seconds (drives the row glow). */
    public val recentlyChangedItemIds: StateFlow<Set<UUID>> get() = recentlyChanged.asStateFlow()

    // Item rules (docs/groups/DESIGN.md §5.2): what the server accepted but did not apply, said to whoever is looking.
    private val ruleRefusalFlow = MutableSharedFlow<RuleRefusal>(extraBufferCapacity = REFUSAL_BUFFER)

    /**
     * An add, tick or removal the server accepted but did not apply (the removal rule or the List Rules): the screen shows the
     * words once. The change has been undone locally (the list is pulled again), so nothing stays queued.
     */
    public val ruleRefusals: SharedFlow<RuleRefusal> get() = ruleRefusalFlow.asSharedFlow()

    private val notAddedTold = HashSet<UUID>()

    private val optimisticPending = MutableStateFlow<Set<UUID>>(emptySet())

    /**
     * Items this person just ticked under an approval list, until the server's reply says pending or refused: shown as waiting
     * from the first moment (§5.2 "Ticks").
     */
    public val optimisticPendingTickIds: StateFlow<Set<UUID>> get() = optimisticPending.asStateFlow()

    /** Lists whose realtime channel is joined, and the screens holding each one. */
    private val subscribedLists = HashSet<UUID>()
    private var subscriberCounts = ListSubscriberCounts()
    private val shoppingListIds = HashSet<UUID>()
    private val online = MutableStateFlow<Map<UUID, Set<String>>>(emptyMap())
    private val shoppersByList = MutableStateFlow<Map<UUID, List<String>>>(emptyMap())
    private val activityByList = MutableStateFlow<Map<UUID, List<ActivityEntry>>>(emptyMap())
    private var refreshCollector: Job? = null

    // Trips (M5 design §4; ServicesSharedListSyncEngine.swift:277-300)

    /**
     * Each synced shared list → the root of its tree: the trip for a stop whose trip is a synced copy here, else the list
     * itself (a plain list, a trip, an orphaned stop).
     */
    private val treeOf = HashMap<UUID, UUID>()

    /** The units a reconcile pass pulls: the distinct values of [treeOf]. */
    private val sharedRootIds = LinkedHashSet<UUID>()

    /** A presenter's list → the channel it holds (a stop's screen holds its trip's). */
    private val presenterRoots = HashMap<UUID, UUID>()

    /** The bindings each joined channel last joined with ([rebindTreeChannelIfNeeded]). */
    private val boundTreeBindings = HashMap<UUID, List<RealtimePostgresBinding>>()

    /** Channels that joined again with new bindings and owe a tree pull once acknowledged. */
    private var treeCatchUps = TreeCatchUps()

    /** Stop deletes waiting to be sent (persisted). */
    private var listDeleteQueue = ListDeleteQueue()
    private val listDeletesInFlight = HashSet<String>()

    /**
     * Lists this device put in a shared tree (an add, a move in, a re-adoption) whose upload hasn't landed (persisted,
     * lowercase ids): its upload is authoritative ([TripTreeSync.uploadCheck]).
     */
    private val pendingTreeUploads = HashSet<String>()

    /**
     * Tree pulls compare their fetch's start with [treeEvents] (the generation of each list's last confirm, adopt, add,
     * remove or detach): the snapshot is older than those ([TripTreeSync.plan]'s `changedDuringPull`). Every other pull does
     * the same for its rows ([isOutdated]): a list's or item's acknowledged write, or its last live row, is an event too. The
     * request's order decides, not `updated_at`: the replies to writes don't carry it, and it's the time a transaction began,
     * not the order of commits.
     */
    private var treeGeneration = 0
    private val treeEvents = HashMap<UUID, Int>()

    /** Tree pulls started for own-account rows ([requestTreePull]), and those owed one more. */
    private val treePullsRunning = HashSet<UUID>()
    private val treePullsOwed = HashSet<UUID>()

    /** The open channels that are groups' (their bindings are [GroupChannel]'s), and the group pulls running or owed one more. */
    private val groupChannelIds = HashSet<UUID>()
    private val groupPullsRunning = HashSet<UUID>()
    private val groupPullsOwed = HashSet<UUID>()

    /** Inbound changes apply one at a time, in arrival order, even when the database suspends. */
    private val inbound = Mutex()

    /**
     * Writes of synced rows take turns, as iOS makes them all on the main actor: a server row being read, merged and
     * written back, and a screen's write with the call reporting it ([localEdit]). Between suspensions either could
     * otherwise land inside the other, the engine writing back a merge of the row as it was before the screen's edit,
     * or the screen reporting its edit of a row the engine has since changed.
     */
    private val rows = Mutex()

    /** User ids present on each list right now. */
    public val onlineUserIds: StateFlow<Map<UUID, Set<String>>> get() = online.asStateFlow()

    /** Other members shopping each list right now, by name ("Jo is shopping now"). */
    public val shoppers: StateFlow<Map<UUID, List<String>>> get() = shoppersByList.asStateFlow()

    /** Each list's feed, newest first, at most [ActivityEntry.FEED_LIMIT]. */
    public val activity: StateFlow<Map<UUID, List<ActivityEntry>>> get() = activityByList.asStateFlow()

    /** Members of each shared list, the owner included. */
    public val members: StateFlow<Map<UUID, List<ListShareMember>>> get() = membersByList.asStateFlow()

    private val rowChanges = MutableSharedFlow<UUID>(extraBufferCapacity = 16)

    /** A list whose row changed on a channel: a tap on its cooking session touches it (iOS `cookingProjectChanged`). */
    public val listRowChanges: SharedFlow<UUID> get() = rowChanges.asSharedFlow()

    /**
     * The members state of each shared list's root as the server last said it (what the caller may do, who would take over), once
     * the server has the membership RPCs ([membershipAvailable]); nothing before, so the controls stay as they were.
     */
    public val membersState: StateFlow<Map<UUID, MembersState>> get() = membersStateByList.asStateFlow()

    /** Whether the server has the membership RPCs: null until the probe answers (and after an inconclusive answer). */
    public val membershipAvailable: StateFlow<Boolean?> get() = membershipPresent.asStateFlow()

    @Serializable
    internal data class QueuedDelete(
        val itemID: String,
        val listID: String,
    )

    private val accountScope: String get() = configuredLease?.scope ?: ClearList.GUEST_SCOPE
    private val pullCursor: SharedPullCursor get() = SharedPullCursor(prefs, accountScope)
    private val myUserId: String? get() = auth.currentUserId?.lowercase()

    /**
     * Who this person is on [list] for the item rules: an unshared list is theirs alone; on a shared one their role is the
     * list's, and they are an admin when they own it or the members state says so (a trip's or group's delegated admin, P2).
     * Until the members state has been read, the owner is the only admin known.
     */
    public fun itemActor(list: ClearList): ItemActor {
        if (!list.isSharedRemotely) return ItemActor.owner(myUserId)
        val role = list.shareRole ?: ShareRole.EDITOR
        val me = myUserId
        val state = membersStateByList.value[treeOf[list.id] ?: list.id]
        val admin =
            role == ShareRole.OWNER ||
                state?.member(me)?.isAdmin == true ||
                state?.groupMembers?.firstOrNull { it.userId == me }?.isAdmin == true
        return ItemActor(me, role, admin)
    }

    /** Whether this person may remove [item] from [list] under its rules, in any way (D20). A list that isn't shared has no rules. */
    public fun canRemove(
        item: ListItem,
        list: ClearList,
    ): Boolean = !list.isSharedRemotely || ItemRules.canRemove(item, itemActor(list), list.rules)

    /** "Someone" until the profile name has loaded. */
    public val myName: String get() = cachedDisplayName ?: "Someone"

    /** The real name only: a placeholder must never be stored as attribution. */
    public val myDisplayNameIfLoaded: String? get() = cachedDisplayName

    // Configuration

    /**
     * Call once the database is ready, and again after an account change, once `AuthClient` has moved to the new
     * account ([SharedListAccountTransitions.completed]). A call while another is still loading the account's queues
     * waits for it, so whoever calls next finds the engine configured (iOS configures in one synchronous step).
     */
    public suspend fun configure() {
        if (configuredLease != null) {
            configuring?.await()
            return
        }
        val lease = auth.accountLease
        configuredLease = lease
        val loaded = CompletableDeferred<Unit>()
        configuring = loaded
        realtime?.onReconnected = {
            launch {
                auth.refreshIfNeeded()
                reconcileAllShared()
                flushQueues()
                catchUpBills()
                catchUpVotes()
            }
        }
        // A list's role as its local copy has it (a stop's is its trip's); the probe's yes rebinds the open channels.
        bills?.listRole = { listId -> store.list(listId, accountScope)?.shareRole }
        bills?.onAvailable = { billsBecameAvailable() }
        votes?.listRole = { listId -> store.list(listId, accountScope)?.shareRole }
        votes?.onAvailable = { votesBecameAvailable() }
        // A vote waits until its plan is on the server: this device holds the plan's server baseline (M9c §A4.5;
        // ServicesSharedListSyncEngine.swift:366-367).
        votes?.isItemOnServer = { itemId -> serverFields[itemId] != null }
        // Joined channels hold the JWT they joined with: hand them every new one.
        refreshCollector = scope.launch { auth.sessionRefreshed.collect { realtime?.refreshAccessToken() } }
        try {
            loadQueues()
            rebuildSharedListCache()
        } finally {
            loaded.complete(Unit)
            if (configuring === loaded) configuring = null
        }
        if (configuredLease != lease || !auth.isAuthenticated) return
        launch {
            loadMyDisplayName()
            reconcileAllShared()
            flushQueues()
            bills?.probeIfNeeded()
            votes?.probeIfNeeded()
        }
    }

    /** Back in the foreground: catch up on anything missed, then replay the queues. */
    public fun handleForeground() {
        if (configuredLease == null || !auth.isAuthenticated) return
        launch {
            auth.refreshIfNeeded()
            realtime?.refreshAccessToken()
            reconcileAllShared()
            flushQueues()
            projectLinks.refreshAll()
            bills?.flush()
            // The recurring bills that came due while the app was away, for the lists on screen (M8 §7).
            bills?.materializeDue(subscribedLists.toList().flatMap { liveTreeIds(it) })
            votes?.flush()
        }
    }

    /** Writes the queues now, before an account change replaces them. */
    public fun saveBeforeAccountTransition() {
        persistQueues()
    }

    /**
     * After the account has been deleted on the server: removes its shared
     * copies from this device and every queue, cursor and backup ledger kept
     * for it. Only for the account the engine is configured for.
     */
    public suspend fun removeDeletedAccountData(scope: String) {
        if (scope != accountScope || scope == ClearList.GUEST_SCOPE) throw CancellationException("Not the configured account")
        // The account's lists that stay on the phone: their view choices and date reminders go with the account. The shared
        // copies' go as each is deleted.
        for (list in store.allLists()) {
            if (!list.isSharedRemotely && list.backupAccountScope == scope) {
                forgetListData(prefs, list.id, store.items(list.id, scope).map { it.id })
            }
        }
        for (list in store.sharedLists(scope)) {
            if (list.sharedAccountScope == scope) {
                forgetList(list.id)
                store.deleteList(list.id, scope)
            }
        }
        queuedDeletes.clear()
        queuedUpsertItemIds.clear()
        itemJournal = OfflineItemJournal()
        listMetadataJournal = ListMetadataJournal()
        pendingPushItemIds.clear()
        pendingPushListIds.clear()
        listDeleteQueue = ListDeleteQueue()
        treeOf.clear()
        sharedRootIds.clear()
        pendingTreeUploads.clear()
        treeEvents.clear()
        projectLinks.reset()
        // Shared bills are the server's (it anonymises the account's places); personal bills stay (M7 §1.8).
        bills?.removeDeletedAccountData(scope)
        paymentLinks?.resetForAccountTransition()
        // The server deleted the account's votes by cascade; their cache and outbox go (M9c §A4.6).
        votes?.removeDeletedAccountData(scope)
        tripAi?.removeDeletedAccountData(scope)
        // Absorb the write forgetList scheduled, so it can't re-create the keys swept below.
        queueWriter.now()
        for (prefix in listOf("$QUEUE_PREFIX.$scope.", "clearlist.sharedSync.$scope.", "clearlist.backup.$scope.")) {
            prefs.keys(prefix).forEach(prefs::remove)
        }
    }

    /**
     * While an account deletion is pending: stops every operation, channel and
     * push for the account (iOS `suspendNetworking`). The queues stay, for the
     * deletion to remove or a refused deletion to keep.
     */
    public fun suspendNetworking() {
        operations.toList().forEach { it.cancel() }
        operations.clear()
        reconcileAllRunner.cancel()
        subscriberCounts = ListSubscriberCounts()
        subscribedLists.toList().forEach(::closeChannel)
        realtime?.disconnect()
        pushFlushJob?.cancel()
        pushFlushJob = null
        bills?.suspend()
        votes?.suspend()
    }

    /**
     * Before an account change: persists the old account's queues, cancels its
     * operations and forgets everything in memory. In-flight work then finds
     * its lease stale and does nothing.
     */
    public fun resetForAccountTransition() {
        persistQueues()
        operations.toList().forEach { it.cancel() }
        operations.clear()
        pushFlushJob?.cancel()
        pushFlushJob = null
        configuredLease = null
        sharedListIds.clear()
        serverFields.clear()
        pendingPushItemIds.clear()
        pendingPushListIds.clear()
        queuedDeletes.clear()
        queuedUpsertItemIds.clear()
        itemJournal = OfflineItemJournal()
        listMetadataJournal = ListMetadataJournal()
        itemPushCoordinator = SerialItemPushCoordinator()
        deletesInFlight.clear()
        metadataPushesInFlight.clear()
        cachedDisplayName = null
        membersByList.value = emptyMap()
        membersStateByList.value = emptyMap()
        membershipPresent.value = null
        recentlyChanged.value = emptySet()
        reconcileAllRunner.cancel()
        refreshCollector?.cancel()
        refreshCollector = null
        subscribedLists.forEach { realtime?.leave(CoopChannel.topic(it)) }
        subscribedLists.clear()
        subscriberCounts = ListSubscriberCounts()
        realtime?.disconnect()
        realtime?.onReconnected = null
        shoppingListIds.clear()
        online.value = emptyMap()
        shoppersByList.value = emptyMap()
        activityByList.value = emptyMap()
        treeOf.clear()
        sharedRootIds.clear()
        presenterRoots.clear()
        boundTreeBindings.clear()
        treeCatchUps = TreeCatchUps()
        listDeleteQueue = ListDeleteQueue()
        listDeletesInFlight.clear()
        pendingTreeUploads.clear()
        treeEvents.clear()
        treePullsRunning.clear()
        treePullsOwed.clear()
        groupChannelIds.clear()
        groupPullsRunning.clear()
        groupPullsOwed.clear()
        // Other people's financial details: the bill cache and outbox go with the account (M7 §7.1), and so do co-members'
        // payment links and the account's exchange-rate back-off (M8; the rates themselves are public and stay).
        bills?.resetForAccountTransition()
        paymentLinks?.resetForAccountTransition()
        fxRates?.resetForAccountTransition()
        // Votes are the trip members' opinions: their cache and outbox go with the account too (M9c §A4.6).
        votes?.resetForAccountTransition()
        // AI trip suggestions are the account's: the state cache and the applied ledger go with it (AI trips A1).
        tripAi?.resetForAccountTransition()
        projectLinks.reset()
    }

    public suspend fun loadMyDisplayName(): String? =
        try {
            fetchMyDisplayName()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    /**
     * The profile's display name, null when it has none. Throws when it couldn't be read, so "no name" is never
     * guessed from a failed request (iOS `fetchMyDisplayName`); once read, the name is kept for presence, the feed
     * and attribution.
     */
    public suspend fun fetchMyDisplayName(): String? {
        cachedDisplayName?.let { return it }
        val name = backend.fetchMyDisplayName()
        if (isCurrentOperation()) cachedDisplayName = name
        return name
    }

    /**
     * Sets the display name on the profile and every membership row (iOS `setDisplayName`, `set_display_name`):
     * trimmed, 1 to 60 characters, else [com.mwbm.clearlist.core.network.SupabaseError.InvalidInput] with the rule
     * before any request. The saved name is used from now on. Returns it.
     */
    public suspend fun setDisplayName(name: String): String {
        val saved = backend.setDisplayName(name)
        if (isCurrentOperation()) cachedDisplayName = saved
        return saved
    }

    /**
     * Runs a screen's write of a synced row and the calls that report it ([itemToggled], [listEdited] …) as one step,
     * never interleaved with the engine applying a server row ([ListRepository] wraps every write in it). Calls nest;
     * keep network calls out of it.
     */
    public suspend fun <T> localEdit(block: suspend () -> T): T = rowsTurn(block)

    private suspend fun <T> rowsTurn(block: suspend () -> T): T {
        if (currentCoroutineContext()[RowsTurn]?.lock === rows) return block()
        return rows.withLock { withContext(RowsTurn(rows)) { block() } }
    }

    /** Marks a coroutine that holds [lock], so its own nested calls go straight in. */
    private class RowsTurn(
        val lock: Mutex,
    ) : AbstractCoroutineContextElement(RowsTurn) {
        companion object Key : CoroutineContext.Key<RowsTurn>
    }

    // Outbound (hot paths). Call each right after the local write.

    public fun itemAdded(
        item: ListItem,
        list: ClearList,
    ) {
        if (!syncs(list)) return
        pushItem(item, list)
        launch { backend.logActivity(list.id, ActivityAction.ADDED, cachedDisplayName, item.name, item.emoji) }
    }

    public fun itemToggled(
        item: ListItem,
        list: ClearList,
    ) {
        if (!syncs(list)) return
        val action = if (item.isChecked) ActivityAction.CHECKED else ActivityAction.UNCHECKED
        pushItem(item, list)
        launch { backend.logActivity(list.id, action, cachedDisplayName, item.name, item.emoji) }
    }

    /** Given to someone, or to nobody: `claimed` when it's me, `assigned` with their name, or `unassigned`. */
    public fun itemAssigned(
        item: ListItem,
        list: ClearList,
    ) {
        if (!syncs(list)) return
        val isMine = item.assignedToUserId?.lowercase()?.let { it == myUserId } == true
        val action =
            when {
                item.assignedToUserId == null && item.assignedTo.isNullOrBlank() -> ActivityAction.UNASSIGNED
                isMine -> ActivityAction.CLAIMED
                else -> ActivityAction.ASSIGNED
            }
        val target = if (isMine) null else item.assignedTo
        pushItem(item, list)
        launch { backend.logActivity(list.id, action, cachedDisplayName, item.name, item.emoji, target) }
    }

    /** Several items given out at once (Share Out, Take Turns): one push each and no feed entries. */
    public fun itemsAssigned(
        items: List<ListItem>,
        list: ClearList,
    ) {
        if (!syncs(list)) return
        items.forEach { pushItem(it, list) }
    }

    /**
     * Call before deleting a single item (never for a whole list: deleting a
     * list must not tombstone its items for every other member). A viewer's
     * deletion isn't sent; the next full pull restores the item.
     */
    public fun itemWillBeDeleted(
        item: ListItem,
        list: ClearList,
    ) {
        if (!syncs(list)) return
        if (list.isSharedViewer) {
            pullCursor.restart(list.id)
            return
        }
        alerts?.listChanged(list.id)
        val delete = QueuedDelete(item.id.toString(), list.id.toString())
        itemJournal.removeItem(item.id)
        queuedUpsertItemIds.remove(item.id.toString())
        enqueueDelete(delete)
        persistQueues()
        launch {
            backend.logActivity(list.id, ActivityAction.DELETED, cachedDisplayName, item.name, item.emoji)
            sendQueuedDelete(delete)
        }
    }

    /**
     * Call before clearing ticked items in bulk (Clear Collected, a finished shop): one `cleared` row for the feed ("Sam cleared 6
     * ticked items", D28), then each item's tombstone as for a single removal, without a `deleted` row apiece.
     */
    public fun itemsWillBeCleared(
        items: List<ListItem>,
        list: ClearList,
    ) {
        if (items.isEmpty() || !syncs(list)) return
        if (list.isSharedViewer) {
            pullCursor.restart(list.id)
            return
        }
        alerts?.listChanged(list.id)
        val deletes = items.map { QueuedDelete(it.id.toString(), list.id.toString()) }
        for ((item, delete) in items.zip(deletes)) {
            itemJournal.removeItem(item.id)
            queuedUpsertItemIds.remove(item.id.toString())
            enqueueDelete(delete)
        }
        persistQueues()
        launch {
            backend.logActivity(list.id, ActivityAction.CLEARED, cachedDisplayName, null, null, itemCount = items.size)
            for (delete in deletes) sendQueuedDelete(delete)
        }
    }

    /** Write-through for one item: journal first, then one request at a time. */
    public fun pushItem(
        item: ListItem,
        list: ClearList,
    ) {
        // A viewer's edit can never be sent, so it isn't journalled either.
        if (!auth.isAuthenticated || !syncs(list) || list.isSharedViewer) return
        val fields = SyncedItemFields.from(item.fitServerBounds())
        val baseline = itemPushCoordinator.sentFields[item.id] ?: serverFields[item.id]
        noteAlerts(item, list, fields, baseline)
        // Other members' shopping notices follow the counts (W28).
        alerts?.listChanged(list.id)
        // Under approval a member's tick shows as waiting at once, until the server's reply settles it (§5.2 "Ticks").
        if (fields.isChecked && baseline?.isChecked != true && list.rules.tickApproval && !itemActor(list).isAdmin) {
            optimisticPending.value = optimisticPending.value + item.id
        }
        // Taken back before anything was sent: nothing is left waiting.
        if (!fields.isChecked && item.id in optimisticPending.value) optimisticPending.value = optimisticPending.value - item.id
        itemJournal.record(item.id, list.id, fields, baseline)
        // Journal before starting I/O: the process may die before the request fails.
        enqueueUpsert(item.id)
        persistQueues()
        launch { sendQueuedItem(item.id) }
    }

    /** Any other edit of a shared item (rename, quantity, notes …): sent after a 400 ms pause. */
    public fun itemEdited(
        item: ListItem,
        list: ClearList,
    ) {
        if (!syncs(list) || list.isSharedViewer) return
        alerts?.listChanged(list.id)
        itemJournal.record(
            item.id,
            list.id,
            SyncedItemFields.from(item.fitServerBounds()),
            itemPushCoordinator.sentFields[item.id] ?: serverFields[item.id],
        )
        enqueueUpsert(item.id)
        queueWriter.request()
        pendingPushItemIds += item.id
        scheduleFlush()
    }

    /** An edit of a shared list's name, emoji, colour, budget or event: sent after a 400 ms pause. */
    public fun listEdited(list: ClearList) {
        if (!syncs(list) || list.isSharedViewer) return
        listMetadataJournal.record(SyncedListMetadata.from(list.fitServerBounds()), list.id)
        queueWriter.request()
        if (listMetadataJournal.pending[list.id.toString()] == null) return
        pendingPushListIds += list.id
        scheduleFlush()
    }

    public fun pushListMetadata(list: ClearList) {
        if (!syncs(list) || list.isSharedViewer) return
        listMetadataJournal.record(SyncedListMetadata.from(list.fitServerBounds()), list.id)
        persistQueues()
        launch { sendListMetadata(list.id) }
    }

    /** Whether the list's item edits are still on their way to the server (alerts wait for them). */
    public fun hasUnsentItems(listId: UUID): Boolean {
        val list = listId.toString()
        return queuedUpsertItemIds.any { itemJournal.entries[it]?.listId == list }
    }

    /** What this edit tells the list's other members (SYNC_SPEC §8.3); [ListAlerts] batches them. */
    private fun noteAlerts(
        item: ListItem,
        list: ClearList,
        fields: SyncedItemFields,
        baseline: SyncedItemFields?,
    ) {
        val alerts = alerts ?: return
        if (list.isSharedViewer) return
        for (kind in alerts(list, fields, baseline, myUserId)) {
            when (kind) {
                // Crossed-out items don't hold the list open, as the server's `all_done` (ServicesSharedListSyncEngine.swift:1059-1061).
                ListAlertKind.COLLECTED ->
                    launch { alerts.itemCollected(list.id, ListStats(store.items(list.id, list.copyScope), null).allCollected) }
                ListAlertKind.GIVEN -> alerts.itemGiven(item.id, list.id)
                ListAlertKind.NOTED -> alerts.itemNoted(item.id, list.id)
                ListAlertKind.SHOPPING, ListAlertKind.REVIEWED, ListAlertKind.PROGRESS -> Unit
            }
        }
    }

    private suspend fun sendQueuedItem(itemId: UUID) {
        if (!isCurrentOperation() || !auth.isAuthenticated) return
        itemPushCoordinator.flush(
            itemId,
            next = { itemJournal.entries[itemId.toString()]?.takeIf { configuredLease == auth.accountLease } },
            send = { entry -> send(itemId, entry) },
            acknowledge = { entry ->
                if (configuredLease == auth.accountLease) {
                    itemJournal.acknowledge(itemId, entry)
                    if (itemJournal.entries[itemId.toString()] == null) queuedUpsertItemIds.remove(itemId.toString())
                    queueWriter.request()
                }
            },
        )
        // A vote cast on the plan while it was uploading goes right after it (M9c §A4.5; ServicesSharedListSyncEngine.swift:1355-1356).
        if (isCurrentOperation() && serverFields[itemId] != null) votes?.plansReachedServer(listOf(itemId))
    }

    /**
     * Sends one journal entry. No baseline means the server hasn't seen the
     * item: a full insert, attributed to the adder. Otherwise only the changed
     * columns, falling back to the full row when no live row matched.
     */
    private suspend fun send(
        itemId: UUID,
        entry: OfflineItemJournal.Entry,
    ) {
        val isInsert = entry.baseline == null
        if (isInsert && cachedDisplayName == null) loadMyDisplayName()
        val stored = store.item(itemId, accountScope)
        val list = stored?.let { store.list(it.listId, accountScope) }
        if (stored == null || list == null || list.id.toString() != entry.listId || !syncs(list) || list.isSharedViewer) {
            throw IllegalStateException("The item is no longer on a list this account can edit")
        }
        if (!isCurrentOperation()) throw CancellationException("The account changed")
        // The full body and the PATCH describe the same captured revision, even if the item changes meanwhile.
        val body =
            if (isInsert) {
                val (attributed, row) = ItemAttribution.firstPushRow(stored.item, list.id, myUserId, cachedDisplayName)
                if (attributed.addedBy != stored.item.addedBy) attributed.addedBy?.let { store.setAddedBy(itemId, it, list.copyScope) }
                row
            } else {
                SupabaseRows.item(stored.item, list.id, myUserId)
            }
        val fullBody = JsonObject(body + entry.fields.fullBodyFields())
        val baseline = entry.baseline
        // The journal entry this request sends must be on disk before it leaves.
        prefs.flush()
        if (baseline == null) {
            backend.upsertListItemRows(listOf(fullBody))
        } else {
            val patch = entry.fields.changes(baseline)
            if (patch.isEmpty()) return
            if ("is_checked" in patch) {
                // A tick is asked back with its stored state: under approval or a refusal it isn't what was sent (§5.3).
                val storedTick = backend.patchListItemRowStored(itemId, patch)
                if (storedTick == null) {
                    backend.upsertListItemRows(listOf(fullBody))
                } else {
                    // Before the pull a refusal asks for, which must not count as older than this write.
                    if (isCurrentOperation()) noteTreeEvent(itemId)
                    readTickReply(itemId, list, sentChecked = patch["is_checked"]?.let { it.toString() == "true" } == true, storedTick)
                }
            } else if (!backend.patchListItemRow(itemId, patch)) {
                backend.upsertListItemRows(listOf(fullBody))
            }
        }
        if (isCurrentOperation()) {
            serverFields[itemId] = entry.fields
            noteTreeEvent(itemId)
        }
    }

    /**
     * What the server stored for a tick. Pending or refused: the sender's next pull brings the stored state, so the full pull is
     * asked for now. [serverFields] stays what was sent, which makes that pull take the server's value over the local tick.
     */
    private fun readTickReply(
        itemId: UUID,
        list: ClearList,
        sentChecked: Boolean,
        stored: StoredTick,
    ) {
        optimisticPending.value = optimisticPending.value - itemId
        when (ItemRules.tickReply(sentChecked, stored.isChecked, stored.tickPendingBy, myUserId)) {
            TickReply.ACCEPTED -> Unit
            TickReply.PENDING -> resync(list.id)
            TickReply.REFUSED -> refused(list.id, RuleRefusal.Kind.TICK)
        }
    }

    /** The server accepted something and did not apply it: undo it here with a full pull, and tell whoever is looking. */
    private fun refused(
        listId: UUID,
        kind: RuleRefusal.Kind,
    ) {
        resync(listId)
        ruleRefusalFlow.tryEmit(RuleRefusal(listId, kind))
    }

    private fun resync(listId: UUID) {
        pullCursor.restart(listId)
        launch { reconcile(listId) }
    }

    private suspend fun sendListMetadata(listId: UUID) {
        // A list on its way into a tree: its upload moves it, once its items are cut. A patch here would move it first.
        if (Ids.wire(listId) in pendingTreeUploads) return
        if (!isCurrentOperation() || !auth.isAuthenticated || !metadataPushesInFlight.add(listId)) return
        try {
            while (true) {
                var entry = listMetadataJournal.pending[listId.toString()] ?: return
                val list = store.list(listId, accountScope)
                if (list == null || !syncs(list)) return
                // A viewer's edit can never be sent; retrying it forever would also keep merging it over the server's copy.
                if (list.isSharedViewer) {
                    resetSyncState(listId)
                    return
                }
                // Only the owner shapes a tree (M5 §4.6; ServicesSharedListSyncEngine.swift:1381-1406): nobody else ever sends
                // structure columns.
                val patch = entry.fields.changes(entry.baseline, includeStructure = list.shareRole == ShareRole.OWNER)
                val stored: RemoteListShape?
                try {
                    prefs.flush()
                    stored =
                        try {
                            if (patch.isNotEmpty()) backend.patchListMetadataRow(listId, patch) else null
                        } catch (e: SupabaseError.Http) {
                            if (!e.isMissingProjectColumns) throw e
                            // A server without projects: the rest goes now, and the project stays on the device (the
                            // baseline keeps it unsent, so it is offered again after a pull).
                            val rest = JsonObject(patch.filterKeys { !it.startsWith("project_") })
                            val reply = if (rest.isNotEmpty()) backend.patchListMetadataRow(listId, rest) else null
                            entry = entry.copy(fields = entry.fields.copy(project = entry.baseline?.project))
                            reply
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!e.isTreeRefusal) return // The durable entry waits for the next flush.
                    // A refused shape is dropped, not retried; the rest goes again, and a tree pull brings the server's shape.
                    if (!isCurrentOperation()) return
                    listMetadataJournal.dropStructure(listId)
                    snapBackStructure(listId)
                    queueWriter.request()
                    val unit = treeOf[listId] ?: listId
                    launch { reconcileUnit(unit) }
                    continue
                }
                if (!isCurrentOperation()) return
                if (patch.isNotEmpty()) noteTreeEvent(listId)
                if (stored != null && !entry.fields.adoptingStructure(stored).hasSameStructure(entry.fields)) {
                    // The server stored another shape (a corrected root, a kept layout): it snaps back.
                    listMetadataJournal.acknowledge(entry, listId, stored)
                    snapBackStructure(listId)
                } else {
                    listMetadataJournal.acknowledge(entry, listId)
                }
                queueWriter.request()
                // The owner made it a trip, or a plain list again: its channel's bindings follow.
                if ("layout" in patch) rebindTreeChannelIfNeeded(treeOf[listId] ?: listId)
            }
        } finally {
            if (configuredLease == auth.accountLease) metadataPushesInFlight.remove(listId)
        }
    }

    /**
     * Puts the list's shape back to what the journal now holds for it (its pending entry, else its baseline), filing or
     * un-filing it, after the server refused or corrected a structure edit (ServicesSharedListSyncEngine.swift:1411-1422).
     */
    private suspend fun snapBackStructure(listId: UUID) {
        val key = listId.toString()
        val target = listMetadataJournal.pending[key]?.fields ?: listMetadataJournal.acknowledged[key] ?: return
        val list =
            rowsTurn {
                store.updateList(listId, accountScope) { current ->
                    TripTreeSync.refile(target.applyStructure(current), wasStop = current.isStop)
                }
            } ?: return
        treeOf[listId] = list.rootListId?.takeIf { it in sharedListIds } ?: listId
        rebindTreeChannelIfNeeded(treeOf[listId] ?: listId)
    }

    private fun scheduleFlush() {
        if (pushFlushJob != null) return
        pushFlushJob =
            scope.launch {
                delay(PUSH_DEBOUNCE)
                pushFlushJob = null
                flushPendingPushes()
            }
    }

    private suspend fun flushPendingPushes() {
        if (configuredLease != auth.accountLease) return
        val itemIds = pendingPushItemIds.toList()
        pendingPushItemIds.clear()
        val listIds = pendingPushListIds.toList()
        pendingPushListIds.clear()
        for (itemId in itemIds) {
            val stored = store.item(itemId, accountScope) ?: continue
            val list = store.list(stored.listId, accountScope) ?: continue
            pushItem(outgoing(stored.item, list), list)
        }
        for (listId in listIds) store.list(listId, accountScope)?.let { pushListMetadata(outgoing(it)) }
    }

    // Trips (outbound, M5 design §4.6-4.7; ServicesSharedListSyncEngine.swift:1083-1317)

    /**
     * Call after saving a new stop (`TripTreeEdits.addStop`) or a list moved into a trip (`TripTreeEdits.moveIntoTrip`).
     * On a shared trip it's uploaded at once, then its items, and the trip's channel binds it. Offline or failed, the next
     * tree pull uploads it (absent remotely, no baseline).
     */
    public fun treeListAdded(list: ClearList) {
        val rootId = list.rootListId
        if (!syncs(list) || list.shareRole != ShareRole.OWNER || rootId == null) return
        treeOf[list.id] = rootId
        val listId = list.id
        // This device put it here: its upload is authoritative until it lands (persisted), and a pull already under way
        // mustn't act on its absence.
        pendingTreeUploads += Ids.wire(listId)
        noteTreeEvent(listId)
        persistQueues()
        launch {
            uploadTreeLists(listOf(listId), rootId)
            pullItems(listId)
        }
    }

    /**
     * Call BEFORE deleting a stop's subtree locally (`TripTreeEdits.subtree`; owner only). Queues one tombstone for the stop,
     * always ([TripTreeSync.stopDelete]: a row the server never had answers 204): the server deletes its sub-stops and
     * tombstones their plans for everyone. The subtree's own items send no tombstones.
     */
    public suspend fun treeListsWillBeDeleted(list: ClearList) {
        if (!syncs(list) || list.shareRole != ShareRole.OWNER || !list.isStop) return
        val root = channelRoot(list)
        val (forget, delete) = TripTreeSync.stopDelete(list, unitLists(root), clock())
        for (id in forget) {
            forgetList(id)
            treeOf.remove(id)
            listDeleteQueue.remove(Ids.wire(id))
            noteTreeEvent(id)
        }
        listDeleteQueue.enqueue(delete)
        persistQueues()
        val rootId = root.id
        launch {
            sendQueuedListDelete(delete)
            rebindTreeChannelIfNeeded(rootId)
        }
    }

    /**
     * Deletes a stop of a shared trip, with its subtree, from this device (owner; a revoked copy is only forgotten):
     * [treeListsWillBeDeleted], then the local delete, then the channel's bindings follow (ServicesSharedListSyncEngine.swift:892-900).
     */
    public suspend fun deleteStop(stopId: UUID) {
        if (!isCurrentOperation()) throw CancellationException("The account changed")
        val list = store.list(stopId, accountScope)?.takeIf { syncs(it) && it.isStop } ?: return
        if (list.shareRole != ShareRole.OWNER && list.shareRole != ShareRole.REVOKED) throw SharedListError.NotConfigured()
        val root = channelRoot(list)
        val subtree = TripTreeEdits.subtree(list, unitLists(root))
        if (list.shareRole == ShareRole.OWNER) treeListsWillBeDeleted(list) else subtree.forEach { forgetList(it.id) }
        store.deleteSubtree(subtree.map { it.id }, list.copyScope)
        rebindTreeChannelIfNeeded(root.id)
    }

    /**
     * Moves a leaf stop out of a shared trip (owner, online only: §4.7; ServicesSharedListSyncEngine.swift:1128-1160). The
     * server's row goes to the top level (members lose the stop at their next pull), then this copy becomes a personal
     * top-level list with new ids. Throws, changing nothing, when offline, refused or not allowed: a stop that holds bills
     * stays in its trip ([SharedListError.StopHasBills]; seams review S3). Returns the new id.
     */
    public suspend fun moveStopOutOfSharedTrip(stopId: UUID): UUID =
        withLease {
            val stop = requireList(stopId)
            val root = channelRoot(stop)
            if (!auth.isAuthenticated ||
                !syncs(stop) ||
                stop.shareRole != ShareRole.OWNER ||
                !stop.isStop ||
                TripTree.children(stop.id, unitLists(root)).isNotEmpty()
            ) {
                throw SharedListError.NotConfigured()
            }
            // At once when this device already holds some of its bills (ServicesSharedListSyncEngine.swift
            // `moveStopOutOfSharedTrip`).
            if (bills?.billsNow(stopId)?.isNotEmpty() == true) throw SharedListError.StopHasBills()
            val layout = ServerBounds.layout(stop.layout)
            try {
                backend.patchListMetadataRow(
                    stopId,
                    JsonObject(
                        mapOf(
                            "layout" to (layout?.let(::JsonPrimitive) ?: JsonNull),
                            "parent_list_id" to JsonNull,
                            "root_list_id" to JsonNull,
                            "sort_order_in_parent" to JsonNull,
                        ),
                    ),
                )
            } catch (e: SupabaseError.TreeRefused) {
                // Its bills would go with it to people who aren't on the trip (migration 20261107160100): it stays.
                if (e.isHasBillsRefusal) throw SharedListError.StopHasBills()
                throw e
            }
            val current = requireList(stopId)
            forgetList(stopId)
            treeOf.remove(stopId)
            listDeleteQueue.remove(Ids.wire(stopId))
            noteTreeEvent(stopId)
            val newId = detachLocally(listOf(current))[stopId]
            queueWriter.request()
            if (root.id != stopId) rebindTreeChannelIfNeeded(root.id)
            newId
        }

    /**
     * Stop Sharing's local detach for lists leaving a tree (§4.4, §4.7): top level, no longer filed, personal, and new ids
     * so the copies can't collide with the server's rows ([TripTreeSync.detach]; ServicesSharedListSyncEngine.swift:1162-1166).
     * Returns old → new.
     */
    private suspend fun detachLocally(lists: List<ClearList>): TripTreeEdits.Reidentified =
        rowsTurn {
            val itemIds = lists.associate { it.id to store.items(it.id, it.copyScope).map(ListItem::id) }
            val detached = TripTreeSync.detach(lists, { itemIds[it].orEmpty() }, clock())
            for ((old, new) in lists.zip(detached.lists)) rekeyedLists[old.id] = new.id
            lists.groupBy { it.copyScope }.forEach { (scope, group) ->
                val pairs = group.map { old -> old.id to detached.lists[lists.indexOf(old)] }
                store.rekeyTree(scope, pairs, detached.ids)
            }
            detached
        }

    /**
     * A stop the server refused to take (HTTP 400 `23514 clearlist_tree:`, a race with another owner device; the UI can't
     * cause it) becomes a personal top-level list instead of being retried forever (ServicesSharedListSyncEngine.swift:1168-1178).
     */
    private suspend fun detachRefusedStop(listId: UUID) {
        val list = store.list(listId, accountScope) ?: return
        forgetList(listId)
        treeOf.remove(listId)
        listDeleteQueue.remove(Ids.wire(listId))
        noteTreeEvent(listId)
        detachLocally(listOf(list))
        queueWriter.request()
    }

    /**
     * Uploads lists of a shared tree the server lacks (§4.4 upload, §4.6; ServicesSharedListSyncEngine.swift:1180-1248),
     * parents first, as the owner's sole-writer rows. First each list's row is read ([SharedListBackend.fetchListRows]) and
     * checked ([TripTreeSync.uploadChecks]): tombstoned here → deleted here; tombstoned elsewhere → new ids, then sent (only
     * for lists this device put here: [pendingTreeUploads], or [intended]); another device's upload → adopted; living
     * elsewhere and not put here by this device → left alone. The upsert's reply is read too (an upsert that meets a
     * tombstone "succeeds"). A refused bulk is retried row by row, and each refused stop is detached. Then the accepted
     * lists' items, as sole-writer rows.
     */
    private suspend fun uploadTreeLists(
        ids: List<UUID>,
        rootId: UUID,
        intended: Set<UUID> = emptySet(),
    ) {
        val uid = myUserId
        if (!isCurrentOperation() || !auth.isAuthenticated || uid == null) return

        fun eligible(list: ClearList) = syncs(list) && list.shareRole == ShareRole.OWNER && list.rootListId == rootId
        val candidates = ids.mapNotNull { store.list(it, accountScope) }.filter(::eligible)
        if (candidates.isEmpty()) return
        val rows =
            try {
                backend.fetchListRows(candidates.map { it.id })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return
            }
        if (!isCurrentOperation()) return
        val root = store.list(rootId, accountScope) ?: return
        val lists = candidates.mapNotNull { store.list(it.id, accountScope) }.filter(::eligible)
        val checks = TripTreeSync.uploadChecks(lists, rows, rootId) { it in intended || Ids.wire(it) in pendingTreeUploads }
        val toSend = mutableListOf<ClearList>()
        for ((id, check) in checks) {
            val list = store.list(id, accountScope)?.takeIf(::eligible) ?: continue
            when (check) {
                TreeUploadCheck.UPLOAD -> toSend += list
                TreeUploadCheck.REIDENTIFY -> reidentifyForUpload(list, root)?.let { toSend += it }
                TreeUploadCheck.ADOPT -> rows.firstOrNull { it.id.lowercase() == Ids.wire(id) }?.let { adopt(it, list, root) }
                TreeUploadCheck.REMOVE -> deleteLocalSubtree(id, root)
                TreeUploadCheck.WAIT -> Unit
            }
        }
        if (toSend.isNotEmpty()) {
            // Cut to the server bounds where they're stored, so what's sent is what's kept.
            val bounded = toSend.mapNotNull { store.fitToServerBounds(it.id, accountScope)?.first }
            // Sole-writer rows (finding 11): nobody else has written them in this tree, so a list moved in doesn't keep its
            // backup's stale values (an old `event_at`).
            val sent = bounded.map { Triple(it.id, SupabaseRows.list(it, uid, soleWriter = true), SyncedListMetadata.from(it)) }
            // A list the server already holds (the personal backup's row) becomes the trip's the moment its row moves, so its
            // items are cut first. Failed, nothing is sent and every list stays pending.
            val held = rows.mapTo(HashSet()) { it.id.lowercase() }
            val heldIds = toSend.map { it.id }.filter { Ids.wire(it) in held }
            try {
                dropUnshownRows(heldIds, toSend.flatMap { list -> store.items(list.id, list.copyScope).map { Ids.wire(it.id) } }.toSet())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return
            }
            if (!isCurrentOperation() || !uploadItems(heldIds)) return
            if (!isCurrentOperation()) return
            val result =
                TripTreeSync.uploadRows(sent.map { it.first to it.second }) { batch ->
                    if (!isCurrentOperation()) throw CancellationException("The account changed")
                    backend.upsertTreeListRows(batch)
                }
            if (!isCurrentOperation()) return
            for ((id, _, fields) in sent) if (id in result.accepted) acceptUploaded(id, fields, rootId)
            for (id in result.refused) detachRefusedStop(id)
            // Tombstoned under this root (it was just written there): deletion wins.
            for (id in result.tombstoned) deleteLocalSubtree(id, root)
            uploadItems(result.accepted)
            if (!isCurrentOperation()) return
        }
        persistQueues()
        rebindTreeChannelIfNeeded(rootId)
    }

    /**
     * A list whose id is a tombstone outside this tree takes new ids ([TripTreeSync.readoptedId], the same on every device)
     * before it's sent; its children follow, and this device's intent moves with it (ServicesSharedListSyncEngine.swift:1250-1264).
     */
    private suspend fun reidentifyForUpload(
        list: ClearList,
        root: ClearList,
    ): ClearList? {
        val old = list.id
        val children = unitLists(root).filter { it.parentListId == old }
        forgetList(old)
        treeOf.remove(old)
        noteTreeEvent(old)
        val renamed =
            rowsTurn {
                val items = store.items(old, list.copyScope).map(ListItem::id)
                val result = TripTreeEdits.reidentify(listOf(list), { items }, TripTreeSync::readoptedId)
                store.rekeyTree(list.copyScope, listOf(old to result.lists.single()), result.ids)
                for (child in children) store.updateList(child.id, accountScope) { it.copy(parentListId = result[old]) }
                result.lists.single()
            }
        treeOf[renamed.id] = root.id
        pendingTreeUploads += Ids.wire(renamed.id)
        return store.list(renamed.id, accountScope)
    }

    /** Deletes a stop and everything below it on this device, no server writes (the server already deleted it), deepest first. */
    private suspend fun deleteLocalSubtree(
        id: UUID,
        root: ClearList,
    ) {
        val list = store.list(id, accountScope) ?: return
        for (member in TripTreeEdits.subtree(list, unitLists(root))) deleteLocalList(member.id)
    }

    /**
     * The items of lists going into a tree, as the first share sends them (sole-writer rows: nobody else has written them
     * yet), cut to what a shared list may hold, over a backup's older and fuller rows. False when they didn't land. For a
     * list the server lacks, the first pull sends them again; it never re-sends a row the server has, which is why a held
     * list's items go before its row moves.
     */
    private suspend fun uploadItems(listIds: List<UUID>): Boolean {
        val uid = myUserId ?: return false
        val lists = listIds.mapNotNull { store.list(it, accountScope) }.filter { it.isSharedRemotely && it.shareRole == ShareRole.OWNER }
        val outbound =
            lists.flatMap { list ->
                store.items(list.id, list.copyScope).map { item ->
                    val (attributed, row) = ItemAttribution.firstPushRow(item, list.id, uid, cachedDisplayName, soleWriter = true)
                    // Attributed once, where it's kept, as iOS's `firstPushRow` writes the model (review 2, S5).
                    if (attributed.addedBy != item.addedBy) attributed.addedBy?.let { store.setAddedBy(item.id, it, list.copyScope) }
                    Triple(list.id, item.id, SyncedItemFields.from(attributed)) to row
                }
            }
        if (outbound.isEmpty()) return true
        try {
            backend.upsertListItemRows(outbound.map { it.second })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        if (!isCurrentOperation()) return false
        for ((key, _) in outbound) {
            val (listId, itemId, fields) = key
            serverFields[itemId] = fields
            noteTreeEvent(itemId)
            itemJournal.remember(fields, itemId, listId)
        }
        persistQueues()
        // Votes waiting for these plans go now (M9c §A4.5; ServicesSharedListSyncEngine.swift:1287).
        votes?.plansReachedServer(outbound.map { it.first.second })
        return true
    }

    /**
     * Before a share: any list the server already holds loses the rows this phone doesn't show, and its items are sent
     * cut, before its row moves or anyone can join. Throws when that doesn't land, so nothing is shared.
     */
    private suspend fun sendHeldItemsFirst(
        listIds: List<UUID>,
        rows: List<Pair<UUID, JsonObject>>,
    ) {
        val held = backend.fetchListRows(listIds).mapTo(HashSet()) { it.id.lowercase() }
        dropUnshownRows(
            listIds.filter { Ids.wire(it) in held },
            rows.mapNotNull { (_, row) -> (row["id"] as? JsonPrimitive)?.content?.lowercase() }.toSet(),
        )
        val first = rows.filter { Ids.wire(it.first) in held }.map { it.second }
        if (first.isNotEmpty()) backend.upsertListItemRows(first)
    }

    /**
     * Deletes the live rows this person's backup left in a still-private list for items this phone no longer shows (deleted
     * since), which would otherwise reach everyone. `clearlist_backup_prune`, as the backup uses it: the server acts only on
     * a list nobody else can read. Rows someone else wrote are kept, and so are tombstones. Deleted outright, not
     * tombstoned: an item another of this person's devices still holds is sent again by that device's first pull as a
     * normal item (ServicesSharedListSyncEngine.swift `dropUnshownRows`).
     */
    private suspend fun dropUnshownRows(
        listIds: List<UUID>,
        shown: Set<String>,
    ) {
        val me = myUserId?.lowercase() ?: throw SharedListError.NotAuthenticated()
        for (listId in listIds) {
            val rows = backend.fetchRemoteListItems(listId, null)
            val gone =
                rows
                    .filter {
                        it.deletedAt == null &&
                            it.userId?.lowercase() == me &&
                            (it.lastModifiedBy?.lowercase() ?: me) == me &&
                            it.id.lowercase() !in shown
                    }.mapTo(HashSet()) { it.id.lowercase() }
            if (gone.isEmpty()) continue
            backend.pruneBackupRows(listId, rows.map { it.id.lowercase() }.filter { it !in gone })
        }
    }

    /** The server now holds [sent]: it's the baseline, and anything edited since is pending (ServicesSharedListSyncEngine.swift:1290-1302). */
    private suspend fun acceptUploaded(
        listId: UUID,
        sent: SyncedListMetadata,
        rootId: UUID,
    ) {
        if (!isCurrentOperation()) return
        val list = store.list(listId, accountScope)?.takeIf { it.isSharedRemotely } ?: return
        listMetadataJournal.adopt(sent, listId)
        listMetadataJournal.record(SyncedListMetadata.from(list), listId)
        sharedListIds += listId
        treeOf[listId] = rootId
        pendingTreeUploads -= Ids.wire(listId)
        noteTreeEvent(listId)
        pullCursor.restart(listId)
        persistQueues()
    }

    private suspend fun sendQueuedListDelete(delete: QueuedListDelete) {
        if (!isCurrentOperation() ||
            !auth.isAuthenticated ||
            delete.listID !in listDeleteQueue ||
            !listDeletesInFlight.add(delete.listID)
        ) {
            return
        }
        try {
            var failure: Throwable? = null
            try {
                prefs.flush()
                backend.softDeleteListOnly(delete.listID, delete.deletedAt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
            }
            if (!isCurrentOperation()) return
            if (TripTreeSync.listDeleteOutcome(failure) != ListDeleteOutcome.KEEP) {
                listDeleteQueue.remove(delete.listID)
                Ids.parse(delete.listID)?.let(::noteTreeEvent)
                queueWriter.request()
            }
        } finally {
            if (configuredLease == auth.accountLease) listDeletesInFlight.remove(delete.listID)
        }
    }

    // Share / join / leave / manage

    /**
     * Shares a list for the first time: uploads the list and every item,
     * creates the owner membership, marks the copy shared, opens its channel
     * and returns an invite. Once the server holds the list and membership, a
     * later failure still leaves the copy marked shared (so it isn't backed
     * up twice as a personal list) before the error is rethrown.
     */
    public suspend fun shareList(
        listId: UUID,
        inviteRole: InviteRole = InviteRole.EDITOR,
    ): ShareInvite =
        withLease {
            if (isKeptPrivate(requireList(listId), accountScope)) throw SharedListError.KeptIsPrivate()
            // Sharing a trip shares the whole tree, from its root (M5 §4.2; ServicesSharedListSyncEngine.swift:690-691).
            if (requireList(listId).isTripNode) return@withLease shareTree(listId, inviteRole)
            // Sharing a group shares its root and every list in it, present and future (D7, D38).
            if (requireList(listId).isGroup && !requireList(listId).isSharedRemotely) return@withLease shareGroupInLease(listId, inviteRole)
            val uid = myUserId
            if (!auth.isAuthenticated || uid == null) throw SharedListError.NotAuthenticated()
            var list = requireList(listId)
            if (!list.isVisible(accountScope) ||
                (list.backupAccountScope != ClearList.UNASSIGNED_SCOPE && list.backupAccountScope != accountScope)
            ) {
                throw SharedListError.JoinFailed(
                    "This list belongs to another backup account. Make a personal copy before sharing it from this account.",
                )
            }
            leavePrivateFolder(listId)
            loadMyDisplayName()
            requireList(listId)
            store.updateList(listId, accountScope) { it.copy(backupAccountScope = accountScope) }
            // The list and every item cut to the server bounds where they're stored, so this copy is what's uploaded.
            val (bounded, items) = store.fitToServerBounds(listId, accountScope) ?: throw CancellationException("The list is gone")
            list = bounded
            // Attributed to the sharer once, like any first upload. The rows are still the owner's alone (nobody has
            // joined), so they carry every optional column, null when unset: a value cleared since the personal backup (the
            // same ids) must not survive on the server (ServicesSharedListSyncEngine.swift:708-713, :2540-2544).
            val outbound =
                items.map { item ->
                    val (attributed, row) = ItemAttribution.firstPushRow(item, listId, uid, cachedDisplayName, soleWriter = true)
                    if (attributed.addedBy != item.addedBy) attributed.addedBy?.let { store.setAddedBy(item.id, it, list.copyScope) }
                    Triple(item.id, SyncedItemFields.from(attributed), row)
                }
            val sentMetadata = SyncedListMetadata.from(list)
            sendHeldItemsFirst(listOf(listId), outbound.map { listId to it.third })
            requireList(listId)
            backend.upsertListRows(listOf(SupabaseRows.list(list, uid, soleWriter = true)))
            list = requireList(listId)
            listMetadataJournal.receive(sentMetadata, SyncedListMetadata.from(list), listId)
            persistQueues()
            backend.bootstrapOwnerMembership(listId, cachedDisplayName)
            try {
                requireList(listId)
                backend.upsertListItemRows(outbound.map { it.third })
                requireList(listId)
                for ((itemId, fields) in outbound) {
                    serverFields[itemId] = fields
                    itemJournal.remember(fields, itemId, listId)
                }
                persistQueues()
                markShared(listId, uid)
                projectLinks.uploadPending(listId)
                backend.createShareInvite(listId, inviteRole)
            } catch (e: Exception) {
                // Only repair a copy still live for this account; a cancelled or switched one stays as it is.
                if (e !is CancellationException && isCurrentOperation()) {
                    runCatching { markShared(listId, uid) }
                }
                throw e
            }
        }

    /**
     * A list that goes up on its own leaves a private folder's `group_id` for `folderID` before anything is sent: the server
     * refuses a folder it doesn't share with it (`not_a_group`) and the list would jump back out (docs/groups/DESIGN.md D46).
     */
    private suspend fun leavePrivateFolder(listId: UUID) {
        val folder = requireList(listId).groupId ?: return
        if (store.list(folder, accountScope)?.isSharedRemotely == true) return
        store.updateList(listId, accountScope) { it.copy(groupId = null, folderId = folder, rulesFollowGroup = true) }
    }

    private suspend fun markShared(
        listId: UUID,
        uid: String,
    ) {
        val shared =
            requireList(listId).copy(
                isSharedRemotely = true,
                sharedAccountScope = accountScope,
                shareRole = ShareRole.OWNER,
                shareOwnerId = uid,
            )
        store.saveList(shared)
        sharedListIds += listId
        openChannel(shared)
    }

    /**
     * The first share of a trip (M5 §4.2; ServicesSharedListSyncEngine.swift:2600-2689): the whole tree from its root, every
     * row the owner's alone (sole-writer rows). List rows go parents first ([SupabaseRows.listBatches]), then the root's owner
     * membership (a stop's would be refused), then the clean-up of rows under the root that aren't in the tree
     * ([TripTreeSync.shareCleanup]), then every list's items, then every list is marked shared and the root's channel opens.
     */
    private suspend fun shareTree(
        nodeId: UUID,
        inviteRole: InviteRole,
    ): ShareInvite {
        val uid = myUserId
        if (!auth.isAuthenticated || uid == null) throw SharedListError.NotAuthenticated()
        val node = requireList(nodeId)
        val mine =
            store.allLists().filter { list ->
                if (list.isSharedRemotely) {
                    list.sharedAccountScope == accountScope && list.shareRole == ShareRole.OWNER
                } else {
                    list.backupAccountScope == ClearList.UNASSIGNED_SCOPE || list.backupAccountScope == accountScope
                }
            }
        val root = TripTree.root(node, mine) ?: node
        val rootId = root.id
        if (!root.isVisible(accountScope) ||
            !root.canShapeTree ||
            !(root.isSharedRemotely || root.backupAccountScope == ClearList.UNASSIGNED_SCOPE || root.backupAccountScope == accountScope)
        ) {
            throw SharedListError.JoinFailed(
                "This list belongs to another backup account. Make a personal copy before sharing it from this account.",
            )
        }
        val treeIds = TripTree.tree(rootId, mine).map { it.id }
        loadMyDisplayName()
        requireList(rootId)
        // Every list and item cut to the server bounds where it's stored, so this copy is what's uploaded.
        val tree =
            treeIds.mapNotNull { id ->
                store.updateList(id, accountScope) { it.copy(backupAccountScope = accountScope) }
                store.fitToServerBounds(id, accountScope)
            }
        // Every row is still the owner's alone: each carries every optional column, null when unset.
        val sent = tree.map { (list, _) -> list.id to SyncedListMetadata.from(list) }
        val outbound =
            tree.flatMap { (list, items) ->
                items.map { item ->
                    val (attributed, row) = ItemAttribution.firstPushRow(item, list.id, uid, cachedDisplayName, soleWriter = true)
                    if (attributed.addedBy != item.addedBy) attributed.addedBy?.let { store.setAddedBy(item.id, it, list.copyScope) }
                    Triple(list.id, item.id, SyncedItemFields.from(attributed)) to row
                }
            }
        sendHeldItemsFirst(treeIds, outbound.map { it.first.first to it.second })
        requireList(rootId)
        backend.upsertListRows(tree.map { (list, _) -> SupabaseRows.list(list, uid, soleWriter = true) })
        requireList(rootId)
        for ((id, fields) in sent) {
            val current = store.list(id, accountScope) ?: continue
            listMetadataJournal.receive(fields, SyncedListMetadata.from(current), id)
        }
        persistQueues()
        backend.bootstrapOwnerMembership(rootId, cachedDisplayName)
        val lists = tree.map { it.first }
        try {
            // The personal backup never deletes: a stop deleted, or moved away, while the trip was personal can still be a
            // live row under this root. Members must not get it, nor this device re-create it. A list that's on this device,
            // whatever its sharing, keeps its own shape and is never tombstoned.
            val byId = TripTree.index(mine)
            val stale = backend.fetchTree(rootId, emptyList())
            val wireIds = treeIds.mapTo(HashSet(), Ids::wire)
            for (action in TripTreeSync.shareCleanup(stale.rows, wireIds) { byId[it] }) {
                when (action) {
                    is ShareCleanup.Reshape -> {
                        // Cut where it's kept, so the row is what this device holds (review 2, S5).
                        val moved = store.list(action.id, accountScope)?.let { store.fitListToServerBounds(it, accountScope) } ?: continue
                        try {
                            backend.upsertListRows(listOf(SupabaseRows.list(moved, uid, soleWriter = true)))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Its own shape can't be stored (its new parent isn't backed up yet): left as is.
                            if (!e.isTreeRefusal) throw e
                        }
                    }
                    is ShareCleanup.Upload -> {
                        pendingTreeUploads += Ids.wire(action.id)
                        persistQueues()
                        uploadTreeLists(listOf(action.id), action.root, intended = setOf(action.id))
                    }
                    is ShareCleanup.Tombstone -> backend.softDeleteListOnly(action.id, SupabaseTimestamp.format(clock()))
                }
            }
            requireList(rootId)
            backend.upsertListItemRows(outbound.map { it.second })
            requireList(rootId)
            for ((key, _) in outbound) {
                val (listId, itemId, fields) = key
                serverFields[itemId] = fields
                itemJournal.remember(fields, itemId, listId)
            }
            persistQueues()
            markTreeShared(lists, rootId, uid)?.let(::openChannel)
            return backend.createShareInvite(rootId, inviteRole)
        } catch (e: Exception) {
            // Past the membership the tree is shared server-side: mark it so, as `shareList` does.
            if (e !is CancellationException && isCurrentOperation()) {
                runCatching { markTreeShared(lists, rootId, uid)?.let(::openChannel) }
            }
            throw e
        }
    }

    /**
     * The first share of a group (docs/groups/DESIGN.md D38): the group root and the lists in it as sole-writer rows (the group
     * first), the owner's membership on the root, every list's items, then the invite on the root. Every list becomes the owner's
     * shared copy. Sharing one list of a group stays [shareList].
     */
    public suspend fun shareGroup(
        groupId: UUID,
        inviteRole: InviteRole = InviteRole.EDITOR,
    ): ShareInvite = withLease { shareGroupInLease(groupId, inviteRole) }

    private suspend fun shareGroupInLease(
        groupId: UUID,
        inviteRole: InviteRole,
    ): ShareInvite =
        run {
            val uid = myUserId
            if (!auth.isAuthenticated || uid == null) throw SharedListError.NotAuthenticated()
            val group = requireList(groupId)
            if (!group.isGroup) throw SharedListError.JoinFailed("This isn't a folder.")
            val mine =
                store.allLists().filter { list ->
                    if (list.isSharedRemotely) {
                        list.sharedAccountScope == accountScope && list.shareRole == ShareRole.OWNER
                    } else {
                        list.backupAccountScope == ClearList.UNASSIGNED_SCOPE || list.backupAccountScope == accountScope
                    }
                }
            if (!group.isVisible(accountScope) ||
                !(
                    group.isSharedRemotely ||
                        group.backupAccountScope == ClearList.UNASSIGNED_SCOPE ||
                        group.backupAccountScope == accountScope
                )
            ) {
                throw SharedListError.JoinFailed(
                    "This list belongs to another backup account. Make a personal copy before sharing it from this account.",
                )
            }
            // What this person owns in a private folder by `folderID`, trips aside, goes in by `group_id` as it is shared (D46):
            // a list not on the server goes up with the folder, one already shared is moved by the server after.
            val held =
                if (group.isSharedRemotely) {
                    emptyList()
                } else {
                    mine.filter { GroupLogic.folderOf(it, mapOf(groupId to group)) == groupId && it.groupId == null && !it.isItinerary }
                }
            val (heldShared, heldPersonal) = held.filter(GroupLogic::canFile).partition { it.isSharedRemotely }
            for (list in heldPersonal) {
                store.updateList(list.id, accountScope) {
                    it.copy(groupId = groupId, folderId = null, rules = group.rules, rulesFollowGroup = true)
                }
            }
            val ids =
                (listOf(groupId) + mine.filter { it.groupId == groupId }.map { it.id } + heldPersonal.map { it.id }).distinct()
            loadMyDisplayName()
            requireList(groupId)
            val all =
                ids.mapNotNull { id ->
                    store.updateList(id, accountScope) { it.copy(backupAccountScope = accountScope) }
                    store.fitToServerBounds(id, accountScope)
                }
            val sent = all.map { (list, _) -> list.id to SyncedListMetadata.from(list) }
            val outbound =
                all.flatMap { (list, items) ->
                    items.map { item ->
                        val (attributed, row) = ItemAttribution.firstPushRow(item, list.id, uid, cachedDisplayName, soleWriter = true)
                        if (attributed.addedBy != item.addedBy) attributed.addedBy?.let { store.setAddedBy(item.id, it, list.copyScope) }
                        Triple(list.id, item.id, SyncedItemFields.from(attributed)) to row
                    }
                }
            sendHeldItemsFirst(ids, outbound.map { it.first.first to it.second })
            requireList(groupId)
            backend.upsertListRows(all.map { (list, _) -> SupabaseRows.list(list, uid, soleWriter = true) })
            requireList(groupId)
            for ((id, fields) in sent) {
                val current = store.list(id, accountScope) ?: continue
                listMetadataJournal.receive(fields, SyncedListMetadata.from(current), id)
            }
            persistQueues()
            backend.bootstrapOwnerMembership(groupId, cachedDisplayName)
            val lists = all.map { it.first }
            try {
                requireList(groupId)
                backend.upsertListItemRows(outbound.map { it.second })
                requireList(groupId)
                for ((key, _) in outbound) {
                    val (listId, itemId, fields) = key
                    serverFields[itemId] = fields
                    itemJournal.remember(fields, itemId, listId)
                }
                persistQueues()
                markGroupShared(lists, uid)
                for (list in lists) if (list.isProject) projectLinks.uploadPending(list.id)
                for (list in heldShared) fileOnServer(list.id, groupId)
                backend.createShareInvite(groupId, inviteRole)
            } catch (e: Exception) {
                if (e !is CancellationException && isCurrentOperation()) runCatching { markGroupShared(lists, uid) }
                throw e
            }
        }

    /**
     * Moves an already shared list of this person's into the folder they have just shared (D46). A refusal (a bill on it, a full
     * folder) or a failed call leaves it where it was: in the folder by `folderID`, for them alone.
     */
    private suspend fun fileOnServer(
        listId: UUID,
        groupId: UUID,
    ) {
        try {
            backend.groupAddList(groupId, listId)
            store.updateList(listId, accountScope) { it.copy(folderId = null) }
            backend.fetchRemoteList(listId)?.let { remote -> applyRemoteList(remote, requireList(listId)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Nothing to undo.
        }
    }

    /**
     * Moves a list into a shared group (docs/groups/DESIGN.md D13, §5.2): online only. A list not yet on the server first goes up
     * as sole-writer rows with its items (as a share does, without an invite), then the server moves it, then the group is pulled so
     * the list shows as the group's. A refusal throws the `GroupError` unchanged.
     */
    public suspend fun moveListIntoGroup(
        listId: UUID,
        groupId: UUID,
    ): GroupMoveReply =
        withLease {
            val uid = myUserId
            if (!auth.isAuthenticated || uid == null) throw SharedListError.NotAuthenticated()
            var list = requireList(listId)
            if (isKeptPrivate(list, accountScope)) throw SharedListError.KeptIsPrivate()
            if (!list.isSharedRemotely) {
                leavePrivateFolder(listId)
                loadMyDisplayName()
                store.updateList(listId, accountScope) { it.copy(backupAccountScope = accountScope) }
                val (bounded, items) = store.fitToServerBounds(listId, accountScope) ?: throw CancellationException("The list is gone")
                list = bounded
                val outbound =
                    items.map { item ->
                        val (attributed, row) = ItemAttribution.firstPushRow(item, listId, uid, cachedDisplayName, soleWriter = true)
                        if (attributed.addedBy != item.addedBy) attributed.addedBy?.let { store.setAddedBy(item.id, it, list.copyScope) }
                        Triple(item.id, SyncedItemFields.from(attributed), row)
                    }
                val sentMetadata = SyncedListMetadata.from(list)
                backend.upsertListRows(listOf(SupabaseRows.list(list, uid, soleWriter = true)))
                list = requireList(listId)
                listMetadataJournal.receive(sentMetadata, SyncedListMetadata.from(list), listId)
                dropUnshownRows(listOf(listId), outbound.map { Ids.wire(it.first) }.toSet())
                backend.upsertListItemRows(outbound.map { it.third })
                for ((itemId, fields, _) in outbound) {
                    serverFields[itemId] = fields
                    itemJournal.remember(fields, itemId, listId)
                }
                persistQueues()
                markShared(listId, uid)
            }
            val reply = backend.groupAddList(groupId, listId)
            // The list is the group's now: its owner, its rules and its group come from the server's row.
            backend.fetchRemoteList(listId)?.let { remote -> applyRemoteList(remote, requireList(listId)) }
            projectLinks.uploadPending(listId)
            reply
        }

    /** Takes a list out of its shared group (D14): online only; the server's row says what became of the list. */
    public suspend fun moveListOutOfGroup(listId: UUID): GroupMoveReply =
        withLease {
            val reply = backend.groupRemoveList(listId)
            val current = store.list(listId, accountScope)
            val remote = runCatching { backend.fetchRemoteList(listId) }.getOrNull()
            if (current != null && remote != null) {
                applyRemoteList(remote, current)
            } else if (current != null) {
                handleRevocation(listId)
            }
            reply
        }

    /** The owner sets the list's (or group's) rules, or resets a grouped list to follow its group (D30, D31). */
    public suspend fun setListRules(
        listId: UUID,
        rules: ListRules?,
    ): RulesReply =
        withLease {
            val reply = if (rules == null) backend.followGroupRules(listId) else backend.setListRules(listId, rules)
            noteTreeEvent(listId)
            store.updateList(listId, accountScope) {
                it.copy(rules = reply.rules, rulesFollowGroup = reply.followGroup, rulesRev = reply.rev)
            }
            // A group's rules are copied into every list that follows it, in the same transaction on the server: read them again.
            if (store.list(listId, accountScope)?.isGroup == true) reconcileAllShared()
            reply
        }

    /** Admins confirm or reject pending ticks, or the ticker withdraws one (D33). */
    public suspend fun reviewTicks(
        listId: UUID,
        items: List<UUID>,
        action: ReviewAction,
    ): ReviewReply =
        withLease {
            val reply = backend.reviewTicks(listId, items, action)
            items.forEach(::noteTreeEvent)
            // The ticker is told by the server from this call (P6); a withdraw sends nothing.
            if (action != ReviewAction.WITHDRAW) alerts?.tellReviewed(listId)
            optimisticPending.value = optimisticPending.value - items.toSet()
            resync(listId)
            reply
        }

    /** The history's page (D18): admins see everything removed in the last 30 days, others only what they added. */
    public suspend fun itemHistory(
        listId: UUID,
        before: String? = null,
    ): HistoryPage = withLease { backend.itemHistory(listId, before, HISTORY_PAGE) }

    /** Restores history entries with one tap (D23); the list is pulled so they show again. */
    public suspend fun restoreItems(
        listId: UUID,
        items: List<UUID>,
    ): RestoreReply =
        withLease {
            val reply = backend.restoreItems(listId, items)
            items.forEach(::noteTreeEvent)
            // The restored rows are live again with a newer `updated_at`: a forced full pull brings them in.
            resync(listId)
            reply
        }

    /** Admins empty the history early (scope 15); the count the server scrubbed. */
    public suspend fun emptyItemHistory(listId: UUID): Int = withLease { backend.emptyItemHistory(listId) }

    /** The group and every list in it become the owner's shared copies, in one transaction (D38). */
    private suspend fun markGroupShared(
        lists: List<ClearList>,
        ownerId: String,
    ) {
        val shared =
            lists.mapNotNull { store.list(it.id, accountScope) }.map {
                it.copy(isSharedRemotely = true, sharedAccountScope = accountScope, shareRole = ShareRole.OWNER, shareOwnerId = ownerId)
            }
        rowsTurn { store.saveLists(shared) }
        for (list in shared) {
            sharedListIds += list.id
            treeOf[list.id] = list.id
            sharedRootIds += list.id
        }
        for (list in shared) store.list(list.id, accountScope)?.let(::openChannel)
    }

    /** Every list of [tree] becomes the owner's shared copy, stops filed, in one transaction; returns the root as stored. */
    private suspend fun markTreeShared(
        tree: List<ClearList>,
        rootId: UUID,
        ownerId: String,
    ): ClearList? {
        val shared =
            tree.mapNotNull { store.list(it.id, accountScope) }.map { list ->
                val marked =
                    list.copy(
                        isSharedRemotely = true,
                        sharedAccountScope = accountScope,
                        shareRole = ShareRole.OWNER,
                        shareOwnerId = ownerId,
                    )
                if (marked.isStop) marked.filedUnderTrip() else marked
            }
        rowsTurn { store.saveLists(shared) }
        for (list in shared) {
            sharedListIds += list.id
            treeOf[list.id] = rootId
        }
        sharedRootIds += rootId
        return store.list(rootId, accountScope)
    }

    /** Another invite link for a list that's already shared. */
    public suspend fun createInvite(
        listId: UUID,
        role: InviteRole,
    ): ShareInvite =
        withLease {
            if (!auth.isAuthenticated) throw SharedListError.NotAuthenticated()
            // Invites exist only on a trip's root (a stop's is refused: "Share the whole trip instead."; :548-549).
            backend.createShareInvite(channelRoot(requireList(listId)).id, role)
        }

    public suspend fun refreshInvites(listId: UUID): List<ShareInvite> =
        withLease {
            backend.fetchShareInvites(channelRoot(requireList(listId)).id)
        }

    /** The links of the shared lists this account owns among [listIds], for the Groups tab's Invitations (iOS `inviteLinks`). */
    public suspend fun inviteLinks(listIds: List<UUID>): List<AttentionInvites.Link> =
        withLease {
            val owned =
                listIds
                    .mapNotNull { store.list(it, accountScope) }
                    .map { channelRoot(it) }
                    .filter { it.isSharedRemotely && it.shareRole == ShareRole.OWNER }
                    .map { it.id }
                    .distinct()
                    .sortedBy { it.toString() }
            if (owned.isEmpty()) return@withLease emptyList()
            val since = clock().minusSeconds(AttentionInvites.REMEMBERED)
            backend.fetchShareInviteStates(owned, since).mapNotNull { row ->
                val created = SupabaseTimestamp.parse(row.createdAt) ?: return@mapNotNull null
                val expires = SupabaseTimestamp.parse(row.expiresAt) ?: return@mapNotNull null
                val used = row.usedBy != null || (row.useCount ?: 0) >= (row.maxUses ?: 1)
                val listId = row.listId.lowercase()
                AttentionInvites.Link(row.id, listId, created.epochSecond, expires.epochSecond, used, row.revokedAt != null)
            }
        }

    public suspend fun revokeInvite(invite: ShareInvite): Unit = withLease { backend.revokeShareInvite(invite.id) }

    /**
     * Joins with an invite token (from a link): creates or reuses the local
     * copy, takes the server's details as its baseline and opens the channel,
     * whose first pull is a full one. Returns the list's id for navigation.
     */
    public suspend fun joinList(token: String): UUID =
        withLease {
            if (configuredLease == null) throw SharedListError.NotConfigured()
            if (!auth.isAuthenticated) throw SharedListError.NotAuthenticated()
            loadMyDisplayName()
            // The account may have moved on during the profile read: the invite would be accepted for the next one.
            if (!isCurrentOperation()) throw CancellationException("The account changed")
            val result = backend.acceptInvite(token)
            val listId = result.joinedListId
            if (listId == null) {
                val unavailable = result.error == SupabaseError.ACCOUNT_UNAVAILABLE
                val reason = if (unavailable) SupabaseError.ACCOUNT_UNAVAILABLE_MESSAGE else result.error
                throw SharedListError.JoinFailed(reason ?: "Couldn't join this list.")
            }
            if (!isCurrentOperation()) throw CancellationException("The account changed")
            val listType = ListType.fromRaw(result.listType ?: "")
            val local =
                store.list(listId, accountScope)
                    ?: ClearList(
                        id = listId,
                        name = result.listName ?: "Shared List",
                        listType = listType,
                        emoji = result.listEmoji ?: listType.defaultEmoji,
                        accentColorHex = result.accentColorHex ?: "#007AFF",
                    )
            // The server's details replace a stale local copy (a revoked copy joined again) and become the merge baseline.
            // The invite reply has no shape; the copy keeps its own until the first pull (a trip's layout; :591-595).
            val metadata =
                SyncedListMetadata(
                    name = result.listName ?: local.name,
                    emoji = result.listEmoji ?: local.emoji,
                    accentColorHex = result.accentColorHex ?: local.accentColorHex,
                    budget = result.budget,
                ).adoptingStructure(SyncedListMetadata.from(local))
            val role = ShareRole.fromRaw(result.role)?.takeIf { it != ShareRole.REVOKED } ?: ShareRole.EDITOR
            openChannel(activateSharedCopy(local, role, result.ownerId, metadata))
            listId
        }

    /**
     * A member leaves: the feed records it first, then the local copy goes (it's the owner's list). Leaving a trip leaves the
     * whole tree: memberships exist only on its root (ServicesSharedListSyncEngine.swift:821-843).
     */
    public suspend fun leaveList(listId: UUID): Unit =
        withLease {
            val root = channelRoot(requireList(listId))
            val tree = unitLists(root)
            probeMembership()
            if (membershipPresent.value == true) {
                // The server writes the `left` row (and, for an owner, hands the list to the successor first); `left: false` means
                // the caller was already gone, which is done too (§3.34).
                refusals(root.id) { backend.leaveListRpc(root.id) }
            } else {
                // An owner can't leave without the RPCs: only a member's `left` row and DELETE exist (§5.9).
                if (root.shareRole == ShareRole.OWNER) throw SharedListError.NotConfigured()
                backend.leaveSharedList(root.id, cachedDisplayName)
            }
            requireList(root.id)
            // Their bills go with them ([forgetList]): other people's financial details (M7 review N8;
            // ServicesSharedListSyncEngine.swift `leaveList`).
            for (member in tree.reversed()) {
                forgetList(member.id)
                treeOf.remove(member.id)
            }
            store.deleteSubtree(tree.reversed().map { it.id }, root.copyScope)
        }

    /**
     * The owner stops sharing: every invite and membership goes, and the list
     * lives on here as a personal copy with new ids for it and its items, so it
     * can't collide with the server's rows. If the server step fails nothing
     * changes locally and it can simply be retried. Returns the new id.
     */
    public suspend fun stopSharing(listId: UUID): UUID = withLease { stopSharingTree(listId)[listId] }

    /**
     * Stop Sharing, as a whole tree (M5 §4.7; ServicesSharedListSyncEngine.swift:845-881): one DELETE of the root's
     * memberships cuts the tree; then every list of it is forgotten, detached and given new ids (it and its items), its
     * shape kept under the new ids, in one transaction. Returns old → new.
     */
    private suspend fun stopSharingTree(listId: UUID): TripTreeEdits.Reidentified {
        val root = channelRoot(requireList(listId))
        val tree = unitLists(root)
        // The server forgets a shared project's links with its sharing, so they are read now.
        for (member in tree) {
            if (member.isProject && !projectLinks.readBeforeUnsharing(member.id)) throw SharedListError.StopSharingFailed()
        }
        requireList(root.id)
        try {
            backend.unshareList(root.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw SharedListError.StopSharingFailed()
        }
        requireList(root.id)
        for (member in tree) projectLinks.keepOnDevice(member.id)
        val detached = tree.mapNotNull { store.list(it.id, accountScope) }
        for (member in detached) {
            forgetList(member.id)
            treeOf.remove(member.id)
            listDeleteQueue.remove(Ids.wire(member.id))
        }
        val result =
            rowsTurn {
                val personal =
                    detached.map { it.copy(isSharedRemotely = false, sharedAccountScope = null, shareRole = null, shareOwnerId = null) }
                val itemIds = detached.associate { it.id to store.items(it.id, it.copyScope).map(ListItem::id) }
                // The detached personal copies must not collide with the server's rows; a tree keeps its shape under the new ids.
                val renamed = TripTreeEdits.reidentify(personal, { itemIds[it].orEmpty() })
                // Recorded first, so a screen that sees the old id go knows where the list went.
                for ((old, new) in detached.zip(renamed.lists)) rekeyedLists[old.id] = new.id
                // Items keep their photos and the lists their recipes.
                store.rekeyTree(root.copyScope, detached.map { it.id }.zip(renamed.lists), renamed.ids)
                relinkProjects(detached.map { it.id }.zip(renamed.lists.map { it.id }).toMap())
                renamed
            }
        queueWriter.request()
        return result
    }

    /** The plan's meals, and what it put on [targetId], take the link ids the server gave (iOS `moveLinks`). */
    private suspend fun moveMealLinks(
        projectId: UUID,
        ids: Map<UUID, UUID>,
        targetId: UUID,
    ) {
        for (listId in listOf(projectId, targetId)) {
            val list = store.list(listId, accountScope) ?: continue
            var changed = false
            for (item in store.items(listId, list.copyScope)) {
                val isPlan = listId == projectId
                val text = if (isPlan) item.mealJson else item.mealShoppingJson
                if ((if (isPlan) MealLinks.movedMeal(text, ids) else MealLinks.movedShopping(text, ids)) == null) continue
                val moved =
                    store.updateItem(listId, item.id, list.copyScope) {
                        if (isPlan) {
                            it.copy(mealJson = MealLinks.movedMeal(it.mealJson, ids) ?: it.mealJson)
                        } else {
                            it.copy(mealShoppingJson = MealLinks.movedShopping(it.mealShoppingJson, ids) ?: it.mealShoppingJson)
                        }
                    } ?: continue
                itemEdited(moved, list)
                changed = true
            }
            if (changed) store.updateList(listId, accountScope) { it.copy(updatedAt = clock()) }?.let(::listEdited)
        }
    }

    /** Links kept on this device follow a list that took a new id. */
    private suspend fun relinkProjects(renamed: Map<UUID, UUID>) {
        val changed =
            store.allLists().filter { list -> list.projectLinks.any { it.target in renamed } }.map { list ->
                list.copy(projectLinks = list.projectLinks.map { it.copy(target = renamed[it.target] ?: it.target) })
            }
        if (changed.isNotEmpty()) store.saveLists(changed)
    }

    /**
     * The id a list took when it stopped sharing on this device ([stopSharing]), or null. iOS gives the same model new
     * ids (ServicesSharedListSyncEngine.swift `stopSharing`), so a screen showing it stays on it; Android re-keys the row,
     * and screens follow it here ([observeListFollowingRekeys]) instead of reading the old id going as the list gone.
     */
    public fun rekeyedId(listId: UUID): UUID? = rekeyedLists[listId]

    /**
     * Deletes a shared list from this device without tombstoning its items for
     * everyone else: a member leaves, an owner stops sharing first (members
     * keep a read-only copy) and removes the server row, and a revoked copy is
     * just forgotten. Personal lists are deleted directly by their caller.
     */
    public suspend fun deleteList(listId: UUID) {
        // Under a lease the account has moved past, nothing is deleted or sent (iOS `requireAvailableList`, first).
        if (!isCurrentOperation()) throw CancellationException("The account changed")
        val list = store.list(listId, accountScope) ?: throw CancellationException("The list is gone")
        if (!list.isSharedRemotely) throw SharedListError.NotConfigured()
        // A stop of a shared trip on this device is deleted as a stop (owner only), not as the trip (:678-687).
        if (channelRoot(list).id != list.id) return deleteStop(listId)
        val tree = unitLists(list)
        when (list.shareRole) {
            ShareRole.REVOKED -> {
                for (member in tree.reversed()) {
                    forgetList(member.id)
                    treeOf.remove(member.id)
                }
                store.deleteSubtree(tree.reversed().map { it.id }, list.copyScope)
            }
            ShareRole.OWNER -> {
                val detached = withLease { stopSharingTree(listId) }
                // Don't leave a memberless row behind on the server; for a trip the server deletes every stop and their plans
                // too (M5 §4.7).
                try {
                    backend.softDeleteList(listId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Nobody can reach it any more; it only costs storage.
                }
                store.deleteSubtree(tree.reversed().map { detached[it.id] }, accountScope)
            }
            else -> leaveList(listId)
        }
    }

    public suspend fun removeMember(
        member: ListShareMember,
        listId: UUID,
    ): Unit =
        withLease {
            val rootId = channelRoot(requireList(listId)).id // memberships are the trip's root's
            probeMembership()
            if (membershipPresent.value == true) {
                val state = refusals(rootId) { backend.removeMemberRpc(rootId, member.userId) }
                requireList(listId)
                applyMembersState(rootId, state)
                return@withLease
            }
            backend.removeMember(rootId, member.userId)
            requireList(listId)
            refreshMembersQuietly(rootId)
        }

    public suspend fun updateRole(
        member: ListShareMember,
        role: InviteRole,
        listId: UUID,
    ): Unit =
        withLease {
            val rootId = channelRoot(requireList(listId)).id // memberships are the trip's root's
            probeMembership()
            if (membershipPresent.value == true) {
                val state = refusals(rootId) { backend.setMemberRoleRpc(rootId, member.userId, role.raw) }
                requireList(listId)
                applyMembersState(rootId, state)
                return@withLease
            }
            backend.updateMemberRole(rootId, member.userId, role.raw)
            requireList(listId)
            refreshMembersQuietly(rootId)
        }

    /**
     * The owner hands the list (a trip: the whole tree) to [newOwner], any other member (§3.35). The reply is the state as the
     * previous owner now sees it: an editor, and on a trip a delegated admin. The screen reads the trip's AI state again (the admin
     * grants moved) and forgets the invite links the previous owner made (the server revoked them).
     */
    public suspend fun transferOwnership(
        newOwner: String,
        listId: UUID,
    ): Unit =
        withLease {
            val root = channelRoot(requireList(listId))
            probeMembership()
            if (membershipPresent.value != true) throw SharedListError.NotConfigured()
            val state = refusals(root.id) { backend.transferOwnershipRpc(root.id, newOwner) }
            requireList(listId)
            applyMembersState(root.id, state)
        }

    /**
     * Runs a membership RPC; after any refusal the members are read again (never retried, §2 of the client spec; the screen reads
     * the trip's AI state again), then the refusal goes on to the caller.
     */
    private suspend fun <T> refusals(
        rootId: UUID,
        call: suspend () -> T,
    ): T =
        try {
            call()
        } catch (e: MembershipError) {
            refreshMembersQuietly(rootId)
            throw e
        }

    /** Asks once per signed-in session whether the server has the membership RPCs; an inconclusive answer is asked again. */
    private suspend fun probeMembership() {
        if (membershipPresent.value != null || !auth.isAuthenticated) return
        val lease = auth.accountLease
        val answer = backend.probeMembership()
        if (lease != auth.accountLease) return
        membershipPresent.value = answer
    }

    /** Holds a members state (an RPC's reply) as the list's members, and acts on our own row ([applyMembers]). */
    private suspend fun applyMembersState(
        rootId: UUID,
        state: MembersState,
    ) {
        leased {
            if (!isCurrentOperation()) return@leased
            val previous = membersByList.value[rootId].orEmpty().associateBy { it.userId.lowercase() }
            val rows =
                state.rows().map { row ->
                    // The state names no row id and no mute: keep what the last full read said.
                    previous[row.userId]?.let { row.copy(id = it.id, alertsMuted = it.alertsMuted) } ?: row
                }
            applyMembers(rootId, rows, state)
        }
    }

    /**
     * Mute or Unmute Alerts for this account on a shared list (iOS `ListDetailView.setAlertsMuted`): asks the server,
     * then reads the members again, whose own row then says so ([members]). Throws when the server couldn't be asked;
     * a member list that can't be read again is left to the next refresh, as iOS's `try?` leaves it. A trip's mutes are
     * its root's (the server reads them there only), so a stop sends its trip's root id ([memberListId]; seams review S2;
     * ServicesSharedListSyncEngine.swift `setAlertsMuted(_:listID:)`).
     */
    public suspend fun setAlertsMuted(
        listId: UUID,
        muted: Boolean,
    ): Unit =
        withLease {
            val rootId = memberListId(listId)
            backend.setListMuted(rootId, muted)
            refreshMembersQuietly(rootId)
        }

    /**
     * The list whose memberships [listId]'s are: a synced stop's are its trip's root's (memberships exist only on the root),
     * anything else's its own. Read [members] with it, for a screen that holds only a list id (iOS `memberListID(of:)`).
     */
    public fun memberListId(listId: UUID): UUID = treeOf[listId] ?: listId

    /**
     * After the server changed a shared list for this person (Ask ClearList, API_CONTRACT §17.4): Realtime drops their own
     * echo and this device never wrote the row, so the list, or its trip, is fetched again (iOS `refetch(listID:)`).
     */
    public suspend fun refetch(listId: UUID): Unit =
        withLease {
            val list = store.list(listId, accountScope)?.takeIf { it.isSharedRemotely } ?: return@withLease
            pullCursor.restart(listId)
            reconcileUnit(list.treeRootId)
        }

    /**
     * [listId]'s members, now and after every change: a stop's are its trip's, so a stop's bill names and offers its trip's
     * people (seams review S1; iOS `members(of:)`).
     */
    public fun membersOf(listId: UUID): Flow<List<ListShareMember>> = members.map { it[memberListId(listId)].orEmpty() }

    /**
     * Who's coming to the list's event (iOS `fetchRSVPs`): each member's reply by lowercase user id. Throws when it
     * couldn't be read, as the account it was asked for has gone.
     */
    public suspend fun fetchRsvps(listId: UUID): Map<String, String> = withLease { backend.fetchRsvps(listId) }

    /** The user's reply to the list's event, or null to take it back (iOS `setRSVP`); throws when it couldn't be saved. */
    public suspend fun setRsvp(
        listId: UUID,
        status: RsvpStatus?,
    ): Unit = withLease { backend.setRsvp(listId, status) }

    /**
     * Runs [action] under the enclosing operation's lease, or the account's current one when there's none (iOS `leased`): the
     * call holds the lease of the account generation it started in, so once that ends its requests are refused and
     * [isCurrentOperation] is false.
     */
    private suspend fun <T> leased(action: suspend () -> T): T =
        withContext(AccountOperation(currentCoroutineContext()[AccountOperation]?.lease ?: auth.accountLease)) { action() }

    /**
     * Runs a user action under [leased] (iOS `validatedLease`): it fails with cancellation before it starts when that lease
     * is no longer the account's, and at each later check once it ends. An enclosing lease is kept, never replaced by the
     * configured one, so work of an account generation that ended stops before its first request.
     */
    private suspend fun <T> withLease(action: suspend () -> T): T {
        if (configuredLease == null) throw SharedListError.NotConfigured()
        return leased {
            if (!isCurrentOperation()) throw CancellationException("The account changed")
            action()
        }
    }

    /** The list as it is now for this account, or cancellation (iOS `requireAvailableList`). */
    private suspend fun requireList(listId: UUID): ClearList {
        if (!isCurrentOperation()) throw CancellationException("The account changed")
        return store.list(listId, accountScope)?.takeIf { it.isVisible(accountScope) } ?: throw CancellationException("The list is gone")
    }

    // Subscribe / unsubscribe and inbound realtime

    /**
     * A screen showing a shared list (list detail, shopping mode, share sheet)
     * opens its channel and reconciles. Counted per list: balance every call
     * with [unsubscribe]; the channel stays open until the last presenter leaves.
     */
    public fun subscribe(list: ClearList) {
        // Presenters are counted by tree (M5 §4.5; ServicesSharedListSyncEngine.swift:405-415): a stop's screen holds its trip's
        // channel.
        val candidate = list.rootListId?.takeIf { list.isSharedRemotely } ?: list.id
        presenterRoots[list.id] = candidate
        subscriberCounts.add(candidate)
        if (candidate == list.id) {
            openChannel(list)
            return
        }
        // The trip's vote pull mark is this call's, as on iOS, whose `openChannel` runs inside `subscribe`: a stop screen's
        // `SharedVotes.open` right after it then pulls the stop once, with the channel's catch-up (M9c §A4.3).
        val votesMark = votes?.pullMark()
        launch {
            val root = channelRoot(list)
            if (root.id != candidate) {
                // Its trip isn't a synced copy here (an orphaned stop): the stop holds its own channel.
                subscriberCounts.remove(candidate)
                presenterRoots[list.id] = root.id
                subscriberCounts.add(root.id)
            }
            openChannel(root, votesMark)
        }
    }

    public fun unsubscribe(listId: UUID) {
        val rootId = presenterRoots[listId] ?: treeOf[listId] ?: listId
        if (subscriberCounts.remove(rootId)) closeChannel(rootId)
    }

    /**
     * The list whose channel, members, presence and feed a list's screen reads: for a stop of a shared trip that's on this
     * device, the trip's root; otherwise the list itself (ServicesSharedListSyncEngine.swift:425-431).
     */
    internal suspend fun channelRoot(list: ClearList): ClearList {
        val rootId = list.rootListId
        if (!list.isSharedRemotely || rootId == null) return list
        val root = store.list(rootId, accountScope) ?: return list
        return if (root.isSharedRemotely && root.parentListId == null) root else list
    }

    /**
     * Nothing opens while an account deletion is pending, at start-up too (iOS `openChannel`'s guard, :297). [votesMark] is the
     * vote pull mark the channel's catch-up goes by ([SharedVotes.pullMark]: now, unless [subscribe] took it).
     */
    private fun openChannel(
        list: ClearList,
        votesMark: Int? = votes?.pullMark(),
    ) {
        if (!auth.isAuthenticated || auth.hasPendingAccountDeletion || !syncs(list) || list.shareRole == ShareRole.REVOKED) return
        val listId = list.id
        if (sharedListIds.add(listId)) launch { seedMissingBaselines(list) }
        if (treeOf[listId] == null) treeOf[listId] = listId
        if (listId in subscribedLists) {
            launch { reconcileUnit(listId) }
            return
        }
        val realtime = realtime ?: return
        subscribedLists += listId
        if (list.isGroup) groupChannelIds += listId
        val channel = realtime.channel(CoopChannel.topic(listId))
        channel.onPostgresChange = { change -> launch { inbound.withLock { handleRemoteChange(change, listId) } } }
        channel.onPresenceChange = { members ->
            if (configuredLease == auth.accountLease && !auth.hasPendingAccountDeletion) {
                online.value = online.value + (listId to CoopChannel.onlineUserIds(members))
                shoppersByList.value = shoppersByList.value + (listId to CoopChannel.shoppers(members, myUserId))
            }
        }
        // A join after a rebind owes the tree a pull (M5 §4.5): events during the switch are only in a pull.
        channel.onJoined = {
            if (configuredLease == auth.accountLease && !auth.hasPendingAccountDeletion && treeCatchUps.joined(listId)) {
                launch {
                    if (listId in groupChannelIds) {
                        pullGroup(listId)
                        return@launch
                    }
                    reconcileUnit(listId)
                    refreshBills(listId)
                    refreshVotes(listId)
                }
            }
        }
        // One channel per tree (M5 §4.5): a plain list keeps the single-list bindings; a trip, even without stops, binds the
        // tree so its first stop arrives live.
        val bindings = treeBindings(list)
        boundTreeBindings[listId] = bindings
        // A bill pull that starts from here on (the list's screen asks for one too) is the channel's catch-up (M7 review N9;
        // ServicesSharedListSyncEngine.swift:527-539).
        val billsMark = bills?.pullMark()
        // So is a trip's vote pull from [votesMark] on (M9c §A4.3; the stop screen's `SharedVotes.open` asks for one too).
        realtime.join(channel, bindings, myUserId, presencePayload(listId))
        launch {
            if (list.isGroup) {
                // A group holds no items, bills or votes: its catch-up is the group's own pull (D6, §5.23).
                pullGroup(listId)
                refreshMembersQuietly(listId)
                refreshActivity(listId)
                return@launch
            }
            reconcileUnit(listId)
            refreshBills(listId, unlessPulledAfter = billsMark)
            refreshVotes(listId, unlessPulledAfter = votesMark)
            refreshMembersQuietly(listId)
            refreshActivity(listId)
            flushQueues()
        }
    }

    private fun closeChannel(listId: UUID) {
        if (!subscribedLists.remove(listId)) return
        realtime?.leave(CoopChannel.topic(listId))
        online.value = online.value - listId
        shoppersByList.value = shoppersByList.value - listId
        boundTreeBindings.remove(listId)
        groupChannelIds.remove(listId)
        treeCatchUps.forget(listId)
    }

    /**
     * A unit's channel bindings: its live lists, as a tree when the root is one ([isTreeRoot]; ServicesSharedListSyncEngine.swift `treeBindings`).
     * The live lists are the synced copies [treeOf] files under the root (iOS reads them from the store; [treeOf] holds the
     * same lists, kept with every adopt, upload, remove and detach), so a join is built without a database read.
     */
    private fun treeBindings(root: ClearList): List<RealtimePostgresBinding> {
        if (root.isGroup) return GroupChannel.bindings(root.id)
        val ids = liveTreeIdsNow(root.id)
        val isTree = isTreeRoot(root)
        var bindings = TripTreeSync.bindings(root.id, ids, isTree)
        // Bills once the server is known to have them (M7 §7.4: a server without the tables could refuse the join;
        // ServicesSharedListSyncEngine.swift:518-530).
        val bills = bills
        if (bills?.isAvailable?.value == true) {
            bindings = bindings + CoopChannel.billBindings(ids + root.id, balances = bills.balancesAvailable.value == true)
        }
        // On a trip only, its votes once the server is known to have them, after the bills' (M9c §A4.4; plain lists never bind
        // them; smoke check V3: 11 bindings on a trip, 12 once M8's balances add bill_recurrences).
        if (isTree && votes?.isAvailable?.value == true) bindings = bindings + CoopChannel.voteBindings(ids + root.id)
        return bindings
    }

    // Bills (M7 §7; ServicesSharedListSyncEngine.swift:459-484)

    /**
     * Pulls the bills of a channel's lists (a trip's stops ride on its root's channel); with [unlessPulledAfter], not a list
     * whose pull started after it ([SharedBills.pullMark]).
     */
    private suspend fun refreshBills(
        rootId: UUID,
        unlessPulledAfter: Int? = null,
    ) {
        val bills = bills ?: return
        if (bills.isAvailable.value != true || !isCurrentOperation() || rootId !in subscribedLists) return
        bills.refresh(liveTreeIds(rootId), unlessPulledAfter)
    }

    /** Reconnect: ask again whether the server has bills if that's unknown, pull every open channel's bills, and send the outbox. */
    private suspend fun catchUpBills() {
        val bills = bills ?: return
        bills.probeIfNeeded()
        for (rootId in subscribedLists.toList()) refreshBills(rootId)
        bills.flush()
    }

    /** The probe found bills: open channels join again with the bill bindings, then pull their bills. */
    private fun billsBecameAvailable() {
        for (rootId in subscribedLists.toList()) {
            launch {
                rebindTreeChannelIfNeeded(rootId)
                refreshBills(rootId)
            }
        }
    }

    // Votes (M9c §A4; ServicesSharedListSyncEngine.swift:596-621)

    /**
     * Pulls the votes of a trip channel's lists (its stops ride on its root's channel); with [unlessPulledAfter], not a list whose
     * pull started after it ([SharedVotes.pullMark]). Plain lists have no votes.
     */
    private suspend fun refreshVotes(
        rootId: UUID,
        unlessPulledAfter: Int? = null,
    ) {
        val votes = votes ?: return
        if (votes.isAvailable.value != true || !isCurrentOperation() || rootId !in subscribedLists) return
        val root = store.list(rootId, accountScope) ?: return
        if (!isTreeRoot(root)) return
        votes.refresh(liveTreeIds(rootId), unlessPulledAfter)
    }

    /** Reconnect: ask again whether the server has votes if that's unknown, pull every open trip channel's votes, and send the outbox. */
    private suspend fun catchUpVotes() {
        val votes = votes ?: return
        votes.probeIfNeeded()
        for (rootId in subscribedLists.toList()) refreshVotes(rootId)
        votes.flush()
    }

    /** The probe found votes: open trip channels join again with the vote binding, then pull their votes. */
    private fun votesBecameAvailable() {
        for (rootId in subscribedLists.toList()) {
            launch {
                rebindTreeChannelIfNeeded(rootId)
                refreshVotes(rootId)
            }
        }
    }

    /** The live (not revoked) lists [treeOf] files under [rootId], root first. */
    private fun liveTreeIdsNow(rootId: UUID): List<UUID> =
        listOf(rootId) + treeOf.filter { it.value == rootId && it.key != rootId && it.key in sharedListIds }.keys.sortedBy { it.toString() }

    /**
     * When a joined channel's bindings changed (a stop created, adopted, uploaded or removed; a list turned into a trip or
     * back), joins it again with the new bindings, keeping its presenters, and owes it a tree pull once the join is
     * acknowledged ([TreeCatchUps]: a re-join isn't a reconnect, so the client reports nothing missed). A repeated join
     * supersedes the old one, so the socket stays up (ServicesSharedListSyncEngine.swift:623-636).
     */
    private suspend fun rebindTreeChannelIfNeeded(rootId: UUID) {
        if (rootId !in subscribedLists) return
        val realtime = realtime ?: return
        val root = store.list(rootId, accountScope) ?: return
        val wanted = treeBindings(root)
        if (!TripTreeSync.needsRebind(boundTreeBindings[rootId], wanted)) return
        boundTreeBindings[rootId] = wanted
        treeCatchUps.rebound(rootId)
        realtime.join(realtime.channel(CoopChannel.topic(rootId)), wanted, myUserId, presencePayload(rootId))
    }

    // Tree generations (finding 4: a pull older than what the device knows; ServicesSharedListSyncEngine.swift:638-655)

    /** Marks the start of a tree pull's fetch; returns the generation to compare events with. */
    private fun beginTreePull(): Int = treeGeneration++

    /** [listId] was confirmed, adopted, added, removed or detached now. */
    private fun noteTreeEvent(listId: UUID) {
        treeEvents[listId] = treeGeneration
    }

    /** The lists with an event after a pull that began at [started]. */
    private fun treeChanges(started: Int): Set<UUID> = treeEvents.filterValues { it > started }.keys

    /**
     * Whether a row of a pull that began at [started] may be older than what this device knows of [id], and so must not be
     * applied. A live row ([started] null) never is: it's noted, so a pull already on its way doesn't undo it.
     */
    private fun isOutdated(
        id: UUID,
        started: Int?,
    ): Boolean {
        if (started != null) return (treeEvents[id] ?: return false) > started
        noteTreeEvent(id)
        return false
    }

    /**
     * Pulls [rootId]'s tree for an own-account row (review 2, S4), one pull at a time per tree: rows arriving during it (a
     * burst of reorders, say) owe it exactly one more (ServicesSharedListSyncEngine.swift:657-671).
     */
    private fun requestTreePull(rootId: UUID) {
        if (!treePullsRunning.add(rootId)) {
            treePullsOwed += rootId
            return
        }
        launch {
            try {
                do {
                    treePullsOwed -= rootId
                    reconcileUnit(rootId)
                } while (rootId in treePullsOwed && isCurrentOperation())
            } finally {
                treePullsRunning -= rootId
            }
        }
    }

    /**
     * Pulls a group's lists for an event on its channel (docs/groups/DESIGN.md §5.23): one pull at a time per group, a burst
     * (the server rewrites every list that follows the group's rules) owing exactly one more.
     */
    private fun requestGroupPull(groupId: UUID) {
        if (!groupPullsRunning.add(groupId)) {
            groupPullsOwed += groupId
            return
        }
        launch {
            try {
                do {
                    groupPullsOwed -= groupId
                    pullGroup(groupId)
                } while (groupId in groupPullsOwed && isCurrentOperation())
            } finally {
                groupPullsRunning -= groupId
            }
        }
    }

    /**
     * One shared group's pull: its own row (rules, name, revocation), then its lists from the server, imported as shared copies with
     * the higher of the group and list roles, existing ones taking the server's row (a rules change), a list that left revoked by
     * path, and each list that is new here pulled for its items (§5.2, §5.23).
     */
    internal suspend fun pullGroup(groupId: UUID) {
        val lease = configuredLease ?: return
        withContext(AccountOperation(lease)) {
            if (!isCurrentOperation() || !auth.isAuthenticated) return@withContext
            store.list(groupId, accountScope)?.takeIf { syncs(it) && it.isGroup && it.shareRole != ShareRole.REVOKED } ?: return@withContext
            reconcileUnit(groupId)
            val direct = directRoles() ?: return@withContext
            if (!isCurrentOperation()) return@withContext
            val activated = LinkedHashSet<UUID>()
            importGroupLists(direct, only = groupId, applyRows = true, activated = activated)
            if (!isCurrentOperation()) return@withContext
            rebuildSharedListCache()
            for (id in activated) reconcileUnit(id)
            if (isCurrentOperation()) revokeEndedGroupAccess(direct)
        }
    }

    /** This account's own list-level roles (its memberships), or null when they can't be read now. */
    private suspend fun directRoles(): Map<UUID, ShareRole>? {
        val shares =
            try {
                backend.fetchMyShares()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return null
            }
        val direct = HashMap<UUID, ShareRole>()
        for (share in shares) {
            val listId = runCatching { UUID.fromString(share.listId) }.getOrNull() ?: continue
            direct[listId] = ShareRole.fromRaw(share.role) ?: ShareRole.EDITOR
        }
        return direct
    }

    /** Shopping mode on a shared list shows "<name> is shopping now" to everyone else on it. */
    public fun setShopping(
        shopping: Boolean,
        listId: UUID,
    ) {
        if (shopping == (listId in shoppingListIds)) return
        if (shopping) shoppingListIds += listId else shoppingListIds -= listId
        if (listId !in subscribedLists) return
        realtime?.let { it.updatePresence(it.channel(CoopChannel.topic(listId)), presencePayload(listId)) }
    }

    private fun presencePayload(listId: UUID) = CoopChannel.presencePayload(myName, listId in shoppingListIds, myUserId)

    /**
     * One streamed row change (API_CONTRACT §4.3). Never advances the pull cursor: only a completed pull may. [listId] is the
     * channel's list: a tree's root, whose one channel carries every list of the tree. Events are routed by row (M5 §4.5,
     * [TripTreeSync.route]; ServicesSharedListSyncEngine.swift:1296-1353).
     */
    internal suspend fun handleRemoteChange(
        change: RealtimePostgresChange,
        listId: UUID,
    ) {
        val isGroupChannel = listId in groupChannelIds
        if (!isGroupChannel && change.table in SharedBills.tableNames) {
            bills?.apply(change) // keyed by the row's own list_id (a stop's bills arrive on its trip's channel)
            return
        }
        if (!isGroupChannel && change.table == VoteRows.TABLE) {
            votes?.apply(change) // keyed by the row's own list_id; a DELETE by its id alone (M9c §A4.4)
            return
        }
        // A cooking tap touches the project's row too (API_CONTRACT §16.6), this device's echo included.
        if (change.table == "grocery_lists" && change.kind != RealtimePostgresChange.Kind.DELETE) {
            (change.record["id"] as? JsonPrimitive)?.contentOrNull?.let(Ids::parse)?.let(rowChanges::tryEmit)
        }
        // A link added or removed only touches the project's row (API_CONTRACT §14.6): read them again, our own echo included.
        if (change.table == "grocery_lists" && change.kind != RealtimePostgresChange.Kind.DELETE) {
            val id = (change.record["id"] as? JsonPrimitive)?.contentOrNull?.let(Ids::parse)
            if (id != null && (id in projectLinks.links.value || store.list(id, accountScope)?.isProject == true)) {
                launch { projectLinks.refresh(id) }
            }
        }
        val routed =
            if (isGroupChannel) {
                GroupChannel.route(change.table, change.record, listId, change.oldRecord)
            } else {
                TripTreeSync.route(change.table, change.record, listId) { treeOf[it] }
            }
        when (val route = routed) {
            TreeRoute.GroupList -> requestGroupPull(listId)
            is TreeRoute.Item -> {
                val remote = decodeRecord(change.record, RemoteListItem.serializer()) ?: return
                if (isMine(remote.lastModifiedBy)) return
                val list = store.list(route.listId, accountScope)?.takeIf { syncs(it) && it.shareRole != ShareRole.REVOKED } ?: return
                applyRemoteItem(remote, list, pulse = true)
            }
            TreeRoute.TreeList -> {
                // A stop's row (created, edited, moved or deleted): the tree plan of that one row.
                val remote = decodeRecord(change.record, RemoteList.serializer()) ?: return
                val root = store.list(listId, accountScope)?.takeIf { syncs(it) && it.shareRole != ShareRole.REVOKED } ?: return
                // This account's own row: this device's echo, or another of its devices' change (an iPhone's, which iCloud
                // doesn't bring here; review 2, S4). The tree is pulled instead of the row applied: the pull reads it against
                // what this device knows since its fetch began (an upload this device's echo races is newer than the
                // snapshot), where a lone row would overwrite it (ServicesSharedListSyncEngine.swift:1536-1548).
                if (isMine(remote.lastModifiedBy)) {
                    requestTreePull(listId)
                    return
                }
                val plan = applyTreePlan(listOf(remote), root, complete = false)
                // A new stop's plans: their events were filtered out until the rebind (finding 5).
                for (created in TripTreeSync.itemPulls(plan, complete = false)) launch { pullItems(created) }
            }
            TreeRoute.Drop -> Unit
            TreeRoute.Root -> {
                val remote = decodeRecord(change.record, RemoteList.serializer()) ?: return
                // Our own echo, always: a later local edit must never be rebased onto it.
                if (isMine(remote.lastModifiedBy)) {
                    // A group's row is touched when a list joins or leaves it, also by another device of this account (DESIGN 5.2).
                    if (isGroupChannel) requestGroupPull(listId)
                    return
                }
                val list = store.list(listId, accountScope)?.takeIf { syncs(it) && it.shareRole != ShareRole.REVOKED } ?: return
                applyRemoteList(remote, list)
                // A group's rules or name changed: its lists follow, so the group is pulled (the follower rows arrive on their own).
                if (isGroupChannel) requestGroupPull(listId)
                rebindTreeChannelIfNeeded(listId) // the list may have become a trip, or stopped being one
            }
            TreeRoute.Activity -> {
                val row = decodeRecord(change.record, ListActivityRow.serializer()) ?: return
                val entry = ActivityEntry.from(row) ?: return
                val feed = listOf(entry) + activityByList.value[listId].orEmpty()
                activityByList.value = activityByList.value + (listId to feed.take(ActivityEntry.FEED_LIMIT))
            }
            TreeRoute.Shares -> {
                // A DELETE carries only the key and reaches every list's channel: react only to this list's rows.
                if (change.kind == RealtimePostgresChange.Kind.DELETE) {
                    val rowId = (change.oldRecord["id"] as? JsonPrimitive)?.contentOrNull?.lowercase() ?: return
                    if (membersByList.value[listId]?.any { it.id.lowercase() == rowId } != true) return
                }
                refreshMembersQuietly(listId)
            }
        }
    }

    private fun isMine(userId: String?): Boolean = userId != null && userId.lowercase() == myUserId

    private fun <T> decodeRecord(
        record: JsonObject,
        serializer: KSerializer<T>,
    ): T? {
        if (record.isEmpty()) return null
        return try {
            SyncJson.decodeFromJsonElement(serializer, record)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    // Reconcile (pull)

    /**
     * Imports lists shared with this account elsewhere, then pulls every shared
     * list. Overlapping triggers (start-up, foreground, reconnect) share one
     * pass, so the import can't race itself into duplicate lists.
     */
    public suspend fun reconcileAllShared() {
        val lease = configuredLease ?: return
        reconcileAllRunner.run {
            withContext(AccountOperation(lease)) {
                if (!isCurrentOperation()) return@withContext
                val direct = importRemoteSharedLists()
                if (!isCurrentOperation()) return@withContext
                if (direct != null) {
                    importGroupLists(direct)
                    if (!isCurrentOperation()) return@withContext
                }
                rebuildSharedListCache()
                // A tree is reconciled once, through its root (M5 §4.1).
                for (rootId in sharedRootIds.toList()) reconcileUnit(rootId)
                if (direct != null && isCurrentOperation()) revokeEndedGroupAccess(direct)
            }
        }
    }

    /**
     * Access through a group that ended (the group's copy was revoked by its pull): a list held only through it goes read-only and
     * archived, as for any revocation. A list with a membership of its own in [direct] stays, at that role.
     */
    private suspend fun revokeEndedGroupAccess(direct: Map<UUID, ShareRole>) {
        for (list in store.sharedLists(accountScope)) {
            val groupId = list.groupId ?: continue
            if (list.shareRole == ShareRole.REVOKED || list.shareRole == ShareRole.OWNER) continue
            val group = store.list(groupId, accountScope) ?: continue
            if (!group.isGroup || group.shareRole != ShareRole.REVOKED) continue
            val own = direct[list.id]
            if (own == null) handleRevocation(list.id) else setShareRole(own, list)
        }
    }

    /**
     * Brings in shared lists that exist on the server but not here (made on the
     * website, or joined on another device) and restores a revoked copy whose
     * membership was granted again. A local list stays private unless it's
     * already shared.
     */
    private suspend fun importRemoteSharedLists(): Map<UUID, ShareRole>? {
        if (!auth.isAuthenticated) return null
        val shares =
            try {
                backend.fetchMyShares()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return null
            }
        if (!isCurrentOperation()) return null
        val direct = HashMap<UUID, ShareRole>()
        for (share in shares) {
            val listId = runCatching { UUID.fromString(share.listId) }.getOrNull() ?: continue
            val role = ShareRole.fromRaw(share.role) ?: ShareRole.EDITOR
            direct[listId] = role
            val existing = store.list(listId, accountScope)
            if (existing != null && existing.shareRole != ShareRole.REVOKED) {
                // Memberships exist only on a trip's root; its role is every stop's (M5 §4.7). A grouped list's role is the higher of
                // its own and its group's (D6), so a pass never lowers what the group gives.
                if (existing.isSharedRemotely) setTreeShareRole(effectiveRole(existing, role), existing)
                continue
            }
            val remote =
                try {
                    backend.fetchRemoteList(listId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            if (remote == null || remote.deletedAt != null) continue
            if (!isCurrentOperation()) return null
            // A join or another pass may have created the copy meanwhile.
            val current = store.list(listId, accountScope)
            if (current != null) {
                if (current.shareRole == ShareRole.REVOKED) {
                    activateSharedCopy(current, role, remote.userId, SyncedListMetadata.from(remote))
                }
                continue
            }
            val created =
                ClearList(
                    id = listId,
                    name = remote.name,
                    listType = ListType.fromRaw(remote.listType),
                    emoji = remote.emoji,
                    accentColorHex = remote.accentColorHex,
                    budget = ServerBounds.amount(remote.budget),
                )
            activateSharedCopy(created, role, remote.userId, SyncedListMetadata.from(remote))
        }
        return direct
    }

    /**
     * The higher of [direct] and the role the group gives [list] (D6): the group's copy here, when it is live. A list whose group
     * can't be read here has only [direct].
     */
    private suspend fun effectiveRole(
        list: ClearList,
        direct: ShareRole?,
    ): ShareRole {
        val group = list.groupId?.let { store.list(it, accountScope) }?.takeIf { it.isGroup && it.shareRole != ShareRole.REVOKED }
        return GroupLogic.higher(direct, group?.shareRole) ?: direct ?: ShareRole.EDITOR
    }

    /**
     * A shared group's lists (docs/groups/DESIGN.md §5.2, §5.23): each live list in the group is imported as a shared copy with the
     * higher of the group role and any list-level role; a list that left the group, or whose group access ended, is revoked unless it
     * has a membership of its own (then it stays, with that role). A list-level membership whose group can't be read is a normal
     * list: it never reaches here. [direct] is this account's own list-level roles.
     */
    private suspend fun importGroupLists(
        direct: Map<UUID, ShareRole>,
        only: UUID? = null,
        applyRows: Boolean = false,
        activated: MutableSet<UUID>? = null,
    ) {
        val local = store.sharedLists(accountScope)
        val groups = local.filter { it.isGroup && it.shareRole != ShareRole.REVOKED && (only == null || it.id == only) }
        for (group in groups) {
            val groupRole = group.shareRole ?: ShareRole.EDITOR
            val here = local.filter { it.groupId == group.id }
            val started = beginTreePull()
            val rows =
                try {
                    backend.fetchGroupLists(group.id, here.map { it.id })
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    continue
                }
            if (!isCurrentOperation()) return
            val live = HashSet<UUID>()
            for (remote in rows.rows) {
                val id = runCatching { UUID.fromString(remote.id) }.getOrNull() ?: continue
                val existing = store.list(id, accountScope)
                if (remote.deletedAt != null) {
                    // Deleted by its owner: nobody keeps it, as a revoked list.
                    if (existing != null &&
                        existing.shareRole != ShareRole.OWNER &&
                        existing.shareRole != ShareRole.REVOKED
                    ) {
                        handleRevocation(id)
                    }
                    continue
                }
                live += id
                val role = GroupLogic.higher(direct[id], groupRole) ?: groupRole
                val metadata = SyncedListMetadata.from(remote)
                when {
                    existing == null -> {
                        activated?.add(id)
                        activateSharedCopy(
                            ServerRules.apply(
                                remote,
                                ClearList(
                                    id = id,
                                    name = remote.name,
                                    listType = ListType.fromRaw(remote.listType),
                                    emoji = remote.emoji,
                                    accentColorHex = remote.accentColorHex,
                                    budget = ServerBounds.amount(remote.budget),
                                ),
                            ),
                            role,
                            remote.userId,
                            metadata,
                        )
                    }
                    existing.shareRole == ShareRole.REVOKED -> {
                        activated?.add(id)
                        activateSharedCopy(existing, role, remote.userId, metadata)
                    }
                    else ->
                        if (existing.isSharedRemotely) {
                            val withRole = setShareRole(role, existing)
                            // A group pull for an event: the server's row, a rules change among them (our own echo never rebases).
                            if (applyRows && !isMine(remote.lastModifiedBy)) applyRemoteList(remote, withRole, started)
                        }
                }
            }
            // A page that wasn't full tells us what's gone: a list of this group that isn't there any more left it (D14).
            if (rows.complete) {
                for (stale in here) {
                    if (stale.id in live || stale.shareRole == ShareRole.REVOKED || stale.shareRole == ShareRole.OWNER) continue
                    if (direct[stale.id] == null) handleRevocation(stale.id) else setShareRole(direct.getValue(stale.id), stale)
                }
            }
        }
        // Losing a list-level membership while still in the group only lowers the role (D6).
        if (only != null) return
        for ((id, _) in direct) {
            val list = store.list(id, accountScope) ?: continue
            if (list.shareRole == ShareRole.REVOKED || !list.isSharedRemotely) continue
            val group = list.groupId?.let { store.list(it, accountScope) } ?: continue
            if (group.isGroup && group.shareRole != ShareRole.REVOKED) setShareRole(effectiveRole(list, direct[id]), list)
        }
    }

    /**
     * Makes a local copy a live membership (a fresh join, or a revoked copy
     * joined again), un-archives it and forces a full pull. The server's
     * metadata replaces the local copy's and becomes the merge baseline, so a
     * stale copy can't be PATCHed over the owner's list. Items get baselines
     * too, so an edit before the first pull sends only the edited fields.
     */
    internal suspend fun activateSharedCopy(
        list: ClearList,
        role: ShareRole,
        ownerId: String?,
        metadata: SyncedListMetadata,
    ): ClearList {
        val (withRole, change) = TripTreeSync.setRole(role, list.copy(isSharedRemotely = true, sharedAccountScope = accountScope))
        val activated = showActivatedCopy(metadata.applyTo(withRole.copy(shareOwnerId = ownerId))).fitServerBounds()
        if (change == TripTreeSync.RoleChange.DEMOTED) resetSyncState(list.id)
        store.saveList(activated)
        listMetadataJournal.adopt(SyncedListMetadata.from(activated), activated.id)
        sharedListIds += activated.id
        if (treeOf[activated.id] == null) treeOf[activated.id] = activated.id
        seedMissingBaselines(activated)
        pullCursor.restart(activated.id)
        persistQueues()
        return activated
    }

    /**
     * Viewers can't write: a downgrade discards unsent edits and re-pulls
     * instead of retrying them forever. A promotion seeds baselines (the
     * read-only copy mirrors the server), so the first edit sends only itself.
     */
    internal suspend fun setShareRole(
        role: ShareRole,
        list: ClearList,
    ): ClearList {
        if (list.shareRole == role) return list
        // Only the role changes: whatever a screen wrote since [list] was read stays (`TripTreeSync.setRole`, :1608-1612).
        var change = TripTreeSync.RoleChange.NONE
        val updated =
            rowsTurn {
                store.updateList(list.id, accountScope) { current -> TripTreeSync.setRole(role, current).also { change = it.second }.first }
            } ?: return list
        if (change == TripTreeSync.RoleChange.DEMOTED) resetSyncState(list.id)
        if (change == TripTreeSync.RoleChange.PROMOTED && list.id in sharedListIds) seedMissingBaselines(updated)
        // Handed on (an owner who is now an editor): the owner-only writes the server would refuse or keep are dropped; items stay.
        if (list.shareRole == ShareRole.OWNER && role != ShareRole.OWNER) dropOwnerOnlyWrites(list.id)
        return updated
    }

    /**
     * Ownership went to someone else: the list's queued structure group and any queued stop delete go (only the owner shapes or deletes a
     * tree), and its structure columns are never sent again ([sendListMetadata]). Queued item edits are kept.
     */
    private fun dropOwnerOnlyWrites(listId: UUID) {
        listMetadataJournal.dropStructure(listId)
        listDeleteQueue.remove(Ids.wire(listId))
        queueWriter.request()
    }

    /** A role on a trip's root is the role on every stop (memberships exist only on the root, M5 §4.7; :1614-1617). */
    private suspend fun setTreeShareRole(
        role: ShareRole,
        root: ClearList,
    ) {
        for (list in TripTreeSync.roleTargets(root, unitLists(root))) setShareRole(role, list)
    }

    /**
     * The list's row (its metadata; revocation, as RLS hides the row once access ends), then its items ([pullItems]): a
     * delta pull (a full one on the first run), then a push of local rows the server has never seen
     * (ServicesSharedListSyncEngine.swift:1858-1881). A tree's root is pulled as a tree by [reconcileUnit].
     */
    public suspend fun reconcile(listId: UUID) {
        if (!isCurrentOperation() || !auth.isAuthenticated) return
        val list = store.list(listId, accountScope) ?: return
        if (!syncs(list)) return
        val pulled =
            try {
                pullListRow(listId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false // Offline: realtime, reconnect or the next foreground retries.
            }
        if (pulled) pullItems(listId)
    }

    /**
     * Pulls and applies the list's own row; false when the list isn't available any more. A row [isOutdated] on arrival is
     * asked for once more, then left to the next pull.
     */
    private suspend fun pullListRow(listId: UUID): Boolean {
        repeat(2) {
            val started = beginTreePull()
            val remote = backend.fetchRemoteList(listId)
            val current = availableList(listId) ?: return false
            if (remote == null) {
                // RLS hides a list this account has left or lost, the owner's too (they may have left on another device).
                handleRevocation(listId)
                return false
            }
            if (applyRemoteList(remote, current, started)) return true
        }
        return true
    }

    /**
     * One list's item delta pull (a full one on the first run), then a push of local rows the server has never seen. Every
     * page arrives before anything is applied, and the cursor only moves to a server time this pull received
     * (ServicesSharedListSyncEngine.swift:2043-2089). Rows passed over as [isOutdated] are asked for once more at once: they may
     * also hold another member's change. The cursor stays before them, so whatever is still passed over comes with the next pull.
     */
    internal suspend fun pullItems(listId: UUID) {
        if (pullItemsOnce(listId)) pullItemsOnce(listId)
    }

    /** One item pull; true when it passed rows over. */
    private suspend fun pullItemsOnce(listId: UUID): Boolean {
        if (!isCurrentOperation() || !auth.isAuthenticated) return false
        var current = availableList(listId) ?: return false
        // A tombstoned list revoked this copy: its items stay as they are in the archive.
        if (current.shareRole == ShareRole.REVOKED || listId !in sharedListIds) return false
        val cursor = pullCursor
        val lastSync = cursor.lastSync(listId)
        val since = cursor.pullStart(listId)
        val started = beginTreePull()
        try {
            val remoteItems = backend.fetchRemoteListItems(listId, since)
            current = availableList(listId) ?: return false
            if (current.shareRole == ShareRole.REVOKED || listId !in sharedListIds) return false
            val applied = ArrayList<Instant>()
            var passedOver: Instant? = null
            for (remote in remoteItems) {
                val stamp = SupabaseTimestamp.parse(remote.updatedAt)
                if (applyRemoteItem(remote, current, pulse = false, started = started)) {
                    stamp?.let(applied::add)
                } else {
                    passedOver = minOf(passedOver ?: Instant.MAX, stamp ?: Instant.MIN)
                }
            }
            val newest = applied.filter { passedOver == null || it < passedOver }.maxOrNull()
            if (passedOver != null && lastSync != null && lastSync >= passedOver) {
                cursor.restart(listId) // A forced full pull's row, from before the cursor.
            } else if (newest != null && (lastSync == null || newest > lastSync)) {
                cursor.advance(listId, newest)
            }

            // A first pull: anything local the server doesn't know (made offline or before sharing) is pushed.
            if (lastSync == null && !current.isSharedViewer) {
                val remoteIds = remoteItems.mapNotNullTo(HashSet()) { runCatching { UUID.fromString(it.id) }.getOrNull() }
                for (item in store.items(listId, current.copyScope)) {
                    // One that reached the server after the pull began isn't unknown to it.
                    if (item.id in remoteIds || isOutdated(item.id, started)) continue
                    // A complete pull without the row: any baseline is a seeded assumption, and the push must be an insert.
                    if (itemPushCoordinator.sentFields[item.id] == null) {
                        serverFields.remove(item.id)
                        itemJournal.forgetBaseline(item.id)
                    }
                    pushItem(outgoing(item, current), current)
                }
            }
            return passedOver != null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false // Offline: realtime, reconnect or the next foreground retries.
        }
    }

    /**
     * A tree's root pulls its whole tree; any other list (an orphaned stop too) pulls alone
     * (ServicesSharedListSyncEngine.swift:1741-1752).
     */
    internal suspend fun reconcileUnit(listId: UUID) {
        if (store.list(listId, accountScope)?.let(::isTreeRoot) == true) {
            reconcileTree(listId)
            return
        }
        reconcile(listId)
        // A fresh join learns that the list is a trip from its first pull (the invite carries no layout).
        if (store.list(listId, accountScope)?.let(::isTreeRoot) == true) reconcileTree(listId)
        if (!isCurrentOperation()) return
        rebindTreeChannelIfNeeded(listId) // a list that stopped being a trip binds as a plain list again
    }

    /**
     * A tree's pull (M5 §4.4; ServicesSharedListSyncEngine.swift:1883-1926): the root's row (revocation, metadata), then
     * every row below it, whose plan creates, updates, removes, detaches and uploads stops; then each live list's items,
     * root first.
     */
    internal suspend fun reconcileTree(rootId: UUID) {
        if (!isCurrentOperation() || !auth.isAuthenticated) return
        availableList(rootId) ?: return
        val pulled =
            try {
                if (!pullListRow(rootId)) return
                var root = availableList(rootId) ?: return
                if (root.shareRole == ShareRole.REVOKED || rootId !in sharedListIds) return
                // Owner: personal lists that arrived under this shared root (finding 3) are fetched with the tree.
                val isOwner = root.shareRole == ShareRole.OWNER
                val candidates = if (isOwner) readoptCandidates(rootId) else emptyList()
                val started = beginTreePull()
                val known = unitLists(root).map { it.id } + candidates.map { it.id }
                val fetched = backend.fetchTree(rootId, known)
                root = availableList(rootId) ?: return
                if (root.shareRole == ShareRole.REVOKED || rootId !in sharedListIds) return
                // Only those the fetch asked about (one that arrived meanwhile waits for the next pull).
                val asked = candidates.mapTo(HashSet()) { it.id }
                if (isOwner) readopt(readoptCandidates(rootId).filter { it.id in asked }, fetched.rows, root)
                // A member's absences count only for lists the fetch asked about (review 2, S2): one that arrived since was on
                // the server after this snapshot was taken.
                val plan = applyTreePlan(fetched.rows, root, fetched.complete, started, asked = known.toSet())
                if (plan.upload.isNotEmpty()) uploadTreeLists(plan.upload, rootId)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false // A network failure stops here: realtime, reconnect and foreground retry.
            }
        if (!pulled) return
        for (id in liveTreeIds(rootId)) {
            if (!isCurrentOperation()) return
            pullItems(id)
        }
    }

    /**
     * Applies a tree pull's plan ([TripTreeSync.plan]) and returns it (its upload is the caller's: owner, complete pulls).
     * [started] is the generation the pull's fetch began at (null for a realtime row): lists with an event after it are
     * newer than the snapshot. [asked] is the lists the fetch asked about (ServicesSharedListSyncEngine.swift:1928-1963).
     */
    private suspend fun applyTreePlan(
        rows: List<RemoteList>,
        root: ClearList,
        complete: Boolean,
        started: Int? = null,
        asked: Set<UUID>? = null,
    ): TreePlan {
        val rootId = root.id
        val plan =
            TripTreeSync.plan(
                rootId,
                rows,
                unitLists(root),
                listMetadataJournal::hasServerBaseline,
                isOwner = root.shareRole == ShareRole.OWNER,
                complete = complete,
                changedDuringPull = started?.let(::treeChanges) ?: emptySet(),
                asked = asked,
            )
        if (plan.isEmpty) return plan
        // Deletion wins (§4.8): a removed stop's unsent edits and queued item edits go with it.
        for (id in plan.remove) deleteLocalList(id)
        for (id in plan.detach) {
            val list = store.list(id, accountScope) ?: continue
            forgetList(id)
            treeOf.remove(id)
            listDeleteQueue.remove(Ids.wire(id))
            noteTreeEvent(id)
            detachLocally(listOf(list))
        }
        for (remote in plan.create) adopt(remote, null, root)
        for ((localId, remote) in plan.update) {
            val list = store.list(localId, accountScope) ?: continue
            when (TripTreeSync.updateAction(list, root, localId in sharedListIds)) {
                TreeUpdateAction.ADOPT -> adopt(remote, list, root)
                TreeUpdateAction.MERGE -> applyRemoteList(remote, list, started)
            }
        }
        persistQueues()
        rebindTreeChannelIfNeeded(rootId)
        return plan
    }

    /**
     * A stop of the tree this device doesn't sync yet (§4.4 create), or a copy taken anew ([TripTreeSync.adoptRemote]): the
     * server's copy is its baseline, and its items come with its first (full) pull (ServicesSharedListSyncEngine.swift:1965-1979).
     */
    private suspend fun adopt(
        remote: RemoteList,
        existing: ClearList?,
        root: ClearList,
    ) {
        val id = Ids.parse(remote.id.lowercase()) ?: return
        val list =
            rowsTurn {
                TripTreeSync.adoptRemote(remote, existing ?: store.list(id, accountScope), root)?.also { store.saveList(it) }
            } ?: return
        listMetadataJournal.adopt(SyncedListMetadata.from(list), id)
        sharedListIds += id
        treeOf[id] = root.id
        pendingTreeUploads -= Ids.wire(id)
        noteTreeEvent(id)
        seedMissingBaselines(list)
        pullCursor.restart(id)
    }

    /**
     * Deletes a stop the tree plan removed: no server writes (the server already has it) and no item tombstones
     * (ServicesSharedListSyncEngine.swift:1981-1990).
     */
    private suspend fun deleteLocalList(id: UUID) {
        val list = store.list(id, accountScope) ?: return
        forgetList(id)
        treeOf.remove(id)
        listDeleteQueue.remove(Ids.wire(id))
        noteTreeEvent(id)
        store.deleteList(id, list.copyScope)
    }

    /** Personal lists of this account under [rootId] (a shared trip this device owns) that arrived after the share (:1749-1756). */
    private suspend fun readoptCandidates(rootId: UUID): List<ClearList> =
        TripTreeSync.readoptCandidates(rootId, store.listsInTree(rootId, accountScope).filter { !it.isSharedRemotely }, accountScope)

    /**
     * The candidates join the shared tree ([TripTreeSync.readopt]): new ids for those the pull shows tombstoned, the root's
     * sharing, and this device's intent, so the pull's upload sends them whatever their rows say (:1758-1773).
     */
    private suspend fun readopt(
        candidates: List<ClearList>,
        rows: List<RemoteList>,
        root: ClearList,
    ) {
        if (candidates.isEmpty()) return
        val ids = candidates.mapTo(HashSet()) { it.id }
        val tombstoned = rows.filter { it.deletedAt != null }.mapNotNullTo(HashSet()) { Ids.parse(it.id.lowercase()) }.intersect(ids)
        val readopted =
            rowsTurn {
                val itemIds = candidates.associate { it.id to store.items(it.id, it.copyScope).map(ListItem::id) }
                val result = TripTreeSync.readopt(candidates, tombstoned, root) { itemIds[it].orEmpty() }
                val (renamed, kept) = result.lists.partition { (old, list) -> old != list.id }
                if (renamed.isNotEmpty()) store.rekeyTree(accountScope, renamed, result.ids)
                store.saveLists(kept.map { it.second })
                result
            }
        for ((_, list) in readopted.lists) {
            treeOf[list.id] = root.id
            pendingTreeUploads += Ids.wire(list.id)
        }
        persistQueues()
    }

    /** Whether [list] is pulled as a tree: a top-level trip, or a top-level list with synced children (:1775-1778). */
    private fun isTreeRoot(list: ClearList): Boolean =
        list.parentListId == null && (list.isItinerary || treeOf.any { it.value == list.id && it.key != list.id })

    /**
     * This account's synced copies of [rootId]'s tree on this device ([TripTreeSync.unit]): the root first (when it's here),
     * then its stops by depth, then those whose parent isn't here. Revoked copies included (:1780-1787).
     */
    private suspend fun treeLists(rootId: UUID): List<ClearList> =
        TripTreeSync.unit(
            rootId,
            store.listsInTree(rootId, accountScope).filter {
                it.isSharedRemotely &&
                    it.sharedAccountScope == accountScope
            },
        )

    /** A lifecycle unit's lists: [root] and its synced stops by depth (just [root] outside a tree; :1789-1792). */
    private suspend fun unitLists(root: ClearList): List<ClearList> = listOf(root) + treeLists(root.id).filter { it.id != root.id }

    /** The live (not revoked) list ids of a unit, root first: what its channel binds and pulls (:1794-1798). */
    private suspend fun liveTreeIds(rootId: UUID): List<UUID> {
        val root = store.list(rootId, accountScope) ?: return listOf(rootId)
        return listOf(rootId) + unitLists(root).drop(1).filter { it.shareRole != ShareRole.REVOKED }.map { it.id }
    }

    /** The list as it is now, after a suspension: still this account's live shared copy (iOS `requireAvailableList`). */
    private suspend fun availableList(listId: UUID): ClearList? {
        if (!isCurrentOperation()) throw CancellationException("The account changed")
        return store.list(listId, accountScope)?.takeIf { syncs(it) }
    }

    /**
     * Applies one server row: a tombstone deletes, anything else merges with unsent local edits. Read, merged and
     * written in one turn ([rows]), so a screen's edit lands before or after it, never in between. [started] is when the
     * row's pull began (null for a live row); false when the row was passed over as [isOutdated].
     */
    internal suspend fun applyRemoteItem(
        remote: RemoteListItem,
        list: ClearList,
        pulse: Boolean,
        started: Int? = null,
    ): Boolean = rowsTurn { applyRemoteItemInTurn(remote, list, pulse, started) }

    private suspend fun applyRemoteItemInTurn(
        remote: RemoteListItem,
        list: ClearList,
        pulse: Boolean,
        started: Int?,
    ): Boolean {
        val itemId = runCatching { UUID.fromString(remote.id) }.getOrNull() ?: return true
        val key = itemId.toString()
        // A local delete waiting to be sent wins over any remote edit.
        if (queuedDeletes.any { it.itemID == key }) return true
        val existing = store.item(itemId, accountScope)?.takeIf { it.listId == list.id }?.item
        // After the last read: nothing suspends from here until the row is written, so no acknowledgement can slip in.
        if (isOutdated(itemId, started)) return false

        if (remote.deletedAt != null) {
            // An add the server stored as a "not added" tombstone (D34): the adder is told once, and only of a recent one.
            if (ServerRules.isNotAdded(remote) &&
                remote.userId?.lowercase() == myUserId &&
                notAddedTold.add(itemId) &&
                SupabaseTimestamp
                    .parse(
                        remote.removedAt ?: remote.deletedAt,
                    )?.let { java.time.Duration.between(it, Instant.now()) < NOT_ADDED_WINDOW } ==
                true
            ) {
                ruleRefusalFlow.tryEmit(RuleRefusal(list.id, RuleRefusal.Kind.ADD))
            }
            serverFields.remove(itemId)
            itemJournal.removeItem(itemId)
            queuedUpsertItemIds.remove(key)
            queueWriter.request()
            if (existing != null) store.deleteItem(itemId, list.copyScope)
            return true
        }

        val received = ItemAttribution.receive(remote, existing ?: ListItem(id = itemId, name = remote.name), isNew = existing == null)
        var incoming = SyncedItemFields.from(remote, received)
        // A row without `facts` says nothing about them: the server still holds what it last sent.
        if (!remote.sendsFacts) serverFields[itemId]?.let { incoming = incoming.copy(facts = it.facts) }
        val local = SyncedItemFields.from(received)
        val pending = itemJournal.merge(incoming, itemId)
        val merged =
            when {
                pending != null -> {
                    // Edits made since the journal's snapshot count too.
                    val withLatest = pending.merging(local, serverFields[itemId])
                    itemJournal.record(itemId, list.id, withLatest, incoming)
                    withLatest
                }
                // An ID-only queued edit without an ancestor must never be discarded.
                key in queuedUpsertItemIds && serverFields[itemId] == null -> local
                existing == null -> incoming
                else -> incoming.merging(local, serverFields[itemId])
            }
        val known = serverFields[itemId]
        store.saveItem(list.id, ServerRules.apply(remote, merged.applyTo(received)), list.copyScope)
        // Unless a write of ours was acknowledged while the row was being saved: what it sent is the newer baseline.
        if (serverFields[itemId] === known) {
            serverFields[itemId] = incoming
            itemJournal.remember(incoming, itemId, list.id)
        }
        queueWriter.request()

        if (pulse) {
            recentlyChanged.value = recentlyChanged.value + itemId
            launch {
                delay(PULSE)
                recentlyChanged.value = recentlyChanged.value - itemId
            }
        }
        return true
    }

    /**
     * The server's list row: a tombstone revokes this copy; otherwise its metadata merges with unsent local edits.
     * Merged into [list] as it's stored now, in one turn ([rows]): a screen's edit since [list] was read is kept. [started] is
     * when the row's pull began (null for a live row); false when the row was passed over as [isOutdated].
     */
    internal suspend fun applyRemoteList(
        remote: RemoteList,
        list: ClearList,
        started: Int? = null,
    ): Boolean {
        // A new `user_id` is a handover (a transfer, a succession): the members are read again, which brings our new role.
        val handedOver = rowsTurn { applyRemoteListRow(remote, list, started) } ?: return false
        if (handedOver) refreshMembersQuietly(treeOf[list.id] ?: list.id)
        return true
    }

    /** [applyRemoteList]'s turn; true when the row names another owner than the copy knew, null when it was passed over. */
    private suspend fun applyRemoteListRow(
        remote: RemoteList,
        list: ClearList,
        started: Int?,
    ): Boolean? {
        run {
            val current = store.list(list.id, accountScope)?.takeIf { syncs(it) } ?: return false
            if (isOutdated(current.id, started)) return null
            if (remote.deletedAt != null) {
                if (current.shareRole != ShareRole.OWNER) handleRevocation(treeOf[current.id] ?: current.id)
                return false
            }
            val incoming = SyncedListMetadata.from(remote)
            // Only the owner shapes a tree (M5 §4.8; :1450-1465): anyone else's copy takes the server's shape, always.
            val local =
                SyncedListMetadata.from(current).let {
                    if (current.shareRole !=
                        ShareRole.OWNER
                    ) {
                        it.adoptingStructure(incoming)
                    } else {
                        it
                    }
                }
            val merged = listMetadataJournal.receive(incoming, local, current.id)
            // is_pinned and is_archived are personal: never applied from the server.
            var applied = ServerRules.apply(remote, merged.applyTo(current))
            if (applied.parentListId != current.parentListId) {
                // Filed when it joined a trip, an everyday list again when it left one.
                applied = TripTreeSync.refile(applied, wasStop = current.isStop)
                treeOf[current.id] = applied.rootListId?.takeIf { it in sharedListIds } ?: current.id
            }
            val owner = remote.userId.lowercase().takeIf { it.isNotEmpty() }
            val known = current.shareOwnerId?.lowercase()
            val handedOver = owner != null && known != null && known != owner
            if (owner != null) applied = applied.copy(shareOwnerId = owner)
            store.saveList(applied)
            queueWriter.request()
            return handedOver
        }
    }

    /**
     * Access ended (removed, or the share torn down): keep the offline data as an archived, read-only copy. [listId] is a
     * unit's root: a trip's revocation reaches every stop, which stay filed under it (M5 §4.7; :1467-1476).
     */
    internal suspend fun handleRevocation(listId: UUID): Unit =
        rowsTurn {
            val root = store.list(listId, accountScope)
            if (root == null) {
                forgetList(listId)
                return@rowsTurn
            }
            val tree = unitLists(root)
            // Their bills go with them ([forgetList]): other people's financial details (M7 review N8;
            // ServicesSharedListSyncEngine.swift:1705-1717).
            for (list in tree) forgetList(list.id)
            // Access is gone: so are any links this device kept for it.
            store.saveLists(
                TripTreeSync.revoke(tree.mapNotNull { store.list(it.id, accountScope) }).map { it.copy(projectLinks = emptyList()) },
            )
        }

    /**
     * Stops syncing a list entirely and drops every piece of its sync state. Every caller abandons the id for good (leave,
     * revocation, Stop Sharing, a stop deleted, moved out, detached or re-identified, the tree plan's remove), so its bills go
     * too, from memory, the cache and the outbox: they're other people's financial details, and nothing would ever pull or
     * show them again (M7 review N8; seams review S4). So do its votes (M9c §A4.6; ServicesSharedListSyncEngine.swift:2504).
     */
    internal suspend fun forgetList(listId: UUID) {
        subscriberCounts.forget(listId)
        closeChannel(listId)
        sharedListIds.remove(listId)
        activityByList.value = activityByList.value - listId
        membersByList.value = membersByList.value - listId
        membersStateByList.value = membersStateByList.value - listId
        resetSyncState(listId)
        pullCursor.forget(listId)
        pendingTreeUploads -= Ids.wire(listId)
        projectLinks.forget(listId)
        bills?.forget(listOf(listId))
        paymentLinks?.forget(listOf(listId))
        votes?.forget(listOf(listId))
    }

    // Offline queues

    private fun enqueueDelete(delete: QueuedDelete) {
        val itemId = UUID.fromString(delete.itemID)
        itemJournal.recordDeletion(itemId, UUID.fromString(delete.listID))
        queuedUpsertItemIds.remove(delete.itemID)
        pendingPushItemIds.remove(itemId)
        serverFields.remove(itemId)
        if (delete !in queuedDeletes) queuedDeletes += delete
    }

    private fun acknowledgeDelete(delete: QueuedDelete) {
        queuedDeletes.remove(delete)
        itemJournal.acknowledgeDeletion(UUID.fromString(delete.itemID))
        noteTreeEvent(UUID.fromString(delete.itemID))
        queueWriter.request()
    }

    private suspend fun sendQueuedDelete(delete: QueuedDelete) {
        if (!isCurrentOperation() || !auth.isAuthenticated || !deletesInFlight.add(delete.itemID)) return
        try {
            // An insert must finish first: a zero-row PATCH could otherwise be acknowledged before the late insert recreates the item.
            itemPushCoordinator.waitUntilIdle(UUID.fromString(delete.itemID))
            if (!isCurrentOperation() || delete !in queuedDeletes) return
            try {
                prefs.flush()
                when (backend.removeListItem(UUID.fromString(delete.itemID))) {
                    ItemRemoval.REMOVED -> acknowledgeDelete(delete)
                    // Accepted but not applied (D22): the row is live. Drop the tombstone, bring the item back with a full pull, say so.
                    ItemRemoval.REFUSED -> {
                        acknowledgeDelete(delete)
                        refused(UUID.fromString(delete.listID), RuleRefusal.Kind.REMOVE)
                    }
                    ItemRemoval.NO_ROW -> resolveUnappliedDelete(delete)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The durable tombstone waits for the next retry.
            }
        } finally {
            if (configuredLease == auth.accountLease) deletesInFlight.remove(delete.itemID)
        }
    }

    /**
     * The delete changed no row. With no live row readable (never uploaded,
     * already deleted, access lost) there's nothing to delete. A live row we
     * couldn't change means we may no longer edit: keep the tombstone and
     * refresh our role.
     */
    private suspend fun resolveUnappliedDelete(delete: QueuedDelete) {
        val isLive = backend.fetchRemoteItemIsLive(UUID.fromString(delete.itemID))
        if (!isCurrentOperation() || delete !in queuedDeletes) return
        if (isLive != true) {
            acknowledgeDelete(delete)
            return
        }
        refreshMembersQuietly(UUID.fromString(delete.listID))
    }

    /**
     * Fetches a list's members and acts on our own row: a role the owner changed
     * applies now (a demoted editor would otherwise keep queuing refused
     * writes), and a missing row means we were removed. Throws when the members
     * couldn't be fetched, so the share sheet can offer a retry.
     */
    public suspend fun refreshMembers(listId: UUID) {
        // A stop's members are its trip's (memberships exist only on the root): never read a stop's own (:1876-1877).
        @Suppress("NAME_SHADOWING")
        val listId = treeOf[listId] ?: listId
        leased {
            if (!isCurrentOperation() || !auth.isAuthenticated) return@leased
            probeMembership()
            var state: MembersState? = null
            val fetched =
                if (membershipPresent.value == true) {
                    try {
                        val read = backend.fetchMembersState(listId)
                        state = read
                        mergedRows(listId, read)
                    } catch (e: MembershipError) {
                        // Not on the list any more (or it's gone): no rows, which revokes the copy below. Anything else is a failure.
                        if (e.reason != MembershipError.Reason.FORBIDDEN) throw e
                        emptyList()
                    }
                } else {
                    backend.fetchListMembers(listId)
                }
            if (!isCurrentOperation()) return@leased
            applyMembers(listId, fetched, state)
        }
    }

    /**
     * A members state as rows: the state's names and roles, with the ids and mutes of the list's own `list_shares` rows when they can
     * be read (the state carries neither; a read that fails keeps what was known).
     */
    private suspend fun mergedRows(
        listId: UUID,
        state: MembersState,
    ): List<ListShareMember> {
        val own =
            try {
                backend.fetchListMembers(listId).associateBy { it.userId.lowercase() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                membersByList.value[listId].orEmpty().associateBy { it.userId.lowercase() }
            }
        return state.rows().map { row -> own[row.userId]?.let { row.copy(id = it.id, alertsMuted = it.alertsMuted) } ?: row }
    }

    /**
     * Holds [fetched] as the list's members and acts on our own row: a role the server changed applies now, the owner's included
     * (a transfer, a succession), the owner is whoever the server says, and a missing row means we were removed, even for a cached
     * owner (they may have left on another device), unless the list's own row still says it's ours (a legacy list made without an
     * owner membership).
     */
    private suspend fun applyMembers(
        listId: UUID,
        fetched: List<ListShareMember>,
        state: MembersState?,
    ) {
        membersByList.value = membersByList.value + (listId to fetched)
        if (state != null) membersStateByList.value = membersStateByList.value + (listId to state)
        val me = myUserId ?: return
        val list = store.list(listId, accountScope) ?: return
        if (!list.isSharedRemotely || list.shareRole == ShareRole.REVOKED) return
        val own = fetched.firstOrNull { it.userId.lowercase() == me }
        if (own != null) {
            val ownerId = state?.ownerId?.toString() ?: fetched.firstOrNull { it.role == ShareRole.OWNER.raw }?.userId?.lowercase()
            if (ownerId != null) setTreeOwnerId(ownerId, list)
            val role = ShareRole.fromRaw(own.role)?.takeIf { it != ShareRole.REVOKED }
            if (role != null && role != list.shareRole) setTreeShareRole(role, list)
        } else if (heldOnlyThroughLiveGroup(list)) {
            // Held only through its group (docs/groups/DESIGN.md §3.7; iOS 2145652ce): there is no row of our own on the list to
            // lose. The group's pull lets go of the list once it is deleted or taken out.
            return
        } else if (!stillOwnedBy(me, listId)) {
            handleRevocation(listId)
        }
    }

    /** A list in a group this account still holds live: with no membership row of its own, that is how it is held. */
    private suspend fun heldOnlyThroughLiveGroup(list: ClearList): Boolean {
        val group = list.groupId?.let { store.list(it, accountScope) } ?: return false
        return group.isGroup && group.isSharedRemotely && group.shareRole != ShareRole.REVOKED
    }

    /** The list's row still names this account as its owner (a legacy list that never had an owner membership). */
    private suspend fun stillOwnedBy(
        me: String,
        listId: UUID,
    ): Boolean {
        val list = store.list(listId, accountScope) ?: return false
        if (list.shareRole != ShareRole.OWNER) return false
        val remote =
            try {
                backend.fetchRemoteList(listId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline: nothing says the access ended.
                return true
            }
        return remote != null && remote.deletedAt == null && remote.userId.lowercase() == me
    }

    /** The owner's id on the root and every list below it (the server moves every stop's `user_id` with the trip's). */
    private suspend fun setTreeOwnerId(
        ownerId: String,
        root: ClearList,
    ) {
        for (list in unitLists(root)) {
            if (list.shareOwnerId?.lowercase() == ownerId) continue
            rowsTurn { store.updateList(list.id, accountScope) { it.copy(shareOwnerId = ownerId) } }
        }
    }

    public suspend fun refreshActivity(listId: UUID) {
        // A trip's feed is its root's: every list of its tree (M5 §4.9; :1902-1920).
        @Suppress("NAME_SHADOWING")
        val listId = treeOf[listId] ?: listId
        leased {
            if (!isCurrentOperation() || !auth.isAuthenticated) return@leased
            val ids = liveTreeIds(listId)
            val rows =
                try {
                    if (ids.size > 1) backend.fetchActivity(ids) else backend.fetchActivity(listId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return@leased
                }
            if (!isCurrentOperation()) return@leased
            activityByList.value = activityByList.value + (listId to rows.mapNotNull { ActivityEntry.from(it) })
        }
    }

    private suspend fun refreshMembersQuietly(listId: UUID) {
        try {
            refreshMembers(listId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The next event, foreground or reconnect retries.
        }
    }

    private fun enqueueUpsert(itemId: UUID) {
        val key = itemId.toString()
        if (key !in queuedUpsertItemIds) queuedUpsertItemIds += key
    }

    /** Replays everything waiting, in order: list metadata, deletes, then item upserts. */
    public suspend fun flushQueues() {
        if (!isCurrentOperation() || !auth.isAuthenticated) return
        queueUnsentUniversal()
        for (key in listMetadataJournal.pending.keys.toList()) {
            if (!isCurrentOperation()) return
            sendListMetadata(UUID.fromString(key))
        }
        // Stop deletes before item deletes (M5 §4.6): the server tombstones a deleted stop's plans.
        for (delete in listDeleteQueue.listDeletes) {
            if (!isCurrentOperation()) return
            sendQueuedListDelete(delete)
        }
        for (delete in queuedDeletes.toList()) {
            if (!isCurrentOperation()) return
            sendQueuedDelete(delete)
        }
        for (key in queuedUpsertItemIds.toList()) {
            if (!isCurrentOperation()) return
            if (key !in queuedUpsertItemIds) continue
            val itemId = UUID.fromString(key)
            val stored = store.item(itemId, accountScope)
            val list = stored?.let { store.list(it.listId, accountScope) }
            if (stored == null || list == null || !syncs(list)) {
                queuedUpsertItemIds.remove(key)
                itemJournal.removeItem(itemId)
                continue
            }
            if (list.isSharedViewer) {
                resetSyncState(list.id)
                continue
            }
            if (itemJournal.entries[key] == null) {
                itemJournal.record(itemId, list.id, SyncedItemFields.from(outgoing(stored.item, list)), serverFields[itemId])
                persistQueues()
            }
            sendQueuedItem(itemId)
        }
        queueWriter.request()
        // Votes go after the plans they're for (M9c §A4.5): one cast on a plan that was still uploading goes now.
        if (!isCurrentOperation()) return
        votes?.flush()
    }

    /**
     * Item details and a list's purpose written before the server was seen to have their columns (20270101100000) went
     * nowhere, and nothing else would send them until the next edit: queued here once the server has them (§19.3; iOS
     * `queueUnsentUniversal`).
     */
    private suspend fun queueUnsentUniversal() {
        val lists = sharedListIds.mapNotNull { store.list(it, accountScope) }.filter { syncs(it) && !it.isSharedViewer }
        val waiting =
            lists.flatMap { list ->
                store
                    .items(list.id, accountScope)
                    .filter { item -> !item.factsJson.isNullOrEmpty() && serverFields[item.id].let { it != null && it.facts == null } }
                    .map { it to list }
            }
        val purposes =
            lists.filter { !it.purpose.isNullOrEmpty() && listMetadataJournal.acknowledged[it.id.toString()]?.purpose.isNullOrEmpty() }
        if (waiting.isEmpty() && purposes.isEmpty()) return
        // A pull only names the columns when a row has changed, so they are asked for.
        if (!UniversalColumns.live) backend.probeUniversalColumns()
        if (!UniversalColumns.live || !isCurrentOperation()) return
        for ((item, list) in waiting) {
            if (item.id.toString() in queuedUpsertItemIds || ItemFactsWire.shared(item.factsJson) == null) continue
            itemJournal.record(item.id, list.id, SyncedItemFields.from(outgoing(item, list)), serverFields[item.id])
            enqueueUpsert(item.id)
        }
        for (list in purposes) listMetadataJournal.record(SyncedListMetadata.from(outgoing(list)), list.id)
        persistQueues()
    }

    /** Writes the queues now: callers are about to start I/O and must not lose the journal to a crash. */
    private fun persistQueues() {
        if (configuredLease == null || configuredLease != auth.accountLease) return
        queueWriter.now()
    }

    private fun writeQueues() {
        val lease = configuredLease ?: return
        if (lease != auth.accountLease) return
        val prefix = "$QUEUE_PREFIX.${lease.scope}"
        if (UniversalColumns.live) prefs.putString(UNIVERSAL_COLUMNS_KEY, "1")
        prefs.putString("$prefix.deletes", SyncJson.encodeToString(ListSerializer(QueuedDelete.serializer()), queuedDeletes))
        prefs.putString("$prefix.upserts", SyncJson.encodeToString(ListSerializer(String.serializer()), queuedUpsertItemIds))
        prefs.putString("$prefix.itemJournal", SyncJson.encodeToString(OfflineItemJournal.serializer(), itemJournal))
        prefs.putString("$prefix.listMetadata", SyncJson.encodeToString(ListMetadataJournal.serializer(), listMetadataJournal))
        prefs.putString("$prefix.listDeletes", SyncJson.encodeToString(ListDeleteQueue.serializer(), listDeleteQueue))
        prefs.putString("$prefix.treeUploads", SyncJson.encodeToString(ListSerializer(String.serializer()), pendingTreeUploads.sorted()))
    }

    /** Restores the queues and puts unsent edits back on the local copies (a crash may have lost the database write). */
    private suspend fun loadQueues() {
        val prefix = "$QUEUE_PREFIX.$accountScope"
        // Before anything is read or sent: a server once seen to have the columns keeps them (API_CONTRACT §19.3).
        if (prefs.getString(UNIVERSAL_COLUMNS_KEY) != null) UniversalColumns.seen()
        val metadata = decode(prefs.getString("$prefix.listMetadata"), ListMetadataJournal.serializer())
        val deletes = decode(prefs.getString("$prefix.deletes"), ListSerializer(QueuedDelete.serializer()))
        val upserts = decode(prefs.getString("$prefix.upserts"), ListSerializer(String.serializer()))
        val journal = decode(prefs.getString("$prefix.itemJournal"), OfflineItemJournal.serializer())
        if (metadata != null) {
            listMetadataJournal = metadata
            for ((key, entry) in metadata.pending) {
                rowsTurn {
                    val list = store.list(UUID.fromString(key), accountScope)
                    // The list keeps its own shape: an entry from before M5 has none, and must not flatten a trip another
                    // device made meanwhile (the next pull brings the server's; :2093-2099).
                    if (list != null &&
                        syncs(list)
                    ) {
                        store.saveList(entry.fields.adoptingStructure(SyncedListMetadata.from(list)).applyTo(list))
                    }
                }
            }
        }
        decode(prefs.getString("$prefix.listDeletes"), ListDeleteQueue.serializer())?.let { listDeleteQueue = it }
        // Older stores have no such key: no intents.
        pendingTreeUploads.clear()
        decode(prefs.getString("$prefix.treeUploads"), ListSerializer(String.serializer()))?.mapTo(pendingTreeUploads) { it.lowercase() }
        deletes?.let {
            queuedDeletes.clear()
            queuedDeletes += it
        }
        upserts?.let {
            queuedUpsertItemIds.clear()
            queuedUpsertItemIds += it
        }
        if (journal == null) return
        itemJournal = journal
        for ((itemKey, listKey) in journal.deletions) {
            val delete = QueuedDelete(itemKey, listKey)
            if (delete !in queuedDeletes) queuedDeletes += delete
            queuedUpsertItemIds.remove(itemKey)
        }
        for ((key, acknowledged) in journal.acknowledged) serverFields[UUID.fromString(key)] = acknowledged.fields
        for ((key, entry) in journal.entries) {
            if (queuedDeletes.any { it.itemID == key }) continue
            rowsTurn {
                val listId = UUID.fromString(entry.listId)
                val list = store.list(listId, accountScope)?.takeIf { syncs(it) } ?: return@rowsTurn
                val itemId = UUID.fromString(key)
                val existing = store.item(itemId, accountScope)
                if (existing != null && existing.listId != listId) return@rowsTurn
                val item = existing?.item ?: ListItem(id = itemId, name = entry.fields.name)
                store.saveItem(listId, entry.fields.applyTo(item), list.copyScope)
                entry.baseline?.let { serverFields[itemId] = it } ?: serverFields.remove(itemId)
                if (key !in queuedUpsertItemIds) queuedUpsertItemIds += key
            }
        }
    }

    // Bookkeeping

    /** Lists that start being tracked here get baselines (iOS `rebuildSharedListCache`). */
    private suspend fun rebuildSharedListCache() {
        val lists = store.sharedLists(accountScope).filter { it.shareRole != ShareRole.REVOKED }
        val previous = sharedListIds.toSet()
        sharedListIds.clear()
        lists.mapTo(sharedListIds) { it.id }
        // Trees (M5 §4.1; :2220-2226): a stop whose trip is a synced copy here belongs to the trip's unit; anything else (a
        // plain list, a trip, an orphaned stop) is its own.
        treeOf.clear()
        for (list in lists) {
            treeOf.putIfAbsent(list.id, list.rootListId?.takeIf { list.parentListId != null && it in sharedListIds } ?: list.id)
        }
        sharedRootIds.clear()
        sharedRootIds += treeOf.values
        for (list in lists) if (list.id !in previous) seedMissingBaselines(list)
    }

    /**
     * A shared list or item without a baseline would send every field with
     * its next edit, reverting collaborators' changes with stale values.
     * Assume the local copy is what the server last held, so only later edits
     * are sent, and force a full pull, which takes the server's value for every
     * field not edited since. Rows with a known pending edit keep their state.
     */
    internal suspend fun seedMissingBaselines(list: ClearList) {
        if (list.shareRole == ShareRole.REVOKED) return
        listMetadataJournal.seedMissingBaseline(SyncedListMetadata.from(list), list.id)
        var requiresFullPull = false
        for (item in store.items(list.id, list.copyScope)) {
            val key = item.id.toString()
            val fields = SyncedItemFields.from(item)
            val pending = key in queuedUpsertItemIds || queuedDeletes.any { it.itemID == key }
            if (itemJournal.seedMissingBaseline(fields, item.id, list.id, pending)) {
                serverFields[item.id] = fields
                requiresFullPull = true
            }
        }
        if (requiresFullPull) pullCursor.restart(list.id)
        queueWriter.request()
    }

    /** Drops unsent edits, queued deletes, baselines and the cursor, so the next (full) pull takes the server's copy wholesale. */
    internal suspend fun resetSyncState(listId: UUID) {
        val list = listId.toString()
        listMetadataJournal.removeList(listId)
        pullCursor.restart(listId)
        queuedDeletes.removeAll { it.listID == list }
        val items = store.items(listId, accountScope)
        val queued = items.map { it.id.toString() }.toSet() + itemJournal.entries.filterValues { it.listId == list }.keys
        queuedUpsertItemIds.removeAll { it in queued }
        items.forEach { serverFields.remove(it.id) }
        itemJournal.removeList(listId)
        queueWriter.request()
    }

    /** A list the engine syncs for this account. */
    private fun syncs(list: ClearList): Boolean = list.isSharedRemotely && list.isVisible(accountScope)

    /**
     * A stored item about to be sent, cut to the server bounds where it's stored too, as iOS's `outgoingFields` cuts
     * the model it sends (ServicesSharedListSyncEngine.swift:2377-2380). Rows [ListRepository] wrote already are, so
     * this writes only one that got here another way; a view-only copy, which sends nothing, is left alone.
     */
    private suspend fun outgoing(
        item: ListItem,
        list: ClearList,
    ): ListItem =
        if (!syncs(list) || list.isSharedViewer) {
            item
        } else {
            store.fitItemToServerBounds(list.id, item, list.copyScope) ?: item.fitServerBounds()
        }

    /** [outgoing] for a stored list's details (iOS `outgoingMetadata`, :1491-1494). */
    private suspend fun outgoing(list: ClearList): ClearList =
        if (!syncs(list) || list.isSharedViewer) list else store.fitListToServerBounds(list, list.copyScope) ?: list.fitServerBounds()

    /**
     * The account whose copy this list is (this account for a personal list):
     * writes based on a list read earlier go back to that same copy, never to
     * another account's copy of the same id.
     */
    private val ClearList.copyScope: String get() = sharedAccountScope ?: accountScope

    /** Work for the configured account, launched with its lease so it goes inert after an account change. */
    private fun launch(work: suspend () -> Unit) {
        val lease = configuredLease ?: return
        val job =
            scope.launch {
                // iOS `launch` (:171): nothing runs for an account whose deletion is pending.
                withContext(AccountOperation(lease)) { if (isCurrentOperation() && !auth.hasPendingAccountDeletion) work() }
            }
        operations += job
        job.invokeOnCompletion { operations -= job }
    }

    private suspend fun isCurrentOperation(): Boolean {
        val configured = configuredLease ?: return false
        if (configured != auth.accountLease) return false
        return currentCoroutineContext()[AccountOperation]?.lease?.let { it == configured } ?: true
    }

    /** Null for anything missing or unreadable: a damaged queue starts empty rather than crashing. */
    private fun <T> decode(
        saved: String?,
        serializer: KSerializer<T>,
    ): T? =
        saved?.let {
            try {
                SyncJson.decodeFromString(serializer, it)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

    // Test and diagnostic views.
    internal val pendingListDeletes: List<QueuedListDelete> get() = listDeleteQueue.listDeletes
    internal val treeUploadIntents: Set<String> get() = pendingTreeUploads
    internal val treeRoots: Map<UUID, UUID> get() = treeOf

    internal fun boundBindings(rootId: UUID): List<RealtimePostgresBinding>? = boundTreeBindings[rootId]

    internal val configuredAccount: AccountLease? get() = configuredLease
    internal val pendingDeletes: List<QueuedDelete> get() = queuedDeletes
    internal val pendingUpserts: List<String> get() = queuedUpsertItemIds
    internal val journal: OfflineItemJournal get() = itemJournal
    internal val metadataJournal: ListMetadataJournal get() = listMetadataJournal

    public companion object {
        /** Refusals the screens haven't taken yet. */
        private const val REFUSAL_BUFFER = 8

        /** The history's page size (the server's most is 200). */
        public const val HISTORY_PAGE: Int = 100

        /** A "not added" notice is for an add made just now, not for old history. */
        private val NOT_ADDED_WINDOW: java.time.Duration = java.time.Duration.ofMinutes(10)

        /**
         * Whether [me] (a user id, any case) muted the list whose [members] these are: their own row says so (iOS
         * `alertsMuted(listID:)`). Read a stop's through its root ([memberListId]).
         */
        public fun isMuted(
            members: List<ListShareMember>,
            me: String?,
        ): Boolean {
            val mine = me?.lowercase() ?: return false
            return members.any { it.userId.lowercase() == mine && it.alertsMuted == true }
        }

        /**
         * The alerts an edit raises: a tick ("collected", never for a trip's plans: M5 §4.6), an item given to someone else,
         * or a note on their item (iOS `alerts(in:fields:baseline:me:)`, ServicesSharedListSyncEngine.swift:1069-1081).
         */
        public fun alerts(
            list: ClearList,
            fields: SyncedItemFields,
            baseline: SyncedItemFields?,
            me: String?,
        ): List<ListAlertKind> =
            buildList {
                if (baseline != null && fields.isChecked && !baseline.isChecked && !list.isTripNode) add(ListAlertKind.COLLECTED)
                val mine = me?.lowercase()
                val to = fields.assigneeId
                if (to != null && to != baseline?.assigneeId && to != mine) add(ListAlertKind.GIVEN)
                // Blank as Swift's `.whitespacesAndNewlines` has it.
                val noted = SwiftText.trimmed(fields.notes.orEmpty()).isNotEmpty()
                if (baseline != null && fields.notes != baseline.notes && to != null && to != mine && noted) add(ListAlertKind.NOTED)
            }

        /**
         * An activated copy is un-archived so it shows up, except a stop, which stays filed under its trip (M5 §3.3): it must
         * never land on Home (iOS `showActivatedCopy`, ServicesSharedListSyncEngine.swift:1836-1842).
         */
        public fun showActivatedCopy(list: ClearList): ClearList {
            val shown = list.copy(isArchived = false, archiveReason = null)
            return if (shown.isStop) shown.filedUnderTrip() else shown
        }

        internal const val QUEUE_PREFIX: String = "clearlist.coopQueue"

        /** Set once the server is seen to have the columns of 20270101100000; not per account. */
        private const val UNIVERSAL_COLUMNS_KEY: String = "universal.columns"
        public val PUSH_DEBOUNCE: Duration = 400.milliseconds
        public val PULSE: Duration = 3.seconds
    }
}

/** An add, tick or removal the server accepted without applying (docs/groups/DESIGN.md D22, D35). */
public data class RuleRefusal(
    val listId: UUID,
    val kind: Kind,
) {
    public enum class Kind { ADD, TICK, REMOVE, CLEAR }

    /** What the person reads (OWNER REVIEW; no promise about anything the server decides). */
    public val text: String
        get() =
            when (kind) {
                Kind.REMOVE -> ItemRuleText.ONLY_ADMINS_DELETE
                Kind.CLEAR -> ItemRuleText.ONLY_ADMINS_CLEAR
                Kind.ADD -> ItemRuleText.ONLY_ADMINS_ADD
                Kind.TICK -> ItemRuleText.TICK_NOT_ALLOWED
            }
}
