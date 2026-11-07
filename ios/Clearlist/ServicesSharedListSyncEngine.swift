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

    var errorDescription: String? {
        switch self {
        case .notAuthenticated:
            return "Sign in with Apple to use shared lists. Open a list and tap the share button to sign in."
        case .notConfigured:
            return "Sharing isn't ready yet — try again in a moment."
        case .joinFailed(let message):
            return message
        case .stopSharingFailed:
            return "Couldn't stop sharing, so the list is still shared. Check your connection and try again."
        }
    }
}

// MARK: - Engine

@MainActor
final class SharedListSyncEngine: ObservableObject {

    static let shared = SharedListSyncEngine()

    // ── Published UI state ─────────────────────────────────────────────────
    @Published private(set) var membersByList:  [UUID: [ListShareMember]] = [:]
    @Published private(set) var onlineUserIDs:  [UUID: Set<String>] = [:]
    /// Other members in shopping mode on each list, by name.
    @Published private(set) var shoppersByList: [UUID: [String]] = [:]
    /// Lists this device is shopping right now (tracked in presence).
    private var shoppingListIDs: Set<UUID> = []
    @Published private(set) var activityByList: [UUID: [ActivityEntry]] = [:]
    /// Item IDs that just changed due to a collaborator — drives the row glow.
    @Published private(set) var recentlyChangedItemIDs: Set<UUID> = []

    // ── Internals ──────────────────────────────────────────────────────────
    private let supabase = SupabaseManager.shared
    private let realtime = RealtimeClient()

    private var storedContext: ModelContext?
    private var configuredLease: AccountLease?
    private var operations: [UUID: Task<Void, Never>] = [:]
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
        recentlyChangedItemIDs = []
        lastAppliedRemoteHash = [:]; serverFields = [:]; remotelyDeletedIDs = []
        identifierIndex = [:]; pendingPushItemIDs = []; pendingPushListIDs = []
        queuedDeletes = []; queuedUpsertItemIDs = []
        itemJournal = OfflineItemJournal(); listMetadataJournal = ListMetadataJournal()
        itemPushCoordinator = SerialItemPushCoordinator()
        deletesInFlight = []; metadataPushesInFlight = []
    }

    func removeDeletedAccountData(scope: String) throws {
        guard scope == supabase.accountScope, let context else { throw CancellationError() }
        let lists = try context.fetch(FetchDescriptor<ClearList>())
        for list in lists where list.isSharedRemotely && list.sharedAccountScope == scope {
            context.delete(list)
        }
        for marker in try context.fetch(FetchDescriptor<AppliedInboxOperation>()) where marker.accountScope == scope {
            context.delete(marker)
        }
        try context.save()
        queuedDeletes = []; queuedUpsertItemIDs = []
        itemJournal = OfflineItemJournal(); listMetadataJournal = ListMetadataJournal()
        pendingPushItemIDs = []; pendingPushListIDs = []
        let defaults = UserDefaults.standard
        for key in defaults.dictionaryRepresentation().keys where
            key.hasPrefix("clearlist.coopQueue.\(scope).") || key.hasPrefix("clearlist.sharedSync.\(scope).")
                || key.hasPrefix("clearlist.backup.\(scope).") {
            defaults.removeObject(forKey: key)
        }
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
    private var queuedDeletes: [QueuedDelete] = []
    private var queuedUpsertItemIDs: [String] = []
    private var itemJournal = OfflineItemJournal()
    private var itemPushCoordinator = SerialItemPushCoordinator()
    private var deletesInFlight: Set<String> = []
    private var listMetadataJournal = ListMetadataJournal()
    private var metadataPushesInFlight: Set<UUID> = []
    private lazy var queueWriter = CoalescedWrite { [weak self] in self?.writeQueues() }

    private var deletesQueueKey: String { "clearlist.coopQueue.\(configuredLease?.scope ?? "guest").deletes" }
    private var upsertsQueueKey: String { "clearlist.coopQueue.\(configuredLease?.scope ?? "guest").upserts" }
    private var itemJournalKey: String { "clearlist.coopQueue.\(configuredLease?.scope ?? "guest").itemJournal" }
    private var listMetadataJournalKey: String { "clearlist.coopQueue.\(configuredLease?.scope ?? "guest").listMetadata" }

    var myName: String { supabase.cachedDisplayName ?? "Someone" }
    /// The real display name only — nil when it hasn't loaded yet. Used where a
    /// placeholder ("Someone") must not be persisted/synced as attribution.
    var myDisplayNameIfLoaded: String? { supabase.cachedDisplayName }
    private var myUserID: String? { supabase.currentUserId }

    private init() {}

    // MARK: - Configuration

    /// Call once from ContentView's `.task` with the main ModelContext.
    func configure(context: ModelContext) {
        guard storedContext == nil else { return }
        configuredLease = supabase.accountLease
        self.context = context

        realtime.configure(
            projectURL: SupabaseManager.Config.supabaseURL,
            apiKey:     SupabaseManager.Config.anonKey,
            tokenProvider: { SupabaseManager.shared.session?.accessToken }
        )
        realtime.onReconnected = { [weak self] in
            guard let self else { return }
            launch { [self] in
                await self.supabase.refreshIfNeeded()
                await self.reconcileAllShared()
                await self.flushQueues()
            }
        }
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
        }
    }

    // MARK: - Subscribe / Unsubscribe

    /// Opens the realtime channel for a shared list and reconciles state.
    /// Reference-counted per list: every call must be balanced by one
    /// `unsubscribe(from:)`, and the channel stays open until the last
    /// presenter unsubscribes. A repeat call only reconciles.
    func subscribe(to list: ClearList) {
        subscriberCounts.add(list.id)
        openChannel(for: list)
    }

    /// Leaves the channel once no presenter holds it. Also closes a channel
    /// opened by share/join before any presenter subscribed.
    func unsubscribe(from listID: UUID) {
        guard subscriberCounts.remove(listID) else { return }
        closeChannel(listID)
    }

    private func openChannel(for list: ClearList) {
        guard supabase.isAuthenticated, !supabase.hasPendingAccountDeletion, list.isSharedRemotely,
              list.isVisibleToCurrentAccount, list.shareRole != "revoked" else { return }
        let listID = list.id
        if sharedListIDs.insert(listID).inserted { seedMissingBaselines(of: list) }
        indexItems(of: list)

        guard !subscribedLists.contains(listID) else {
            launch { [self] in await reconcile(listID: listID) }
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

        realtime.join(
            channel,
            postgresChanges: [
                RealtimePostgresBinding(event: "*",      table: "list_items",    filter: "list_id=eq.\(idString)"),
                RealtimePostgresBinding(event: "*",      table: "grocery_lists", filter: "id=eq.\(idString)"),
                RealtimePostgresBinding(event: "INSERT", table: "list_activity", filter: "list_id=eq.\(idString)"),
                RealtimePostgresBinding(event: "*",      table: "list_shares",   filter: "list_id=eq.\(idString)")
            ],
            presenceKey: myUserID,
            presencePayload: presencePayload(for: listID)
        )

        launch { [self] in
            await reconcile(listID: listID)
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
        return try await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            try supabase.validate(AccountOperation.lease ?? supabase.accountLease)

            guard supabase.isAuthenticated, let uid = myUserID else { throw SharedListError.notAuthenticated }
            try requireAvailableList(list)
            let listID = list.id

            guard list.isVisibleToCurrentAccount,
                  list.backupAccountScope == AccountDataMigration.unassignedBackup || list.backupAccountScope == supabase.accountScope else {
                throw SharedListError.joinFailed("This list belongs to another backup account. Make a personal copy before sharing it from this account.")
            }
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
                return try await supabase.createShareInvite(listId: listID.uuidString, role: inviteRole)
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
        return try await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            try supabase.validate(AccountOperation.lease ?? supabase.accountLease)

            try requireAvailableList(list)
            guard list.isVisibleToCurrentAccount else { throw CancellationError() }
            guard supabase.isAuthenticated else { throw SharedListError.notAuthenticated }
            return try await supabase.createShareInvite(listId: list.id.uuidString, role: role)

        }
    }

    /// Accepts an invite token (from clearlist://joinList?token=…), creates or
    /// updates the local list, pulls all items, and subscribes.
    /// Returns the joined list's id for navigation.
    @discardableResult
    func joinList(token: String) async throws -> UUID {
        return try await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            try supabase.validate(AccountOperation.lease ?? supabase.accountLease)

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
            let metadata = SyncedListMetadata(
                name: result.listName ?? list.name, emoji: result.listEmoji ?? list.emoji,
                accentColorHex: result.accentColorHex ?? list.accentColorHex, budget: result.budget)
            activateSharedCopy(list, role: result.role ?? "editor", ownerID: result.ownerId, metadata: metadata)

            // Full pull (no lastSync yet) happens inside openChannel → reconcile.
            openChannel(for: list)
            return listID

        }
    }

    /// Collaborator leaves a shared list. The local copy is deleted (it's the
    /// owner's list — same behaviour as leaving a shared iOS Reminders list).
    func leaveList(_ list: ClearList) async throws {
        return try await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            try supabase.validate(AccountOperation.lease ?? supabase.accountLease)

            try requireAvailableList(list)
            guard list.isVisibleToCurrentAccount else { throw CancellationError() }
            guard let context else { throw SharedListError.notConfigured }
            let listID = list.id
            try await supabase.leaveSharedList(listId: listID.uuidString)
            try requireAvailableList(list, id: listID)
            forgetList(listID)
            context.delete(list)

        }
    }

    /// Owner stops sharing: removes all members + invites server-side.
    /// The list itself survives everywhere as a local copy.
    func stopSharing(_ list: ClearList) async throws {
        return try await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            try supabase.validate(AccountOperation.lease ?? supabase.accountLease)

            try requireAvailableList(list)
            guard list.isVisibleToCurrentAccount else { throw CancellationError() }
            let listID = list.id
            do {
                try await supabase.unshareList(listId: listID.uuidString)
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                // Nothing local changed: the list stays shared and Stop
                // Sharing can simply be retried.
                throw SharedListError.stopSharingFailed
            }
            try requireAvailableList(list, id: listID)
            forgetList(listID)
            list.isSharedRemotely = false
            list.sharedAccountScope = nil
            list.shareRole = nil
            list.shareOwnerId = nil
            // The detached personal copy must not collide with another account's
            // cached collaboration row in widget/deep-link UUID lookups.
            list.id = UUID()
            for item in list.items { item.id = UUID() }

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
        switch list.shareRole {
        case "revoked":
            forgetList(list.id)
            context.delete(list)
        case "owner":
            let remoteID = list.id.uuidString
            try await stopSharing(list)
            // stopSharing re-ids this copy; don't leave its memberless server row behind.
            try? await supabase.softDeleteList(id: remoteID)
            try requireAvailableList(list)
            context.delete(list)
        default:
            try await leaveList(list)
        }
    }

    func removeMember(_ member: ListShareMember, from list: ClearList) async throws {
        return try await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            try supabase.validate(AccountOperation.lease ?? supabase.accountLease)

            try requireAvailableList(list)
            guard list.isVisibleToCurrentAccount else { throw CancellationError() }
            let listID = list.id
            try await supabase.removeMember(listId: listID.uuidString, userId: member.userId)
            try requireAvailableList(list, id: listID)
            try? await refreshMembers(listID: listID)

        }
    }

    func updateRole(of member: ListShareMember, to role: String, in list: ClearList) async throws {
        return try await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            try supabase.validate(AccountOperation.lease ?? supabase.accountLease)

            try requireAvailableList(list)
            guard list.isVisibleToCurrentAccount else { throw CancellationError() }
            let listID = list.id
            try await supabase.updateMemberRole(listId: listID.uuidString, userId: member.userId, role: role)
            try requireAvailableList(list, id: listID)
            try? await refreshMembers(listID: listID)

        }
    }

    func refreshInvites(for list: ClearList) async throws -> [ShareInvite] {
        return try await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            try requireAvailableList(list)
            guard list.isVisibleToCurrentAccount else { throw CancellationError() }
            return try await supabase.fetchShareInvites(listId: list.id.uuidString)
        }
    }

    func revokeInvite(_ invite: ShareInvite) async throws {
        return try await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            try supabase.validate(AccountOperation.lease ?? supabase.accountLease)
            try await supabase.revokeShareInvite(id: invite.id)
        }
    }

    // MARK: - Outbound (hot paths)

    /// Call right after inserting a new item into a shared list.
    func itemAdded(_ item: ListItem, in list: ClearList) {
        guard list.isSharedRemotely, list.isVisibleToCurrentAccount else { return }
        let listID = list.id
        indexItem(item, listID: listID)
        let name = item.name, emoji = item.emoji
        pushItem(item, listID: listID)
        launch { [self] in await supabase.logActivity(listId: listID.uuidString, action: "added", itemName: name, itemEmoji: emoji) }
    }

    /// Call right after toggling an item's checked state.
    func itemToggled(_ item: ListItem, in list: ClearList) {
        guard list.isSharedRemotely, list.isVisibleToCurrentAccount else { return }
        let listID = list.id
        let action = item.isChecked ? "checked" : "unchecked"
        let name = item.name, emoji = item.emoji
        pushItem(item, listID: listID)
        launch { [self] in await supabase.logActivity(listId: listID.uuidString, action: action, itemName: name, itemEmoji: emoji) }
    }

    /// Call right after giving an item to someone, or to nobody.
    func itemAssigned(_ item: ListItem, in list: ClearList) {
        guard list.isSharedRemotely, list.isVisibleToCurrentAccount else { return }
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
        guard list.isSharedRemotely, list.isVisibleToCurrentAccount else { return }
        for item in items { pushItem(item, listID: list.id) }
    }

    /// Call BEFORE `modelContext.delete(item)` — afterwards the row is gone.
    /// Pass `from:` when the item has already been orphaned from its list
    /// (e.g. undo-delete flows call `list.removeItem` first, nilling `item.list`).
    func itemWillBeDeleted(_ item: ListItem, from listOverride: ClearList? = nil) {
        guard let list = listOverride ?? item.list, list.isSharedRemotely, list.isVisibleToCurrentAccount else { return }
        // A viewer can't delete for everyone: no tombstone, no feed entry. The
        // next full pull restores the server's item to the read-only copy.
        guard !list.isSharedViewer else {
            identifierIndex.removeValue(forKey: item.persistentModelID)
            lastAppliedRemoteHash.removeValue(forKey: item.id)
            remotelyDeletedIDs.insert(item.id)   // didSave's delete pass must skip it
            pullCursor.restart(list.id)
            return
        }
        let delete = QueuedDelete(itemID: item.id.uuidString, listID: list.id.uuidString)
        let name = item.name, emoji = item.emoji
        identifierIndex.removeValue(forKey: item.persistentModelID)
        lastAppliedRemoteHash.removeValue(forKey: item.id)
        remotelyDeletedIDs.insert(item.id)   // didSave's delete pass must skip it
        itemJournal.remove(itemID: item.id)
        queuedUpsertItemIDs.removeAll { $0 == item.id.uuidString }
        enqueueDelete(delete)
        persistQueues()

        launch { [self] in
            await supabase.logActivity(listId: delete.listID, action: "deleted", itemName: name, itemEmoji: emoji)
            await sendQueuedDelete(delete)
        }
    }

    /// Generic write-through used by the didSave observer and hot paths.
    func pushItem(_ item: ListItem, listID: UUID) {
        guard supabase.isAuthenticated else { return }
        let itemID = item.id
        let fields = outgoingFields(item)
        let baseline = itemPushCoordinator.sentFields[itemID] ?? serverFields[itemID]
        noteAlerts(item, fields: fields, baseline: baseline, listID: listID)
        itemJournal.record(itemID: itemID, listID: listID, fields: fields, baseline: baseline)
        // Journal before starting I/O: suspension or termination must not lose
        // edits merely because the request hasn't failed yet.
        enqueueUpsert(itemID)
        persistQueues()
        launch { [self] in await sendQueuedItem(itemID) }
    }

    /// What this edit tells the list's other members: a tick, an item given
    /// to someone else, or a note on their item (see `ListAlerts`, which batches them).
    private func noteAlerts(_ item: ListItem, fields: SyncedItemFields, baseline: SyncedItemFields?, listID: UUID) {
        guard let list = item.list, !list.isSharedViewer else { return }
        if let baseline, fields.isChecked, !baseline.isChecked {
            // Crossed-out items don't hold the list open (as the server's `all_done`).
            ListAlerts.shared.itemCollected(in: listID, listIsDone: list.allCollected)
        }
        let me = myUserID?.lowercased()
        if let to = fields.assigneeID, to != baseline?.assigneeID, to != me {
            ListAlerts.shared.itemGiven(item.id, in: listID)
        }
        if let baseline, fields.notes != baseline.notes, let to = fields.assigneeID, to != me,
           !(fields.notes ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            ListAlerts.shared.itemNoted(item.id, in: listID)
        }
    }

    /// Whether edits to `listID`'s items are still on their way to the server.
    func hasUnsentItems(in listID: UUID) -> Bool {
        queuedUpsertItemIDs.contains { itemJournal.entries[$0]?.listID == listID }
    }

    private func sendQueuedItem(_ itemID: UUID) async {
        return await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            guard isCurrentOperation else { return }

            guard supabase.isAuthenticated else { return }
            await itemPushCoordinator.flush(itemID: itemID, next: {
                self.isCurrentOperation ? self.itemJournal.entries[itemID.uuidString] : nil
            }, send: { entry in
                // No baseline: the server hasn't seen the item, so this is its insert.
                let isInsert = entry.baseline == nil
                if isInsert, self.myDisplayNameIfLoaded == nil { await self.supabase.loadMyDisplayName() }
                guard let item = self.fetchItem(itemID), let list = item.list,
                      list.id == entry.listID, list.isSharedRemotely, list.isVisibleToCurrentAccount, !list.isSharedViewer else {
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
                    self.queuedUpsertItemIDs.removeAll { $0 == itemID.uuidString }
                }
                if let item = self.fetchItem(itemID), SyncedItemFields(item) == entry.fields {
                    self.lastAppliedRemoteHash[itemID] = self.contentHash(of: item)
                }
                self.schedulePersist()
            })

        }
    }

    func pushListMetadata(_ list: ClearList) {
        guard list.isSharedRemotely, list.isVisibleToCurrentAccount, !list.isSharedViewer else { return }
        listMetadataJournal.record(outgoingMetadata(list), listID: list.id)
        persistQueues()
        let id = list.id
        launch { [self] in await sendListMetadata(listID: id) }
    }

    private func sendListMetadata(listID: UUID) async {
        return await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            guard isCurrentOperation else { return }

            guard supabase.isAuthenticated, metadataPushesInFlight.insert(listID).inserted else { return }
            defer { if isCurrentOperation { metadataPushesInFlight.remove(listID) } }
            while let entry = listMetadataJournal.pending[listID.uuidString] {
                guard let list = fetchList(listID), list.isSharedRemotely, list.isVisibleToCurrentAccount else { return }
                // A viewer's edit can never be sent; retrying it forever would
                // also keep merging it over the server's copy.
                guard !list.isSharedViewer else {
                    resetSyncState(of: listID)
                    return
                }
                do {
                    let patch = entry.fields.changes(since: entry.baseline)
                    if !patch.isEmpty { try await supabase.patchListMetadataRow(id: listID.uuidString, fields: patch) }
                    listMetadataJournal.acknowledge(entry, listID: listID)
                    schedulePersist()
                } catch { return } // Keep the durable entry for foreground/reconnect.
            }

        }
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
            guard let list = item.list, list.isSharedRemotely, list.isVisibleToCurrentAccount else { continue }
            indexItem(item, listID: list.id)
            // Viewers can't write; skip the echo of a change applied FROM remote.
            if list.isSharedViewer || lastAppliedRemoteHash[item.id] == contentHash(of: item) { continue }
            schedulePush(itemID: item.id)
        }
        for list in changes.lists where list.isSharedRemotely && list.isVisibleToCurrentAccount {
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
        if let item = fetchItem(itemID), let list = item.list, list.isSharedRemotely && list.isVisibleToCurrentAccount {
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
            guard let item = fetchItem(itemID), let list = item.list, list.isSharedRemotely, list.isVisibleToCurrentAccount else { continue }
            pushItem(item, listID: list.id)
        }
        for listID in listIDs {
            guard let list = fetchList(listID) else { continue }
            pushListMetadata(list)
        }
    }

    // MARK: - Inbound (realtime)

    private func handleRemoteChange(_ change: RealtimePostgresChange, listID: UUID) {
        switch change.table {
        case "list_items":
            guard let remote: RemoteListItem = decodeRecord(change.record) else { return }
            if let mine = myUserID, remote.lastModifiedBy == mine { return }   // echo
            // Deliberately leaves lastSync alone: only a completed pull may
            // advance it, or events racing a reconnect would hide the outage.
            guard let list = fetchList(listID) else { return }
            applyRemoteItem(remote, to: list, pulse: true)

        case "grocery_lists":
            guard let remote: RemoteList = decodeRecord(change.record) else { return }
            // Suppress our own echo unconditionally, like the item path above.
            // Keying on metadataPushesInFlight was racy: the PATCH's await clears
            // that flag before the postgres_changes echo arrives, so a second
            // local edit in that gap could be rebased onto a stale remote baseline.
            if let mine = myUserID, remote.lastModifiedBy == mine { return }
            guard let list = fetchList(listID) else { return }
            applyRemoteList(remote, to: list)

        case "list_activity":
            guard let row: ListActivityRow = decodeRecord(change.record),
                  let entry = activityEntry(from: row) else { return }
            var feed = activityByList[listID] ?? []
            feed.insert(entry, at: 0)
            activityByList[listID] = Array(feed.prefix(50))

        case "list_shares":
            // Under RLS a DELETE carries only the primary key and reaches every
            // list's channel, so react only to a row known to be this list's.
            // refreshMembers detects our own removal (never for the owner).
            if change.kind == .delete {
                guard let rowID = (change.oldRecord["id"] as? String)?.lowercased(),
                      membersByList[listID]?.contains(where: { $0.id.lowercased() == rowID }) == true else { return }
            }
            launch { [self] in try? await refreshMembers(listID: listID) }

        default:
            break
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
    /// passes its rows' local copies, looked up together.
    private func applyRemoteItem(_ remote: RemoteListItem, to list: ClearList, pulse: Bool,
                                 prefetched: PrefetchedItems? = nil) {
        guard let context, let itemID = UUID(uuidString: remote.id) else { return }
        let listID = list.id

        // A local delete waiting to be sent wins over any remote edit.
        if queuedDeletes.contains(where: { $0.itemID == itemID.uuidString }) { return }

        let existing: ListItem?
        if let known = prefetched?.take(itemID) { existing = known } else { existing = fetchItem(itemID) }

        // Tombstone → remove locally.
        if remote.deletedAt != nil {
            serverFields.removeValue(forKey: itemID)
            itemJournal.remove(itemID: itemID)
            queuedUpsertItemIDs.removeAll { $0 == itemID.uuidString }
            schedulePersist()
            if let item = existing {
                remotelyDeletedIDs.insert(itemID)
                identifierIndex.removeValue(forKey: item.persistentModelID)
                lastAppliedRemoteHash.removeValue(forKey: itemID)
                item.list?.removeItem(item)
                context.delete(item)
            }
            return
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

        let incoming = SyncedItemFields(remote, fallback: item)
        let isQueued = queuedUpsertItemIDs.contains(itemID.uuidString)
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
    }

    private func applyRemoteList(_ remote: RemoteList, to list: ClearList) {
        let listID = list.id

        // Revoked copies remain archived under their original account scope.
        if remote.deletedAt != nil {
            if list.shareRole != "owner" { handleRevocation(listID: listID) }
            return
        }

        let merged = listMetadataJournal.receive(SyncedListMetadata(remote), local: SyncedListMetadata(list), listID: listID)
        merged.apply(to: list)
        schedulePersist()
        // is_pinned / is_archived are personal — deliberately not applied.
    }

    /// We lost access (removed by owner, or the share was torn down).
    /// Preserve offline data as an archived, read-only account-owned copy.
    private func handleRevocation(listID: UUID) {
        forgetList(listID)
        if let list = fetchList(listID) {
            list.shareRole = "revoked"
            list.isArchived = true
        }
    }

    // MARK: - Reconcile (pull)

    /// Overlapping triggers (configure, foreground, reconnect) share one pass,
    /// so the import can't race itself into duplicate lists.
    private func reconcileAllShared() async {
        return await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            // The pass runs in a task that inherits this lease.
            await reconcileAllRunner.run { [self] in
                guard isCurrentOperation else { return }
                await importRemoteSharedLists()
                guard isCurrentOperation else { return }
                removeCloudKitDuplicates()
                rebuildSharedListCache()
                for listID in sharedListIDs {
                    await reconcile(listID: listID)
                }
            }
        }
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
        return await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            guard isCurrentOperation else { return }

            guard supabase.isAuthenticated else { return }
            let shares = (try? await supabase.fetchMyShares()) ?? []
            guard isCurrentOperation else { return }
            for share in shares {
                guard let listID = UUID(uuidString: share.listId) else { continue }
                if let existing = fetchList(listID), existing.shareRole != "revoked" {
                    if existing.isSharedRemotely { setShareRole(share.role, of: existing) }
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
        list.isArchived = false
        list.archiveReason = nil
        metadata.apply(to: list)
        list.fitServerBounds()
        listMetadataJournal.adopt(SyncedListMetadata(list), listID: list.id)
        sharedListIDs.insert(list.id)
        seedMissingBaselines(of: list)
        pullCursor.restart(list.id)
        persistQueues()
    }

    /// Viewers can't write: a downgrade discards unsent edits and re-pulls
    /// instead of retrying them forever. A promotion seeds baselines (the
    /// read-only copy mirrors the server), so the first edit sends only itself.
    private func setShareRole(_ role: String, of list: ClearList) {
        let couldEdit = list.shareRole != nil && !list.isSharedViewer
        list.shareRole = role
        if couldEdit && list.isSharedViewer { resetSyncState(of: list.id) }
        if !couldEdit && !list.isSharedViewer && sharedListIDs.contains(list.id) { seedMissingBaselines(of: list) }
    }

    /// Delta-pull (or full pull on first run) + push of local-only rows.
    private func reconcile(listID: UUID) async {
        return await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            guard isCurrentOperation else { return }

            guard supabase.isAuthenticated, let list = fetchList(listID), list.isSharedRemotely, list.isVisibleToCurrentAccount else { return }

            let cursor = pullCursor
            let lastSync = cursor.lastSync(for: listID)
            let since = cursor.pullStart(for: listID)
            do {
                // List metadata (also detects revocation: RLS hides the row).
                let remoteList = try await supabase.fetchRemoteList(listId: listID.uuidString)
                try requireAvailableList(list, id: listID)
                guard list.isSharedRemotely, list.isVisibleToCurrentAccount else { return }
                if let remoteList {
                    applyRemoteList(remoteList, to: list)
                } else if list.shareRole != "owner" {
                    handleRevocation(listID: listID)
                    return
                }
                // A tombstoned list revokes this copy: its items must stay as
                // they are in the archived read-only copy.
                guard list.shareRole != "revoked", sharedListIDs.contains(listID) else { return }

                let remoteItems = try await supabase.fetchRemoteListItems(listId: listID.uuidString, since: since)
                try requireAvailableList(list, id: listID)
                guard list.isSharedRemotely, list.isVisibleToCurrentAccount,
                      list.shareRole != "revoked", sharedListIDs.contains(listID) else { return }
                // The cursor only ever moves to a server timestamp this pull
                // received; an empty first pull stays a full pull next time.
                // A full pull inserts every live row missing locally.
                var newest = lastSync
                let prefetched = prefetchItems(for: remoteItems)
                for remote in remoteItems {
                    applyRemoteItem(remote, to: list, pulse: false, prefetched: prefetched)
                    if let stamp = SupabaseTimestamp.parse(remote.updatedAt), stamp > (newest ?? .distantPast) {
                        newest = stamp
                    }
                }
                if let newest, newest != lastSync { cursor.advance(listID, to: newest) }

                // First pull: anything local that the server doesn't know about yet
                // (created offline / pre-share) gets pushed.
                if lastSync == nil && !list.isSharedViewer {
                    let remoteIDs = Set(remoteItems.compactMap { UUID(uuidString: $0.id) })
                    for item in list.items where !remoteIDs.contains(item.id) {
                        // A complete pull without the row: any baseline is a
                        // seeded assumption, and the push must be an insert.
                        if itemPushCoordinator.sentFields[item.id] == nil {
                            serverFields.removeValue(forKey: item.id)
                            itemJournal.forgetBaseline(itemID: item.id)
                        }
                        pushItem(item, listID: listID)
                    }
                }
            } catch {
                // Network failure — realtime/reconnect/foreground will retry.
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
        return try await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            guard isCurrentOperation else { return }

            guard supabase.isAuthenticated else { return }
            let members = try await supabase.fetchListMembers(listId: listID.uuidString)
            guard isCurrentOperation else { return }
            membersByList[listID] = members

            guard let mine = myUserID?.lowercased(), let list = fetchList(listID),
                  list.isSharedRemotely, list.shareRole != "revoked" else { return }
            if let own = members.first(where: { $0.userId.lowercased() == mine }) {
                // The owner changed our role: apply it now, not at the next
                // foreground (a demoted editor would keep queuing refused writes).
                if own.role != list.shareRole, ["owner", "editor", "viewer"].contains(own.role) {
                    setShareRole(own.role, of: list)
                }
            } else if list.shareRole != "owner" {
                // Our own row vanished and we're not the owner: we've been removed.
                handleRevocation(listID: listID)
            }

        }
    }

    func refreshActivity(listID: UUID) async {
        return await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            guard isCurrentOperation else { return }

            guard supabase.isAuthenticated else { return }
            guard let rows = try? await supabase.fetchActivity(listId: listID.uuidString) else { return }
            activityByList[listID] = rows.compactMap { activityEntry(from: $0) }

        }
    }

    private func activityEntry(from row: ListActivityRow) -> ActivityEntry? {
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
            queuedUpsertItemIDs.removeAll { $0 == delete.itemID }
            pendingPushItemIDs.remove(itemID)
            serverFields.removeValue(forKey: itemID)
        }
        if !queuedDeletes.contains(delete) { queuedDeletes.append(delete) }
    }

    private func acknowledgeDelete(_ delete: QueuedDelete) {
        queuedDeletes.removeAll { $0 == delete }
        if let itemID = UUID(uuidString: delete.itemID) { itemJournal.acknowledgeDeletion(itemID: itemID) }
        schedulePersist()
    }

    private func sendQueuedDelete(_ delete: QueuedDelete) async {
        return await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            guard isCurrentOperation else { return }

            guard supabase.isAuthenticated, let itemID = UUID(uuidString: delete.itemID),
                  deletesInFlight.insert(delete.itemID).inserted else { return }
            defer { if isCurrentOperation { deletesInFlight.remove(delete.itemID) } }
            // An insert must finish before DELETE: otherwise a zero-row PATCH
            // could be acknowledged before the late insert recreates the item.
            await itemPushCoordinator.waitUntilIdle(itemID: itemID)
            guard isCurrentOperation, queuedDeletes.contains(delete) else { return }
            do {
                if try await supabase.softDeleteListItem(id: delete.itemID) {
                    acknowledgeDelete(delete)
                } else {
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
        if !queuedUpsertItemIDs.contains(itemID.uuidString) {
            queuedUpsertItemIDs.append(itemID.uuidString)
        }
    }

    private func flushQueues() async {
        return await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            guard isCurrentOperation else { return }

            guard supabase.isAuthenticated else { return }

            for key in Array(listMetadataJournal.pending.keys) {
                guard isCurrentOperation else { return }
                if let listID = UUID(uuidString: key) { await sendListMetadata(listID: listID) }
            }

            for delete in queuedDeletes {
                guard isCurrentOperation else { return }
                await sendQueuedDelete(delete)
            }

            for idString in queuedUpsertItemIDs {
                guard isCurrentOperation else { return }
                guard queuedUpsertItemIDs.contains(idString), let itemID = UUID(uuidString: idString) else { continue }
                guard let item = fetchItem(itemID), let list = item.list, list.isSharedRemotely, list.isVisibleToCurrentAccount else {
                    queuedUpsertItemIDs.removeAll { $0 == idString }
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

        }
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
        UserDefaults.standard.set(queuedUpsertItemIDs, forKey: upsertsQueueKey)
        persist(itemJournal, forKey: itemJournalKey)
        persist(listMetadataJournal, forKey: listMetadataJournalKey)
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
                if let id = UUID(uuidString: key), let list = fetchList(id), list.isSharedRemotely && list.isVisibleToCurrentAccount {
                    entry.fields.apply(to: list)
                }
            }
        }
        if let data = defaults.data(forKey: deletesQueueKey),
           let deletes = try? Self.jsonDecoder.decode([QueuedDelete].self, from: data) {
            queuedDeletes = deletes
        }
        queuedUpsertItemIDs = defaults.stringArray(forKey: upsertsQueueKey) ?? []
        if let data = defaults.data(forKey: itemJournalKey),
           let journal = try? Self.jsonDecoder.decode(OfflineItemJournal.self, from: data) {
            itemJournal = journal
            for (itemID, listID) in journal.deletions {
                let delete = QueuedDelete(itemID: itemID, listID: listID.uuidString)
                if !queuedDeletes.contains(delete) { queuedDeletes.append(delete) }
                queuedUpsertItemIDs.removeAll { $0 == itemID }
            }
            for (key, baseline) in journal.acknowledged {
                if let itemID = UUID(uuidString: key) { serverFields[itemID] = baseline.fields }
            }
            for (idString, entry) in journal.entries {
                guard let itemID = UUID(uuidString: idString),
                      !queuedDeletes.contains(where: { $0.itemID == idString }),
                      let list = fetchList(entry.listID), list.isSharedRemotely, list.isVisibleToCurrentAccount else { continue }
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
                if !queuedUpsertItemIDs.contains(idString) { queuedUpsertItemIDs.append(idString) }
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
        let lists = ((try? context.fetch(descriptor)) ?? []).filter { $0.isVisibleToCurrentAccount && $0.shareRole != "revoked" }
        let previous = sharedListIDs
        sharedListIDs = Set(lists.map(\.id))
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
            let pending = queuedUpsertItemIDs.contains(item.id.uuidString)
                || queuedDeletes.contains { $0.itemID == item.id.uuidString }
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
    /// presenters and drops every piece of sync state.
    private func forgetList(_ listID: UUID) {
        subscriberCounts.forget(listID)
        closeChannel(listID)
        sharedListIDs.remove(listID)
        membersByList.removeValue(forKey: listID)
        activityByList.removeValue(forKey: listID)
        resetSyncState(of: listID)
        pullCursor.forget(listID)
    }

    /// Drops unsent edits, queued deletes, baselines and the pull cursor, so
    /// the next (full) pull takes the server's copy wholesale.
    private func resetSyncState(of listID: UUID) {
        listMetadataJournal.remove(listID: listID)
        pullCursor.restart(listID)
        queuedDeletes.removeAll { $0.listID == listID.uuidString }
        let items = fetchList(listID)?.items ?? []
        let queued = Set(items.map(\.id.uuidString) + itemJournal.entries.filter { $0.value.listID == listID }.map(\.key))
        queuedUpsertItemIDs.removeAll { queued.contains($0) }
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
        return try await AccountOperation.$lease.withValue(AccountOperation.lease ?? supabase.accountLease) {
            try supabase.validate(AccountOperation.lease ?? supabase.accountLease)

            guard let base = baseline else {
                try await supabase.upsertListItemRows([out.fullBody])
                serverFields[out.itemID] = out.fields
                return
            }
            let patch = out.fields.changes(since: base)
            guard !patch.isEmpty else { return }
            let matched = try await supabase.patchListItemRow(id: out.itemID.uuidString, fields: patch)
            if !matched {
                try await supabase.upsertListItemRows([out.fullBody])
            }
            serverFields[out.itemID] = out.fields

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
        return hasher.finalize()
    }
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
