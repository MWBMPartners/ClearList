//
//  ServicesSharedListSyncEngine.swift
//  Clearlist
//
//  The cooperative-lists engine: keeps SwiftData lists that are shared via
//  Supabase (`ClearList.isSharedRemotely`) in live, bidirectional sync with
//  `grocery_lists` / `list_items`, and surfaces members, presence, and the
//  activity feed to the UI.
//
//  ARCHITECTURE
//  ────────────
//  • SwiftData remains the local working copy (and CloudKit still privately
//    syncs each user's own devices). Supabase is the shared source of truth
//    for lists that have been shared.
//
//  • OUTBOUND — two complementary paths:
//      1. Hot-path hooks (`itemAdded` / `itemToggled` / `itemWillBeDeleted`)
//         push immediately and write the activity feed.
//      2. A `ModelContext.didSave` observer catches everything else (edits in
//         sheets, voice adds, widget queues, shopping mode) and pushes with a
//         short debounce. Echo loops are broken by comparing a content hash
//         against the last state applied FROM remote.
//    Deletes are soft (deleted_at) so other members receive tombstones.
//
//  • INBOUND — a realtime channel per open shared list streams
//    postgres_changes for list_items / grocery_lists / list_activity /
//    list_shares. Events stamped `last_modified_by == me` are echoes of our
//    own writes and are ignored. A catch-up delta pull (updated_at > lastSync,
//    tombstones included) runs on subscribe, on reconnect, and on foreground,
//    so nothing is missed while the socket was down.
//
//  • CONFLICTS — last-writer-wins per row (server updated_at order). Local
//    rows with an in-flight outbound push are not overwritten by pulls.
//
//  • OFFLINE — failed pushes land in UserDefaults-persisted queues and are
//    replayed on reconnect / foreground.
//

import Foundation
import Combine
import SwiftData

// MARK: - Errors

enum SharedListError: LocalizedError {
    case notAuthenticated
    case notConfigured
    case joinFailed(String)
    /// Stop Sharing failed before anything changed locally.
    case stopSharingFailed
    /// A stop with bills stays in its trip (the server's `has_bills`, seams review S3): its bills, claims and
    /// settlements belong to the trip's people. Nothing changed.
    case stopHasBills
    /// "Kept for later" is the person's own private place (V2 A12).
    case keptIsPrivate

    var errorDescription: String? {
        switch self {
        case .keptIsPrivate:
            return "This list is private, so it can't be shared. Move the item to another list first."   // OWNER REVIEW
        case .notAuthenticated:
            return "Sign in with Apple to use shared lists. Open a list and tap the share button to sign in."
        case .notConfigured:
            return "Sharing isn't ready yet — try again in a moment."
        case .joinFailed(let message):
            return message
        case .stopSharingFailed:
            return "Couldn't stop sharing, so the list is still shared. Check your connection and try again."
        case .stopHasBills:
            return "This stop has bills, so it can't move out of the trip."
        }
    }
}

// MARK: - Engine

@MainActor
final class SharedListSyncEngine: ObservableObject {

    static let shared = SharedListSyncEngine()

    // ── Published UI state ─────────────────────────────────────────────────
    @Published private(set) var membersByList:  [UUID: [ListShareMember]] = [:]
    /// The server's members state of each unit's root (membership authority; empty on a server without it).
    @Published private(set) var membersStateByList: [UUID: MembersState] = [:]
    /// Whether the server has membership authority, leaving and succession (the `clearlist_list_members` probe):
    /// nil until asked, or after an inconclusive answer, and counted as absent meanwhile.
    @Published private(set) var membershipAvailable: Bool?
    private var membershipProbeTask: Task<Void, Never>?
    /// The invite ids this device has seen for each unit, so their tokens go when ownership moves.
    private var inviteIDsByList: [UUID: Set<String>] = [:]
    @Published private(set) var onlineUserIDs:  [UUID: Set<String>] = [:]
    /// Other members in shopping mode on each list, by name.
    @Published private(set) var shoppersByList: [UUID: [String]] = [:]
    /// Lists this device is shopping right now (tracked in presence).
    private var shoppingListIDs: Set<UUID> = []
    @Published private(set) var activityByList: [UUID: [ActivityEntry]] = [:]
    /// Item IDs that just changed due to a collaborator — drives the row glow.
    @Published private(set) var recentlyChangedItemIDs: Set<UUID> = []
    /// A sentence for the screen to show once: the server kept an item as it was (a removal or tick the rules don't
    /// allow), or made a tick wait for an admin (docs/groups/DESIGN.md D22, D33). The list screen takes and clears it.
    @Published private(set) var itemNotice: ItemNotice?

    struct ItemNotice: Equatable, Identifiable {
        let id = UUID()
        let listID: UUID
        let text: String
    }

    func clearItemNotice(_ id: UUID) { if itemNotice?.id == id { itemNotice = nil } }
    private func postItemNotice(_ text: String, listID: UUID) { itemNotice = ItemNotice(listID: listID, text: text) }

    // ── Internals ──────────────────────────────────────────────────────────
    private let supabase: SupabaseManager
    private let realtime: RealtimeClient
    /// False for a test's engine: its channels register and join, but the client never opens a socket.
    private let connectsRealtime: Bool
    /// Shared-list bills (M7 §7): their bindings ride on each list's channel once the server has bills.
    /// Nil for a test engine that doesn't exercise them.
    private let bills: SharedBills?
    /// Co-members' payment links (M8 §5.2, memory only) and the exchange rates' back-off (§4.4): forgotten
    /// with the account (and a list's links with the list). Nil for a test engine.
    private let paymentLinks: PaymentLinksService?
    private let fxRates: FxRates?
    /// Ideas board votes (M9c §A4): their binding rides on each trip's channel once the server has votes.
    /// Nil for a test engine that doesn't exercise them.
    private let votes: SharedVotes?
    /// AI trip suggestions (AI trips I1): their state cache and the applied ledger go with the account. Nil for
    /// a test engine that doesn't exercise them.
    private let tripAI: TripAIStore?

    private var storedContext: ModelContext?
    private var configuredLease: AccountLease?
    private var operations: [UUID: Task<Void, Never>] = [:]
    /// The configured store, for what has to read it as the account changes.
    var configuredContext: ModelContext? { storedContext }
    private var context: ModelContext? {
        get { isCurrentOperation ? storedContext : nil }
        set { storedContext = newValue }
    }
    private var isCurrentOperation: Bool {
        guard let configuredLease, configuredLease == supabase.accountLease else { return false }
        return AccountOperation.lease.map { $0 == configuredLease } ?? true
    }

    /// Persist the old account before replacing any in-memory state. In-flight
    /// callbacks carry a lease and become inert after this synchronous boundary.
    func suspendNetworking() {
        for task in operations.values { task.cancel() }
        operations.removeAll()
        reconcileAllRunner.cancel()
        subscriberCounts = ListSubscriberCounts()
        for id in Array(subscribedLists) { closeChannel(id) }
        realtime.disconnect()
        pushFlushTask?.cancel()
        pushFlushTask = nil
        bills?.suspend()
        votes?.suspend()
    }

    /// The bills and the payment links of lists the user is no longer on (removed from, or left).
    private func forgetMoney(_ listIDs: [UUID]) {
        bills?.forget(listIDs: listIDs)
        paymentLinks?.forget(listIDs: listIDs)
    }

    func saveBeforeAccountTransition() throws {
        try storedContext?.save()
    }

    func resetForAccountTransition() {
        persistQueues()
        for task in operations.values { task.cancel() }
        operations.removeAll()
        reconcileAllRunner.cancel()
        pushFlushTask?.cancel()
        pushFlushTask = nil
        saveObserver?.stop()
        saveObserver = nil
        if let refreshObserver { NotificationCenter.default.removeObserver(refreshObserver) }
        refreshObserver = nil
        for id in subscribedLists { realtime.leave(topic: "realtime:coop:\(id.uuidString.lowercased())") }
        realtime.disconnect()
        realtime.onReconnected = nil
        configuredLease = nil
        storedContext = nil
        subscribedLists = []; subscriberCounts = ListSubscriberCounts(); sharedListIDs = []
        membersByList = [:]; onlineUserIDs = [:]; activityByList = [:]; shoppersByList = [:]; shoppingListIDs = []
        membersStateByList = [:]; membershipAvailable = nil; inviteIDsByList = [:]
        membershipProbeTask?.cancel(); membershipProbeTask = nil
        recentlyChangedItemIDs = []
        lastAppliedRemoteHash = [:]; serverFields = [:]; remotelyDeletedIDs = []
        identifierIndex = [:]; pendingPushItemIDs = []; pendingPushListIDs = []
        queuedDeletes = []; queuedUpsertItemIDs = QueuedItemIDs()
        itemJournal = OfflineItemJournal(); listMetadataJournal = ListMetadataJournal()
        itemPushCoordinator = SerialItemPushCoordinator()
        deletesInFlight = []; metadataPushesInFlight = []
        treeOf = [:]; sharedRootIDs = []; presenterRoots = [:]; boundTreeBindings = [:]; treeCatchUps = TreeCatchUps()
        listDeleteQueue = ListDeleteQueue(); listDeletesInFlight = []
        pendingTreeUploads = []; treeEvents = [:]; treePullsRunning = []; treePullsOwed = []
        // Other people's financial details: the bill cache and outbox go with the account (M7 §7.1), and so do
        // co-members' payment links and the account's exchange-rate back-off (M8; the rates themselves are
        // public and stay).
        bills?.resetForAccountTransition()
        paymentLinks?.resetForAccountTransition()
        fxRates?.resetForAccountTransition()
        // Votes are the trip members' opinions: their cache and outbox go with the account too (M9c §A4.6).
        votes?.resetForAccountTransition()
        // AI trip suggestions are the account's: the state cache and the applied ledger go with it (AI trips I1).
        tripAI?.resetForAccountTransition()
        projectLinks.reset()
    }

    func removeDeletedAccountData(scope: String) throws {
        guard scope == supabase.accountScope, let context else { throw CancellationError() }
        let lists = try context.fetch(FetchDescriptor<ClearList>())
        // The account's lists, those that stay on the phone too: their view choices and date reminders go with it.
        let owned = lists.filter { $0.isSharedRemotely ? $0.sharedAccountScope == scope : $0.backupAccountScope == scope }
        ListLocalData.forget(lists: Set(owned.map(\.id)), items: Set(owned.flatMap(\.items).map(\.id)))
        for list in lists where list.isSharedRemotely && list.sharedAccountScope == scope {
            context.delete(list)
        }
        for marker in try context.fetch(FetchDescriptor<AppliedInboxOperation>()) where marker.accountScope == scope || marker.accountScope == InboxApplier.markerScope(scope) {
            context.delete(marker)
        }
        try context.save()
        queuedDeletes = []; queuedUpsertItemIDs = QueuedItemIDs()
        itemJournal = OfflineItemJournal(); listMetadataJournal = ListMetadataJournal()
        pendingPushItemIDs = []; pendingPushListIDs = []
        listDeleteQueue = ListDeleteQueue(); treeOf = [:]; sharedRootIDs = []
        pendingTreeUploads = []; treeEvents = [:]
        projectLinks.reset()
        // Shared bills are the server's (it anonymises the account's places); personal bills stay (M7 §1.8).
        bills?.removeDeletedAccountData(scope: scope)
        paymentLinks?.resetForAccountTransition()
        // The server deleted the account's votes by cascade; their cache and outbox go (M9c §A4.6).
        votes?.removeDeletedAccountData(scope: scope)
        tripAI?.removeDeletedAccountData(scope: scope)
        let defaults = UserDefaults.standard
        for key in defaults.dictionaryRepresentation().keys where
            key.hasPrefix("clearlist.coopQueue.\(scope).") || key.hasPrefix("clearlist.sharedSync.\(scope).")
                || key.hasPrefix("clearlist.backup.\(scope).") {
            defaults.removeObject(forKey: key)
        }
        AccountDataMigration.removeDeletedAccountConsent(scope: scope, defaults: defaults)
    }

    private func launch(_ work: @escaping @MainActor () async -> Void) {
        let lease = AccountOperation.lease ?? supabase.accountLease
        let id = UUID()
        operations[id] = Task {
            defer { self.operations.removeValue(forKey: id) }
            await AccountOperation.$lease.withValue(lease) {
                guard self.isCurrentOperation, !self.supabase.hasPendingAccountDeletion else { return }
                await work()
            }
        }
    }

    /// Runs `operation` under the enclosing operation's lease, or the account's current one when there's none: once
    /// that account generation ends, every request it makes is refused and `isCurrentOperation` turns false.
    private func leased<R>(_ operation: () async throws -> R) async rethrows -> R {
        try await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease, operation: operation)
    }

    /// `leased`, throwing `CancellationError` before `operation` starts when that lease is no longer the account's.
    private func validatedLease<R>(_ operation: () async throws -> R) async throws -> R {
        try await leased {
            try supabase.validate(AccountOperation.lease ?? supabase.accountLease)
            return try await operation()
        }
    }

    private var saveObserver: SharedListSaveObserver?
    private var refreshObserver: NSObjectProtocol?
    /// Lists whose realtime channel is currently joined.
    private var subscribedLists: Set<UUID> = []
    /// Presenters (list screens, shopping mode, share sheet) holding each channel.
    private var subscriberCounts = ListSubscriberCounts()
    private var sharedListIDs: Set<UUID> = []
    /// Configure, foreground, and reconnect share one import + reconcile pass.
    private let reconcileAllRunner = CoalescingRunner()

    /// Echo suppression: content hash of the state we last applied FROM remote.
    private var lastAppliedRemoteHash: [UUID: Int] = [:]
    /// Last field values the server is known to hold, per item. The common
    /// ancestor for merging remote changes and for field-level pushes.
    private var serverFields: [UUID: SyncedItemFields] = [:]
    /// Items we deleted because remote told us to (so didSave won't re-push).
    private var remotelyDeletedIDs: Set<UUID> = []
    /// Items whose refused add was already announced (docs/groups/DESIGN.md D34).
    private var notAddedNoticed: Set<UUID> = []
    /// PersistentIdentifier → (item UUID, list UUID), needed to resolve deletes.
    private var identifierIndex: [PersistentIdentifier: (itemID: UUID, listID: UUID)] = [:]

    /// Outbound debounce.
    private var pendingPushItemIDs: Set<UUID> = []
    private var pendingPushListIDs: Set<UUID> = []
    private var pushFlushTask: Task<Void, Never>?

    /// Offline replay queues (persisted).
    private struct QueuedDelete: Codable, Equatable {
        let itemID: String
        let listID: String
    }
    private var queuedDeletes: [QueuedDelete] = [] {
        didSet { deletingItemIDs = Set(queuedDeletes.map(\.itemID)) }
    }
    /// The items `queuedDeletes` holds: looked up per item (a pulled row, a seeded baseline), changed seldom.
    private var deletingItemIDs: Set<String> = []
    private var queuedUpsertItemIDs = QueuedItemIDs()
    private var itemJournal = OfflineItemJournal()
    private var itemPushCoordinator = SerialItemPushCoordinator()
    private var deletesInFlight: Set<String> = []
    private var listMetadataJournal = ListMetadataJournal()
    private var metadataPushesInFlight: Set<UUID> = []
    private lazy var queueWriter = CoalescedWrite { [weak self] in self?.writeQueues() }

    // ── Trips (M5 design §4) ───────────────────────────────────────────────
    /// Each synced shared list → the root of its tree: the trip for a stop whose trip is a local shared copy,
    /// else the list itself (a plain list, a trip, an orphaned stop).
    private var treeOf: [UUID: UUID] = [:]
    /// The units a reconcile pass pulls: the distinct values of `treeOf`.
    private var sharedRootIDs: Set<UUID> = []
    /// A presenter's list → the channel it holds (a stop's screen holds its trip's).
    private var presenterRoots: [UUID: UUID] = [:]
    /// The bindings each joined channel last joined with (`rebindTreeChannelIfNeeded`).
    private var boundTreeBindings: [UUID: [RealtimePostgresBinding]] = [:]
    /// Channels that joined again with new bindings and owe a tree pull once acknowledged.
    private var treeCatchUps = TreeCatchUps()
    /// Stop deletes waiting to be sent (persisted).
    private var listDeleteQueue = ListDeleteQueue()
    private var listDeletesInFlight: Set<String> = []
    private var listDeletesQueueKey: String { "clearlist.coopQueue.\(configuredLease?.scope ?? "guest").listDeletes" }
    /// Lists this device put in a shared tree (an add, a move in, a re-adoption) whose upload hasn't landed
    /// (persisted, lowercase ids): its upload is authoritative (`TripTreeSync.uploadCheck`).
    private var pendingTreeUploads: Set<String> = []
    /// Lists this account has a membership on in its own right, from the last memberships pull (not those it reaches
    /// only through a group).
    private var ownShareListIDs: Set<UUID> = []
    private var treeUploadsKey: String { "clearlist.coopQueue.\(configuredLease?.scope ?? "guest").treeUploads" }
    /// Tree pulls compare their fetch's start with `treeEvents` (the generation of each list's last confirm,
    /// adopt, add, remove or detach): the snapshot is older than those (`TripTreeSync.plan(changedDuringPull:)`).
    /// Every other pull does the same for its rows (`isOutdated`): a list's or item's acknowledged write, or its
    /// last live row, is an event too. The request's order decides, not `updated_at`: the replies to writes don't
    /// carry it, and it's the time a transaction began, not the order of commits.
    private var treeGeneration = 0
    private var treeEvents: [UUID: Int] = [:]
    /// Tree pulls started for own-account rows (`requestTreePull`), and those owed one more.
    private var treePullsRunning: Set<UUID> = []
    private var treePullsOwed: Set<UUID> = []

    private var deletesQueueKey: String { "clearlist.coopQueue.\(configuredLease?.scope ?? "guest").deletes" }
    private var upsertsQueueKey: String { "clearlist.coopQueue.\(configuredLease?.scope ?? "guest").upserts" }
    private var itemJournalKey: String { "clearlist.coopQueue.\(configuredLease?.scope ?? "guest").itemJournal" }
    private var listMetadataJournalKey: String { "clearlist.coopQueue.\(configuredLease?.scope ?? "guest").listMetadata" }

    var myName: String { supabase.cachedDisplayName ?? "Someone" }
    /// The real display name only — nil when it hasn't loaded yet. Used where a
    /// placeholder ("Someone") must not be persisted/synced as attribution.
    var myDisplayNameIfLoaded: String? { supabase.cachedDisplayName }
    private var myUserID: String? { supabase.currentUserId }
    /// This account's id, lowercase, for the rules' screens (who a waiting tick is from).
    var myUserIDForRules: String? { supabase.currentUserId?.lowercased() }

    /// Shared projects' links (ServicesProjectLinks.swift).
    let projectLinks: ProjectLinkStore

    private convenience init() {
        self.init(supabase: .shared, realtime: RealtimeClient(), connectsRealtime: true, bills: .shared,
                  paymentLinks: .shared, fxRates: .shared, votes: .shared, tripAI: .shared)
    }

    /// For tests (`TripTreeEngineTests`): an engine whose requests go through `supabase` (a manager with a
    /// scripted transport) and whose channels join on `realtime` without a socket, so a test delivers their
    /// events itself (`RealtimeChannel.onPostgresChange`, `onJoined`). `bills` (`SharedBillsTests`) joins
    /// shared bills to its channels, and `votes` (`SharedVotesTests`) the Ideas board's votes to its trips' channels.
    init(supabase: SupabaseManager, realtime: RealtimeClient, connectsRealtime: Bool, bills: SharedBills? = nil,
         paymentLinks: PaymentLinksService? = nil, fxRates: FxRates? = nil, votes: SharedVotes? = nil,
         tripAI: TripAIStore? = nil) {
        self.supabase = supabase
        self.realtime = realtime
        self.connectsRealtime = connectsRealtime
        self.bills = bills
        self.paymentLinks = paymentLinks
        self.fxRates = fxRates
        self.votes = votes
        self.tripAI = tripAI
        projectLinks = ProjectLinkStore(supabase: supabase)
    }

    // MARK: - Configuration

    /// Call once from ContentView's `.task` with the main ModelContext.
    func configure(context: ModelContext) {
        guard storedContext == nil else { return }
        configuredLease = supabase.accountLease
        self.context = context

        let manager = supabase
        if connectsRealtime {
            realtime.configure(
                projectURL: SupabaseManager.Config.supabaseURL,
                apiKey:     SupabaseManager.Config.anonKey,
                tokenProvider: { manager.session?.accessToken }
            )
        }
        realtime.onReconnected = { [weak self] in
            guard let self else { return }
            launch { [self] in
                await self.supabase.refreshIfNeeded()
                await self.reconcileAllShared()
                await self.flushQueues()
                // The Chores widget's queued approvals (W19).
                await CompanionReview.drain(accountScope: self.supabase.accountScope)
                await self.catchUpBills()
                await self.catchUpVotes()
            }
        }
        bills?.listRole = { [weak self] listID in self?.fetchList(listID)?.shareRole }
        bills?.onAvailable = { [weak self] in self?.billsBecameAvailable() }
        votes?.listRole = { [weak self] listID in self?.fetchList(listID)?.shareRole }
        votes?.onAvailable = { [weak self] in self?.votesBecameAvailable() }
        // A vote waits until its plan is on the server: this device holds the plan's server baseline (M9c §A4.5).
        votes?.isItemOnServer = { [weak self] itemID in self?.serverFields[itemID] != nil }
        refreshObserver = NotificationCenter.default.addObserver(
            forName: .supabaseSessionRefreshed, object: nil, queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated { self?.realtime.refreshAccessToken() }
        }

        loadQueues()
        registerSaveObserver()
        rebuildSharedListCache()   // also seeds every list's missing baselines

        guard supabase.isAuthenticated else { return }
        launch { [self] in
            await supabase.loadMyDisplayName()
            await reconcileAllShared()
            await flushQueues()
            await bills?.probeIfNeeded()
            await votes?.probeIfNeeded()
        }
    }

    /// Foreground resume: catch up on anything missed and replay queues.
    func handleScenePhaseActive() {
        guard context != nil, supabase.isAuthenticated else { return }
        launch { [self] in
            await supabase.refreshIfNeeded()
            realtime.refreshAccessToken()
            await reconcileAllShared()
            await flushQueues()
            await projectLinks.refreshAll()
            await bills?.flush()
            // The recurring bills that came due while the app was away, for the lists on screen (M8 §7).
            await bills?.materializeDue(listIDs: subscribedLists.flatMap { liveTreeIDs($0) })
            await votes?.flush()
        }
    }

    // MARK: - Subscribe / Unsubscribe

    /// Opens the realtime channel for a shared list and reconciles state.
    /// Reference-counted per list: every call must be balanced by one
    /// `unsubscribe(from:)`, and the channel stays open until the last
    /// presenter unsubscribes. A repeat call only reconciles.
    /// Presenters are counted by tree (M5 §4.5): a stop's screen holds its trip's channel.
    func subscribe(to list: ClearList) {
        let root = channelRoot(of: list)
        presenterRoots[list.id] = root.id
        subscriberCounts.add(root.id)
        openChannel(for: root)
    }

    /// Leaves the channel once no presenter holds it. Also closes a channel
    /// opened by share/join before any presenter subscribed.
    func unsubscribe(from listID: UUID) {
        let rootID = presenterRoots[listID] ?? treeOf[listID] ?? listID
        guard subscriberCounts.remove(rootID) else { return }
        closeChannel(rootID)
    }

    /// The list whose channel, members, presence and feed a list's screen reads: for a stop of a shared trip
    /// that's on this device, the trip's root; otherwise the list itself.
    func channelRoot(of list: ClearList) -> ClearList {
        guard list.isSharedRemotely, let rootID = list.rootListID, let root = fetchList(rootID),
              root.isSharedRemotely, root.parentListID == nil else { return list }
        return root
    }

    /// `channelRoot(of:)`'s id: read `membersByList`, `onlineUserIDs` and `activityByList` with it.
    func channelRootID(of list: ClearList) -> UUID { channelRoot(of: list).id }

    /// The list whose memberships `listID`'s are: a synced stop's are its trip's root's (memberships exist only on
    /// the root), anything else's its own. For screens that hold only a list id (a bill's).
    func memberListID(of listID: UUID) -> UUID { treeOf[listID] ?? listID }

    /// A list's members: a stop's are its trip's (a stop's bill names and picks its trip's people).
    func members(of listID: UUID) -> [ListShareMember] { membersByList[memberListID(of: listID)] ?? [] }

    #if DEBUG
    /// UI tests only (`-ClearlistGallery sharesheet…`): `state` stands in for `listID`'s members state and the
    /// server has membership authority; leaving, transferring, role changes and removals then change it in memory.
    func seedMembershipForUITests(_ state: MembersState, of listID: UUID) {
        membershipAvailable = true
        membersStateByList[listID] = state
        membersByList[listID] = state.shareMembers
    }

    private func seededMembershipState(of listID: UUID) -> MembersState? {
        uiTestAccounts[listID] != nil ? membersStateByList[listID] : nil
    }

    private func seedTransfer(to member: ListShareMember, listID: UUID) {
        guard var state = membersStateByList[listID], let me = uiTestAccounts[listID] else { return }
        let target = member.userId.lowercased()
        state.ownerId = target
        for index in state.members.indices {
            let id = state.members[index].userId.lowercased()
            if id == target { state.members[index].role = "owner"; state.members[index].isAdmin = false }
            else if id == me { state.members[index].role = "editor"; state.members[index].isAdmin = state.isTrip }
        }
        state.myRole = "editor"
        state.canManageMembers = state.isTrip
        state.canManageAdmins = false
        state.canTransfer = false
        membersStateByList[listID] = state
        membersByList[listID] = state.shareMembers
        if let list = fetchList(listID) ?? seededList(listID) {
            setTreeShareRole("editor", of: list)
            noteOwner(target, of: list)
        }
        dropInviteLinks(of: listID)
    }

    /// A list the gallery seeded for the UI tests' signed-out account (`uitest-votes`): `fetchList` only finds the
    /// signed-in account's, so a seeded transfer looks here too and the sheet's own list changes with it.
    private func seededList(_ listID: UUID) -> ClearList? {
        allLists().first { $0.id == listID && $0.isSharedRemotely && $0.sharedAccountScope == "uitest-votes" }
    }

    private func seedChangeMember(path: String, body: [String: Any], member: ListShareMember, listID: UUID) {
        guard var state = membersStateByList[listID] else { return }
        let target = member.userId.lowercased()
        if path == MembershipWire.removePath {
            state.members.removeAll { $0.userId.lowercased() == target }
        } else if let role = body["p_role"] as? String, let index = state.members.firstIndex(where: { $0.userId.lowercased() == target }) {
            state.members[index].role = role
            if role == "viewer" { state.members[index].isAdmin = false }
        }
        membersStateByList[listID] = state
        membersByList[listID] = state.shareMembers
    }

    /// UI tests only (`-ClearlistGallery receiptsplit`): `members` stand in for `listID`'s members, with no server.
    func seedMembersForUITests(_ members: [ListShareMember], of listID: UUID) { membersByList[listID] = members }

    /// UI tests only (`-ClearlistGallery sharesheet`): `invites` stand in for `listID`'s invite links and `me` for the
    /// signed-in account on its share sheet, with no server. Reading the links gives these; revoking one drops it
    /// (and its token) here only.
    func seedInvitesForUITests(_ invites: [ShareInvite], of listID: UUID, me: String) {
        uiTestInvites[listID] = invites
        uiTestAccounts[listID] = me.lowercased()
    }

    /// The account that stands in for the signed-in one on `listID`'s share sheet (`seedInvitesForUITests`).
    func uiTestAccount(of listID: UUID) -> String? { uiTestAccounts[listID] }

    private var uiTestInvites: [UUID: [ShareInvite]] = [:]
    private var uiTestAccounts: [UUID: String] = [:]
    #endif

    // MARK: - Alerts (mute)

    /// Whether this member muted the alerts of `listID`'s unit: a trip's are read on its root (seams review S2). A
    /// person counts as muted on a list in a group if their row on the list or on the group is muted (§3.7).
    func alertsMuted(listID: UUID) -> Bool {
        let me = myUserID?.lowercased()
        func muted(_ rows: [ListShareMember]) -> Bool { rows.first { $0.userId.lowercased() == me }?.alertsMuted == true }
        if muted(members(of: listID)) { return true }
        if let groupID = fetchList(listID)?.groupID { return muted(membersByList[groupID] ?? []) }
        return false
    }

    /// Mutes or unmutes this member's alerts for `listID`'s unit, then re-reads its members. The server reads a
    /// trip's mutes on its root only, so a stop sends its trip's root id (seams review S2). A group is muted by
    /// passing the group's id; someone who is on a list only through its group can only mute the group (§3.7).
    func setAlertsMuted(_ muted: Bool, listID: UUID) async throws {
        let me = myUserID?.lowercased()
        var rootID = memberListID(of: listID)
        if let groupID = fetchList(listID)?.groupID, let me,
           !members(of: listID).contains(where: { $0.userId.lowercased() == me }) || (!muted && alertsMutedOnGroup(groupID)) {
            rootID = groupID
        }
        try await supabase.setListMuted(listID: rootID, muted: muted)
        try? await refreshMembers(listID: rootID)
    }

    private func alertsMutedOnGroup(_ groupID: UUID) -> Bool {
        let me = myUserID?.lowercased()
        return (membersByList[groupID] ?? []).first { $0.userId.lowercased() == me }?.alertsMuted == true
    }

    private func openChannel(for list: ClearList) {
        guard supabase.isAuthenticated, !supabase.hasPendingAccountDeletion, list.isSharedRemotely,
              list.isVisible(in: supabase.accountScope), list.shareRole != "revoked" else { return }
        let listID = list.id
        if sharedListIDs.insert(listID).inserted { seedMissingBaselines(of: list) }
        if treeOf[listID] == nil { treeOf[listID] = listID }
        indexItems(of: list)
        let isTree = isTreeRoot(list)
        if isTree { for stop in treeLists(listID) where stop.id != listID { indexItems(of: stop) } }

        guard !subscribedLists.contains(listID) else {
            launch { [self] in await reconcileUnit(listID) }
            return
        }
        subscribedLists.insert(listID)

        let idString = listID.uuidString.lowercased()
        let channel = realtime.channel(topic: "realtime:coop:\(idString)")
        let channelLease = supabase.accountLease
        channel.onPostgresChange = { [weak self] change in
            guard let self, self.supabase.accountLease == channelLease, !self.supabase.hasPendingAccountDeletion else { return }
            self.handleRemoteChange(change, listID: listID)
        }
        channel.onPresenceChange = { [weak self] members in
            guard let self, self.supabase.accountLease == channelLease, !self.supabase.hasPendingAccountDeletion else { return }
            self.onlineUserIDs[listID] = Set(members.compactMap { $0.payload["user_id"] as? String })
            let me = self.myUserID?.lowercased()
            self.shoppersByList[listID] = members.compactMap { member in
                guard member.payload["shopping"] as? Bool == true,
                      (member.payload["user_id"] as? String)?.lowercased() != me else { return nil }
                return member.payload["name"] as? String ?? "Someone"
            }
        }

        // A join after a rebind owes the tree a pull (M5 §4.5): events during the switch are only in a pull.
        channel.onJoined = { [weak self] in
            guard let self, self.supabase.accountLease == channelLease, !self.supabase.hasPendingAccountDeletion,
                  self.treeCatchUps.joined(listID) else { return }
            self.launch { [self] in
                await self.reconcileUnit(listID)
                await self.syncGroupIfGroup(listID)
                await self.refreshBills(of: listID)
                await self.refreshVotes(of: listID)
            }
        }

        // One channel per tree (M5 §4.5): a plain list keeps the single-list bindings; a trip, even without
        // stops, binds the tree so its first stop arrives live.
        let bindings = treeBindings(listID)
        boundTreeBindings[listID] = bindings
        // A bill pull that starts from here on (the list's screen asks for one too) is the channel's catch-up.
        let billsMark = bills?.pullMark()
        let votesMark = votes?.pullMark()
        realtime.join(
            channel,
            postgresChanges: bindings,
            presenceKey: myUserID,
            presencePayload: presencePayload(for: listID)
        )

        launch { [self] in
            await reconcileUnit(listID)
            await syncGroupIfGroup(listID)
            await refreshBills(of: listID, unlessPulledAfter: billsMark)
            await refreshVotes(of: listID, unlessPulledAfter: votesMark)
            try? await refreshMembers(listID: listID)
            await refreshActivity(listID: listID)
            await flushQueues()
        }
    }

    private func closeChannel(_ listID: UUID) {
        guard subscribedLists.remove(listID) != nil else { return }
        realtime.leave(topic: "realtime:coop:\(listID.uuidString.lowercased())")
        onlineUserIDs.removeValue(forKey: listID)
        shoppersByList.removeValue(forKey: listID)
        boundTreeBindings.removeValue(forKey: listID)
        treeCatchUps.forget(listID)
    }

    /// A unit's channel bindings: its live lists, as a tree when the root is one (`isTreeRoot`), their bills once
    /// the server is known to have them (M7 §7.4: a server without the tables could refuse the join), and, on a
    /// trip only, its votes once the server is known to have them (M9c §A4.4; plain lists never bind them).
    private func treeBindings(_ rootID: UUID) -> [RealtimePostgresBinding] {
        // A group's channel carries its lists' rows, not items (§4 §5.23).
        if fetchList(rootID)?.isGroup == true { return GroupTree.channelBindings(groupID: rootID) }
        let ids = liveTreeIDs(rootID)
        let isTree = fetchList(rootID).map(isTreeRoot) ?? false
        var bindings = TripTreeSync.bindings(rootID: rootID, listIDs: ids, isTree: isTree)
        if let bills, bills.isAvailable == true {
            bindings += BillWire.bindings(listIDs: ids + [rootID], balances: bills.balancesAvailable == true)
        }
        if isTree, votes?.isAvailable == true { bindings += VoteWire.bindings(listIDs: ids + [rootID]) }
        return bindings
    }

    // MARK: Bills (M7 §7)

    /// Pulls the bills of a channel's lists (a trip's stops ride on its root's channel); with `mark`, not
    /// a list whose pull started after it (`SharedBills.pullMark`).
    private func refreshBills(of rootID: UUID, unlessPulledAfter mark: Int? = nil) async {
        guard let bills, bills.isAvailable == true, isCurrentOperation, subscribedLists.contains(rootID) else { return }
        await bills.refresh(listIDs: liveTreeIDs(rootID), unlessPulledAfter: mark)
    }

    /// Reconnect: ask again whether the server has bills if that's unknown, pull every open channel's
    /// bills, and send the outbox.
    private func catchUpBills() async {
        guard let bills else { return }
        await bills.probeIfNeeded()
        for rootID in subscribedLists { await refreshBills(of: rootID) }
        await bills.flush()
    }

    /// The probe found bills: open channels join again with the bill bindings, then pull their bills.
    private func billsBecameAvailable() {
        for rootID in subscribedLists {
            rebindTreeChannelIfNeeded(rootID)
            launch { [self] in await refreshBills(of: rootID) }
        }
    }

    // MARK: Votes (M9c §A4)

    /// Pulls the votes of a trip channel's lists (its stops ride on its root's channel); with `mark`, not a list
    /// whose pull started after it (`SharedVotes.pullMark`). Plain lists have no votes.
    private func refreshVotes(of rootID: UUID, unlessPulledAfter mark: Int? = nil) async {
        guard let votes, votes.isAvailable == true, isCurrentOperation, subscribedLists.contains(rootID),
              let root = fetchList(rootID), isTreeRoot(root) else { return }
        await votes.refresh(listIDs: liveTreeIDs(rootID), unlessPulledAfter: mark)
    }

    /// Reconnect: ask again whether the server has votes if that's unknown, pull every open trip channel's votes,
    /// and send the outbox.
    private func catchUpVotes() async {
        guard let votes else { return }
        await votes.probeIfNeeded()
        for rootID in subscribedLists { await refreshVotes(of: rootID) }
        await votes.flush()
    }

    /// The probe found votes: open trip channels join again with the vote binding, then pull their votes.
    private func votesBecameAvailable() {
        for rootID in subscribedLists {
            rebindTreeChannelIfNeeded(rootID)
            launch { [self] in await refreshVotes(of: rootID) }
        }
    }

    /// When a joined channel's bindings changed (a stop created, adopted, uploaded or removed; a list turned
    /// into a trip or back), joins it again with the new bindings, keeping its presenters, and owes it a tree
    /// pull once the join is acknowledged (`TreeCatchUps`: a re-join isn't a reconnect, so `RealtimeClient`
    /// reports nothing missed). A repeated join supersedes the old one (`RealtimeClient.join`), so the socket
    /// stays up.
    private func rebindTreeChannelIfNeeded(_ rootID: UUID) {
        guard subscribedLists.contains(rootID) else { return }
        let wanted = treeBindings(rootID)
        guard TripTreeSync.needsRebind(bound: boundTreeBindings[rootID], wanted: wanted) else { return }
        boundTreeBindings[rootID] = wanted
        treeCatchUps.rebound(rootID)
        realtime.join(realtime.channel(topic: "realtime:coop:\(rootID.uuidString.lowercased())"),
                      postgresChanges: wanted, presenceKey: myUserID, presencePayload: presencePayload(for: rootID))
    }

    // MARK: Tree generations (finding 4: a pull older than what the device knows)

    /// Marks the start of a tree pull's fetch; returns the generation to compare events with.
    private func beginTreePull() -> Int {
        let started = treeGeneration
        treeGeneration += 1
        return started
    }

    /// `listID` was confirmed, adopted, added, removed or detached now.
    private func noteTreeEvent(_ listID: UUID) {
        treeEvents[listID] = treeGeneration
    }

    /// The lists with an event after a pull that began at `started`.
    private func treeChanges(since started: Int) -> Set<UUID> {
        Set(treeEvents.filter { $0.value > started }.keys)
    }

    /// Whether a row of a pull that began at `started` may be older than what this device knows of `id`, and so
    /// must not be applied. A live row (`started` nil) never is: it's noted, so a pull already on its way doesn't
    /// undo it.
    private func isOutdated(_ id: UUID, since started: Int?) -> Bool {
        if let started { return treeEvents[id].map { $0 > started } ?? false }
        noteTreeEvent(id)
        return false
    }

    /// Pulls `rootID`'s tree for an own-account row (S4), one pull at a time per tree: rows arriving during it
    /// (a burst of reorders, say) owe it exactly one more.
    private func requestTreePull(_ rootID: UUID) {
        guard treePullsRunning.insert(rootID).inserted else {
            treePullsOwed.insert(rootID)
            return
        }
        launch { [self] in
            repeat {
                treePullsOwed.remove(rootID)
                await reconcileUnit(rootID)
            } while treePullsOwed.contains(rootID) && isCurrentOperation
            treePullsRunning.remove(rootID)
        }
    }

    /// Requests can outlive a local deletion or a transition back to a personal
    /// copy. Check lifecycle metadata before touching retained model fields.
    @discardableResult
    private func requireAvailableList(_ list: ClearList, id: UUID? = nil) throws -> ModelContext {
        try supabase.validate(AccountOperation.lease ?? supabase.accountLease)
        guard let context else { throw SharedListError.notConfigured }
        try SharedListModelLifetime.require(list, in: context, id: id)
        return context
    }

    // MARK: - Share / Join / Leave / Manage

    /// Shares a list for the first time (or mints a fresh link): pushes the
    /// list + every item to Supabase, bootstraps the owner membership row,
    /// marks the local model shared, subscribes, and returns an invite.
    @discardableResult
    func shareList(_ list: ClearList, inviteRole: String = "editor") async throws -> ShareInvite {
        guard !InboxKeptList.isKeptPrivate(list) else { throw SharedListError.keptIsPrivate }
        // Sharing a trip shares the whole tree, from its root (M5 §4.2).
        if list.isTripNode { return try await shareTree(of: list, inviteRole: inviteRole) }
        // Sharing a group shares the group and every list in it (docs/groups/DESIGN.md D38).
        if list.isGroup { return try await shareGroup(list, inviteRole: inviteRole) }
        return try await validatedLease {
            guard supabase.isAuthenticated, let uid = myUserID else { throw SharedListError.notAuthenticated }
            try requireAvailableList(list)
            let listID = list.id

            guard list.isVisible(in: supabase.accountScope),
                  list.backupAccountScope == AccountDataMigration.unassignedBackup || list.backupAccountScope == supabase.accountScope else {
                throw SharedListError.joinFailed("This list belongs to another backup account. Make a personal copy before sharing it from this account.")
            }
            if !list.isSharedRemotely { list.keepsOwnFolder() }
            await supabase.loadMyDisplayName()
            let context = try requireAvailableList(list, id: listID)
            list.backupAccountScope = supabase.accountScope
            list.fitServerBounds()
            for item in list.items { item.fitServerBounds() }
            try context.save()

            // The rows are still the owner's alone (nobody has joined), so they
            // carry every optional column, null when unset: a value cleared since
            // the personal backup (the same ids) must not survive on the server.
            let items = list.items.map { outbound($0, listID: listID) }
            let sentMetadata = SyncedListMetadata(list)
            try await sendHeldItemsFirst([listID], items.map { (listID: listID, body: $0.fullBody) })
            try requireAvailableList(list, id: listID)
            try await supabase.upsertListRows([SupabaseRows.list(list, userID: myUserID, soleWriter: true)])
            try requireAvailableList(list, id: listID)
            _ = listMetadataJournal.receive(sentMetadata, local: SyncedListMetadata(list), listID: listID)
            persistQueues()
            try await supabase.bootstrapOwnerMembership(
                listId: listID.uuidString,
                displayName: supabase.cachedDisplayName
            )
            // Past this point the list is genuinely shared server-side (row +
            // owner membership exist). If a later step fails, mark the local
            // model shared anyway so it isn't left as a "personal" list that the
            // backup path would double-write; the save-observer then reconciles
            // the item rows. The flag is otherwise set last, on the happy path,
            // so it doesn't race the manual initial push below.
            do {
                try requireAvailableList(list, id: listID)
                try await supabase.upsertListItemRows(items.map(\.fullBody))
                try requireAvailableList(list, id: listID)
                for item in items {
                    serverFields[item.itemID] = item.fields
                    itemJournal.remember(item.fields, itemID: item.itemID, listID: listID)
                }
                persistQueues()

                list.isSharedRemotely = true
                list.sharedAccountScope = supabase.accountScope
                list.shareRole = "owner"
                list.shareOwnerId = uid
                sharedListIDs.insert(listID)

                openChannel(for: list)
                await projectLinks.uploadPending(list)
                return noteInvite(try await supabase.createShareInvite(listId: listID.uuidString, role: inviteRole), listID: listID)
            } catch {
                // Only repair when the model is still live for this account; a
                // cancelled/transitioned list must not be touched.
                if let context = try? requireAvailableList(list, id: listID) {
                    list.isSharedRemotely = true
                    list.sharedAccountScope = supabase.accountScope
                    list.shareRole = "owner"
                    list.shareOwnerId = uid
                    sharedListIDs.insert(listID)
                    try? context.save()
                    openChannel(for: list)
                }
                throw error
            }
        }
    }

    /// Mints an additional invite link for an already-shared list.
    func createInvite(for list: ClearList, role: String) async throws -> ShareInvite {
        return try await validatedLease {
            try requireAvailableList(list)
            guard list.isVisible(in: supabase.accountScope) else { throw CancellationError() }
            guard supabase.isAuthenticated else { throw SharedListError.notAuthenticated }
            // Invites exist only on a trip's root (a stop's is refused: "Share the whole trip instead.").
            let rootID = channelRoot(of: list).id
            return noteInvite(try await supabase.createShareInvite(listId: rootID.uuidString, role: role), listID: rootID)
        }
    }

    /// Accepts an invite token (from clearlist://joinList?token=…), creates or
    /// updates the local list, pulls all items, and subscribes.
    /// Returns the joined list's id for navigation.
    @discardableResult
    func joinList(token: String) async throws -> UUID {
        return try await validatedLease {
            guard let context else { throw SharedListError.notConfigured }
            guard supabase.isAuthenticated else { throw SharedListError.notAuthenticated }

            await supabase.loadMyDisplayName()
            let result = try await supabase.acceptInvite(token: token)
            guard result.success == true,
                  let listIdString = result.listId,
                  let listID = UUID(uuidString: listIdString) else {
                let reason = result.error == SupabaseError.accountUnavailable
                    ? SupabaseError.accountUnavailableMessage
                    : result.error
                throw SharedListError.joinFailed(reason ?? "Couldn't join this list.")
            }

            let list: ClearList
            if let existing = fetchList(listID) {
                list = existing
            } else {
                list = ClearList(
                    id:             listID,
                    name:           result.listName ?? "Shared List",
                    emoji:          result.listEmoji,
                    listType:       ListType(rawValue: result.listType ?? "") ?? .general,
                    accentColorHex: result.accentColorHex ?? "#007AFF"
                )
                context.insert(list)
            }
            // The server's name/emoji/colour/budget replace a stale local copy
            // (a revoked copy joined again) and become the merge baseline.
            // The reply carries only the root's layout; a group's lists come with its first pull.
            if result.layout == GroupLayout.group, list.layout != GroupLayout.group { list.layout = GroupLayout.group }
            // The invite reply has no shape; the copy keeps its own until the first pull (a trip's layout).
            let metadata = SyncedListMetadata(
                name: result.listName ?? list.name, emoji: result.listEmoji ?? list.emoji,
                accentColorHex: result.accentColorHex ?? list.accentColorHex, budget: result.budget)
                .adoptingStructure(of: SyncedListMetadata(list))
            activateSharedCopy(list, role: result.role ?? "editor", ownerID: result.ownerId, metadata: metadata)
            ownShareListIDs.insert(listID)

            // Full pull (no lastSync yet) happens inside openChannel → reconcile.
            openChannel(for: list)
            // A group's invite reaches every list in it, and the group's channel brings the ones added later.
            if list.isGroup { await syncGroupLists(groupID: listID, groupRole: result.role ?? "editor") }
            return listID
        }
    }

    /// Collaborator leaves a shared list. The local copy is deleted (it's the
    /// owner's list — same behaviour as leaving a shared iOS Reminders list).
    func leaveList(_ list: ClearList) async throws {
        return try await validatedLease {
            try requireAvailableList(list)
            guard list.isVisible(in: supabase.accountScope) else { throw CancellationError() }
            guard let context else { throw SharedListError.notConfigured }
            // Leaving a trip leaves the whole tree (memberships exist only on its root).
            let root = channelRoot(of: list)
            let listID = root.id
            var tree = unitLists(root)
            // Leaving a group takes the lists held only through it with it.
            if root.isGroup { tree += GroupTree.heldOnlyThrough(root.id, in: allLists(), ownMemberships: ownShareListIDs) }
            let handOn = ItemPlaces.handingOver(tree.flatMap(\.items), in: context)
            if membershipAvailable == true {
                // The server writes the `left` row (and, for an owner, hands the list to its successor first).
                try await leaveThroughRPC(root: root, listID: listID)
            } else {
                try await supabase.leaveSharedList(listId: listID.uuidString)
            }
            try requireAvailableList(root, id: listID)
            // Their bills are other people's financial details: off the list, they go (M7 review N8).
            forgetMoney(tree.map(\.id) + [listID])
            votes?.forget(listIDs: tree.map(\.id) + [listID])
            for member in tree.reversed() where !member.isDeleted {
                forgetList(member.id)
                treeOf.removeValue(forKey: member.id)
                context.delete(member)
            }
            handOn()
        }
    }

    /// Owner stops sharing: removes all members + invites server-side.
    /// The list itself survives everywhere as a local copy.
    func stopSharing(_ list: ClearList) async throws {
        return try await validatedLease {
            try requireAvailableList(list)
            guard list.isVisible(in: supabase.accountScope) else { throw CancellationError() }
            // A trip stops sharing as a whole: one DELETE of the root's memberships cuts the tree (M5 §4.7).
            let root = channelRoot(of: list)
            let listID = root.id
            let tree = unitLists(root)
            for member in tree where member.isProject {
                guard await projectLinks.readBeforeUnsharing(member) else { throw SharedListError.stopSharingFailed }
            }
            try requireAvailableList(root, id: listID)
            do {
                try await supabase.unshareList(listId: listID.uuidString)
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                // Nothing local changed: the list stays shared and Stop
                // Sharing can simply be retried.
                throw SharedListError.stopSharingFailed
            }
            try requireAvailableList(root, id: listID)
            let detached = tree.filter { !$0.isDeleted }
            for member in detached {
                projectLinks.keepOnDevice(member)
                forgetList(member.id)
                treeOf.removeValue(forKey: member.id)
                listDeleteQueue.remove(listID: member.id.uuidString)
                member.isSharedRemotely = false
                member.sharedAccountScope = nil
                member.shareRole = nil
                member.shareOwnerId = nil
            }
            // The detached personal copies must not collide with another account's
            // cached collaboration rows in widget/deep-link UUID lookups; a tree keeps
            // its shape under the new ids.
            TripTreeEdits.reidentify(detached)
            schedulePersist()
        }
    }

    /// Deletes a shared list from this device without tombstoning its items for
    /// everyone else: members leave, owners stop sharing first (members keep their
    /// read-only copy), and revoked copies are forgotten locally with no request.
    /// Callers delete personal (non-shared) lists directly.
    func deleteList(_ list: ClearList) async throws {
        // Callers hop to a Task first; the list may already be gone.
        let context = try requireAvailableList(list)
        guard list.isSharedRemotely else { throw SharedListError.notConfigured }
        #if DEBUG
        if seededMembershipState(of: list.id) != nil {   // UI tests: no server, the copy just goes
            for member in unitLists(list).reversed() where !member.isDeleted { context.delete(member) }
            return
        }
        #endif
        // A stop of a shared trip on this device is deleted as a stop (owner only), not as the trip.
        let root = channelRoot(of: list)
        if root !== list {
            guard list.shareRole == "owner" || list.shareRole == "revoked" else { throw SharedListError.notConfigured }
            let subtree = TripTreeEdits.subtree(of: list, in: unitLists(root))
            if list.shareRole == "owner" { treeListsWillBeDeleted(list) } else { for member in subtree { forgetList(member.id) } }
            for member in subtree where !member.isDeleted { context.delete(member) }
            rebindTreeChannelIfNeeded(root.id)
            return
        }
        let tree = unitLists(list)
        switch list.shareRole {
        case "revoked":
            for member in tree.reversed() where !member.isDeleted {
                forgetList(member.id)
                treeOf.removeValue(forKey: member.id)
                context.delete(member)
            }
        case "owner":
            let remoteID = list.id.uuidString
            try await stopSharing(list)
            // stopSharing re-ids this copy; don't leave its memberless server row behind.
            // For a trip the server deletes every stop and their plans too (M5 §4.7).
            try? await supabase.softDeleteList(id: remoteID)
            try requireAvailableList(list)
            for member in tree.reversed() where !member.isDeleted { context.delete(member) }
        default:
            try await leaveList(list)
        }
    }

    func removeMember(_ member: ListShareMember, from list: ClearList) async throws {
        return try await validatedLease {
            try requireAvailableList(list)
            guard list.isVisible(in: supabase.accountScope) else { throw CancellationError() }
            let listID = channelRoot(of: list).id   // memberships are the trip's root's
            if membershipAvailable == true {
                try await changeMember(path: MembershipWire.removePath, body: MembershipWire.removeBody(list: listID, member: member.userId),
                                       member: member, list: list, listID: listID)
                return
            }
            try await supabase.removeMember(listId: listID.uuidString, userId: member.userId)
            try requireAvailableList(list)
            try? await refreshMembers(listID: listID)
        }
    }

    func updateRole(of member: ListShareMember, to role: String, in list: ClearList) async throws {
        return try await validatedLease {
            try requireAvailableList(list)
            guard list.isVisible(in: supabase.accountScope) else { throw CancellationError() }
            let listID = channelRoot(of: list).id   // memberships are the trip's root's
            if membershipAvailable == true {
                try await changeMember(path: MembershipWire.setRolePath,
                                       body: MembershipWire.roleBody(list: listID, member: member.userId, role: role),
                                       member: member, list: list, listID: listID)
                return
            }
            try await supabase.updateMemberRole(listId: listID.uuidString, userId: member.userId, role: role)
            try requireAvailableList(list)
            try? await refreshMembers(listID: listID)
        }
    }

    // MARK: - Membership authority (§3.31-§3.35)

    /// Asks the server once per signed-in session whether it has membership authority (again after an
    /// inconclusive answer): `404 PGRST202` no, `403` yes.
    func probeMembershipIfNeeded() async {
        guard membershipAvailable == nil, supabase.isAuthenticated, !supabase.hasPendingAccountDeletion else { return }
        if let membershipProbeTask { return await membershipProbeTask.value }
        let lease = supabase.accountLease
        let task = Task { @MainActor [weak self] in
            guard let self else { return }
            let reply = try? await self.supabase.billRequest(path: MembershipWire.listMembersPath, method: "POST",
                                                             body: MembershipWire.probeBody, timeout: 15)
            let answer = reply.flatMap { MembershipWire.availability(status: $0.status, data: $0.data) }
            guard lease == self.supabase.accountLease else { return }
            self.membershipAvailable = answer
        }
        membershipProbeTask = task
        await task.value
        membershipProbeTask = nil
    }

    /// A membership RPC's refusal, before it's put in words.
    private struct MembershipRPCFailure: Error {
        let refusal: MembershipRefusal
        let status: Int
    }

    private func membershipRPC(_ path: String, _ body: [String: Any]) async throws -> Data {
        let reply = try await supabase.billRequest(path: path, method: "POST", body: body)
        guard (200..<300).contains(reply.status) else {
            throw MembershipRPCFailure(refusal: MembershipWire.refusal(status: reply.status, data: reply.data), status: reply.status)
        }
        return reply.data
    }

    /// After a refusal the members and the trip's AI state are read again, never retried; the error to show, or
    /// nil when the refusal says nothing (the list is gone, or the refresh finds we were removed).
    private func membershipRefused(_ failure: MembershipRPCFailure, listID: UUID, isTrip: Bool, name: String?,
                                   op: MembershipWire.Op = .other) async -> Error? {
        try? await refreshMembers(listID: listID)
        if isTrip { await tripAI?.refresh(trip: listID) }
        switch failure.refusal {
        case .accountUnavailable:
            return SupabaseError.httpError(statusCode: 403, message: SupabaseError.accountUnavailable)
        case .other:
            return SupabaseError.httpError(statusCode: failure.status, message: "HTTP \(failure.status)")
        default:
            guard let message = MembershipWire.message(for: failure.refusal, name: name, isTrip: isTrip, op: op) else { return nil }
            return MembershipError(refusal: failure.refusal, message: message)
        }
    }

    /// A role change or a removal through its RPC (admins, the owner included); the reply is the new members state.
    private func changeMember(path: String, body: [String: Any], member: ListShareMember, list: ClearList, listID: UUID) async throws {
        #if DEBUG
        if seededMembershipState(of: listID) != nil {
            seedChangeMember(path: path, body: body, member: member, listID: listID)
            return
        }
        #endif
        do {
            let state = try MembersState.decode(try await membershipRPC(path, body))
            try requireAvailableList(list)
            applyMembersState(state, listID: listID)   // a stop's role follows the trip's (`setTreeShareRole`)
        } catch let failure as MembershipRPCFailure {
            if let error = await membershipRefused(failure, listID: listID, isTrip: list.isItinerary, name: member.displayName) { throw error }
        }
    }

    /// Hands the list to `member` (the owner only). The caller becomes an editor, and on a trip an admin; the
    /// links they sent stop working, so their tokens go.
    func transferOwnership(to member: ListShareMember, in list: ClearList) async throws {
        return try await validatedLease {
            try requireAvailableList(list)
            guard list.isVisible(in: supabase.accountScope) else { throw CancellationError() }
            let root = channelRoot(of: list)
            let listID = root.id
            #if DEBUG
            if seededMembershipState(of: listID) != nil {
                seedTransfer(to: member, listID: listID)
                return
            }
            #endif
            // The links this owner can still read, so their tokens can go with them.
            if let live = try? await supabase.fetchShareInvites(listId: listID.uuidString) {
                for invite in live { noteInvite(invite, listID: listID) }
            }
            do {
                let state = try MembersState.decode(try await membershipRPC(
                    MembershipWire.transferPath, MembershipWire.transferBody(list: listID, newOwner: member.userId)))
                try requireAvailableList(list)
                applyMembersState(state, listID: listID)
                dropInviteLinks(of: listID)
                if list.isItinerary { await tripAI?.refresh(trip: listID) }
            } catch let failure as MembershipRPCFailure {
                if let error = await membershipRefused(failure, listID: listID, isTrip: list.isItinerary, name: member.displayName, op: .transfer) { throw error }
            }
        }
    }

    /// The owner's or a member's leave through `clearlist_leave_list`. A reply of `left: false` (already gone) and a
    /// refusal that says nothing (not on it any more, or the list was deleted) are done too.
    private func leaveThroughRPC(root: ClearList, listID: UUID) async throws {
        #if DEBUG
        if seededMembershipState(of: listID) != nil { return }
        #endif
        do {
            let reply = try JSONDecoder().decode(LeaveReply.self, from: try await membershipRPC(MembershipWire.leavePath, MembershipWire.leaveBody(listID)))
            _ = reply   // `newOwnerId` may differ from the name shown if someone else raced; nothing to say
        } catch let failure as MembershipRPCFailure {
            if failure.refusal.isSilent { return }
            if let error = await membershipRefused(failure, listID: listID, isTrip: root.isItinerary, name: nil, op: .leave) { throw error }
            throw SharedListError.notConfigured
        }
    }

    /// The members state the server last sent for `listID`'s root, as the People sheet reads it.
    func membersState(of listID: UUID) -> MembersState? { membersStateByList[memberListID(of: listID)] }

    /// Stores a members state, shows its members, and follows what it says about this account: its role (a
    /// role change by an admin, becoming or losing the ownership) and the owner (`shareOwnerId`).
    private func applyMembersState(_ state: MembersState, listID: UUID, alertsMuted: [String: Bool]? = nil) {
        let carried = alertsMuted ?? Dictionary((membersByList[listID] ?? []).compactMap { member in
            member.alertsMuted.map { (member.userId.lowercased(), $0) }
        }, uniquingKeysWith: { first, _ in first })
        membersStateByList[listID] = state
        membersByList[listID] = state.shareMembers.map { member in
            var row = member
            row.alertsMuted = carried[member.userId.lowercased()]
            return row
        }
        guard let mine = myUserID?.lowercased(), let list = fetchList(listID),
              list.isSharedRemotely, list.shareRole != "revoked" else { return }
        guard let own = state.member(mine) else {
            handleRevocation(listID: listID)
            return
        }
        applyOwnRole(own.role, of: list, ownerID: state.ownerId)
    }

    /// Follows this account's role and the owner of a unit's root. Becoming the owner starts the owner-only work
    /// (a viewer's copy seeds its baselines, as any promotion does; nothing is re-uploaded); losing the ownership
    /// stops it. A new owner revokes the links the old one sent.
    private func applyOwnRole(_ role: String, of list: ClearList, ownerID: String?) {
        let previousRole = list.shareRole
        if role != previousRole, ["owner", "editor", "viewer"].contains(role) {
            setTreeShareRole(role, of: list)
            if previousRole == "owner" && role != "owner" { releaseOwnerOnlyWork(of: list) }
        }
        noteOwner(ownerID, of: list)
    }

    /// Stores the owner's id on every list of the unit (`grocery_lists.user_id` moves with a handover) and forgets
    /// the links of the previous owner.
    private func noteOwner(_ ownerID: String?, of list: ClearList) {
        guard let ownerID, !ownerID.isEmpty else { return }
        let root = channelRoot(of: list)
        let previous = root.shareOwnerId?.lowercased()
        for member in unitLists(root) where member.shareOwnerId?.lowercased() != ownerID.lowercased() {
            member.shareOwnerId = ownerID.lowercased()
        }
        if root.shareOwnerId?.lowercased() != ownerID.lowercased() { root.shareOwnerId = ownerID.lowercased() }
        if let previous, previous != ownerID.lowercased() { dropInviteLinks(of: root.id) }
        schedulePersist()
    }

    /// After a transfer this account is an editor: structure edits and list deletions still queued (and uploads of
    /// stops not yet sent) would be refused or kept by the server, so they go; item edits stay.
    private func releaseOwnerOnlyWork(of list: ClearList) {
        for member in unitLists(channelRoot(of: list)) {
            _ = listMetadataJournal.dropStructure(listID: member.id)
            listDeleteQueue.remove(listID: member.id.uuidString)
            pendingTreeUploads.remove(member.id.uuidString.lowercased())
            pendingPushListIDs.remove(member.id)
        }
        persistQueues()
    }

    @discardableResult
    private func noteInvite(_ invite: ShareInvite, listID: UUID) -> ShareInvite {
        inviteIDsByList[listID, default: []].insert(invite.id)
        return invite
    }

    /// Their links are revoked by the server: the tokens kept here for sending go.
    private func dropInviteLinks(of listID: UUID) {
        for id in inviteIDsByList.removeValue(forKey: listID) ?? [] { InviteTokenStore.remove(forInvite: id) }
        #if DEBUG
        uiTestInvites[listID] = nil
        #endif
    }

    func refreshInvites(for list: ClearList) async throws -> [ShareInvite] {
        #if DEBUG
        if let seeded = uiTestInvites[list.id] { return seeded }
        #endif
        return try await leased {
            try requireAvailableList(list)
            guard list.isVisible(in: supabase.accountScope) else { throw CancellationError() }
            let rootID = channelRoot(of: list).id
            let invites = try await supabase.fetchShareInvites(listId: rootID.uuidString)
            for invite in invites { noteInvite(invite, listID: rootID) }
            return invites
        }
    }

    /// The links of the shared lists this account owns among `lists`, for the Groups tab's Invitations.
    func inviteLinks(for lists: [ClearList]) async throws -> [AttentionInvites.Link] {
        try await leased {
            let owned = Set(lists.map { channelRoot(of: $0) }.filter { $0.isSharedRemotely && $0.shareRole == "owner" }
                .map { $0.id.uuidString.lowercased() })
            guard !owned.isEmpty else { return [] }
            return try await supabase.fetchShareInviteStates(listIds: owned.sorted()).compactMap(\.link)
        }
    }

    func revokeInvite(_ invite: ShareInvite) async throws {
        #if DEBUG
        if let listID = UUID(uuidString: invite.listId), uiTestInvites[listID] != nil {
            uiTestInvites[listID]?.removeAll { $0.id == invite.id }
            InviteTokenStore.remove(forInvite: invite.id)
            return
        }
        #endif
        return try await validatedLease {
            try await supabase.revokeShareInvite(id: invite.id)
        }
    }

    // MARK: - Item rules (docs/groups/DESIGN.md D20, D32)

    /// This account's standing on `list` for the rules: the owner and delegated admins are admins (D9, P2).
    /// Without the members state (an older server, or not yet fetched) only the owner is known to be one.
    func itemActor(for list: ClearList) -> ItemActor {
        guard list.isSharedRemotely else { return .personal }
        let state = membersState(of: list.id)
        let me = myUserID?.lowercased()
        let isAdmin = list.shareRole == "owner" || state?.myRole == "owner" || (state?.canManageMembers ?? false)
            || state?.member(me)?.isAdmin == true
        return list.itemActor(isAdmin: isAdmin, userID: myUserID)
    }

    /// Whether this account may add items to `list` under the List Rules (a viewer never; a member only while
    /// "Members can add items" is on). Smart Inbox, Siri and the companions file only where this is true.
    func canAdd(to list: ClearList) -> Bool {
        guard list.isSharedRemotely else { return true }
        return ItemRules.canAdd(itemActor(for: list), list.rules)
    }

    /// Whether this account may remove `item` from its list under the rules (hides Delete when not).
    func canRemove(_ item: ListItem, from list: ClearList) -> Bool {
        guard list.isSharedRemotely else { return true }
        return ItemRules.canRemove(itemActor(for: list), list.rules, item.ruleFacts)
    }

    // MARK: - Outbound (hot paths)

    /// Call right after inserting a new item into a shared list.
    func itemAdded(_ item: ListItem, in list: ClearList) {
        guard list.isSharedRemotely, list.isVisible(in: supabase.accountScope) else { return }
        let listID = list.id
        indexItem(item, listID: listID)
        let name = item.name, emoji = item.emoji
        pushItem(item, listID: listID)
        launch { [self] in await supabase.logActivity(listId: listID.uuidString, action: "added", itemName: name, itemEmoji: emoji) }
    }

    /// Call right after toggling an item's checked state.
    func itemToggled(_ item: ListItem, in list: ClearList) {
        guard list.isSharedRemotely, list.isVisible(in: supabase.accountScope) else { return }
        let listID = list.id
        let action = item.isChecked ? "checked" : "unchecked"
        let name = item.name, emoji = item.emoji
        pushItem(item, listID: listID)
        launch { [self] in await supabase.logActivity(listId: listID.uuidString, action: action, itemName: name, itemEmoji: emoji) }
    }

    /// A tick this person asked for under approval: the row already waits (`ListItem.askTick`); the tick goes up as
    /// one, the server's reply settles it, and the feed hears "checked" (the server drops a client row it refused or held).
    func itemTickAsked(_ item: ListItem, in list: ClearList) {
        guard list.isSharedRemotely, list.isVisible(in: supabase.accountScope) else { return }
        let listID = list.id
        let name = item.name, emoji = item.emoji
        pushItem(item, listID: listID)
        launch { [self] in await supabase.logActivity(listId: listID.uuidString, action: "checked", itemName: name, itemEmoji: emoji) }
    }

    /// Call right after giving an item to someone, or to nobody.
    func itemAssigned(_ item: ListItem, in list: ClearList) {
        guard list.isSharedRemotely, list.isVisible(in: supabase.accountScope) else { return }
        let listID = list.id
        let isMine = item.assignedToUserID != nil && item.assignedToUserID?.lowercased() == myUserID?.lowercased()
        let action = item.assigneeKey == nil ? "unassigned" : isMine ? "claimed" : "assigned"
        let name = item.name, emoji = item.emoji, target = isMine ? nil : item.assignedTo
        pushItem(item, listID: listID)
        launch { [self] in
            await supabase.logActivity(listId: listID.uuidString, action: action, itemName: name,
                                       itemEmoji: emoji, targetName: target)
        }
    }

    /// Call after giving several items out at once (Share Out, Take Turns):
    /// one push each, no feed entries.
    func itemsAssigned(_ items: [ListItem], in list: ClearList) {
        guard list.isSharedRemotely, list.isVisible(in: supabase.accountScope) else { return }
        for item in items { pushItem(item, listID: list.id) }
    }

    /// Call BEFORE `modelContext.delete(item)` — afterwards the row is gone.
    /// Pass `from:` when the item has already been orphaned from its list
    /// (e.g. undo-delete flows call `list.removeItem` first, nilling `item.list`).
    func itemWillBeDeleted(_ item: ListItem, from listOverride: ClearList? = nil, logsFeed: Bool = true) {
        guard let list = listOverride ?? item.list, list.isSharedRemotely, list.isVisible(in: supabase.accountScope) else { return }
        // A viewer can't delete for everyone: no tombstone, no feed entry. The
        // next full pull restores the server's item to the read-only copy. So does a removal the rules don't allow
        // this person (the screens hide it; this is for a path that doesn't, and a stale copy of the rules).
        guard !list.isSharedViewer, canRemove(item, from: list) else {
            identifierIndex.removeValue(forKey: item.persistentModelID)
            lastAppliedRemoteHash.removeValue(forKey: item.id)
            remotelyDeletedIDs.insert(item.id)   // didSave's delete pass must skip it
            pullCursor.restart(list.id)
            return
        }
        let delete = QueuedDelete(itemID: item.id.uuidString, listID: list.id.uuidString)
        let name = item.name, emoji = item.emoji
        noteProgress(in: list, listID: list.id)
        identifierIndex.removeValue(forKey: item.persistentModelID)
        lastAppliedRemoteHash.removeValue(forKey: item.id)
        remotelyDeletedIDs.insert(item.id)   // didSave's delete pass must skip it
        enqueueDelete(delete)   // also drops the item's unsent edit
        persistQueues()

        launch { [self] in
            if logsFeed { await supabase.logActivity(listId: delete.listID, action: "deleted", itemName: name, itemEmoji: emoji) }
            await sendQueuedDelete(delete)
        }
    }

    /// Call once after a bulk clear of `count` ticked items on a shared list (their removals were sent with
    /// `logsFeed: false`): one feed row, "Sam cleared 6 ticked items" (D28).
    func itemsCleared(count: Int, in list: ClearList) {
        guard count > 0, list.isSharedRemotely, list.isVisible(in: supabase.accountScope), !list.isSharedViewer else { return }
        let listID = list.id.uuidString
        launch { [self] in
            await supabase.logActivity(listId: listID, action: "cleared", itemName: nil, itemEmoji: nil, itemCount: count)
        }
    }

    /// Generic write-through used by the didSave observer and hot paths.
    func pushItem(_ item: ListItem, listID: UUID) {
        guard supabase.isAuthenticated else { return }
        let itemID = item.id
        let fields = outgoingFields(item)
        let baseline = itemPushCoordinator.sentFields[itemID] ?? serverFields[itemID]
        noteAlerts(item, fields: fields, baseline: baseline, listID: listID)
        noteProgress(item, listID: listID)
        itemJournal.record(itemID: itemID, listID: listID, fields: fields, baseline: baseline)
        // Journal before starting I/O: suspension or termination must not lose
        // edits merely because the request hasn't failed yet.
        enqueueUpsert(itemID)
        persistQueues()
        launch { [self] in await sendQueuedItem(itemID) }
    }

    /// A local edit on a shared list changes the counts a shopper's Live Activity shows (W28): `ListAlerts` asks the
    /// server to send them once the list has been quiet for 3 s. Not for a viewer, and not for a trip's plans.
    private func noteProgress(_ item: ListItem, listID: UUID) {
        guard let list = item.list else { return }
        noteProgress(in: list, listID: listID)
    }

    private func noteProgress(in list: ClearList, listID: UUID) {
        guard list.isSharedRemotely, !list.isSharedViewer, !list.isTripNode else { return }
        ListAlerts.shared.listChanged(listID: listID)
    }

    /// What this edit tells the list's other members: a tick, an item given
    /// to someone else, or a note on their item (see `ListAlerts`, which batches them).
    private func noteAlerts(_ item: ListItem, fields: SyncedItemFields, baseline: SyncedItemFields?, listID: UUID) {
        guard let list = item.list, !list.isSharedViewer else { return }
        for kind in Self.alerts(in: list, fields: fields, baseline: baseline, me: myUserID) {
            switch kind {
            // Crossed-out items don't hold the list open (as the server's `all_done`).
            case .collected: ListAlerts.shared.itemCollected(in: listID, listIsDone: list.allCollected)
            case .given: ListAlerts.shared.itemGiven(item.id, in: listID)
            case .noted: ListAlerts.shared.itemNoted(item.id, in: listID)
            case .shopping: break
            }
        }
    }

    /// The alerts an edit raises: a tick ("collected", never for a trip's plans: M5 §4.6), an item given to
    /// someone else, or a note on their item.
    static func alerts(in list: ClearList, fields: SyncedItemFields, baseline: SyncedItemFields?, me: String?) -> [ListAlerts.Kind] {
        var kinds: [ListAlerts.Kind] = []
        if let baseline, fields.isChecked, !baseline.isChecked, !list.isTripNode { kinds.append(.collected) }
        let me = me?.lowercased()
        if let to = fields.assigneeID, to != baseline?.assigneeID, to != me { kinds.append(.given) }
        if let baseline, fields.notes != baseline.notes, let to = fields.assigneeID, to != me,
           !(fields.notes ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            kinds.append(.noted)
        }
        return kinds
    }

    // MARK: - Trips (outbound, M5 design §4.6-4.7)

    /// Call after saving a new stop (`TripTreeEdits.addStop`) or a list moved into a trip
    /// (`TripTreeEdits.moveIntoTrip`). On a shared trip it's uploaded at once, then its items, and the trip's
    /// channel binds it. Offline or failed, the next tree pull uploads it (absent remotely, no baseline).
    func treeListAdded(_ list: ClearList) {
        guard list.isSharedRemotely, list.isVisible(in: supabase.accountScope), list.shareRole == "owner",
              let rootID = list.rootListID else { return }
        treeOf[list.id] = rootID
        indexItems(of: list)
        let listID = list.id
        // This device put it here: its upload is authoritative until it lands (persisted), and a pull already
        // under way mustn't act on its absence.
        pendingTreeUploads.insert(listID.uuidString.lowercased())
        noteTreeEvent(listID)
        persistQueues()
        launch { [self] in
            await uploadTreeLists([listID], rootID: rootID)
            await pullItems(listID: listID)
        }
    }

    /// Call BEFORE deleting a stop's subtree locally (`TripTreeEdits.subtree`; owner only). Queues one
    /// tombstone for the stop, always (`TripTreeSync.stopDelete`: a row the server never had answers 204):
    /// the server deletes its sub-stops and tombstones their plans for everyone. The subtree's own items send
    /// no tombstones.
    func treeListsWillBeDeleted(_ list: ClearList) {
        guard list.isSharedRemotely, list.isVisible(in: supabase.accountScope), list.shareRole == "owner", list.isStop else { return }
        let root = channelRoot(of: list)
        let (forget, delete) = TripTreeSync.stopDelete(of: list, unit: unitLists(root), at: Date())
        for id in forget {
            forgetList(id)
            treeOf.removeValue(forKey: id)
            listDeleteQueue.remove(listID: id.uuidString)
            noteTreeEvent(id)
        }
        listDeleteQueue.enqueue(delete)
        persistQueues()
        let rootID = root.id
        launch { [self] in
            await sendQueuedListDelete(delete)
            rebindTreeChannelIfNeeded(rootID)
        }
    }

    /// Moves a leaf stop out of a shared trip (owner, online only: §4.7). The server's row goes to the top
    /// level (members lose the stop at their next pull), then this copy becomes a personal top-level list with
    /// new ids. Throws, changing nothing, when offline, refused or not allowed; a stop with bills throws
    /// `SharedListError.stopHasBills` (the server keeps it in its trip, seams review S3), at once when this device
    /// already holds some of them.
    func moveStopOutOfSharedTrip(_ stop: ClearList) async throws {
        return try await validatedLease {
            try requireAvailableList(stop)
            let root = channelRoot(of: stop)
            guard supabase.isAuthenticated, stop.isSharedRemotely, stop.isVisible(in: supabase.accountScope), stop.shareRole == "owner",
                  stop.isStop, TripTree.children(of: stop.id, in: unitLists(root)).isEmpty else {
                throw SharedListError.notConfigured
            }
            let stopID = stop.id
            if bills?.bills(listID: stopID).isEmpty == false { throw SharedListError.stopHasBills }
            let layout = ServerBounds.layout(stop.layout)
            do {
                try await supabase.patchListMetadataRow(id: stopID.uuidString, fields: [
                    "layout": layout.map { $0 as Any } ?? NSNull(), "parent_list_id": NSNull(), "root_list_id": NSNull(),
                    "sort_order_in_parent": NSNull()])
            } catch let error as SupabaseError where error.isStopWithBillsRefusal {
                throw SharedListError.stopHasBills
            }
            try requireAvailableList(stop, id: stopID)
            forgetList(stopID)
            treeOf.removeValue(forKey: stopID)
            listDeleteQueue.remove(listID: stopID.uuidString)
            noteTreeEvent(stopID)
            detachLocally([stop])
            schedulePersist()
            if root !== stop { rebindTreeChannelIfNeeded(root.id) }
        }
    }

    /// Stop Sharing's local detach for lists leaving a tree (§4.4, §4.7): top level, no longer filed, personal,
    /// and new ids so the copies can't collide with the server's rows. Children first.
    private func detachLocally(_ lists: [ClearList]) {
        TripTreeSync.detach(lists)
    }

    /// A stop the server refused to take (HTTP 400 `23514 clearlist_tree:`, a race with another owner
    /// device; the UI can't cause it) becomes a personal top-level list instead of being retried forever.
    private func detachRefusedStop(_ listID: UUID) {
        guard let list = fetchList(listID) else { return }
        forgetList(listID)
        treeOf.removeValue(forKey: listID)
        listDeleteQueue.remove(listID: listID.uuidString)
        noteTreeEvent(listID)
        detachLocally([list])
        schedulePersist()
    }

    /// Uploads lists of a shared tree the server lacks (§4.4 `upload`, §4.6), parents first, as the owner's
    /// sole-writer rows (the server has none of them under this tree, or only this device's own earlier
    /// copy). First each list's row is read (`fetchListRows`) and checked (`TripTreeSync.uploadChecks`):
    /// tombstoned here → deleted here; tombstoned elsewhere → new ids, then sent (only for lists this device
    /// put here: `pendingTreeUploads`, or `intended`); another device's upload → adopted; living elsewhere and
    /// not put here by this device → left alone. The upsert's reply is read too (an upsert that meets a
    /// tombstone "succeeds"). A refused bulk is retried row by row, and each refused stop is detached. Then
    /// the accepted lists' items, as sole-writer rows.
    private func uploadTreeLists(_ ids: [UUID], rootID: UUID, intended: Set<UUID> = []) async {
        return await leased {
            guard isCurrentOperation, supabase.isAuthenticated, let uid = myUserID else { return }
            @MainActor func eligible(_ list: ClearList) -> Bool {
                !list.isDeleted && list.isSharedRemotely && list.isVisible(in: supabase.accountScope) && list.shareRole == "owner"
                    && list.rootListID == rootID
            }
            let candidates = ids.compactMap(fetchList).filter(eligible)
            guard !candidates.isEmpty else { return }
            let rows: [RemoteList]
            do { rows = try await supabase.fetchListRows(ids: candidates.map(\.id)) } catch { return }
            guard isCurrentOperation, let root = fetchList(rootID) else { return }
            let lists = candidates.filter(eligible)
            let checks = TripTreeSync.uploadChecks(lists, rows: rows, rootID: rootID, intended: {
                intended.contains($0) || self.pendingTreeUploads.contains($0.uuidString.lowercased())
            })
            var toSend: [ClearList] = []
            for (id, check) in checks {
                guard let list = fetchList(id), eligible(list) else { continue }
                switch check {
                case .upload:
                    toSend.append(list)
                case .reidentify:
                    toSend.append(reidentifyForUpload(list, root: root))
                case .adopt:
                    if let row = rows.first(where: { $0.id.lowercased() == id.uuidString.lowercased() }) {
                        adopt(row, existing: list, under: root)
                    }
                case .remove:
                    deleteLocalSubtree(id, root: root)
                case .wait:
                    break
                }
            }
            if !toSend.isEmpty {
                for list in toSend {
                    list.fitServerBounds()
                    for item in list.items { item.fitServerBounds() }
                }
                // Sole-writer rows (finding 11): nobody else has written them in this tree, so a list moved in
                // doesn't keep its backup's stale values (an old `event_at`).
                let sent = toSend.map { (id: $0.id, row: SupabaseRows.list($0, userID: uid, soleWriter: true), fields: SyncedListMetadata($0)) }
                // A list the server already holds (the personal backup's row) becomes the trip's the moment its row
                // moves, so its items are cut first. Failed, nothing is sent and every list stays pending.
                let held = Set(rows.map { $0.id.lowercased() })
                let heldIDs = toSend.map(\.id).filter { held.contains($0.uuidString.lowercased()) }
                do {
                    try await dropUnshownRows(heldIDs, shown: Set(toSend.flatMap { $0.items.map(\.id) }))
                } catch { return }
                guard isCurrentOperation, await uploadItems(of: heldIDs), isCurrentOperation else { return }
                let result = await TripTreeSync.uploadRows(sent.map { ($0.id, $0.row) }) { rows in
                    guard self.isCurrentOperation else { throw CancellationError() }
                    return try await self.supabase.upsertTreeListRows(rows)
                }
                guard isCurrentOperation else { return }
                for upload in sent where result.accepted.contains(upload.id) {
                    acceptUploaded(upload.id, sent: upload.fields, rootID: rootID)
                }
                for id in result.refused { detachRefusedStop(id) }
                // Tombstoned under this root (it was just written there): deletion wins.
                for id in result.tombstoned { deleteLocalSubtree(id, root: root) }
                await uploadItems(of: result.accepted)
                guard isCurrentOperation else { return }
            }
            persistQueues()
            try? context?.save()
            rebindTreeChannelIfNeeded(rootID)
        }
    }

    /// A list whose id is a tombstone outside this tree takes new ids (`TripTreeSync.readoptedID`, the same on
    /// every device) before it's sent; its children follow, and this device's intent moves with it.
    private func reidentifyForUpload(_ list: ClearList, root: ClearList) -> ClearList {
        let old = list.id
        let children = unitLists(root).filter { $0.parentListID == old }
        forgetList(old)
        treeOf.removeValue(forKey: old)
        noteTreeEvent(old)
        let map = TripTreeEdits.reidentify([list], using: TripTreeSync.readoptedID)
        for child in children { if let new = map[old] { child.parentListID = new } }
        treeOf[list.id] = root.id
        pendingTreeUploads.insert(list.id.uuidString.lowercased())
        indexItems(of: list)
        return list
    }

    /// Deletes a stop and everything below it on this device, no server writes (the server already deleted
    /// it), deepest first.
    private func deleteLocalSubtree(_ id: UUID, root: ClearList) {
        guard let list = fetchList(id) else { return }
        for member in TripTreeEdits.subtree(of: list, in: unitLists(root)) { deleteLocalList(member.id) }
    }

    /// The items of lists going into a tree, as the first share sends them (sole-writer rows: nobody else has
    /// written them yet), cut to what a shared list may hold, over a backup's older and fuller rows. False when
    /// they didn't land. For a list the server lacks, the first pull sends them again; it never re-sends a row the
    /// server has, which is why a held list's items go before its row moves.
    @discardableResult
    private func uploadItems(of listIDs: [UUID]) async -> Bool {
        let lists = listIDs.compactMap(fetchList).filter { $0.isSharedRemotely && $0.shareRole == "owner" }
        let items = lists.flatMap { list in list.items.map { (listID: list.id, item: outbound($0, listID: list.id)) } }
        guard !items.isEmpty else { return true }
        do { try await supabase.upsertListItemRows(items.map(\.item.fullBody)) } catch { return false }
        guard isCurrentOperation else { return false }
        for (listID, item) in items {
            serverFields[item.itemID] = item.fields
            noteTreeEvent(item.itemID)
            itemJournal.remember(item.fields, itemID: item.itemID, listID: listID)
        }
        persistQueues()
        votes?.plansReachedServer(items.map(\.item.itemID))
        return true
    }

    /// Before a share: any list the server already holds loses the rows this phone doesn't show, and its items are
    /// sent cut, before its row moves or anyone can join. Throws when that doesn't land, so nothing is shared.
    private func sendHeldItemsFirst(_ listIDs: [UUID], _ rows: [(listID: UUID, body: [String: Any])]) async throws {
        let held = Set(try await supabase.fetchListRows(ids: listIDs).map { $0.id.lowercased() })
        try await dropUnshownRows(listIDs.filter { held.contains($0.uuidString.lowercased()) },
                                  shown: Set(rows.compactMap { ($0.body["id"] as? String).flatMap(UUID.init(uuidString:)) }))
        let first = rows.filter { held.contains($0.listID.uuidString.lowercased()) }.map(\.body)
        if !first.isEmpty { try await supabase.upsertListItemRows(first) }
    }

    /// Deletes the live rows this person's backup left in a still-private list for items this phone no longer shows
    /// (deleted since), which would otherwise reach everyone. `clearlist_backup_prune`, as the backup uses it: the
    /// server acts only on a list nobody else can read. Rows someone else wrote are kept, and so are tombstones.
    /// Deleted outright, not tombstoned: an item this person's other device still holds (iCloud hasn't brought it
    /// here) is sent again by that device's first pull as a normal item.
    private func dropUnshownRows(_ listIDs: [UUID], shown: Set<UUID>) async throws {
        guard let me = myUserID?.lowercased() else { throw SharedListError.notAuthenticated }
        for listID in listIDs {
            let rows = try await supabase.fetchRemoteListItems(listId: listID.uuidString, since: nil)
            let gone = Set(rows.filter { row in
                row.deletedAt == nil && row.userId?.lowercased() == me && (row.lastModifiedBy?.lowercased() ?? me) == me
                    && UUID(uuidString: row.id).map { !shown.contains($0) } == true
            }.map { $0.id.lowercased() })
            if gone.isEmpty { continue }
            let keep = rows.map { $0.id.lowercased() }.filter { !gone.contains($0) }
            let reply = try await supabase.backupPrune(
                lists: [["list_id": listID.uuidString.lowercased(), "item_ids": keep]], forget: [])
            guard (200..<300).contains(reply.status) else {
                throw SupabaseError.httpError(statusCode: reply.status, message: "Couldn't tidy the list before sharing it.")
            }
        }
    }

    /// The server now holds `sent`: it's the baseline, and anything edited since is pending.
    private func acceptUploaded(_ listID: UUID, sent: SyncedListMetadata, rootID: UUID) {
        guard isCurrentOperation, let list = fetchList(listID), list.isSharedRemotely else { return }
        listMetadataJournal.adopt(sent, listID: listID)
        listMetadataJournal.record(SyncedListMetadata(list), listID: listID)
        sharedListIDs.insert(listID)
        treeOf[listID] = rootID
        pendingTreeUploads.remove(listID.uuidString.lowercased())
        noteTreeEvent(listID)
        indexItems(of: list)
        pullCursor.restart(listID)
        persistQueues()
    }

    private func sendQueuedListDelete(_ delete: QueuedListDelete) async {
        return await leased {
            guard isCurrentOperation, supabase.isAuthenticated, listDeleteQueue.contains(delete.listID),
                  listDeletesInFlight.insert(delete.listID).inserted else { return }
            defer { if isCurrentOperation { listDeletesInFlight.remove(delete.listID) } }
            var failure: Error?
            do { try await supabase.softDeleteListOnly(id: delete.listID, deletedAt: delete.deletedAt) } catch { failure = error }
            guard isCurrentOperation else { return }
            if TripTreeSync.listDeleteOutcome(after: failure) != .keep {
                listDeleteQueue.remove(listID: delete.listID)
                if let listID = UUID(uuidString: delete.listID) { noteTreeEvent(listID) }
                schedulePersist()
            }
        }
    }

    /// Whether edits to `listID`'s items are still on their way to the server.
    func hasUnsentItems(in listID: UUID) -> Bool {
        queuedUpsertItemIDs.ordered.contains { itemJournal.entries[$0]?.listID == listID }
    }

    private func sendQueuedItem(_ itemID: UUID) async {
        return await leased {
            guard isCurrentOperation, supabase.isAuthenticated else { return }
            await itemPushCoordinator.flush(itemID: itemID, next: {
                self.isCurrentOperation ? self.itemJournal.entries[itemID.uuidString] : nil
            }, send: { entry in
                // No baseline: the server hasn't seen the item, so this is its insert.
                let isInsert = entry.baseline == nil
                if isInsert, self.myDisplayNameIfLoaded == nil { await self.supabase.loadMyDisplayName() }
                guard let item = self.fetchItem(itemID), let list = item.list,
                      list.id == entry.listID, list.isSharedRemotely, list.isVisible(in: supabase.accountScope), !list.isSharedViewer else {
                    throw SharedListError.notConfigured
                }
                // Full-body insert and field PATCH must describe the same captured
                // revision, even if the live model changes during the request.
                var body = isInsert
                    ? ItemAttribution.firstPushRow(item, listID: list.id, userID: self.myUserID, adderName: self.myDisplayNameIfLoaded)
                    : SupabaseRows.item(item, listID: list.id, userID: self.myUserID)
                for (column, value) in entry.fields.fullBodyFields { body[column] = value }
                try await self.send(OutboundItem(itemID: itemID, fields: entry.fields, fullBody: body), baseline: entry.baseline)
            }, acknowledge: { entry in
                guard self.isCurrentOperation else { return }
                self.itemJournal.acknowledge(itemID: itemID, sent: entry)
                if self.itemJournal.entries[itemID.uuidString] == nil {
                    self.queuedUpsertItemIDs.remove(itemID.uuidString)
                }
                if let item = self.fetchItem(itemID), SyncedItemFields(item) == entry.fields {
                    self.lastAppliedRemoteHash[itemID] = self.contentHash(of: item)
                }
                self.schedulePersist()
            })
            // A vote cast on the plan while it was uploading goes right after it (M9c §A4.5).
            if isCurrentOperation, serverFields[itemID] != nil { votes?.plansReachedServer([itemID]) }
        }
    }

    func pushListMetadata(_ list: ClearList) {
        guard list.isSharedRemotely, list.isVisible(in: supabase.accountScope), !list.isSharedViewer else { return }
        listMetadataJournal.record(outgoingMetadata(list), listID: list.id)
        persistQueues()
        let id = list.id
        launch { [self] in await sendListMetadata(listID: id) }
    }

    private func sendListMetadata(listID: UUID) async {
        return await leased {
            // A list on its way into a tree: its upload moves it, once its items are cut. A patch here would move it first.
            guard isCurrentOperation, supabase.isAuthenticated, !pendingTreeUploads.contains(listID.uuidString.lowercased()),
                  metadataPushesInFlight.insert(listID).inserted else { return }
            defer { if isCurrentOperation { metadataPushesInFlight.remove(listID) } }
            while var entry = listMetadataJournal.pending[listID.uuidString] {
                guard let list = fetchList(listID), list.isSharedRemotely, list.isVisible(in: supabase.accountScope) else { return }
                // A viewer's edit can never be sent; retrying it forever would
                // also keep merging it over the server's copy.
                guard !list.isSharedViewer else {
                    resetSyncState(of: listID)
                    return
                }
                do {
                    // Only the owner shapes a tree (M5 §4.6): nobody else ever sends structure columns.
                    let patch = entry.fields.changes(since: entry.baseline, includeStructure: list.shareRole == "owner")
                    var stored: RemoteListShape?
                    if !patch.isEmpty {
                        do {
                            stored = try await supabase.patchListMetadataRow(id: listID.uuidString, fields: patch)
                        } catch let error as SupabaseError where error.isMissingProjectColumns {
                            // A server without projects: the rest goes now, and the project stays on the device
                            // (the baseline keeps it unsent, so it is offered again after a pull).
                            let rest = patch.filter { !$0.key.hasPrefix("project_") }
                            if !rest.isEmpty { stored = try await supabase.patchListMetadataRow(id: listID.uuidString, fields: rest) }
                            entry.fields.project = entry.baseline?.project
                        }
                    }
                    guard isCurrentOperation else { return }
                    if !patch.isEmpty { noteTreeEvent(listID) }
                    if let stored, !entry.fields.adoptingStructure(of: stored).hasSameStructure(as: entry.fields) {
                        // The server stored another shape (a corrected root, a kept layout): it snaps back.
                        listMetadataJournal.acknowledge(entry, listID: listID, storedShape: stored)
                        snapBackStructure(of: listID)
                    } else {
                        listMetadataJournal.acknowledge(entry, listID: listID)
                    }
                    schedulePersist()
                    // The owner made it a trip, or a plain list again: its channel's bindings follow.
                    if patch.keys.contains("layout") { rebindTreeChannelIfNeeded(treeOf[listID] ?? listID) }
                } catch let error as SupabaseError where error.isTreeRefusal {
                    // A refused shape is dropped, not retried; the rest goes again, and a tree pull brings
                    // the server's shape.
                    guard isCurrentOperation else { return }
                    _ = listMetadataJournal.dropStructure(listID: listID)
                    snapBackStructure(of: listID)
                    schedulePersist()
                    let unit = treeOf[listID] ?? listID
                    launch { [self] in await reconcileUnit(unit) }
                } catch { return } // Keep the durable entry for foreground/reconnect.
            }
        }
    }

    /// Puts the list's shape back to what the journal now holds for it (its pending entry, else its
    /// baseline), filing or un-filing it, after the server refused or corrected a structure edit.
    private func snapBackStructure(of listID: UUID) {
        let key = listID.uuidString
        guard let list = fetchList(listID),
              let target = listMetadataJournal.pending[key]?.fields ?? listMetadataJournal.acknowledged[key] else { return }
        let wasStop = list.isStop
        target.applyStructure(to: list)
        TripTreeSync.refile(list, wasStop: wasStop)
        treeOf[listID] = list.rootListID.flatMap { sharedListIDs.contains($0) ? $0 : nil } ?? listID
        rebindTreeChannelIfNeeded(treeOf[listID] ?? listID)
    }

    // MARK: - didSave observer (outbound safety net)

    private func registerSaveObserver() {
        guard saveObserver == nil, let context else { return }
        saveObserver = SharedListSaveObserver(context: context) { [weak self] changes in
            self?.handleDidSave(changes)
        }
    }

    private func handleDidSave(_ changes: SharedListSaveObserver.Changes) {
        guard context != nil, !sharedListIDs.isEmpty else { return }

        for item in changes.items {
            guard let list = item.list, list.isSharedRemotely, list.isVisible(in: supabase.accountScope) else { continue }
            indexItem(item, listID: list.id)
            // Viewers can't write; skip the echo of a change applied FROM remote.
            if list.isSharedViewer || lastAppliedRemoteHash[item.id] == contentHash(of: item) { continue }
            schedulePush(itemID: item.id)
        }
        for list in changes.lists where list.isSharedRemotely && list.isVisible(in: supabase.accountScope) {
            guard !list.isSharedViewer else { continue }
            listMetadataJournal.record(outgoingMetadata(list), listID: list.id)
            schedulePersist()
            guard listMetadataJournal.pending[list.id.uuidString] != nil else { continue }
            pendingPushListIDs.insert(list.id)
            scheduleFlush()
        }

        var liveLists: [UUID: Bool] = [:]
        var deletes: [QueuedDelete] = []
        for pid in changes.deletedIdentifiers {
            guard let entry = identifierIndex.removeValue(forKey: pid) else { continue }
            lastAppliedRemoteHash.removeValue(forKey: entry.itemID)
            if remotelyDeletedIDs.remove(entry.itemID) != nil { continue }   // remote-driven
            // Deleting a whole shared list here (or a copy that is no longer
            // shared) must never tombstone its items for every other member,
            // and a viewer's deletion can never be sent.
            guard sharedListIDs.contains(entry.listID) else { continue }
            let isLive = liveLists[entry.listID] ?? {
                guard let list = fetchList(entry.listID) else { return false }
                if list.isSharedViewer { pullCursor.restart(entry.listID); return false }
                return true
            }()
            liveLists[entry.listID] = isLive
            guard isLive else { continue }
            let delete = QueuedDelete(itemID: entry.itemID.uuidString, listID: entry.listID.uuidString)
            enqueueDelete(delete)
            deletes.append(delete)
        }
        guard !deletes.isEmpty else { return }
        persistQueues()   // one write for the whole save, before any request
        for delete in deletes { launch { [self] in await sendQueuedDelete(delete) } }
    }

    private func schedulePush(itemID: UUID) {
        if let item = fetchItem(itemID), let list = item.list, list.isSharedRemotely && list.isVisible(in: supabase.accountScope) {
            itemJournal.record(itemID: itemID, listID: list.id, fields: outgoingFields(item),
                               baseline: itemPushCoordinator.sentFields[itemID] ?? serverFields[itemID])
            enqueueUpsert(itemID)
            schedulePersist()   // the push itself (pushItem) writes again right before I/O
        }
        pendingPushItemIDs.insert(itemID)
        scheduleFlush()
    }

    private func scheduleFlush() {
        guard pushFlushTask == nil else { return }
        pushFlushTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(400))
            guard let self, !Task.isCancelled else { return }
            self.pushFlushTask = nil
            self.flushPendingPushes()
        }
    }

    private func flushPendingPushes() {
        guard context != nil else { return }
        let itemIDs = pendingPushItemIDs; pendingPushItemIDs = []
        let listIDs = pendingPushListIDs; pendingPushListIDs = []

        for itemID in itemIDs {
            guard let item = fetchItem(itemID), let list = item.list, list.isSharedRemotely, list.isVisible(in: supabase.accountScope) else { continue }
            pushItem(item, listID: list.id)
        }
        for listID in listIDs {
            guard let list = fetchList(listID) else { continue }
            pushListMetadata(list)
        }
    }

    // MARK: - Inbound (realtime)

    /// `listID` is the channel's list: a tree's root, whose one channel carries every list of the tree. Events
    /// are routed by row (M5 §4.5, `TripTreeSync.route`).
    private func handleRemoteChange(_ change: RealtimePostgresChange, listID: UUID) {
        if SharedBills.tableNames.contains(change.table) {
            bills?.apply(change)   // keyed by the row's own list_id (a stop's bills arrive on its trip's channel)
            return
        }
        if change.table == VoteWire.table {
            votes?.apply(change)   // keyed by the row's own list_id; a DELETE by its id alone (M9c §A4.4)
            return
        }
        // A link added or removed only touches the project's row (§14.6): read them again, our own echo included.
        if change.table == "grocery_lists", change.kind != .delete, let id = (change.record["id"] as? String).flatMap(UUID.init(uuidString:)),
           projectLinks.links[id] != nil || fetchList(id)?.isProject == true {
            launch { [self] in await projectLinks.refresh(id) }
        }
        // A list added to, edited in, or taken out of a shared group (its `group_id`): live on the group's channel.
        if change.table == "grocery_lists", fetchList(listID)?.isGroup == true,
           (change.record["id"] as? String)?.lowercased() != listID.uuidString.lowercased(),
           GroupTree.isGroupListEvent(record: change.record, oldRecord: change.oldRecord, groupID: listID) {
            applyGroupListEvent(change, groupID: listID)
            return
        }
        switch TripTreeSync.route(table: change.table, record: change.record, rootID: listID, treeRootOf: { self.treeOf[$0] }) {
        case .item(let itemListID):
            guard let remote: RemoteListItem = decodeRecord(change.record) else { return }
            if let mine = myUserID, remote.lastModifiedBy == mine { return }   // echo
            // Deliberately leaves lastSync alone: only a completed pull may
            // advance it, or events racing a reconnect would hide the outage.
            guard let list = fetchList(itemListID) else { return }
            applyRemoteItem(remote, to: list, pulse: true)

        case .treeList:
            // A stop's row (created, edited, moved or deleted): the tree plan of that one row.
            guard let remote: RemoteList = decodeRecord(change.record) else { return }
            guard let root = fetchList(listID), root.isSharedRemotely, root.shareRole != "revoked" else { return }
            // This account's own row: this device's echo, or another of its devices' change, which iCloud doesn't
            // bring when that device is an Android phone (review 2, S4). The tree is pulled instead of the row
            // applied: the pull reads it against what this device knows since its fetch began (an upload this
            // device's echo races is newer than the snapshot), where a lone row would overwrite it.
            if let mine = myUserID, remote.lastModifiedBy?.lowercased() == mine.lowercased() {
                requestTreePull(listID)
                return
            }
            let plan = applyTreePlan(rows: [remote], root: root, complete: false)
            // A new stop's plans: their events were filtered out until the rebind (finding 5).
            for created in TripTreeSync.itemPulls(after: plan, complete: false) {
                launch { [self] in await pullItems(listID: created) }
            }

        case .drop:
            break

        case .root:
            guard let remote: RemoteList = decodeRecord(change.record) else { return }
            // A cooking tap touches the project's row, this device's echo included (API_CONTRACT §16.6).
            NotificationCenter.default.post(name: .cookingProjectChanged, object: listID)
            // Suppress our own echo unconditionally, like the item path above.
            // Keying on metadataPushesInFlight was racy: the PATCH's await clears
            // that flag before the postgres_changes echo arrives, so a second
            // local edit in that gap could be rebased onto a stale remote baseline.
            // A group's row is touched when a list joins or leaves it (GB-02), so it pulls on our own echo too
            // (another device of this account may have moved a list; DESIGN §5.2).
            if let mine = myUserID, remote.lastModifiedBy == mine {
                if Self.pullsGroupOnRootEvent(isGroup: fetchList(listID)?.isGroup == true) {
                    launch { [self] in await syncGroupIfGroup(listID) }
                }
                return
            }
            guard let list = fetchList(listID) else { return }
            let ownerMoved = list.shareOwnerId != nil && list.shareOwnerId?.lowercased() != remote.userId.lowercased()
            applyRemoteList(remote, to: list)
            if ownerMoved { launch { [self] in try? await refreshMembers(listID: listID) } }   // a handover: our own role moved too
            rebindTreeChannelIfNeeded(listID)   // the list may have become a trip, or stopped being one
            if list.isGroup { launch { [self] in await syncGroupIfGroup(listID) } }

        case .activity:
            // A tree's feed is its root's: every list's entries (M5 §6.3 Activity).
            guard let row: ListActivityRow = decodeRecord(change.record),
                  let entry = activityEntry(from: row) else { return }
            var feed = activityByList[listID] ?? []
            feed.insert(entry, at: 0)
            activityByList[listID] = Array(feed.prefix(50))

        case .shares:
            // Under RLS a DELETE carries only the primary key and reaches every
            // list's channel, so react only to a row known to be this list's.
            // refreshMembers detects our own removal (an owner's too, once the list's row no longer names them).
            if change.kind == .delete {
                guard let rowID = (change.oldRecord["id"] as? String)?.lowercased(),
                      membersByList[listID]?.contains(where: { $0.id.lowercased() == rowID }) == true else { return }
            }
            launch { [self] in try? await refreshMembers(listID: listID) }
        }
    }

    // Reused across the per-event decode path and queue persistence. Defaults
    // only (no date/key strategies), all use is @MainActor, so sharing them is
    // safe and avoids allocating a coder per realtime event / per write.
    private static let jsonDecoder = JSONDecoder()
    private static let jsonEncoder = JSONEncoder()

    private func decodeRecord<T: Decodable>(_ record: [String: Any]) -> T? {
        // JSONSerialization raises (uncatchably) on an invalid object.
        guard !record.isEmpty, JSONSerialization.isValidJSONObject(record),
              let data = try? JSONSerialization.data(withJSONObject: record) else { return nil }
        return try? Self.jsonDecoder.decode(T.self, from: data)
    }

    /// The caller resolves `list` once, not per row of a pull; a pull also
    /// passes its rows' local copies, looked up together. `started` is when the row's pull began (nil for a live
    /// row); false when the row was passed over (`isOutdated`).
    @discardableResult
    private func applyRemoteItem(_ remote: RemoteListItem, to list: ClearList, pulse: Bool,
                                 since started: Int? = nil, prefetched: PrefetchedItems? = nil) -> Bool {
        guard let context, let itemID = UUID(uuidString: remote.id) else { return true }
        let listID = list.id
        let key = itemID.uuidString

        // A local delete waiting to be sent wins over any remote edit.
        if deletingItemIDs.contains(key) { return true }
        if isOutdated(itemID, since: started) { return false }

        let existing: ListItem?
        if let known = prefetched?.take(itemID) { existing = known } else { existing = fetchItem(itemID) }

        // Tombstone → remove locally.
        if remote.deletedAt != nil {
            // This person's add that the rules refused (D34): said once.
            if NotAddedNotice.applies(kind: remote.removedKind, addedBy: remote.userId, me: myUserID,
                                      removedAt: SupabaseTimestamp.parse(remote.removedAt)),
               notAddedNoticed.insert(itemID).inserted {
                postItemNotice(NotAddedNotice.text, listID: listID)
            }
            serverFields.removeValue(forKey: itemID)
            itemJournal.remove(itemID: itemID)
            queuedUpsertItemIDs.remove(key)
            schedulePersist()
            if let item = existing {
                remotelyDeletedIDs.insert(itemID)
                identifierIndex.removeValue(forKey: item.persistentModelID)
                lastAppliedRemoteHash.removeValue(forKey: itemID)
                item.list?.removeItem(item)
                context.delete(item)
            }
            return true
        }

        let item: ListItem
        if let existing {
            item = existing
        } else {
            item = ListItem(id: itemID, name: remote.name)
            item.list = list
            context.insert(item)
        }
        ItemAttribution.receive(remote, into: item, isNew: existing == nil)

        var incoming = SyncedItemFields(remote, fallback: item)
        // A row without `facts` says nothing about them: the server still holds what it last sent.
        if !remote.sendsFacts, let held = serverFields[itemID] { incoming.facts = held.facts }
        let isQueued = queuedUpsertItemIDs.contains(key)
        let hasUnsentEdits = isQueued || (serverFields[itemID].map { SyncedItemFields(item) != $0 } ?? false)
        let merged: SyncedItemFields
        if let pending = itemJournal.merge(remote: incoming, itemID: itemID) {
            // Include edits made since the last outbound snapshot too.
            merged = pending.merging(localEdits: SyncedItemFields(item), since: serverFields[itemID])
            itemJournal.record(itemID: itemID, listID: listID, fields: merged, baseline: incoming)
        } else if isQueued && serverFields[itemID] == nil {
            // Compatibility with the old ID-only queue: there is no ancestor
            // to merge against, but a queued edit must never be discarded.
            merged = SyncedItemFields(item)
        } else {
            merged = existing == nil ? incoming : incoming.merging(localEdits: SyncedItemFields(item), since: serverFields[itemID])
        }
        merged.apply(to: item)
        serverFields[itemID] = incoming
        itemJournal.remember(incoming, itemID: itemID, listID: listID)
        schedulePersist()

        // Unsent local edits stay dirty so the didSave observer pushes them.
        if !hasUnsentEdits { lastAppliedRemoteHash[itemID] = contentHash(of: item) }
        indexItem(item, listID: listID)

        if pulse {
            recentlyChangedItemIDs.insert(itemID)
            launch { [weak self] in
                try? await Task.sleep(for: .seconds(3))
                guard let self, self.isCurrentOperation else { return }
                _ = self.recentlyChangedItemIDs.remove(itemID)
            }
        }
        return true
    }

    /// `started` is when the row's pull began (nil for a live row); false when the row was passed over (`isOutdated`).
    @discardableResult
    private func applyRemoteList(_ remote: RemoteList, to list: ClearList, since started: Int? = nil) -> Bool {
        let listID = list.id
        if isOutdated(listID, since: started) { return false }

        // Revoked copies remain archived under their original account scope.
        if remote.deletedAt != nil {
            // An owner's own deletion stays theirs; a list another account owns is revoked, a cached owner included.
            if list.shareRole != "owner" || remote.userId.lowercased() != (myUserID ?? "").lowercased() {
                handleRevocation(listID: treeOf[listID] ?? listID)
            }
            return true
        }
        if list.parentListID == nil { noteOwner(remote.userId, of: list) }   // `user_id` moves with a handover

        let incoming = SyncedListMetadata(remote)
        var local = SyncedListMetadata(list)
        // Only the owner shapes a tree (M5 §4.8): anyone else's copy takes the server's shape, always.
        if list.shareRole != "owner" { local = local.adoptingStructure(of: incoming) }
        let wasStop = list.isStop
        let parentBefore = list.parentListID
        let merged = listMetadataJournal.receive(incoming, local: local, listID: listID)
        merged.apply(to: list)
        list.takeRules(from: remote)
        if list.parentListID != parentBefore {
            // Filed when it joined a trip, an everyday list again when it left one.
            TripTreeSync.refile(list, wasStop: wasStop)
            treeOf[listID] = list.rootListID.flatMap { sharedListIDs.contains($0) ? $0 : nil } ?? listID
        }
        schedulePersist()
        // is_pinned / is_archived are personal — deliberately not applied.
        return true
    }

    /// We lost access (removed by owner, or the share was torn down).
    /// Preserve offline data as an archived, read-only account-owned copy.
    /// `listID` is a unit's root: a trip's revocation reaches every stop
    /// (M5 §4.7), which stay filed under it.
    private func handleRevocation(listID: UUID) {
        guard let root = fetchList(listID) else {
            forgetList(listID)
            forgetMoney([listID])
            votes?.forget(listIDs: [listID])
            return
        }
        var tree = unitLists(root)
        // Losing a group takes the lists held only through it (§5.2 Revocation); lists with their own membership stay.
        if root.isGroup { tree += GroupTree.heldOnlyThrough(root.id, in: allLists(), ownMemberships: ownShareListIDs) }
        for list in tree { forgetList(list.id) }
        // Their bills are other people's financial details: off the list, they go (M7 review N8). So do the votes.
        forgetMoney(tree.map(\.id) + [listID])
        votes?.forget(listIDs: tree.map(\.id) + [listID])
        // Access is gone: so are any links this device kept for it.
        for list in tree where !list.isDeleted && list.projectLinksData != nil { list.projectLinksData = nil }
        TripTreeSync.revoke(tree)
    }

    // MARK: - Reconcile (pull)

    /// Overlapping triggers (configure, foreground, reconnect) share one pass,
    /// so the import can't race itself into duplicate lists.
    private func reconcileAllShared() async {
        return await leased {
            // The pass runs in a task that inherits this lease.
            await reconcileAllRunner.run { [self] in
                guard isCurrentOperation else { return }
                await importRemoteSharedLists()
                guard isCurrentOperation else { return }
                removeCloudKitDuplicates()
                rebuildSharedListCache()
                // A tree is reconciled once, through its root (M5 §4.1).
                for listID in sharedRootIDs {
                    await reconcileUnit(listID)
                }
            }
        }
    }

    /// A tree's root pulls its whole tree; any other list (an orphaned stop too) pulls alone.
    func reconcileUnit(_ listID: UUID) async {
        if let list = fetchList(listID), isTreeRoot(list) {
            await reconcileTree(rootID: listID)
            return
        }
        await reconcile(listID: listID)
        // A fresh join learns that the list is a trip from its first pull (the invite carries no layout).
        if let list = fetchList(listID), isTreeRoot(list) { await reconcileTree(rootID: listID) }
        guard isCurrentOperation else { return }
        rebindTreeChannelIfNeeded(listID)   // a list that stopped being a trip binds as a plain list again
    }

    /// Collapses CloudKit-mirrored duplicates of shared rows before the pulls,
    /// so they update the one survivor that `fetchList`/`fetchItem` return.
    private func removeCloudKitDuplicates() {
        guard let context else { return }
        let outcome = SharedCopyDeduplicator.run(in: context, scope: supabase.accountScope,
                                                 currentList: fetchList, currentItem: fetchItem)
        guard !outcome.touchedListIDs.isEmpty else { return }
        // The survivor keeps the id: unindexed rows never reach the delete
        // pass, so no server tombstone is queued for them.
        for id in outcome.deleted { identifierIndex.removeValue(forKey: id) }
        // Two devices can each keep a different row and delete the other's, and
        // CloudKit then removes both. Pulling touched lists in full for a while
        // re-inserts anything lost that way once the deletion lands.
        for listID in outcome.touchedListIDs { pullCursor.forceFullPull(listID, until: Date().addingTimeInterval(3600)) }
        try? context.save()
    }

    /// Pulls shared lists that exist on Supabase but not in SwiftData yet —
    /// lists created on the website, or joined on another device — and
    /// restores a revoked copy whose membership was granted again.
    /// An existing local list stays private unless it is already shared.
    private func importRemoteSharedLists() async {
        return await leased {
            guard isCurrentOperation, supabase.isAuthenticated else { return }
            let fetchedShares = try? await supabase.fetchMyShares()
            let shares = fetchedShares ?? []
            guard isCurrentOperation else { return }
            if let fetchedShares { ownShareListIDs = Set(fetchedShares.compactMap { UUID(uuidString: $0.listId) }) }
            for share in shares {
                guard let listID = UUID(uuidString: share.listId) else { continue }
                if let existing = fetchList(listID), existing.shareRole != "revoked" {
                    // Memberships exist only on a trip's root; its role is every stop's (M5 §4.7).
                    if existing.isSharedRemotely { setTreeShareRole(share.role, of: existing) }
                    // A group's membership reaches every list in it (docs/groups/DESIGN.md D6).
                    if existing.isGroup { await importGroupLists(groupID: listID, groupRole: share.role) }
                    continue
                }
                guard let remote = try? await supabase.fetchRemoteList(listId: share.listId),
                      remote.deletedAt == nil,
                      let remoteID = UUID(uuidString: remote.id) else { continue }
                // joinList or another pass may have created the copy meanwhile.
                guard isCurrentOperation, let context else { return }
                if let existing = fetchList(remoteID) {
                    if existing.shareRole == "revoked" {
                        activateSharedCopy(existing, role: share.role, ownerID: remote.userId, metadata: SyncedListMetadata(remote))
                    }
                    continue
                }

                let list = ClearList(
                    id: remoteID,
                    name: remote.name,
                    emoji: remote.emoji,
                    listType: ListType(rawValue: remote.listType) ?? .general,
                    accentColorHex: remote.accentColorHex
                )
                list.budget = ServerBounds.amount(remote.budget)
                context.insert(list)
                activateSharedCopy(list, role: share.role, ownerID: remote.userId, metadata: SyncedListMetadata(remote))
                list.takeRules(from: remote)
                if remote.layout == GroupLayout.group { await importGroupLists(groupID: remoteID, groupRole: share.role) }
            }
        }
    }

    /// Marks a local copy as a live membership (fresh join, or a revoked copy
    /// joined again), un-archives it so it shows up, and forces a full pull.
    /// The server's metadata replaces the local copy's and becomes the merge
    /// baseline before the next save, so the autosave this mutation triggers
    /// has nothing to send: a stale copy can't be PATCHed over the owner's
    /// list. Items get baselines too, so an edit before the first pull sends
    /// only the edited fields.
    private func activateSharedCopy(_ list: ClearList, role: String, ownerID: String?, metadata: SyncedListMetadata) {
        list.isSharedRemotely = true
        list.sharedAccountScope = supabase.accountScope
        setShareRole(role, of: list)
        list.shareOwnerId = ownerID
        Self.showActivatedCopy(list)
        metadata.apply(to: list)
        list.fitServerBounds()
        listMetadataJournal.adopt(SyncedListMetadata(list), listID: list.id)
        sharedListIDs.insert(list.id)
        if treeOf[list.id] == nil { treeOf[list.id] = list.id }
        seedMissingBaselines(of: list)
        pullCursor.restart(list.id)
        persistQueues()
    }

    /// An activated copy is un-archived so it shows up, except a stop, which stays filed under its trip
    /// (M5 §3.3): it must never land on Home.
    static func showActivatedCopy(_ list: ClearList) {
        list.isArchived = false
        list.archiveReason = nil
        if list.isStop { list.fileUnderTrip() }
    }

    /// Viewers can't write: a downgrade discards unsent edits and re-pulls
    /// instead of retrying them forever. A promotion seeds baselines (the
    /// read-only copy mirrors the server), so the first edit sends only itself.
    private func setShareRole(_ role: String, of list: ClearList) {
        let change = TripTreeSync.setRole(role, of: list)
        if change == .demoted { resetSyncState(of: list.id) }
        if change == .promoted && sharedListIDs.contains(list.id) { seedMissingBaselines(of: list) }
    }

    /// A role on a trip's root is the role on every stop (memberships exist only on the root, M5 §4.7).
    private func setTreeShareRole(_ role: String, of root: ClearList) {
        for list in TripTreeSync.roleTargets(of: root, unit: unitLists(root)) { setShareRole(role, of: list) }
    }

    /// Delta-pull (or full pull on first run) + push of local-only rows.
    private func reconcile(listID: UUID) async {
        let pulled: Bool = await leased {
            guard isCurrentOperation, supabase.isAuthenticated, let list = fetchList(listID), list.isSharedRemotely,
                  list.isVisible(in: supabase.accountScope) else { return false }

            do {
                return try await pullListRow(list, listID: listID)
            } catch {
                return false   // Network failure — realtime/reconnect/foreground will retry.
            }
        }
        if pulled { await pullItems(listID: listID) }
    }

    /// Pulls and applies the list's own row (which also detects revocation: RLS hides the row); false when the list
    /// isn't available any more. A row outdated on arrival (`isOutdated`) is asked for once more, then left to the
    /// next pull.
    private func pullListRow(_ list: ClearList, listID: UUID) async throws -> Bool {
        for _ in 0..<2 {
            let started = beginTreePull()
            let remote = try await supabase.fetchRemoteList(listId: listID.uuidString)
            try requireAvailableList(list, id: listID)
            guard list.isSharedRemotely, list.isVisible(in: supabase.accountScope) else { return false }
            guard let remote else {
                // RLS hides the row: removed, or (an owner) left or replaced on another device.
                handleRevocation(listID: listID)
                return false
            }
            if applyRemoteList(remote, to: list, since: started) { break }
        }
        return true
    }

    /// A tree's pull (M5 §4.4): the root's row (revocation, metadata), then every row below it, whose plan
    /// creates, updates, removes, detaches and uploads stops; then each live list's items, root first.
    private func reconcileTree(rootID: UUID) async {
        let pulled: Bool = await leased {
            guard isCurrentOperation, supabase.isAuthenticated, let root = fetchList(rootID), root.isSharedRemotely,
                  root.isVisible(in: supabase.accountScope) else { return false }
            do {
                guard try await pullListRow(root, listID: rootID) else { return false }
                guard root.shareRole != "revoked", sharedListIDs.contains(rootID) else { return false }
                // Owner: personal lists iCloud brought under this shared root (finding 3) are fetched with the tree.
                let isOwner = root.shareRole == "owner"
                let candidates = isOwner ? readoptCandidates(rootID) : []
                let started = beginTreePull()
                let known = unitLists(root).map(\.id) + candidates.map(\.id)
                let fetched = try await supabase.fetchTree(rootID: rootID, knownIDs: known)
                try requireAvailableList(root, id: rootID)
                guard root.isSharedRemotely, root.shareRole != "revoked", sharedListIDs.contains(rootID) else { return false }
                // Only those the fetch asked about (one that arrived meanwhile waits for the next pull).
                let asked = Set(candidates.map(\.id))
                if isOwner { readopt(readoptCandidates(rootID).filter { asked.contains($0.id) }, rows: fetched.rows, under: root) }
                // A member's absences count only for lists the fetch asked about (S2): one iCloud brought from
                // their other iPhone since was on the server after this snapshot was taken.
                let plan = applyTreePlan(rows: fetched.rows, root: root, complete: fetched.complete, since: started,
                                         asked: Set(known))
                if !plan.upload.isEmpty { await uploadTreeLists(plan.upload, rootID: rootID) }
                return true
            } catch {
                return false   // A network failure stops here: realtime, reconnect and foreground retry.
            }
        }
        guard pulled else { return }
        for list in liveTreeIDs(rootID) {
            guard isCurrentOperation else { return }
            await pullItems(listID: list)
        }
    }

    /// Applies a tree pull's plan (`TripTreeSync.plan`) and returns it (its `upload` is the caller's: owner,
    /// complete pulls). `since` is the generation the pull's fetch began at (nil for a realtime row): lists
    /// with an event after it are newer than the snapshot. `asked` is the lists the fetch asked about.
    @discardableResult
    private func applyTreePlan(rows: [RemoteList], root: ClearList, complete: Bool, since started: Int? = nil,
                               asked: Set<UUID>? = nil) -> TreePlan {
        guard let context else { return TreePlan() }
        let rootID = root.id
        let plan = TripTreeSync.plan(rootID: rootID, remote: rows, local: unitLists(root),
                                     hasBaseline: { self.listMetadataJournal.hasServerBaseline($0) },
                                     isOwner: root.shareRole == "owner", complete: complete,
                                     changedDuringPull: started.map(treeChanges(since:)) ?? [], asked: asked)
        guard !plan.isEmpty else { return plan }
        // Deletion wins (§4.8): a removed stop's unsent edits and queued item edits go with it.
        for id in plan.remove { deleteLocalList(id) }
        for id in plan.detach {
            guard let list = fetchList(id) else { continue }
            forgetList(id)
            treeOf.removeValue(forKey: id)
            listDeleteQueue.remove(listID: id.uuidString)
            noteTreeEvent(id)
            detachLocally([list])
        }
        for remote in plan.create { adopt(remote, existing: nil, under: root) }
        for update in plan.update {
            guard let list = fetchList(update.local) else { continue }
            switch TripTreeSync.updateAction(for: list, root: root, isTracked: sharedListIDs.contains(list.id)) {
            case .adopt: adopt(update.remote, existing: list, under: root)
            case .merge: applyRemoteList(update.remote, to: list, since: started)
            }
        }
        persistQueues()
        try? context.save()
        rebindTreeChannelIfNeeded(rootID)
        return plan
    }

    /// A stop of the tree this device doesn't sync yet (§4.4 `create`), or a copy taken anew
    /// (`TripTreeSync.adoptRemote`): the server's copy is its baseline, and its items come with its first
    /// (full) pull.
    private func adopt(_ remote: RemoteList, existing: ClearList?, under root: ClearList) {
        guard let context, let id = UUID(uuidString: remote.id),
              let list = TripTreeSync.adoptRemote(remote, existing: existing ?? fetchList(id), under: root, in: context) else { return }
        listMetadataJournal.adopt(SyncedListMetadata(list), listID: id)
        sharedListIDs.insert(id)
        treeOf[id] = root.id
        pendingTreeUploads.remove(id.uuidString.lowercased())
        noteTreeEvent(id)
        indexItems(of: list)
        seedMissingBaselines(of: list)
        pullCursor.restart(id)
    }

    /// Deletes a stop the tree plan removed: no server writes (the server already has it) and no item
    /// tombstones (its items' deletes reach `handleDidSave` with the list forgotten).
    private func deleteLocalList(_ id: UUID) {
        guard let context, let list = fetchList(id) else { return }
        forgetList(id)
        treeOf.removeValue(forKey: id)
        listDeleteQueue.remove(listID: id.uuidString)
        noteTreeEvent(id)
        context.delete(list)
    }

    /// Personal lists of this account under `rootID` (a shared trip this device owns) that iCloud brought after
    /// the share (`TripTreeSync.readoptCandidates`).
    private func readoptCandidates(_ rootID: UUID) -> [ClearList] {
        guard let context else { return [] }
        let root: UUID? = rootID
        let descriptor = FetchDescriptor<ClearList>(predicate: #Predicate<ClearList> { $0.isSharedRemotely == false && $0.rootListID == root })
        return TripTreeSync.readoptCandidates(rootID: rootID, in: (try? context.fetch(descriptor)) ?? [], scope: supabase.accountScope)
    }

    /// The candidates join the shared tree (`TripTreeSync.readopt`): new ids for those the pull shows tombstoned
    /// (the share's clean-up tombstoned what this device didn't have), the root's sharing, and this device's
    /// intent, so the pull's `upload` sends them whatever their rows say.
    private func readopt(_ candidates: [ClearList], rows: [RemoteList], under root: ClearList) {
        guard !candidates.isEmpty else { return }
        let ids = Set(candidates.map(\.id))
        let tombstoned = Set(rows.filter { $0.deletedAt != nil }.compactMap { UUID(uuidString: $0.id) }).intersection(ids)
        TripTreeSync.readopt(candidates, tombstoned: tombstoned, under: root)
        for list in candidates {
            treeOf[list.id] = root.id
            pendingTreeUploads.insert(list.id.uuidString.lowercased())
            indexItems(of: list)
        }
        persistQueues()
        try? context?.save()
    }

    /// Whether `list` is pulled as a tree: a top-level trip, or a top-level list with synced children.
    private func isTreeRoot(_ list: ClearList) -> Bool {
        list.parentListID == nil && (list.isItinerary || treeOf.contains { $0.value == list.id && $0.key != list.id })
    }

    /// This account's synced copies of `rootID`'s tree on this device (`TripTreeSync.unit`): the root first
    /// (when it's here), then its stops by depth, then those whose parent isn't here. Revoked copies included.
    private func treeLists(_ rootID: UUID) -> [ClearList] {
        guard let context else { return [] }
        let descriptor = FetchDescriptor<ClearList>(predicate: #Predicate<ClearList> { $0.isSharedRemotely == true })
        let synced = ((try? context.fetch(descriptor)) ?? []).filter { $0.sharedAccountScope == supabase.accountScope }
        return TripTreeSync.unit(rootID: rootID, in: synced)
    }

    /// A lifecycle unit's lists: `root` and its synced stops by depth (just `root` outside a tree).
    private func unitLists(_ root: ClearList) -> [ClearList] {
        [root] + treeLists(root.id).filter { $0.id != root.id }
    }

    /// The live (not revoked) list ids of a unit, root first: what its channel binds and pulls.
    private func liveTreeIDs(_ rootID: UUID) -> [UUID] {
        guard let root = fetchList(rootID) else { return [rootID] }
        return [rootID] + unitLists(root).dropFirst().filter { $0.shareRole != "revoked" && !$0.isDeleted }.map(\.id)
    }

    /// One list's item delta pull (or full pull on first run) + push of local-only rows. Rows passed over
    /// (`isOutdated`) are asked for once more at once: they may also hold another member's change. The cursor stays
    /// before them, so whatever is still passed over comes with the next pull.
    private func pullItems(listID: UUID) async {
        if await pullItemsOnce(listID: listID) { _ = await pullItemsOnce(listID: listID) }
    }

    /// One item pull; true when it passed rows over.
    private func pullItemsOnce(listID: UUID) async -> Bool {
        return await leased {
            guard isCurrentOperation, supabase.isAuthenticated, let list = fetchList(listID), list.isSharedRemotely,
                  list.isVisible(in: supabase.accountScope), list.shareRole != "revoked",
                  sharedListIDs.contains(listID) else { return false }

            let cursor = pullCursor
            let lastSync = cursor.lastSync(for: listID)
            let since = cursor.pullStart(for: listID)
            let started = beginTreePull()
            do {
                let remoteItems = try await supabase.fetchRemoteListItems(listId: listID.uuidString, since: since)
                try requireAvailableList(list, id: listID)
                guard list.isSharedRemotely, list.isVisible(in: supabase.accountScope),
                      list.shareRole != "revoked", sharedListIDs.contains(listID) else { return false }
                // The cursor only ever moves to a server timestamp this pull
                // received; an empty first pull stays a full pull next time.
                // A full pull inserts every live row missing locally.
                var applied: [Date] = []
                var passedOver: Date?
                let prefetched = prefetchItems(for: remoteItems)
                for remote in remoteItems {
                    let stamp = SupabaseTimestamp.parse(remote.updatedAt)
                    if applyRemoteItem(remote, to: list, pulse: false, since: started, prefetched: prefetched) {
                        if let stamp { applied.append(stamp) }
                    } else {
                        passedOver = min(passedOver ?? .distantFuture, stamp ?? .distantPast)
                    }
                }
                let newest = applied.filter { $0 < passedOver ?? .distantFuture }.max()
                if let passedOver, let lastSync, lastSync >= passedOver {
                    cursor.restart(listID)   // A forced full pull's row, from before the cursor.
                } else if let newest, newest > lastSync ?? .distantPast {
                    cursor.advance(listID, to: newest)
                }

                // First pull: anything local that the server doesn't know about yet
                // (created offline / pre-share) gets pushed.
                if lastSync == nil && !list.isSharedViewer {
                    let remoteIDs = Set(remoteItems.compactMap { UUID(uuidString: $0.id) })
                    // One that reached the server after the pull began isn't unknown to it.
                    for item in list.items where !remoteIDs.contains(item.id) && !isOutdated(item.id, since: started) {
                        // A complete pull without the row: any baseline is a
                        // seeded assumption, and the push must be an insert.
                        if itemPushCoordinator.sentFields[item.id] == nil {
                            serverFields.removeValue(forKey: item.id)
                            itemJournal.forgetBaseline(itemID: item.id)
                        }
                        pushItem(item, listID: listID)
                    }
                }
                return passedOver != nil
            } catch {
                return false   // Network failure — realtime/reconnect/foreground will retry.
            }
        }
    }

    private var pullCursor: SharedPullCursor {
        SharedPullCursor(defaults: .standard, scope: configuredLease?.scope ?? "guest")
    }

    // MARK: - Shopping now

    /// Shopping mode on a shared list shows "James is shopping now" to everyone else on it.
    func setShopping(_ shopping: Bool, listID: UUID) {
        guard shopping != shoppingListIDs.contains(listID) else { return }
        if shopping { shoppingListIDs.insert(listID) } else { shoppingListIDs.remove(listID) }
        guard subscribedLists.contains(listID) else { return }
        realtime.updatePresence(realtime.channel(topic: "realtime:coop:\(listID.uuidString.lowercased())"),
                                payload: presencePayload(for: listID))
    }

    private func presencePayload(for listID: UUID) -> [String: Any] {
        var payload: [String: Any] = ["name": myName, "shopping": shoppingListIDs.contains(listID)]
        if let uid = myUserID { payload["user_id"] = uid }
        return payload
    }

    // MARK: - Members & Activity

    /// Throws when the member list couldn't be fetched, so the share sheet can
    /// offer a retry; background callers ignore the error.
    func refreshMembers(listID: UUID) async throws {
        // A stop's members are its trip's (memberships exist only on the root): never read a stop's own.
        let listID = treeOf[listID] ?? listID
        return try await leased {
            guard isCurrentOperation, supabase.isAuthenticated else { return }
            if membershipAvailable == true {
                do {
                    let state = try MembersState.decode(try await membershipRPC(MembershipWire.listMembersPath, MembershipWire.listBody(listID)))
                    guard isCurrentOperation else { return }
                    // The RPC doesn't carry each member's mute: the memberships' rows do.
                    let rows = try? await supabase.fetchListMembers(listId: listID.uuidString)
                    guard isCurrentOperation else { return }
                    let muted = rows.map { Dictionary($0.compactMap { row in row.alertsMuted.map { (row.userId.lowercased(), $0) } },
                                                      uniquingKeysWith: { first, _ in first }) }
                    applyMembersState(state, listID: listID, alertsMuted: muted)
                } catch let failure as MembershipRPCFailure {
                    guard isCurrentOperation else { return }
                    // Not on it any more (a removal, or the owner leaving on another device): the revocation path.
                    if failure.refusal == .forbidden || failure.refusal == .deleted, let list = fetchList(listID),
                       list.isSharedRemotely, list.shareRole != "revoked" {
                        handleRevocation(listID: listID)
                    }
                    if !(failure.refusal == .forbidden || failure.refusal == .deleted) {
                        throw SupabaseError.httpError(statusCode: failure.status, message: "HTTP \(failure.status)")
                    }
                }
                return
            }
            let members = try await supabase.fetchListMembers(listId: listID.uuidString)
            guard isCurrentOperation else { return }
            membersByList[listID] = members

            guard let mine = myUserID?.lowercased(), let list = fetchList(listID),
                  list.isSharedRemotely, list.shareRole != "revoked" else { return }
            let ownerID = members.first { $0.role == "owner" }?.userId
            if let own = members.first(where: { $0.userId.lowercased() == mine }) {
                // The owner changed our role: apply it now, not at the next
                // foreground (a demoted editor would keep queuing refused writes).
                applyOwnRole(own.role, of: list, ownerID: ownerID)
            } else if let groupID = list.groupID, !ownShareListIDs.contains(listID),
                      let group = fetchList(groupID), group.isSharedRemotely, group.shareRole != "revoked" {
                // Held only through its group (§3.7): there is no row of our own on the list to lose. The group's
                // pull lets go of the list once it is deleted or taken out.
                return
            } else if list.shareRole != "owner" {
                // Our own row vanished and we're not the owner: we've been removed.
                handleRevocation(listID: listID)
            } else {
                // A cached owner whose membership is gone has left (or been replaced) on another device, unless the
                // list's own row still names this account (a legacy list without an owner row).
                let named: Bool
                do { named = try await supabase.fetchRemoteList(listId: listID.uuidString)?.userId.lowercased() == mine }
                catch { return }   // inconclusive: the next refresh decides
                guard isCurrentOperation, !named, list.shareRole == "owner" else { return }
                handleRevocation(listID: listID)
            }
        }
    }

    func refreshActivity(listID: UUID) async {
        let listID = treeOf[listID] ?? listID   // a trip's feed is its root's
        return await leased {
            guard isCurrentOperation, supabase.isAuthenticated else { return }
            // A trip's feed is every list of its tree (M5 §4.9).
            let ids = liveTreeIDs(listID)
            let fetched: [ListActivityRow]?
            if ids.count > 1 {
                fetched = try? await supabase.fetchActivity(listIDs: ids)
            } else {
                fetched = try? await supabase.fetchActivity(listId: listID.uuidString)
            }
            guard let rows = fetched, isCurrentOperation else { return }
            activityByList[listID] = rows.compactMap { activityEntry(from: $0) }
        }
    }

    func activityEntry(from row: ListActivityRow) -> ActivityEntry? {
        let kind: ActivityEntry.Kind
        let emoji = row.itemEmoji ?? "📦"
        let name  = row.itemName ?? ""
        switch row.action {
        case "added":     kind = .addedItem(emoji: emoji, name: name)
        case "checked":   kind = .checkedItem(emoji: emoji, name: name)
        case "unchecked": kind = .uncheckedItem(emoji: emoji, name: name)
        case "deleted":   kind = .deletedItem(emoji: emoji, name: name)
        case "claimed":   kind = .claimedItem(emoji: emoji, name: name)
        case "assigned":  kind = .assignedItem(emoji: emoji, name: name, to: row.targetName ?? "someone")
        case "unassigned": kind = .unassignedItem(emoji: emoji, name: name)
        case "joined":    kind = .joined
        case "left":      kind = .left
        case "admin_added":   kind = .adminAdded(target: row.targetName ?? "someone")
        case "admin_removed": kind = .adminRemoved(target: row.targetName ?? "someone")
        case "owner_changed": kind = .ownerChanged(target: row.targetName ?? "someone")
        case "became_owner":  kind = .becameOwner
        case "cleared":       kind = .cleared(count: max(1, row.itemCount ?? 1))
        case "restored":      kind = .restoredItem(emoji: emoji, name: name)
        case "rules_changed": kind = .rulesChanged
        case "tick_confirmed": kind = .ticksApproved(count: max(1, row.itemCount ?? 1))
        case "tick_rejected":  kind = .ticksRejected(count: max(1, row.itemCount ?? 1))
        case "history_emptied": kind = .historyEmptied
        default:          return nil
        }
        return ActivityEntry(
            collaboratorName: row.userName,
            kind: kind,
            timestamp: SupabaseTimestamp.parse(row.createdAt) ?? Date()
        )
    }

    // MARK: - Offline queues

    private func enqueueDelete(_ delete: QueuedDelete) {
        if let itemID = UUID(uuidString: delete.itemID), let listID = UUID(uuidString: delete.listID) {
            itemJournal.recordDeletion(itemID: itemID, listID: listID)
            queuedUpsertItemIDs.remove(delete.itemID)
            pendingPushItemIDs.remove(itemID)
            serverFields.removeValue(forKey: itemID)
        }
        if !queuedDeletes.contains(delete) { queuedDeletes.append(delete) }
    }

    private func acknowledgeDelete(_ delete: QueuedDelete) {
        queuedDeletes.removeAll { $0 == delete }
        if let itemID = UUID(uuidString: delete.itemID) {
            itemJournal.acknowledgeDeletion(itemID: itemID)
            noteTreeEvent(itemID)
        }
        schedulePersist()
    }

    private func sendQueuedDelete(_ delete: QueuedDelete) async {
        return await leased {
            guard isCurrentOperation, supabase.isAuthenticated, let itemID = UUID(uuidString: delete.itemID),
                  deletesInFlight.insert(delete.itemID).inserted else { return }
            defer { if isCurrentOperation { deletesInFlight.remove(delete.itemID) } }
            // An insert must finish before DELETE: otherwise a zero-row PATCH
            // could be acknowledged before the late insert recreates the item.
            await itemPushCoordinator.waitUntilIdle(itemID: itemID)
            guard isCurrentOperation, queuedDeletes.contains(delete) else { return }
            do {
                switch try await supabase.softDeleteListItemOutcome(id: delete.itemID) {
                case .deleted:
                    acknowledgeDelete(delete)
                case .refused:
                    // The server kept the item (D22): drop the tombstone, no retry, and bring the row back.
                    acknowledgeDelete(delete)
                    if let listID = UUID(uuidString: delete.listID) {
                        pullCursor.restart(listID)
                        postItemNotice(ItemRules.deleteRefusal, listID: listID)
                        await pullItems(listID: listID)
                    }
                case .noRow:
                    try await resolveUnappliedDelete(delete)
                }
            } catch { /* Keep the durable tombstone for the next retry. */ }
        }
    }

    /// The PATCH changed no row. Nothing to delete when no live row is
    /// readable (never uploaded, already deleted, access lost). A live row we
    /// couldn't change means we may no longer edit: keep the tombstone and
    /// refresh our role; a demotion's reset drops it and the full pull
    /// restores the item.
    private func resolveUnappliedDelete(_ delete: QueuedDelete) async throws {
        let isLive = try await supabase.fetchRemoteItemIsLive(id: delete.itemID)
        guard isCurrentOperation, queuedDeletes.contains(delete) else { return }
        guard isLive == true else {
            acknowledgeDelete(delete)
            return
        }
        if let listID = UUID(uuidString: delete.listID) { try await refreshMembers(listID: listID) }
    }

    private func enqueueUpsert(_ itemID: UUID) {
        queuedUpsertItemIDs.append(itemID.uuidString)
    }

    private func flushQueues() async {
        return await leased {
            guard isCurrentOperation, supabase.isAuthenticated else { return }

            await queueUnsentUniversal()

            for key in Array(listMetadataJournal.pending.keys) {
                guard isCurrentOperation else { return }
                if let listID = UUID(uuidString: key) { await sendListMetadata(listID: listID) }
            }

            // Stop deletes before item deletes (M5 §4.6): the server tombstones a deleted stop's plans.
            for delete in listDeleteQueue.listDeletes {
                guard isCurrentOperation else { return }
                await sendQueuedListDelete(delete)
            }

            for delete in queuedDeletes {
                guard isCurrentOperation else { return }
                await sendQueuedDelete(delete)
            }

            for idString in queuedUpsertItemIDs.ordered {
                guard isCurrentOperation else { return }
                guard queuedUpsertItemIDs.contains(idString), let itemID = UUID(uuidString: idString) else { continue }
                guard let item = fetchItem(itemID), let list = item.list, list.isSharedRemotely, list.isVisible(in: supabase.accountScope) else {
                    queuedUpsertItemIDs.remove(idString)
                    itemJournal.remove(itemID: itemID)
                    continue
                }
                guard !list.isSharedViewer else {
                    resetSyncState(of: list.id)
                    continue
                }
                if itemJournal.entries[idString] == nil {
                    itemJournal.record(itemID: itemID, listID: list.id, fields: outgoingFields(item), baseline: serverFields[itemID])
                    persistQueues()
                }
                await sendQueuedItem(itemID)
            }

            schedulePersist()

            // Votes go after the plans they're for (M9c §A4.5): one cast on a plan that was still uploading goes now.
            guard isCurrentOperation else { return }
            await votes?.flush()
        }
    }

    /// Item details and a list's purpose written before the server was seen to have their columns (20270101100000) went
    /// nowhere, and nothing else would send them until the next edit: queued here once the server has them.
    private func queueUnsentUniversal() async {
        let lists = sharedListIDs.compactMap { fetchList($0) }
            .filter { $0.isSharedRemotely && !$0.isSharedViewer && $0.isVisible(in: supabase.accountScope) }
        let waiting = lists.flatMap { list in list.items.compactMap { item -> (UUID, UUID)? in
            guard item.factsJSON?.isEmpty == false, let sent = serverFields[item.id], sent.facts == nil else { return nil }
            return (item.id, list.id)
        } }
        let purposes = lists.filter {
            $0.purpose?.isEmpty == false && listMetadataJournal.acknowledged[$0.id.uuidString]?.purpose?.isEmpty != false
        }
        guard !waiting.isEmpty || !purposes.isEmpty else { return }
        // A pull only names the columns when a row has changed, so they are asked for.
        if !UniversalColumns.live { await supabase.probeUniversalColumns() }
        guard UniversalColumns.live, isCurrentOperation else { return }
        for (itemID, listID) in waiting where !queuedUpsertItemIDs.contains(itemID.uuidString) {
            guard let item = fetchItem(itemID), ItemFactsWire.shared(item.factsJSON) != nil else { continue }
            itemJournal.record(itemID: itemID, listID: listID, fields: outgoingFields(item), baseline: serverFields[itemID])
            enqueueUpsert(itemID)
        }
        for list in purposes { listMetadataJournal.record(outgoingMetadata(list), listID: list.id) }
        persistQueues()
    }

    /// Writes the queues now: callers are about to start I/O (or reset state)
    /// and must not lose the journal to a crash. A superseded operation writes
    /// nothing, so it can't absorb the current account's pending write.
    private func persistQueues() {
        guard isCurrentOperation else { return }
        queueWriter.now()
    }

    /// Bookkeeping that isn't followed by I/O (pull results, acknowledgements)
    /// is written once per main-queue turn, however many rows it touched.
    private func schedulePersist() {
        queueWriter.request()
    }

    /// Journal numbers are finite by construction (`ServerBounds`), so one
    /// bad value can't make a whole journal unencodable.
    private func writeQueues() {
        guard isCurrentOperation else { return }
        persist(queuedDeletes, forKey: deletesQueueKey)
        UserDefaults.standard.set(queuedUpsertItemIDs.ordered, forKey: upsertsQueueKey)
        persist(itemJournal, forKey: itemJournalKey)
        persist(listMetadataJournal, forKey: listMetadataJournalKey)
        persist(listDeleteQueue, forKey: listDeletesQueueKey)
        UserDefaults.standard.set(pendingTreeUploads.sorted(), forKey: treeUploadsKey)
    }

    private func persist<Value: Encodable>(_ value: Value, forKey key: String) {
        do {
            UserDefaults.standard.set(try Self.jsonEncoder.encode(value), forKey: key)
        } catch {
            #if DEBUG
            print("SharedListSyncEngine: \(key) not persisted: \(error)")
            #endif
        }
    }

    private func loadQueues() {
        let defaults = UserDefaults.standard
        if let data = defaults.data(forKey: listMetadataJournalKey),
           let journal = try? Self.jsonDecoder.decode(ListMetadataJournal.self, from: data) {
            listMetadataJournal = journal
            for (key, entry) in journal.pending {
                if let id = UUID(uuidString: key), let list = fetchList(id), list.isSharedRemotely && list.isVisible(in: supabase.accountScope) {
                    // The list keeps its own shape: an entry from before M5 has none, and must not flatten a
                    // trip another device made meanwhile (the next pull brings the server's).
                    entry.fields.adoptingStructure(of: SyncedListMetadata(list)).apply(to: list)
                }
            }
        }
        if let data = defaults.data(forKey: listDeletesQueueKey),
           let queue = try? Self.jsonDecoder.decode(ListDeleteQueue.self, from: data) {
            listDeleteQueue = queue
        }
        // Older stores have no such key: no intents.
        pendingTreeUploads = Set((defaults.stringArray(forKey: treeUploadsKey) ?? []).map { $0.lowercased() })
        if let data = defaults.data(forKey: deletesQueueKey),
           let deletes = try? Self.jsonDecoder.decode([QueuedDelete].self, from: data) {
            queuedDeletes = deletes
        }
        queuedUpsertItemIDs = QueuedItemIDs(defaults.stringArray(forKey: upsertsQueueKey) ?? [])
        if let data = defaults.data(forKey: itemJournalKey),
           let journal = try? Self.jsonDecoder.decode(OfflineItemJournal.self, from: data) {
            itemJournal = journal
            for (itemID, listID) in journal.deletions {
                let delete = QueuedDelete(itemID: itemID, listID: listID.uuidString)
                if !queuedDeletes.contains(delete) { queuedDeletes.append(delete) }
                queuedUpsertItemIDs.remove(itemID)
            }
            for (key, baseline) in journal.acknowledged {
                if let itemID = UUID(uuidString: key) { serverFields[itemID] = baseline.fields }
            }
            for (idString, entry) in journal.entries {
                guard let itemID = UUID(uuidString: idString),
                      !deletingItemIDs.contains(idString),
                      let list = fetchList(entry.listID), list.isSharedRemotely, list.isVisible(in: supabase.accountScope) else { continue }
                let item: ListItem
                if let existing = fetchItem(itemID) {
                    guard existing.list?.id == entry.listID else { continue }
                    item = existing
                } else {
                    item = ListItem(id: itemID, name: entry.fields.name)
                    item.list = list
                    context?.insert(item)
                }
                entry.fields.apply(to: item)
                serverFields[itemID] = entry.baseline
                queuedUpsertItemIDs.append(idString)
            }
        }
    }

    // MARK: - Outgoing snapshots

    /// Journal snapshot of an item, after bringing it within server bounds.
    private func outgoingFields(_ item: ListItem) -> SyncedItemFields {
        item.fitServerBounds()
        return SyncedItemFields(item)
    }

    private func outgoingMetadata(_ list: ClearList) -> SyncedListMetadata {
        list.fitServerBounds()
        return SyncedListMetadata(list)
    }

    // MARK: - Lookups & bookkeeping

    private func fetchList(_ listID: UUID) -> ClearList? {
        guard let context else { return nil }
        let descriptor = FetchDescriptor<ClearList>(
            predicate: #Predicate<ClearList> { $0.id == listID }
        )
        let matches = (try? context.fetch(descriptor)) ?? []
        return matches.first { $0.isSharedRemotely && $0.sharedAccountScope == supabase.accountScope }
            ?? matches.first { !$0.isSharedRemotely && $0.backupAccountScope == supabase.accountScope }
    }

    private func fetchItem(_ itemID: UUID) -> ListItem? {
        guard let context else { return nil }
        let descriptor = FetchDescriptor<ListItem>(
            predicate: #Predicate<ListItem> { $0.id == itemID }
        )
        return (try? context.fetch(descriptor))?.first(where: isSyncedCopy)
    }

    /// Of the copies of an item id, the one the engine syncs: on a shared list of this account.
    private func isSyncedCopy(_ item: ListItem) -> Bool {
        item.list?.isSharedRemotely == true && item.list?.sharedAccountScope == supabase.accountScope
    }

    /// A pull's local copies of its rows, found with one fetch instead of one
    /// `fetchItem` per row. Each id is answered once. A repeated row (whose first
    /// pass may have inserted or deleted a copy) and an id with several synced
    /// copies (which one `fetchItem` finds first is the fetch's order) go back to
    /// `fetchItem`, so every row gets exactly the copy it would have.
    private final class PrefetchedItems {
        private var copies: [UUID: ListItem?]

        init(_ copies: [UUID: ListItem?]) { self.copies = copies }

        /// The copy, or nil for none, when known; nil when the caller must fetch.
        func take(_ itemID: UUID) -> ListItem?? { copies.removeValue(forKey: itemID) }
    }

    /// `fetchItem` for every row of a pull, in one fetch (see `PrefetchedItems`).
    private func prefetchItems(for remoteItems: [RemoteListItem]) -> PrefetchedItems {
        let ids = Array(Set(remoteItems.compactMap { UUID(uuidString: $0.id) }))
        guard let context, !ids.isEmpty,
              let fetched = try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate<ListItem> { ids.contains($0.id) }))
        else { return PrefetchedItems([:]) }
        let synced = Dictionary(grouping: fetched.filter(isSyncedCopy), by: \.id)
        var copies: [UUID: ListItem?] = [:]
        for id in ids {
            let found = synced[id] ?? []
            if found.count < 2 { copies.updateValue(found.first, forKey: id) }
        }
        return PrefetchedItems(copies)
    }

    /// Lists that start being tracked here (first configure, or shared lists
    /// that reached this device through iCloud meanwhile) get baselines.
    private func rebuildSharedListCache() {
        guard let context else { return }
        let descriptor = FetchDescriptor<ClearList>(
            predicate: #Predicate<ClearList> { $0.isSharedRemotely == true }
        )
        let lists = ((try? context.fetch(descriptor)) ?? []).filter { $0.isVisible(in: supabase.accountScope) && $0.shareRole != "revoked" }
        let previous = sharedListIDs
        sharedListIDs = Set(lists.map(\.id))
        // Trees (M5 §4.1): a stop whose trip is a synced copy here belongs to the trip's unit; anything else
        // (a plain list, a trip, an orphaned stop) is its own.
        let ids = sharedListIDs
        treeOf = Dictionary(lists.map { list in
            (list.id, list.rootListID.flatMap { list.parentListID != nil && ids.contains($0) ? $0 : nil } ?? list.id)
        }, uniquingKeysWith: { first, _ in first })
        sharedRootIDs = Set(treeOf.values)
        for list in lists { indexItems(of: list) }
        // Through fetchList: of CloudKit duplicates, the copy the engine syncs.
        for listID in sharedListIDs.subtracting(previous) {
            if let list = fetchList(listID) { seedMissingBaselines(of: list) }
        }
    }

    /// A shared list or item without a baseline would send all of its fields
    /// with its next edit, reverting collaborators' changes with stale values.
    /// Assume the local copy is what the server last held so only later edits
    /// are sent, and force a full pull, which then takes the server's value
    /// for every field not edited since. Rows with a known pending edit keep
    /// their own state.
    private func seedMissingBaselines(of list: ClearList) {
        guard list.shareRole != "revoked" else { return }
        let listID = list.id
        listMetadataJournal.seedMissingBaseline(SyncedListMetadata(list), listID: listID)
        var requiresFullPull = false
        for item in list.items {
            let fields = SyncedItemFields(item)
            let key = item.id.uuidString
            let pending = queuedUpsertItemIDs.contains(key) || deletingItemIDs.contains(key)
            if itemJournal.seedMissingBaseline(fields, itemID: item.id, listID: listID,
                                               hasLegacyPendingEdit: pending) {
                serverFields[item.id] = fields
                requiresFullPull = true
            }
        }
        if requiresFullPull { pullCursor.restart(listID) }
        schedulePersist()
    }

    private func indexItems(of list: ClearList) {
        for item in list.items { indexItem(item, listID: list.id) }
    }

    private func indexItem(_ item: ListItem, listID: UUID) {
        identifierIndex[item.persistentModelID] = (item.id, listID)
    }

    /// Stops syncing a list entirely: closes its channel regardless of
    /// presenters and drops every piece of sync state. Its bills go too (memory, cache file and outbox; seams
    /// review S4): every caller abandons the id (leave, Stop Sharing, delete, a stop removed, moved out or
    /// detached, a re-id for upload, revocation), so they're other people's details it no longer shows.
    private func forgetList(_ listID: UUID) {
        bills?.forget(listIDs: [listID])
        votes?.forget(listIDs: [listID])
        subscriberCounts.forget(listID)
        closeChannel(listID)
        sharedListIDs.remove(listID)
        membersByList.removeValue(forKey: listID)
        activityByList.removeValue(forKey: listID)
        resetSyncState(of: listID)
        pullCursor.forget(listID)
        pendingTreeUploads.remove(listID.uuidString.lowercased())
        projectLinks.forget(listID)
    }

    /// Drops unsent edits, queued deletes, baselines and the pull cursor, so
    /// the next (full) pull takes the server's copy wholesale.
    private func resetSyncState(of listID: UUID) {
        listMetadataJournal.remove(listID: listID)
        pullCursor.restart(listID)
        queuedDeletes.removeAll { $0.listID == listID.uuidString }
        let items = fetchList(listID)?.items ?? []
        let queued = Set(items.map(\.id.uuidString) + itemJournal.entries.filter { $0.value.listID == listID }.map(\.key))
        queuedUpsertItemIDs.remove(queued)
        for item in items { serverFields.removeValue(forKey: item.id) }
        itemJournal.remove(listID: listID)
        schedulePersist()
    }

    /// Pushes only the fields that changed since the server's last known state,
    /// so two people editing different fields of one item don't overwrite each
    /// other. Items the server hasn't seen yet get a full upsert.
    private struct OutboundItem {
        let itemID: UUID
        let fields: SyncedItemFields
        let fullBody: [String: Any]
    }

    /// Snapshot of an item the first share uploads, taken synchronously: the
    /// model may be deleted mid-request. Its row is still the owner's alone.
    private func outbound(_ item: ListItem, listID: UUID) -> OutboundItem {
        OutboundItem(itemID: item.id, fields: SyncedItemFields(item),
                     fullBody: ItemAttribution.firstPushRow(item, listID: listID, userID: myUserID,
                                                            adderName: myDisplayNameIfLoaded, soleWriter: true))
    }

    private func send(_ out: OutboundItem, baseline: SyncedItemFields?) async throws {
        return try await validatedLease {
            guard let base = baseline else {
                try await supabase.upsertListItemRows([out.fullBody])
                serverFields[out.itemID] = out.fields
                noteTreeEvent(out.itemID)
                return
            }
            let patch = out.fields.changes(since: base)
            guard !patch.isEmpty else { return }
            let (matched, stored) = try await supabase.patchListItemRowReadingTick(id: out.itemID.uuidString, fields: patch)
            if !matched {
                try await supabase.upsertListItemRows([out.fullBody])
            }
            serverFields[out.itemID] = out.fields
            noteTreeEvent(out.itemID)
            if matched, let stored {
                takeStoredTick(stored, sent: out.fields, itemID: out.itemID)
            } else if matched, let item = fetchItem(out.itemID), item.tickAsked == true {
                // A server that doesn't know about approvals took the tick as sent.
                item.tickAsked = nil
                if !item.isChecked { item.isChecked = true }
                item.tickPendingBy = nil; item.tickPendingAt = nil; item.tickPendingName = nil
            }
        }
    }

    /// The server's answer to a tick (docs/groups/DESIGN.md §4 §5.3): what it stored wins. A tick made pending leaves
    /// the item unticked with "Waiting for approval"; a tick, untick or cross-out the rules refused snaps back.
    private func takeStoredTick(_ stored: SupabaseManager.StoredTick, sent: SyncedItemFields, itemID: UUID) {
        guard let item = fetchItem(itemID), let list = item.list, isCurrentOperation else { return }
        let me = myUserID?.lowercased()
        let reply = TickReply.classify(sentChecked: sent.isChecked, storedChecked: stored.isChecked, pendingBy: stored.pendingBy, me: me)
        let pendingMine = reply == .pending
        // The server has answered the tick this device showed as waiting.
        let asked = item.tickAsked == true
        if asked { item.tickAsked = nil }
        guard reply != .matches else {
            if asked, stored.isChecked, !item.isChecked {
                item.isChecked = true
                item.tickPendingBy = nil; item.tickPendingAt = nil; item.tickPendingName = nil
                serverFields[itemID] = SyncedItemFields(item)
                lastAppliedRemoteHash[itemID] = contentHash(of: item)
                schedulePersist()
            }
            return
        }
        if stored.isChecked {
            // Refused untick: still ticked.
            if !item.isChecked { item.isChecked = true }
        } else {
            if item.isChecked { item.isChecked = false }
            if item.checkedBy != nil { item.checkedBy = nil }
            if item.checkedAt != nil { item.checkedAt = nil }
        }
        let by = stored.isChecked ? nil : stored.pendingBy
        if item.tickPendingBy != by { item.tickPendingBy = by }
        let at = by == nil ? nil : SupabaseTimestamp.parse(stored.pendingAt)
        if item.tickPendingAt != at { item.tickPendingAt = at }
        let name = by == nil ? nil : stored.pendingName
        if item.tickPendingName != name { item.tickPendingName = name }
        // The stored state is the new baseline, so the correction doesn't read as an edit to send back.
        let fields = SyncedItemFields(item)
        serverFields[itemID] = fields
        itemJournal.remember(fields, itemID: itemID, listID: list.id)
        lastAppliedRemoteHash[itemID] = contentHash(of: item)
        schedulePersist()
        if pendingMine {
            // A tick waiting for an admin: tell them (kind `pending`), once per tick.
            let listID = list.id
            launch { [self] in _ = try? await supabase.notifyList(listID: listID, kind: "pending", itemIDs: []) }
            if !asked { postItemNotice("Waiting for approval", listID: list.id) }
        } else {
            postItemNotice(ItemRules.tickRefusal, listID: list.id)
        }
    }

    /// Echo detection: hash of every field we replicate.
    private func contentHash(of item: ListItem) -> Int {
        var hasher = Hasher()
        hasher.combine(item.name)
        hasher.combine(item.emoji)
        hasher.combine(item.quantity)
        hasher.combine(item.unit)
        hasher.combine(item.category.rawValue)
        hasher.combine(item.isChecked)
        hasher.combine(item.checkedBy)
        hasher.combine(item.notes)
        hasher.combine(item.estimatedPrice)
        hasher.combine(item.sortOrder)
        hasher.combine(item.recipeSource)
        hasher.combine(item.assignedTo)
        hasher.combine(item.assignedToUserID)
        hasher.combine(item.dueDate.flatMap(ServerBounds.epochSeconds))
        hasher.combine(item.link)
        // Without these a local cross-out would look like a remote echo and never push.
        hasher.combine(item.crossedOutAt.flatMap(ServerBounds.epochSeconds))
        hasher.combine(item.crossedOutBy)
        // Plan fields (M5): without them a local plan edit would look like a remote echo and never push.
        hasher.combine(item.startAt.flatMap(ServerBounds.epochSeconds))
        hasher.combine(item.endAt.flatMap(ServerBounds.epochSeconds))
        hasher.combine(item.durationMinutes)
        hasher.combine(item.dayDate)
        hasher.combine(item.place)
        hasher.combine(item.bookingRef)
        hasher.combine(item.costMinor)
        hasher.combine(item.currency)
        hasher.combine(item.travelModeToNext)
        // The link price (M9e): without it a baseline saved on an item last written by a pull would look like a
        // remote echo and never push.
        hasher.combine(item.linkPriceBaseline)
        // V2's meals, as they are sent: likewise.
        hasher.combine(ServerBounds.stored(item.mealJSON, limit: PlannedMeal.maxLength))
        hasher.combine(ServerBounds.stored(item.mealShoppingJSON, limit: MealShoppingRecord.maxLength))
        hasher.combine(ServerBounds.cancelBy(item.cancelByText))
        hasher.combine(ItemFactsWire.shared(item.factsJSON))
        return hasher.finalize()
    }

    // MARK: - Trips (sharing a tree, M5 design §4.2)

    /// The first share of a trip: the whole tree from its root, every row the owner's alone (sole-writer rows).
    /// List rows go parents first (`listBatches`), then the root's owner membership (a stop's would be
    /// refused), then every list's items, then every list is marked shared and the root's channel opens.
    private func shareTree(of node: ClearList, inviteRole: String) async throws -> ShareInvite {
        return try await validatedLease {
            guard supabase.isAuthenticated, let uid = myUserID else { throw SharedListError.notAuthenticated }
            let context = try requireAvailableList(node)
            let lists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
            let mine = lists.filter { list in
                list.isSharedRemotely ? list.sharedAccountScope == supabase.accountScope && list.shareRole == "owner"
                    : list.backupAccountScope == AccountDataMigration.unassignedBackup || list.backupAccountScope == supabase.accountScope
            }
            let root = TripTree.root(of: node, in: mine) ?? node
            let rootID = root.id
            guard root.isVisible(in: supabase.accountScope), root.canShapeTree,
                  root.isSharedRemotely || root.backupAccountScope == AccountDataMigration.unassignedBackup
                    || root.backupAccountScope == supabase.accountScope else {
                throw SharedListError.joinFailed("This list belongs to another backup account. Make a personal copy before sharing it from this account.")
            }
            let tree = TripTree.tree(rootID: rootID, in: mine)
            await supabase.loadMyDisplayName()
            try requireAvailableList(root, id: rootID)
            for list in tree {
                list.backupAccountScope = supabase.accountScope
                list.fitServerBounds()
                for item in list.items { item.fitServerBounds() }
            }
            try context.save()

            // Every row is still the owner's alone: each carries every optional column, null when unset.
            let treeIDs = Set(tree.map { $0.id.uuidString.lowercased() })
            let sent = tree.map { (id: $0.id, fields: SyncedListMetadata($0)) }
            let items = tree.flatMap { list in list.items.map { (listID: list.id, item: outbound($0, listID: list.id)) } }
            try await sendHeldItemsFirst(tree.map(\.id), items.map { (listID: $0.listID, body: $0.item.fullBody) })
            try requireAvailableList(root, id: rootID)
            try await supabase.upsertListRows(tree.map { SupabaseRows.list($0, userID: uid, soleWriter: true) })
            try requireAvailableList(root, id: rootID)
            for (id, fields) in sent {
                guard let list = tree.first(where: { $0.id == id }), !list.isDeleted else { continue }
                _ = listMetadataJournal.receive(fields, local: SyncedListMetadata(list), listID: id)
            }
            persistQueues()
            try await supabase.bootstrapOwnerMembership(listId: rootID.uuidString, displayName: supabase.cachedDisplayName)
            do {
                // The personal backup never deletes: a stop deleted, or moved away, while the trip was personal
                // can still be a live row under this root. Members must not get it, nor this device re-create it
                // (`TripTreeSync.shareCleanup`). A list that's on this device, whatever its sharing, keeps its own
                // shape and is never tombstoned; a stop iCloud hasn't brought yet is re-adopted when it arrives.
                let byID = TripTree.index(mine)
                let stale = try await supabase.fetchTree(rootID: rootID, knownIDs: [])
                for action in TripTreeSync.shareCleanup(rows: stale.rows, treeIDs: treeIDs, local: { byID[$0] }) {
                    switch action {
                    case .reshape(let id):
                        guard let moved = byID[id], !moved.isDeleted else { continue }
                        moved.fitServerBounds()   // cut where it's kept, so the row is what this device holds
                        do {
                            try await supabase.upsertListRows([SupabaseRows.list(moved, userID: uid, soleWriter: true)])
                        } catch let error as SupabaseError where error.isTreeRefusal {
                            continue   // its own shape can't be stored (its new parent isn't backed up yet): left as is
                        }
                    case .upload(let id, let other):
                        pendingTreeUploads.insert(id.uuidString.lowercased())
                        persistQueues()
                        await uploadTreeLists([id], rootID: other, intended: [id])
                    case .tombstone(let id):
                        try await supabase.softDeleteListOnly(id: id, deletedAt: SupabaseTimestamp.string(from: Date()))
                    }
                }
                try requireAvailableList(root, id: rootID)
                try await supabase.upsertListItemRows(items.map(\.item.fullBody))
                try requireAvailableList(root, id: rootID)
                for (listID, item) in items {
                    serverFields[item.itemID] = item.fields
                    itemJournal.remember(item.fields, itemID: item.itemID, listID: listID)
                }
                persistQueues()
                markTreeShared(tree, rootID: rootID, ownerID: uid)
                openChannel(for: root)
                return noteInvite(try await supabase.createShareInvite(listId: rootID.uuidString, role: inviteRole), listID: rootID)
            } catch {
                // Past the membership the tree is shared server-side: mark it so, as `shareList` does.
                if let context = try? requireAvailableList(root, id: rootID) {
                    markTreeShared(tree, rootID: rootID, ownerID: uid)
                    try? context.save()
                    openChannel(for: root)
                }
                throw error
            }
        }
    }

    private func markTreeShared(_ tree: [ClearList], rootID: UUID, ownerID: String) {
        for list in tree where !list.isDeleted {
            list.isSharedRemotely = true
            list.sharedAccountScope = supabase.accountScope
            list.shareRole = "owner"
            list.shareOwnerId = ownerID
            if list.isStop { list.fileUnderTrip() }
            sharedListIDs.insert(list.id)
            treeOf[list.id] = rootID
        }
        sharedRootIDs.insert(rootID)
    }

    // MARK: - Groups and List Rules (docs/groups/DESIGN.md D13-D17, D29-D33, D38, §5.2)

    /// Sets a list's rules (owner only). A shared list goes through `clearlist_set_list_rules` and takes its reply; a
    /// personal one is local, and goes up with the share. A group's rules also reach the lists that follow it.
    func setRules(_ rules: ListRules, for list: ClearList) async throws {
        try await changeRules(of: list) { [supabase] in
            try await supabase.setListRules(listID: list.id, rules: rules)
        } local: {
            list.rules = rules
            if list.isGrouped { list.rulesFollowGroup = false }
        }
    }

    /// A grouped list goes back to following its group's rules.
    func resetRulesToGroup(_ list: ClearList, groupRules: ListRules) async throws {
        try await changeRules(of: list) { [supabase] in
            try await supabase.resetListRulesToGroup(listID: list.id)
        } local: {
            list.rules = groupRules
            list.rulesFollowGroup = true
        }
    }

    private func changeRules(of list: ClearList, send: () async throws -> GroupWire.RulesReply?,
                             local: () -> Void) async throws {
        let applyToFollowers: (ClearList) -> Void = { [weak self] changed in
            guard changed.isGroup, let context = self?.context else { return }
            let all = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
            for follower in GroupTree.held(in: changed.id, from: all) where follower.rulesFollowGroup ?? true {
                follower.rules = changed.rules
                self?.noteTreeEvent(follower.id)
            }
        }
        guard list.isSharedRemotely, list.isVisible(in: supabase.accountScope) else {
            local()
            list.rulesRev = (list.rulesRev ?? 0) + 1
            applyToFollowers(list)
            return
        }
        guard list.shareRole == "owner" else { throw GroupError(refusal: .ownerOnly) }
        if let reply = try await send() {
            // The reply names the root whose rules were set (a stop's: its trip); the stored values win, including
            // the preset, which the server names (`everyday`, `chores`, `custom`).
            let target = reply.listID.flatMap(UUID.init(uuidString:)).flatMap(fetchList) ?? list
            target.rules = reply.rules
            if target.isGrouped { target.rulesFollowGroup = reply.followGroup }
            target.rulesRev = reply.rev
            noteTreeEvent(target.id)
            applyToFollowers(target)
        }
        await refreshActivity(listID: list.id)
    }

    /// Approve (`confirm`), reject, or withdraw (the ticker's own) waiting ticks, then bring the items up to date.
    /// The people who ticked hear that it was reviewed (P6).
    func reviewTicks(_ items: [ListItem], in list: ClearList, action: GroupWire.ReviewAction) async throws {
        guard list.isSharedRemotely, !items.isEmpty else { return }
        let ids = items.map(\.id)
        let reply = try await supabase.reviewTicks(listID: list.id, items: ids, action: action)
        ids.forEach(noteTreeEvent)
        await refreshItems(of: list)
        if action != .withdraw, reply.handled > 0 {
            let listID = list.id
            // `{listId, kind: "reviewed"}`: the server knows whose ticks were reviewed (`clearlist_tick_reviews`).
            launch { [self] in _ = try? await supabase.notifyList(listID: listID, kind: "reviewed", itemIDs: []) }
        }
        await refreshActivity(listID: list.id)
    }

    /// A review made outside a list screen (the Chores widget, docs/widgets/DESIGN.md W18): pull the list's items, and tell
    /// the people who ticked, as `reviewTicks` does.
    func refreshItemsAfterCompanionReview(listID: UUID, handled: Int) async {
        if let list = fetchList(listID) { await refreshItems(of: list) }
        if handled > 0 { _ = try? await supabase.notifyList(listID: listID, kind: "reviewed", itemIDs: []) }
        await refreshActivity(listID: listID)
    }

    /// After the server changed a shared list for this person (Ask ClearList, API_CONTRACT §17.4): Realtime drops
    /// their own echo and this device never wrote the row, so the list, or its trip, is fetched again.
    func refetch(listID: UUID) async {
        guard let list = fetchList(listID), list.isSharedRemotely else { return }
        pullCursor.restart(listID)
        await reconcileUnit(list.treeRootID)
    }

    /// A full pull of one list's items (after a restore, a review, or a refusal).
    func refreshItems(of list: ClearList) async {
        pullCursor.restart(list.id)
        await pullItems(listID: list.id)
    }

    /// Restores history entries, then pulls the list (the items come back as they were; D23).
    func restoreHistory(_ ids: [UUID], in list: ClearList) async throws {
        _ = try await supabase.restoreItems(listID: list.id, items: ids)
        ids.forEach(noteTreeEvent)
        await refreshItems(of: list)
        await refreshActivity(listID: list.id)
    }

    /// Shares a group: the group and every list in it as the owner's rows, the group's memberships, the invite
    /// (D38). Each list stays its own unit, so "Share this list only" still works on any of them (scope 6).
    @discardableResult
    func shareGroup(_ group: ClearList, inviteRole: String = "editor") async throws -> ShareInvite {
        guard group.isGroup else { return try await shareList(group, inviteRole: inviteRole) }
        let invite = try await sendGroup(group, inviteRole: inviteRole)
        // The lists this person already shared on their own join it now it is on the server. One it refuses (bills) stays
        // where it is, for them alone (D46).
        for list in allLists() where list.folderID == group.id && GroupTree.serverHolds(list, in: group) {
            try? await moveList(list, into: group)
        }
        return invite
    }

    private func sendGroup(_ group: ClearList, inviteRole: String) async throws -> ShareInvite {
        try await validatedLease {
            guard supabase.isAuthenticated, let uid = myUserID else { throw SharedListError.notAuthenticated }
            let context = try requireAvailableList(group)
            let groupID = group.id
            let everything = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
            let owned = everything.filter { list in
                list.isSharedRemotely ? list.sharedAccountScope == supabase.accountScope && list.shareRole == "owner"
                    : list.backupAccountScope == AccountDataMigration.unassignedBackup || list.backupAccountScope == supabase.accountScope
            }
            guard group.isVisible(in: supabase.accountScope) else {
                throw SharedListError.joinFailed("This folder belongs to another backup account. Make a personal copy before sharing it from this account.")
            }
            let nodes = [group] + GroupTree.held(in: groupID, from: owned).filter { !$0.isArchived || $0.isSharedRemotely }
            await supabase.loadMyDisplayName()
            try requireAvailableList(group, id: groupID)
            for list in nodes {
                list.backupAccountScope = supabase.accountScope
                list.fitServerBounds()
                for item in list.items { item.fitServerBounds() }
            }
            try context.save()
            let sent = nodes.map { (id: $0.id, fields: SyncedListMetadata($0)) }
            let items = nodes.flatMap { list in list.items.map { (listID: list.id, item: outbound($0, listID: list.id)) } }
            try await sendHeldItemsFirst(nodes.map(\.id), items.map { (listID: $0.listID, body: $0.item.fullBody) })
            try requireAvailableList(group, id: groupID)
            try await supabase.upsertListRows(nodes.map { SupabaseRows.list($0, userID: uid, soleWriter: true) })
            try requireAvailableList(group, id: groupID)
            for (id, fields) in sent {
                guard let list = nodes.first(where: { $0.id == id }), !list.isDeleted else { continue }
                _ = listMetadataJournal.receive(fields, local: SyncedListMetadata(list), listID: id)
            }
            persistQueues()
            try await supabase.bootstrapOwnerMembership(listId: groupID.uuidString, displayName: supabase.cachedDisplayName)
            @MainActor func markShared() {
                for list in nodes where !list.isDeleted {
                    list.isSharedRemotely = true
                    list.sharedAccountScope = supabase.accountScope
                    list.shareRole = "owner"
                    list.shareOwnerId = uid
                    sharedListIDs.insert(list.id)
                    treeOf[list.id] = list.id
                    sharedRootIDs.insert(list.id)
                }
            }
            do {
                try await supabase.upsertListItemRows(items.map(\.item.fullBody))
                try requireAvailableList(group, id: groupID)
                for (listID, item) in items {
                    serverFields[item.itemID] = item.fields
                    itemJournal.remember(item.fields, itemID: item.itemID, listID: listID)
                }
                persistQueues()
                markShared()
                for list in nodes where !list.isDeleted { openChannel(for: list) }
                // The rules set while the group was personal (the columns are pinned: only the RPC writes them).
                for list in nodes where list.rules != .everyday && (list.isGroup || !(list.rulesFollowGroup ?? true)) {
                    _ = try? await supabase.setListRules(listID: list.id, rules: list.rules)
                }
                for list in nodes where !list.isDeleted && list.isProject { await projectLinks.uploadPending(list) }
                return noteInvite(try await supabase.createShareInvite(listId: groupID.uuidString, role: inviteRole), listID: groupID)
            } catch {
                if let context = try? requireAvailableList(group, id: groupID) {
                    markShared()
                    try? context.save()
                    for list in nodes where !list.isDeleted { openChannel(for: list) }
                }
                throw error
            }
        }
    }

    /// Moves `list` into `group` (D13), out of any folder it is in. A shared group the server can hold it in: online,
    /// through the server, then both are pulled. Otherwise a change on this device (D46): a personal list's goes up with
    /// the next backup.
    func moveList(_ list: ClearList, into group: ClearList) async throws {
        guard GroupTree.canMoveIn(list), group.isGroup else { throw GroupError(refusal: .structure("in_group")) }
        guard list.groupID != group.id else { return }
        if let folder = GroupTree.folder(of: list, among: GroupTree.folderIDs(in: allLists())), folder != group.id {
            try await removeFromGroup(list)
        }
        guard group.isSharedRemotely, group.isVisible(in: supabase.accountScope), GroupTree.serverHolds(list, in: group) else {
            GroupTree.file(list, in: group)
            return
        }
        try await validatedLease {
            guard supabase.isAuthenticated, let uid = myUserID else { throw SharedListError.notAuthenticated }
            try requireAvailableList(list)
            let listID = list.id
            if !list.isSharedRemotely {
                // The group can only take a list the server holds: upload it as the owner's rows first.
                list.backupAccountScope = supabase.accountScope
                list.fitServerBounds()
                for item in list.items { item.fitServerBounds() }
                let items = list.items.map { outbound($0, listID: listID) }
                try await supabase.upsertListRows([SupabaseRows.list(list, userID: uid, soleWriter: true)])
                try await dropUnshownRows([listID], shown: Set(items.map(\.itemID)))
                try await supabase.upsertListItemRows(items.map(\.fullBody))
                for item in items {
                    serverFields[item.itemID] = item.fields
                    itemJournal.remember(item.fields, itemID: item.itemID, listID: listID)
                }
                list.isSharedRemotely = true
                list.sharedAccountScope = supabase.accountScope
                list.shareRole = "owner"
                list.shareOwnerId = uid
                sharedListIDs.insert(listID)
                treeOf[listID] = listID
                sharedRootIDs.insert(listID)
            }
            let added = try await supabase.groupAddList(group: group.id, list: listID)
            noteTreeEvent(listID)
            try requireAvailableList(list, id: listID)
            // A group admin's own list goes to the group's owner: this person keeps what the group gives them (GB-01).
            if let newOwner = added.ownerID, newOwner != uid.lowercased(), list.shareRole == "owner" {
                list.shareRole = group.shareRole == "owner" ? "editor" : (group.shareRole ?? "editor")
                list.shareOwnerId = newOwner
                releaseOwnerOnlyWork(of: list)
            }
            list.groupID = group.id
            list.folderID = nil
            list.rulesFollowGroup = true
            list.rules = group.rules
            persistQueues()
            await reconcileUnit(listID)
            await projectLinks.uploadPending(list)
        }
    }

    /// Takes `list` out of its group (D14). A shared group: online, through the server; the list keeps the rules it
    /// had. Someone who only had it through the group loses it at their next pull.
    func removeFromGroup(_ list: ClearList) async throws {
        guard let group = list.groupID.flatMap(fetchList), group.isSharedRemotely, group.isVisible(in: supabase.accountScope) else {
            list.leaveFolder()
            return
        }
        try await validatedLease {
            try requireAvailableList(list)
            try await supabase.groupRemoveList(list: list.id)
            try requireAvailableList(list)
            noteTreeEvent(list.id)
            list.groupID = nil
            list.rulesFollowGroup = nil
            await reconcileUnit(list.id)
        }
    }

    /// The lists of every shared group this account is in, imported as shared copies (D6, §5.2): the role on each is
    /// the higher of the group's role and any role the list has already. A list whose group can't be read stays a
    /// normal list.
    private func importGroupLists(groupID: UUID, groupRole: String) async {
        await syncGroupLists(groupID: groupID, groupRole: groupRole)
    }

    /// Whether a root-row event pulls the group (own echo included, DESIGN §5.2).
    static func pullsGroupOnRootEvent(isGroup: Bool) -> Bool { isGroup }

    private func syncGroupIfGroup(_ listID: UUID) async {
        guard let list = fetchList(listID), list.isGroup, list.isSharedRemotely, list.shareRole != "revoked" else { return }
        await syncGroupLists(groupID: listID, groupRole: list.shareRole ?? "editor")
    }

    /// One group pull (§5.23): imports the live lists, and lets go of a list this account held only through the group
    /// once the pull shows it deleted or taken out. A pull that couldn't be read changes nothing.
    private func syncGroupLists(groupID: UUID, groupRole: String) async {
        guard isCurrentOperation, supabase.isAuthenticated, context != nil else { return }
        let known = GroupTree.held(in: groupID, from: allLists()).map(\.id)
        guard let rows = try? await supabase.groupListPull(groupID: groupID, known: known) else { return }
        guard isCurrentOperation else { return }
        var live: Set<UUID> = []
        for remote in rows {
            guard remote.deletedAt == nil, remote.layout != GroupLayout.group, let id = UUID(uuidString: remote.id) else { continue }
            live.insert(id)
            takeGroupList(remote, groupRole: groupRole)
        }
        guard let fresh = fetchList(groupID), fresh.shareRole != "revoked" else { return }
        for gone in GroupTree.heldOnlyThrough(groupID, in: allLists(), ownMemberships: ownShareListIDs) where !live.contains(gone.id) {
            handleRevocation(listID: gone.id)
        }
    }

    private func allLists() -> [ClearList] {
        guard let context else { return [] }
        return (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
    }

    /// One list of a group, imported or brought up to date.
    private func takeGroupList(_ remote: RemoteList, groupRole: String) {
        guard let context, let id = UUID(uuidString: remote.id) else { return }
        func rank(_ role: String?) -> Int { GroupRoles.rank(role) }
        if let existing = fetchList(id) {
            if existing.shareRole == "revoked" {
                activateSharedCopy(existing, role: groupRole, ownerID: remote.userId, metadata: SyncedListMetadata(remote))
                existing.takeRules(from: remote)
            } else if existing.isSharedRemotely, rank(groupRole) > rank(existing.shareRole), existing.shareRole != "owner" {
                setShareRole(groupRole, of: existing)
            }
            return
        }
        let list = ClearList(id: id, name: remote.name, emoji: remote.emoji,
                             listType: ListType(rawValue: remote.listType) ?? .general, accentColorHex: remote.accentColorHex)
        list.budget = ServerBounds.amount(remote.budget)
        context.insert(list)
        activateSharedCopy(list, role: groupRole, ownerID: remote.userId, metadata: SyncedListMetadata(remote))
        list.takeRules(from: remote)
        openChannel(for: list)
    }

    /// A realtime row of a group's list. A new or changed live list is taken in at once; a list that was deleted or
    /// taken out is settled by the group pull, which also tells it from a list this account has in its own right.
    private func applyGroupListEvent(_ change: RealtimePostgresChange, groupID: UUID) {
        guard let group = fetchList(groupID), group.isSharedRemotely, group.shareRole != "revoked" else { return }
        let role = group.shareRole ?? "editor"
        if change.kind != .delete, let remote: RemoteList = decodeRecord(change.record),
           remote.deletedAt == nil, remote.layout != GroupLayout.group,
           remote.groupID?.lowercased() == groupID.uuidString.lowercased() {
            if let mine = myUserID, remote.lastModifiedBy?.lowercased() == mine.lowercased(), fetchList(UUID(uuidString: remote.id) ?? groupID) != nil { return }
            takeGroupList(remote, groupRole: role)
            return
        }
        launch { [self] in await syncGroupLists(groupID: groupID, groupRole: role) }
    }

    // MARK: - Test hooks (`TripTreeEngineTests`)

    /// Waits until every launched operation, and the debounced push, has finished.
    func settle() async {
        for _ in 0..<1_000 {
            if let task = operations.values.first {
                await task.value
            } else if let flush = pushFlushTask {
                await flush.value
                if pushFlushTask == flush { return }
            } else {
                return
            }
        }
    }

    /// The bindings `rootID`'s channel last joined with (nil when it isn't joined).
    func boundBindings(_ rootID: UUID) -> [RealtimePostgresBinding]? { boundTreeBindings[rootID] }

    /// Lists this device put in a shared tree whose upload hasn't landed (lowercase ids).
    var treeUploadIntents: Set<String> { pendingTreeUploads }

    /// Whether the server was seen to hold `listID`'s metadata.
    func hasServerBaseline(_ listID: UUID) -> Bool { listMetadataJournal.hasServerBaseline(listID) }
}

// The notification contains identifiers for every saved entity, not just items.
// SwiftData's generic registeredModel<T>(for:) force-casts its registered object
// to T; asking it for a ListItem when the identifier belongs to a ClearList
// aborts the process. Resolve an existential first and conditionally cast it.
@MainActor
final class SharedListSaveObserver {
    struct Changes {
        var items: [ListItem] = []
        var lists: [ClearList] = []
        var deletedIdentifiers: [PersistentIdentifier] = []
    }

    private let context: ModelContext
    private let didSave: @MainActor (Changes) -> Void
    private var token: NSObjectProtocol?

    init(context: ModelContext, didSave: @escaping @MainActor (Changes) -> Void) {
        self.context = context
        self.didSave = didSave
        token = NotificationCenter.default.addObserver(
            forName: ModelContext.didSave, object: nil, queue: .main
        ) { [weak self] notification in
            // OperationQueue.main guarantees this synchronous callback is on
            // the main executor, including saves posted by a background context.
            MainActor.assumeIsolated { self?.receive(notification) }
        }
    }

    deinit {
        if let token { NotificationCenter.default.removeObserver(token) }
    }

    func stop() {
        if let token { NotificationCenter.default.removeObserver(token) }
        token = nil
    }

    private func receive(_ notification: Notification) {
        guard let savedContext = notification.object as? ModelContext,
              savedContext === context else { return }
        var changes = Changes()
        let inserted = notification.savedIdentifiers(.insertedIdentifiers) ?? []
        let updated = notification.savedIdentifiers(.updatedIdentifiers) ?? []
        changes.deletedIdentifiers = notification.savedIdentifiers(.deletedIdentifiers) ?? []
        let deleted = Set(changes.deletedIdentifiers)
        for identifier in Set(inserted + updated) where !deleted.contains(identifier) {
            let model = context.model(for: identifier)
            if let item = model as? ListItem, !item.isDeleted {
                changes.items.append(item)
            } else if let list = model as? ClearList, !list.isDeleted {
                changes.lists.append(list)
            }
        }
        didSave(changes)
    }
}

extension Notification {
    /// The identifiers a `ModelContext.didSave` notification lists under `key`
    /// (keyed by the enum or by its raw string); nil when the key is absent.
    func savedIdentifiers(_ key: ModelContext.NotificationKey) -> [PersistentIdentifier]? {
        userInfo?[key] as? [PersistentIdentifier] ?? userInfo?[key.rawValue] as? [PersistentIdentifier]
    }
}

@MainActor
enum SharedListModelLifetime {
    static func require(_ list: ClearList, in context: ModelContext, id: UUID? = nil) throws {
        guard list.modelContext === context, !list.isDeleted else { throw CancellationError() }
        if let id, list.id != id { throw CancellationError() }
    }
}

/// Item ids in the order they were queued (stored as that array), with a set beside them: looking an id up, or
/// adding or removing one that isn't queued, doesn't walk the queue.
struct QueuedItemIDs {
    private(set) var ordered: [String]
    private var members: Set<String>

    init(_ ordered: [String] = []) {
        self.ordered = ordered
        members = Set(ordered)
    }

    func contains(_ id: String) -> Bool { members.contains(id) }

    /// Queues `id` last, unless it's queued already.
    mutating func append(_ id: String) {
        if members.insert(id).inserted { ordered.append(id) }
    }

    mutating func remove(_ id: String) {
        if members.remove(id) != nil { ordered.removeAll { $0 == id } }
    }

    mutating func remove(_ ids: Set<String>) {
        guard !members.isDisjoint(with: ids) else { return }
        ordered.removeAll(where: ids.contains)
        members.subtract(ids)
    }
}

/// How many presenters hold each list's realtime channel.
struct ListSubscriberCounts {
    private var counts: [UUID: Int] = [:]

    mutating func add(_ listID: UUID) {
        counts[listID, default: 0] += 1
    }

    /// Releases one presenter. True when none remain, so the channel should
    /// close — including a channel that no presenter ever counted.
    mutating func remove(_ listID: UUID) -> Bool {
        let remaining = (counts[listID] ?? 0) - 1
        guard remaining > 0 else {
            counts.removeValue(forKey: listID)
            return true
        }
        counts[listID] = remaining
        return false
    }

    mutating func forget(_ listID: UUID) {
        counts.removeValue(forKey: listID)
    }
}

/// Runs one pass at a time. Callers that arrive mid-pass wait for it, and
/// exactly one further pass follows so work requested meanwhile isn't lost.
@MainActor
final class CoalescingRunner {
    private var current: Task<Void, Never>?
    private var generation = 0
    private var rerunRequested = false

    func run(_ pass: @escaping @MainActor () async -> Void) async {
        if let current {
            rerunRequested = true
            return await current.value
        }
        generation &+= 1
        let owner = generation
        let task = Task { @MainActor [weak self] in
            repeat {
                self?.rerunRequested = false
                await pass()
            } while self?.generation == owner && self?.rerunRequested == true
            if self?.generation == owner { self?.current = nil }
        }
        current = task
        await task.value
    }

    /// Detaches the in-flight pass (account reset); it finishes inertly.
    func cancel() {
        generation &+= 1
        current?.cancel()
        current = nil
        rerunRequested = false
    }
}

/// CloudKit mirrors every model while each of the user's devices also inserts
/// shared rows under their Supabase id, so one list or item can exist twice.
/// Keeps one row per id, chosen by the same rule on every device so two
/// devices never delete each other's survivor. Personal lists are CloudKit's.
@MainActor
enum SharedCopyDeduplicator {
    struct Outcome {
        /// Deleted rows; callers must stop tracking them as deletable items.
        var deleted: [PersistentIdentifier] = []
        /// Lists that had a duplicate (of themselves or of an item).
        var touchedListIDs: Set<UUID> = []
    }

    /// `currentList`/`currentItem` resolve the row the engine has been applying
    /// changes to; its synced state moves onto the survivor before deletion.
    static func run(in context: ModelContext, scope: String,
                    currentList: (UUID) -> ClearList?, currentItem: (UUID) -> ListItem?) -> Outcome {
        let descriptor = FetchDescriptor<ClearList>(predicate: #Predicate { $0.isSharedRemotely == true })
        let lists = ((try? context.fetch(descriptor)) ?? []).filter { $0.sharedAccountScope == scope }
        var outcome = Outcome()
        var survivors: [ClearList] = []

        for group in Dictionary(grouping: lists, by: \.id).values {
            let ordered = group.sorted(by: precedes)
            let survivor = ordered[0]
            survivors.append(survivor)
            guard ordered.count > 1 else { continue }
            if let current = currentList(survivor.id), current !== survivor { adopt(current, into: survivor) }
            for duplicate in ordered.dropFirst() {
                let items = duplicate.items, recipes = duplicate.recipes
                duplicate.items = []
                duplicate.recipes = []
                survivor.items.append(contentsOf: items)
                survivor.recipes.append(contentsOf: recipes)
                survivor.isPinned = survivor.isPinned || duplicate.isPinned
                survivor.folderID = survivor.folderID ?? duplicate.folderID
                outcome.deleted.append(duplicate.persistentModelID)
                context.delete(duplicate)
            }
            outcome.touchedListIDs.insert(survivor.id)
        }

        for list in survivors {
            for group in Dictionary(grouping: list.items, by: \.id).values where group.count > 1 {
                let ordered = group.sorted(by: precedes)
                let survivor = ordered[0]
                if let current = currentItem(survivor.id), current !== survivor {
                    SyncedItemFields(current).apply(to: survivor)
                }
                let duplicates = Set(ordered.dropFirst().map(\.persistentModelID))
                list.items.removeAll { duplicates.contains($0.persistentModelID) }
                for duplicate in ordered.dropFirst() {
                    outcome.deleted.append(duplicate.persistentModelID)
                    context.delete(duplicate)
                }
                outcome.touchedListIDs.insert(list.id)
            }
        }
        return outcome
    }

    /// Earliest creation wins. Dates compare at whole milliseconds, the
    /// precision CloudKit keeps, so a device's own row and its mirrored copy
    /// elsewhere order the same way.
    static func precedes(_ a: ClearList, _ b: ClearList) -> Bool {
        (milliseconds(a.createdAt), milliseconds(a.updatedAt), a.name)
            < (milliseconds(b.createdAt), milliseconds(b.updatedAt), b.name)
    }

    static func precedes(_ a: ListItem, _ b: ListItem) -> Bool {
        (milliseconds(a.createdAt), a.name, a.sortOrder) < (milliseconds(b.createdAt), b.name, b.sortOrder)
    }

    private static func milliseconds(_ date: Date) -> Double {
        // NaN compares false both ways and would break the sort's ordering.
        let ms = (date.timeIntervalSinceReferenceDate * 1000).rounded(.down)
        return ms.isNaN ? -.infinity : ms
    }

    private static func adopt(_ current: ClearList, into survivor: ClearList) {
        SyncedListMetadata(current).apply(to: survivor)
        survivor.shareRole = current.shareRole
        survivor.shareOwnerId = current.shareOwnerId
        survivor.isArchived = current.isArchived
        survivor.archiveReason = current.archiveReason
    }
}

/// Per-list pull position in UserDefaults: the newest server `updated_at`
/// applied, plus an optional window during which every pull is a full one.
/// Keys share the `clearlist.sharedSync.<scope>.` prefix that account
/// deletion sweeps.
struct SharedPullCursor {
    let defaults: UserDefaults
    let scope: String

    private func key(_ listID: UUID) -> String { "clearlist.sharedSync.\(scope).\(listID.uuidString)" }
    private func fullPullKey(_ listID: UUID) -> String { key(listID) + ".fullPullUntil" }

    func lastSync(for listID: UUID) -> Date? {
        defaults.object(forKey: key(listID)) as? Date
    }

    /// Where the next pull starts: nil (everything) while a full pull is
    /// forced, otherwise the last applied server timestamp.
    func pullStart(for listID: UUID, now: Date = Date()) -> Date? {
        if let until = defaults.object(forKey: fullPullKey(listID)) as? Date {
            if until > now { return nil }
            defaults.removeObject(forKey: fullPullKey(listID))
        }
        return lastSync(for: listID)
    }

    func advance(_ listID: UUID, to date: Date) {
        defaults.set(date, forKey: key(listID))
    }

    func forceFullPull(_ listID: UUID, until: Date) {
        defaults.set(until, forKey: fullPullKey(listID))
    }

    /// Drops the position so the next pull is a full one.
    func restart(_ listID: UUID) {
        defaults.removeObject(forKey: key(listID))
    }

    func forget(_ listID: UUID) {
        restart(listID)
        defaults.removeObject(forKey: fullPullKey(listID))
    }
}

/// Collapses any number of write requests into one write on the next
/// main-queue turn; `now()` writes at once and absorbs a pending request.
@MainActor
final class CoalescedWrite {
    private let write: () -> Void
    private var isPending = false

    init(_ write: @escaping () -> Void) {
        self.write = write
    }

    func request() {
        guard !isPending else { return }
        isPending = true
        DispatchQueue.main.async { [weak self] in
            MainActor.assumeIsolated {
                guard let self, self.isPending else { return }
                self.now()
            }
        }
    }

    func now() {
        isPending = false
        write()
    }
}
