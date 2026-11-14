//
//  ContentView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import SwiftData
import CoreData
import WidgetKit
import Combine

struct ContentView: View {

    @Environment(\.modelContext) private var modelContext
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var supabase = SupabaseManager.shared
    @AppStorage("clearlist.nativeGroceryListID") private var nativeGroceryListID: String = ""
    @AppStorage("clearlist.smartSuggestions") private var smartSuggestions = true

    /// Set by the join deep link / AuthView when the user isn't signed in yet;
    /// redeemed automatically once authenticated.
    @AppStorage("clearlist.pendingInviteToken") private var pendingInviteToken: String = ""

    /// Drives the TabView selection so deep links (e.g. from widgets) can switch tabs.
    private let producingLease = SupabaseManager.shared.accountLease
    private var accountScope: String { producingLease.scope }
    private var isCurrentAccount: Bool { producingLease == supabase.accountLease }
    @State private var selectedTab = 0

    /// Written here, observed by HomeView to trigger list navigation from widgets.
    @AppStorage("clearlist.openListID") private var openListID: String = ""

    /// A join or recipe link that failed, or a notice about queued imports.
    @State private var notice: (title: String, message: String)?
    @State private var joinAfterNamePrompt: NameGatedAction?
    @State private var queueErrorMessage: String?
    /// Account migration and the App Group inbox scope are ready; the inbox
    /// steps wait for this, and a failed activation is retried on foreground.
    @State private var accountDataReady = false
    /// Imports already reported as having nowhere to go (alert once per batch).
    @State private var reportedStuckImports: Set<UUID> = []
    /// The starter Groceries list needs no further duplicate check this session.
    @State private var starterListSettled = false
    private let storeIsTemporary = StoreHealth.isTemporary
    @State private var companionRefreshTask: Task<Void, Never>?
    @State private var lastAIPermissions: [Bool] = []
    @State private var nowNextRefreshTask: Task<Void, Never>?
    @State private var lastLeaveReminders = LeaveReminders.isOn
    /// Receipts or AI permissions changed since the spending summary and the AI
    /// export's receipt sections were computed; list edits leave them alone.
    @State private var receiptDataIsStale = true
    @State private var aiReceiptSections: AIExportService.ReceiptSections?
    @State private var exportedAILists: [AIExportList]?
    /// Process-wide (survives the account remount): see `endStaleLiveActivitiesOnce`.
    private static var hasEndedStaleLiveActivities = false
    #if canImport(UIKit)
    /// A booking shared from the share sheet, waiting to be reviewed (M9b §1.12), and the ones put off until the
    /// next foreground.
    @State private var pendingBooking: InboxEntry<BookingImportItem>?
    @State private var keptBookings: Set<UUID> = []
    @State private var bookingToast: String?
    #endif

    var body: some View {
        // Native keeps the system tab bar; the other styles draw their own on
        // each tab's first screen (StyleTabBar, see styleTabBarVisibility).
        TabView(selection: $selectedTab) {
            HomeView(selectedTab: $selectedTab)
                .tabItem { Label("Lists",     systemImage: "list.bullet") }
                .tag(0)
            NavigationStack {
                AnalyticsView()
                    // Its rail's tab switch, where the bars stand down the side.
                    .environment(\.styleRailTabs, StyleRailTabs(selection: $selectedTab))
                    .styleTabBarVisibility()
                    .safeAreaInset(edge: .bottom, spacing: 0) {
                        if !Theme.current.usesSystemTabBar { StyleTabBar(selection: $selectedTab) }
                    }
            }
                .tabItem { Label("Analytics", systemImage: "chart.bar.fill") }
                .tag(1)
        }
        .safeAreaInset(edge: .top, spacing: 0) {
            if storeIsTemporary { TemporaryStoreBanner() }
        }
        .displayNamePrompt(before: $joinAfterNamePrompt)
        #if canImport(UIKit)
        .sheet(item: $pendingBooking) { entry in
            BookingImportView(target: .shared(entry), onAdded: { bookingToast = $0 }, onKeepForLater: { keptBookings.insert(entry.id) })
        }
        .overlay(alignment: .bottom) {
            if let message = bookingToast {
                BookingAddedToast(message: message) { bookingToast = nil }
                    .padding(.horizontal, 16)
                    .padding(.bottom, 72)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(.easeInOut(duration: 0.2), value: bookingToast)
        #endif
        .task {
            guard isCurrentAccount else { return }
            if scenePhase == .active { endStaleLiveActivitiesOnce() }
            guard !storeIsTemporary else { return }
            RememberedEmoji.shared.reload(from: modelContext)
            #if DEBUG
            StyleGallery.seedIfNeeded(in: modelContext)
            UITestTripSeed.seedIfRequested(in: modelContext)
            if StyleGallery.screen == "analytics" { selectedTab = 1 }
            #endif
            activateAccountData(reportingFailure: true)
            ClaudeReceiptService.migrateAPIKeyFromUserDefaultsIfNeeded()
            // Cooperative lists: register the didSave observer, reconcile shared
            // lists, and replay any offline mutation queues.
            SharedListSyncEngine.shared.configure(context: modelContext)
            seedOrSettleStarterList()
            deleteOrphanedItems()
            ReceiptMaintenance.runAtLaunch(in: modelContext)
            AppGroupService.sweepBookingFiles()
            #if DEBUG
            if accountDataReady { UITestBookingSeed.enqueueInboxIfRequested(accountScope: accountScope) }
            #endif
            applyExtensionQueues()
            archiveEndedPermanentTrips()
            updateListCompletionDates()
            if accountDataReady { pruneAppliedInboxMarkers() }
            refreshCompanionData()
            // Push all local lists to Supabase as initial backup (no-op if not
            // signed in) once per activation: a launch that isn't active yet is
            // backed up by the activation that follows. Plain Task (not detached):
            // ModelContext is bound to the main actor and must not be fetched
            // from off it — the await points inside syncAll keep the UI free anyway.
            if scenePhase == .active {
                Task { await SupabaseSyncService.syncAll(context: modelContext) }
            }
            // Redeem an invite captured before sign-in (cold launch via a link).
            redeemPendingInviteIfPossible()
            // Shared-list alerts: refresh this device's token (no prompt) and
            // send any report a closed app left behind.
            await ListAlerts.shared.enable(prompting: false)
            ListAlerts.shared.reportNow()
        }
        .onChange(of: supabase.isAuthenticated) { _, isAuthed in
            // Signed in from AuthView / Settings → redeem any waiting invite.
            if isAuthed { redeemPendingInviteIfPossible() }
        }
        .onChange(of: supabase.hasPendingAccountDeletion) { _, pending in
            guard !pending, isCurrentAccount, !storeIsTemporary else { return }
            SharedListSyncEngine.shared.handleScenePhaseActive()
        }
        .onChange(of: scenePhase) { oldPhase, newPhase in
            guard isCurrentAccount else { return }
            if newPhase == .active {
                endStaleLiveActivitiesOnce()
                guard !storeIsTemporary else { return }
                activateAccountData(reportingFailure: false)
                // Widget, Siri, Watch and Share Extension changes must land in
                // SwiftData before the snapshot below overwrites the App Group.
                #if canImport(UIKit)
                keptBookings.removeAll()
                #endif
                applyExtensionQueues()
                SharedListSyncEngine.shared.handleScenePhaseActive()
                seedOrSettleStarterList()
                archiveEndedPermanentTrips()
                // Run any recurring list resets that came due while closed, and
                // re-arm reset/reminder notifications.
                NotificationService.shared.reconcile(in: modelContext)
                updateListCompletionDates()
                // A new day, week or month moves the spending totals.
                receiptDataIsStale = true
                refreshCompanionData()
                // Supabase sync on every foreground — idempotent upserts.
                // Plain Task: keep ModelContext access on the main actor.
                Task {
                    await SupabaseSyncService.syncAll(context: modelContext)
                }
            } else if oldPhase == .active {
                // Publish the final edits before iOS suspends the app (once:
                // leaving goes active → inactive → background); waiting for
                // another foreground leaves widgets and Watch stale.
                try? modelContext.save()
                refreshCompanionData()
                // Leaving the app ends the pause: tell the list now.
                ListAlerts.shared.reportNow()
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: DispatchQueue.main)) { notification in
            if let savedContext = notification.object as? ModelContext, savedContext !== modelContext { return }
            let changes = Self.companionChanges(in: notification)
            if changes.receipts { receiptDataIsStale = true }
            if changes.lists || changes.receipts { scheduleCompanionRefresh() }
        }
        .onReceive(NotificationCenter.default.publisher(for: .NSPersistentStoreRemoteChange).receive(on: DispatchQueue.main)) { _ in
            // iCloud imports. In the foreground the next save or leaving the app
            // republishes; in the background nothing else would until the next launch.
            guard isCurrentAccount, !storeIsTemporary else { return }
            seedOrSettleStarterList()
            // Emoji chosen on another device.
            RememberedEmoji.shared.reload(from: modelContext)
            if scenePhase != .active { scheduleCompanionRefresh() }
        }
        .onReceive(NotificationCenter.default.publisher(for: UserDefaults.didChangeNotification).receive(on: DispatchQueue.main)) { _ in
            if LeaveReminders.isOn != lastLeaveReminders {
                lastLeaveReminders = LeaveReminders.isOn
                scheduleNowNextRefresh()
            }
            let permissions = aiPermissions
            guard permissions != lastAIPermissions else { return }
            lastAIPermissions = permissions
            receiptDataIsStale = true
            scheduleCompanionRefresh()
        }
        .onChange(of: TravelETAStore.shared.revision) { scheduleNowNextRefresh() }
        .onReceive(NotificationCenter.default.publisher(for: .nowNextRefreshRequested)) { _ in scheduleNowNextRefresh() }
        .onReceive(NotificationCenter.default.publisher(for: .appGroupQueueFailure)) { notification in
            queueErrorMessage = notification.userInfo?["message"] as? String
        }
        .onReceive(NotificationCenter.default.publisher(for: .companionInboxChanged)) { _ in
            // Posts arrive in bursts ("check off milk, eggs, bread"): apply each,
            // publish once.
            applyExtensionQueues()
            scheduleCompanionRefresh()
        }
        .onChange(of: openListID, initial: true) {
            // Widgets, Siri, deep links, joins and notifications open lists on the Lists tab.
            if !openListID.isEmpty { selectedTab = 0 }
        }
        .onOpenURL { url in
            handleDeepLink(url)
        }
        .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
            if let url = activity.webpageURL { handleDeepLink(url) }
        }
        .alert(notice?.title ?? "", isPresented: .init(
            get: { notice != nil },
            set: { if !$0 { notice = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(notice?.message ?? "")
        }
        .alert("Couldn't Save Changes", isPresented: .init(
            get: { queueErrorMessage != nil },
            set: { if !$0 { queueErrorMessage = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(queueErrorMessage ?? "")
        }
    }

    // MARK: - First Launch

    /// Shopping state doesn't survive the process, so a Live Activity left by the
    /// previous one would never be updated or ended: end it the first time this
    /// process comes to the foreground, before any shopping trip can start. Not at
    /// launch — a Live Activity button can relaunch the app in the background to
    /// handle its tap.
    private func endStaleLiveActivitiesOnce() {
        guard !Self.hasEndedStaleLiveActivities else { return }
        Self.hasEndedStaleLiveActivities = true
        ShoppingActivityService.shared.endAll()
    }

    /// Seeds the starter Groceries into an empty store (decided once per install),
    /// then removes it if it turns out to duplicate lists arriving from iCloud.
    private func seedOrSettleStarterList() {
        guard !starterListSettled else { return }
        if nativeGroceryListID.isEmpty {
            nativeGroceryListID = StarterGroceryList.seed(in: modelContext)?.id.uuidString ?? StarterGroceryList.notSeeded
        }
        guard let id = UUID(uuidString: nativeGroceryListID) else {
            starterListSettled = true
            return
        }
        starterListSettled = StarterGroceryList.settle(id, in: modelContext)
    }

    /// Account migration, then the App Group inbox scope. A failure is reported
    /// (at launch) and retried on the next foreground; everything that doesn't
    /// read the inbox keeps running meanwhile.
    private func activateAccountData(reportingFailure: Bool) {
        guard !accountDataReady else { return }
        do {
            try AccountDataMigration.prepare(in: modelContext, manager: supabase)
            try AppGroupService.activateAccountScope(accountScope, legacyOwnerScope: supabase.legacyOwnerScope)
            accountDataReady = true
        } catch {
            guard reportingFailure else { return }
            queueErrorMessage = "Changes from Siri, widgets, the Watch and the Share sheet will be added once Clearlist can open them; it will try again next time you open the app. (\(error.localizedDescription))"
        }
    }

    /// Finishes an undo-delete the app was killed in the middle of. Only the
    /// recorded item is touched: CloudKit can deliver items before their list
    /// relationship, so "has no list" alone doesn't mean abandoned.
    private func deleteOrphanedItems() {
        guard let pendingID = PendingItemDelete.recordedID else { return }
        PendingItemDelete.clear()
        let descriptor = FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == pendingID })
        guard let item = try? modelContext.fetch(descriptor).first, item.list == nil else { return }
        modelContext.delete(item)
    }

    // MARK: - Permanent Lists

    /// Archives and clears permanent lists shopped without pressing Finish, once
    /// that trip is over (see `PermanentListCycle.archiveEndedTrip`).
    private func archiveEndedPermanentTrips() {
        let descriptor = FetchDescriptor<ClearList>(predicate: #Predicate {
            $0.isPermanent && !$0.isArchived && !$0.isTemplate && !$0.isSharedRemotely
        })
        for list in (try? modelContext.fetch(descriptor)) ?? [] {
            PermanentListCycle.archiveEndedTrip(list, in: modelContext)
        }
    }

    // MARK: - App Group Sync

    private var aiPermissions: [Bool] {
        [AISettings.isEnabled, AISettings.canReadLists, AISettings.canReadSpending]
    }

    /// A travel answer arrived, the Leave Reminders setting changed or notifications were just allowed: Now and next is
    /// recomputed after a second (answers come in bursts).
    private func scheduleNowNextRefresh() {
        nowNextRefreshTask?.cancel()
        nowNextRefreshTask = Task { @MainActor in
            do { try await Task.sleep(for: .seconds(1)) }
            catch { return }
            guard isCurrentAccount, !storeIsTemporary, (try? AppGroupService.activeAccountScope()) == accountScope else { return }
            await NowNextService.shared.refresh(in: modelContext, accountScope: accountScope, isActive: scenePhase == .active)
        }
    }

    private func scheduleCompanionRefresh() {
        companionRefreshTask?.cancel()
        companionRefreshTask = Task { @MainActor in
            do { try await Task.sleep(for: .milliseconds(300)) }
            catch { return }
            refreshCompanionData()
        }
    }

    /// Which companion outputs a save can change: list snapshots (lists, items) and the
    /// receipt-derived spending summary / AI sections (receipts and nutrition). Purchase
    /// history feeds neither, though every grocery check-off saves it.
    static func companionChanges(in notification: Notification) -> (lists: Bool, receipts: Bool) {
        let keys: [ModelContext.NotificationKey] = [.insertedIdentifiers, .updatedIdentifiers, .deletedIdentifiers]
        let groups = keys.compactMap { notification.savedIdentifiers($0) }
        guard !groups.isEmpty else { return (true, true) }
        let entities = Set(groups.joined().map(\.entityName))
        return (!entities.isDisjoint(with: ["ClearList", "ListItem"]),
                !entities.isDisjoint(with: ["Receipt", "ReceiptItem", "NutritionCache"]))
    }

    /// Republishes the App Group snapshots. List snapshots are rebuilt every time
    /// but only reload widgets / reach the Watch when they changed; the spending
    /// summary and the AI receipt sections are recomputed only when stale. Until this
    /// account's App Group scope is active every write would be dropped, so nothing is
    /// computed (or remembered as published).
    private func refreshCompanionData() {
        guard isCurrentAccount, !storeIsTemporary,
              (try? AppGroupService.activeAccountScope()) == accountScope else { return }
        companionRefreshTask?.cancel()
        companionRefreshTask = nil
        let lists = activeLists()
        syncListsToAppGroup(lists)
        // A trip root's eventDate is an arbitrary noon on day 1; Now and next covers trips instead (M9a §2.8).
        EventCountdownActivityService.shared.sync(EventCountdownEvent.events(of: lists))

        Task {
            await NowNextService.shared.refresh(in: modelContext, accountScope: accountScope, isActive: scenePhase == .active)
        }

        let recomputed = receiptDataIsStale
        if recomputed {
            receiptDataIsStale = false
            lastAIPermissions = aiPermissions
            // Siri's spending summary and the AI export share one set of totals.
            let receiptData = AIExportService.receiptData(in: modelContext)
            AppGroupService.writeSpendingSummary(receiptData.summary, accountScope: accountScope)
            aiReceiptSections = receiptData.sections
        }
        let aiLists = AIExportService.exportLists(lists)
        guard recomputed || aiLists != exportedAILists else { return }
        exportedAILists = aiLists
        AIExportService.write(lists: aiLists, sections: aiReceiptSections, accountScope: accountScope)
    }

    /// This account's open lists (not archived, not templates) in Home order, so
    /// companions show them as Home does and unchanged data encodes identically.
    private func activeLists() -> [ClearList] {
        let descriptor = FetchDescriptor<ClearList>(predicate: #Predicate { !$0.isArchived && !$0.isTemplate })
        return ClearList.inHomeOrder(((try? modelContext.fetch(descriptor)) ?? []).filter { $0.isVisible(in: accountScope) && $0.isEverydayList })
    }

    /// The list Siri, widgets and the Watch treat as groceries — this device's own
    /// Groceries while it is writable, else the first writable grocery list — and
    /// failing that, for imports with nowhere else to go, the first writable list.
    static func primaryWritableList(in lists: [ClearList], preferredID: String) -> ClearList? {
        let writable = lists.filter { !$0.isSharedViewer }
        let groceries = writable.filter { $0.listType == .grocery }
        return groceries.first { $0.id.uuidString == preferredID } ?? groceries.first ?? writable.first
    }

    /// Where a queued import lands: its own list while that is open and writable,
    /// else `fallback`; nil keeps it queued.
    static func importDestination(listID: String, in lists: [ClearList], fallback: ClearList?) -> ClearList? {
        let id = UUID(uuidString: listID)
        return lists.first { $0.id == id && !$0.isSharedViewer } ?? fallback
    }

    /// What widgets, the Watch and Siri see of `lists`, in list order. Crossed-out
    /// items are left out (decision D3), so every companion row and count ignores
    /// them with no change to the snapshot format or to older Watch builds.
    static func widgetSnapshots(of lists: [ClearList], accountScope: String) -> [WidgetListSnapshot] {
        lists.map { list in
            WidgetListSnapshot(
                id:             list.id.uuidString,
                name:           list.name,
                emoji:          list.emoji,
                accentColorHex: list.accentColorHex,
                isPinned:       list.isPinned,
                // Finite values only: one NaN would fail the whole JSON payload.
                budget:         ServerBounds.amount(list.budget),
                estimatedSpend: ServerBounds.amount(list.estimatedTotal),
                eventDate:      list.eventDate,
                items:          list.orderedItems.filter { !$0.isCrossedOut }.map { item in
                    WidgetItemSnapshot(
                        id:        item.id.uuidString,
                        name:      item.name,
                        emoji:     ItemEmoji.shown(for: item) ?? "",
                        quantity:  ServerBounds.quantity(item.quantity),
                        unit:      item.unit,
                        isChecked: item.isChecked,
                        category:  item.category.rawValue
                    )
                },
                accountScope: accountScope,
                isReadOnly: list.isSharedViewer
            )
        }
    }

    /// Writes list summaries (for Share Extension / AppIntent) and full snapshots
    /// (for widget and Watch) to the shared App Group.
    private func syncListsToAppGroup(_ allLists: [ClearList]) {
        // List summaries — Share Extension / AppIntent picker
        AppGroupService.syncLists(allLists.filter { !$0.isSharedViewer }.map {
            ListSummary(id: $0.id.uuidString, name: $0.name, emoji: $0.emoji, accentColorHex: $0.accentColorHex, accountScope: accountScope)
        }, accountScope: accountScope)

        // Full snapshots — widget rendering
        let snapshots = Self.widgetSnapshots(of: allLists, accountScope: accountScope)

        // Grocery list ID — used by Siri intents and Watch to find the primary grocery list
        let primary = Self.primaryWritableList(in: allLists, preferredID: nativeGroceryListID)
        let primaryID = primary.flatMap { $0.listType == .grocery ? $0.id.uuidString : nil } ?? ""

        let widgetChanged = AppGroupService.writeWidgetData(snapshots, accountScope: accountScope)
        let groceryChanged = AppGroupService.writeGroceryListID(primaryID, accountScope: accountScope)
        if widgetChanged || groceryChanged { WidgetCenter.shared.reloadAllTimelines() }
        // Compared with what the Watch last received, not with the App Group: an
        // intent's optimistic snapshot edit already reloaded widgets but not the Watch.
        WatchConnectivityService.shared.sendListsToWatch(snapshots, groceryListID: primaryID, accountScope: accountScope)
    }

    // MARK: - List Completion Tracking

    /// Sets `completedAt` on lists that just became 100% complete, and clears it
    /// if items have been unchecked. Skips permanent lists (they self-reset).
    private func updateListCompletionDates() {
        let descriptor = FetchDescriptor<ClearList>(
            predicate: #Predicate<ClearList> {
                $0.isArchived == false && $0.parentListID == nil && $0.isPermanent == false && $0.isTemplate == false
            }
        )
        guard let activeLists = try? modelContext.fetch(descriptor) else { return }

        for list in activeLists where list.isVisible(in: accountScope) && !list.isSharedViewer {
            guard !list.items.isEmpty else {
                list.completedAt = nil
                continue
            }
            let isComplete = list.progress >= 1.0
            if isComplete && list.completedAt == nil {
                list.completedAt = Date()
            } else if !isComplete && list.completedAt != nil {
                list.completedAt = nil
            }
        }
    }

    // MARK: - Extension Queues

    private func applyExtensionQueues() {
        guard accountDataReady else { return }
        processImportQueue()
        processToggleQueue()
        processTravelImportQueue()
        processCreateListQueue()
        presentBookingImports()
    }

    // MARK: - Booking Import Queue

    /// Shows the oldest shared booking not put off (M9b §1.12) when nothing else is being reviewed. It stays queued
    /// until the person adds it or discards it, and nothing is written to a trip before then.
    private func presentBookingImports() {
        #if canImport(UIKit)
        guard isCurrentAccount, pendingBooking == nil,
              let queue = readInbox({ try AppGroupService.readBookingQueue(accountScope: accountScope) }),
              let next = queue.first(where: { !keptBookings.contains($0.id) }) else { return }
        pendingBooking = next
        #endif
    }

    // MARK: - Import Queue

    /// Processes items queued by the Share Extension or AppIntent into SwiftData.
    /// Items whose list was deleted, archived or became read-only go to the
    /// primary list (with a notice) rather than wait forever.
    private func processImportQueue() {
        guard isCurrentAccount, let queue = readInbox({ try AppGroupService.readQueue(accountScope: accountScope) }) else { return }
        guard !queue.isEmpty else { return }
        guard prepareQueueChanges() else { return }

        let lists = activeLists()
        let fallback = Self.primaryWritableList(in: lists, preferredID: nativeGroceryListID)
        guard let applied = appliedInboxIDs(in: queue) else { return }
        var completed = applied
        var stuck: Set<UUID> = []
        var redirectedCount = 0
        for envelope in queue where !applied.contains(envelope.id) {
            let entry = envelope.payload
            guard let list = Self.importDestination(listID: entry.listID, in: lists, fallback: fallback) else {
                stuck.insert(envelope.id)
                continue
            }
            if list.id != UUID(uuidString: entry.listID) { redirectedCount += entry.items.count }
            modelContext.insert(AppliedInboxOperation(operationID: envelope.id, accountScope: accountScope))
            completed.insert(envelope.id)
            var sortOrder = list.nextSortOrder
            for imp in entry.items {
                // An import without its own amount gets the remembered one, as typed adds do.
                let amount = imp.quantity == 1 && imp.unit == "each"
                    ? ListDetailView.defaultAmount(for: imp.name, smartSuggestions: smartSuggestions, in: modelContext)
                    : (quantity: imp.quantity, unit: imp.unit)
                let resolved = CustomEmojiService.listItemStyle(imp.name, in: modelContext)
                let item = ListItem(
                    name:         imp.name,
                    emoji:        resolved.emoji,
                    quantity:     amount.quantity,
                    unit:         amount.unit,
                    category:     resolved.category,
                    recipeSource: entry.recipeSource,
                    sortOrder:    sortOrder
                )
                sortOrder += 1
                item.list = list
                modelContext.insert(item)
            }
            list.markAsUpdated()
        }
        if commitQueueChanges() {
            acknowledgeInbox(completed) { try AppGroupService.clearQueue(processedIDs: $0, accountScope: accountScope) }
            if redirectedCount > 0, let fallback {
                notice = ("Added to \(fallback.name)",
                          "\(redirectedCount) \(redirectedCount == 1 ? "item" : "items") from Siri or the Share sheet went to \(fallback.name): the list \(redirectedCount == 1 ? "it was" : "they were") sent to was deleted, archived or is read-only.")
            }
        }
        if !stuck.isSubset(of: reportedStuckImports) {
            reportedStuckImports.formUnion(stuck)
            queueErrorMessage = "Items from Siri or the Share sheet are waiting for a list to go to. Create a list and they'll be added next time you open Clearlist."
        }
    }

    // MARK: - Widget Toggle Queue

    /// Applies check/uncheck taps from the widget, Watch, Siri and Live Activity
    /// to SwiftData, keeping purchase history in step like in-app check-offs.
    private func processToggleQueue() {
        guard isCurrentAccount, let queue = readInbox({ try AppGroupService.readToggleQueue(accountScope: accountScope) }) else { return }
        guard !queue.isEmpty else { return }
        guard prepareQueueChanges() else { return }

        let targetIDs = queue.compactMap { UUID(uuidString: $0.payload.itemID) }
        guard let targets = try? modelContext.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { targetIDs.contains($0.id) })) else { return }
        let itemsByID = Dictionary(targets.filter { $0.list?.isVisible(in: accountScope) == true }.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        guard let applied = appliedInboxIDs(in: queue) else { return }
        for envelope in queue where !applied.contains(envelope.id) {
            modelContext.insert(AppliedInboxOperation(operationID: envelope.id, accountScope: accountScope))
            let toggle = envelope.payload
            guard let itemID = UUID(uuidString: toggle.itemID), let item = itemsByID[itemID] else { continue }
            let wasChecked = item.isChecked
            guard ExtensionItemMutation.apply(toggle, to: item), item.isChecked != wasChecked,
                  let list = item.list, list.listType == .grocery else { continue }
            if item.isChecked {
                PurchaseHistoryService.record(item, listName: list.name, in: modelContext)
            } else {
                PurchaseHistoryService.unrecord(item, in: modelContext)
            }
        }
        if commitQueueChanges() { acknowledgeInbox(Set(queue.map(\.id))) { try AppGroupService.clearToggleQueue(processedIDs: $0, accountScope: accountScope) } }
    }

    // MARK: - Travel Import Queue

    /// Processes travel bookings shared from the Share Extension into DetectedTrips + packing lists.
    private func processTravelImportQueue() {
        guard isCurrentAccount, let travelItems = readInbox({ try AppGroupService.readTravelQueue(accountScope: accountScope) }) else { return }
        guard !travelItems.isEmpty else { return }
        guard prepareQueueChanges() else { return }

        guard let applied = appliedInboxIDs(in: travelItems) else { return }
        for envelope in travelItems where !applied.contains(envelope.id) {
            modelContext.insert(AppliedInboxOperation(operationID: envelope.id, accountScope: accountScope))
            let item = envelope.payload
            let startDate = item.startDate ?? .now
            let trip = DetectedTrip(
                destination: item.destination,
                startDate: startDate,
                endDate: item.endDate ?? startDate.addingTimeInterval(7 * 24 * 60 * 60),
                tripTypeRaw: item.tripTypeRaw,
                weatherCategoryRaw: item.weatherCategoryRaw,
                source: "shareSheet",
                rawText: item.rawText
            )
            modelContext.insert(trip)

            let list = PackingListGenerator.generate(for: trip, in: modelContext)
            trip.isConvertedToList = true
            trip.convertedListID = list.id
        }

        if commitQueueChanges() { acknowledgeInbox(Set(travelItems.map(\.id))) { try AppGroupService.clearTravelQueue(processedIDs: $0, accountScope: accountScope) } }
    }

    // MARK: - Create List Queue

    /// Processes list-creation requests queued by AI intents.
    private func processCreateListQueue() {
        guard isCurrentAccount, let queue = readInbox({ try AppGroupService.readCreateListQueue(accountScope: accountScope) }) else { return }
        guard !queue.isEmpty else { return }
        guard prepareQueueChanges() else { return }

        guard let applied = appliedInboxIDs(in: queue) else { return }
        for envelope in queue where !applied.contains(envelope.id) {
            modelContext.insert(AppliedInboxOperation(operationID: envelope.id, accountScope: accountScope))
            let entry = envelope.payload
            let listType = ListType(lenientRawValue: entry.listTypeRaw) ?? .general
            let emoji = entry.emoji ?? listType.defaultEmoji
            let list = ClearList(
                name: entry.name,
                emoji: emoji,
                listType: listType,
                accentColorHex: "#007AFF"
            )
            AccountDataMigration.bindNewPersonalList(list)
            modelContext.insert(list)

            for (index, itemName) in entry.itemNames.enumerated() {
                let resolved = CustomEmojiService.listItemStyle(itemName, in: modelContext)
                let item = ListItem(
                    name:      itemName,
                    emoji:     resolved.emoji,
                    category:  resolved.category,
                    sortOrder: index
                )
                item.list = list
                modelContext.insert(item)
            }
        }
        if commitQueueChanges() { acknowledgeInbox(Set(queue.map(\.id))) { try AppGroupService.clearCreateListQueue(processedIDs: $0, accountScope: accountScope) } }
    }

    /// Markers of batch operations already applied by a pass whose acknowledgment
    /// failed, so the retry never applies them twice. Fetches only this batch's IDs.
    static func appliedInboxMarkers(for ids: [UUID], accountScope: String, in context: ModelContext) throws -> [AppliedInboxOperation] {
        try context.fetch(FetchDescriptor<AppliedInboxOperation>(predicate: #Predicate {
            ids.contains($0.operationID) && $0.accountScope == accountScope
        }))
    }

    private func appliedInboxIDs<T>(in queue: [InboxEntry<T>]) -> Set<UUID>? {
        readInbox { Set(try Self.appliedInboxMarkers(for: queue.map(\.id), accountScope: accountScope, in: modelContext).map(\.operationID)) }
    }

    private func readInbox<T>(_ read: () throws -> T) -> T? {
        do { return try read() }
        catch { queueErrorMessage = error.localizedDescription; return nil }
    }

    /// Acknowledged operations can't be read again, so their markers go too.
    private func acknowledgeInbox(_ ids: Set<UUID>, _ acknowledge: (Set<UUID>) throws -> Void) {
        do { try acknowledge(ids) }
        catch { queueErrorMessage = error.localizedDescription; return }
        let markers = (try? Self.appliedInboxMarkers(for: Array(ids), accountScope: accountScope, in: modelContext)) ?? []
        for marker in markers { modelContext.delete(marker) }
    }

    /// Earlier builds kept every marker: drop those whose operation has left the inbox.
    private func pruneAppliedInboxMarkers() {
        let scope = accountScope
        guard let pending = try? AppGroupService.pendingOperationIDs(accountScope: scope),
              let markers = try? modelContext.fetch(FetchDescriptor<AppliedInboxOperation>(predicate: #Predicate { $0.accountScope == scope }))
        else { return }
        for marker in markers where !pending.contains(marker.operationID) { modelContext.delete(marker) }
    }

    /// Preserve unrelated edits before applying a queue batch, so a failed
    /// batch can be rolled back and safely retried without duplicate imports.
    private func prepareQueueChanges() -> Bool {
        do {
            if modelContext.hasChanges { try modelContext.save() }
            return true
        } catch {
            queueErrorMessage = "Your imported changes are still queued. Free up storage or restart Clearlist, then try again."
            return false
        }
    }

    private func commitQueueChanges() -> Bool {
        do {
            try modelContext.save()
            return true
        } catch {
            modelContext.rollback()
            queueErrorMessage = "Your imported changes are still queued. Free up storage or restart Clearlist, then try again."
            return false
        }
    }

    // MARK: - Deep Link Handler

    private func handleDeepLink(_ url: URL) {
        guard isCurrentAccount, !storeIsTemporary else { return }
        if ClearlistApp.joinToken(from: url) != nil {
            if let token = OutgoingShare.incomingToken(from: url) { handleJoinToken(token) }
            return
        }
        guard
            url.scheme?.lowercased() == "clearlist",
            let comps = URLComponents(url: url, resolvingAgainstBaseURL: false)
        else { return }

        switch url.host?.lowercased() {
        case "additems": handleAddItemsLink(comps)
        case "list":     handleOpenListLink(comps)
        case "recipe":   handleRecipeLink(comps)
        default: break
        }
    }

    /// `clearlist://joinList?token=XXXX` (or the https join link) — accepts a
    /// shared-list invite, pulls the list + items from Supabase, and navigates to it.
    private func handleJoinToken(_ token: String) {
        // Cold launches deliver onOpenURL before .task runs — make sure the
        // engine has a ModelContext (configure is idempotent).
        SharedListSyncEngine.shared.configure(context: modelContext)

        // Not signed in yet (e.g. skipped auth) — stash and prompt; the token
        // is redeemed automatically once the user signs in (Settings → Account).
        guard supabase.isAuthenticated else {
            pendingInviteToken = token
            notice = ("Couldn't Join List", "Sign in to join this shared list — open Settings → Account to sign in, and you'll join automatically.")
            return
        }
        redeemInvite(token: token)
    }

    /// Joins via the engine (once the user has a name to join under, or chose
    /// not to give one) and navigates to the list on success.
    private func redeemInvite(token: String) {
        joinAfterNamePrompt = NameGatedAction { join(token: token) }
    }

    private func join(token: String) {
        Task {
            do {
                try supabase.validate(producingLease)
                let listID = try await SharedListSyncEngine.shared.joinList(token: token)
                try supabase.validate(producingLease)
                openListID = listID.uuidString   // HomeView observes and navigates
            } catch {
                notice = ("Couldn't Join List", error.localizedDescription)
            }
        }
    }

    /// Redeems a token captured before authentication, once signed in.
    private func redeemPendingInviteIfPossible() {
        guard supabase.isAuthenticated, !pendingInviteToken.isEmpty, !storeIsTemporary else { return }
        let token = pendingInviteToken
        pendingInviteToken = ""
        SharedListSyncEngine.shared.configure(context: modelContext)
        redeemInvite(token: token)
    }

    /// `clearlist://addItems?listId=UUID&items=item1,item2&recipe=RecipeName`
    private func handleAddItemsLink(_ comps: URLComponents) {
        var params: [String: String] = [:]
        comps.queryItems?.forEach { params[$0.name] = $0.value ?? "" }

        guard
            let listId     = params["listId"], !listId.isEmpty,
            let itemsParam = params["items"],  !itemsParam.isEmpty
        else { return }

        let recipe   = params["recipe"].flatMap { $0.isEmpty ? nil : $0 }
        let allLists = (try? modelContext.fetch(FetchDescriptor<ClearList>())) ?? []
        guard let list = allLists.first(where: { $0.id.uuidString == listId && $0.isVisible(in: accountScope) && !$0.isSharedViewer }) else { return }

        var sortOrder = list.nextSortOrder
        itemsParam
            .components(separatedBy: ",")
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }
            .forEach { name in
                let resolved = CustomEmojiService.listItemStyle(name, in: modelContext)
                let item = ListItem(
                    name:         name,
                    emoji:        resolved.emoji,
                    category:     resolved.category,
                    recipeSource: recipe,
                    sortOrder:    sortOrder
                )
                sortOrder += 1
                item.list = list
                modelContext.insert(item)
            }
        list.markAsUpdated()
    }

    /// `clearlist://list?id=UUID` — tapping a widget opens the specific list.
    private func handleOpenListLink(_ comps: URLComponents) {
        var params: [String: String] = [:]
        comps.queryItems?.forEach { params[$0.name] = $0.value ?? "" }
        guard let id = params["id"], !id.isEmpty else { return }
        // A Now and next tap also names the trip day (`&stop=…&day=…`); the trip's screen opens it once (M9a §2.8).
        TripDayLink.record(stop: params["stop"], day: params["day"])
        openListID = id   // HomeView observes and navigates
    }

    /// `clearlist://recipe?code=XXXXXX` — imports a shared recipe's ingredients
    /// into the primary grocery list (else the first writable list) and opens it.
    private func handleRecipeLink(_ comps: URLComponents) {
        var params: [String: String] = [:]
        comps.queryItems?.forEach { params[$0.name] = $0.value ?? "" }
        guard let code = params["code"], !code.isEmpty else { return }

        Task {
            do {
                try supabase.validate(producingLease)
                let recipe      = try await SupabaseManager.shared.fetchRecipe(shareCode: code)
                try supabase.validate(producingLease)
                let ingredients = try await SupabaseManager.shared.fetchIngredients(for: recipe.id)
                try supabase.validate(producingLease)

                guard let list = Self.primaryWritableList(in: activeLists(), preferredID: nativeGroceryListID) else {
                    notice = ("Couldn't Import Recipe", "Create a list first, then open the recipe link again.")
                    return
                }
                let listID = list.id.uuidString

                var sortOrder = list.nextSortOrder
                for ingredient in ingredients {
                    let style = Self.itemStyle(for: ingredient, in: modelContext)
                    let item = ListItem(
                        name:         ingredient.name,
                        emoji:        style.emoji,
                        quantity:     ingredient.quantity ?? 1,
                        unit:         ingredient.unit ?? "each",
                        category:     style.category,
                        recipeSource: recipe.title,
                        sortOrder:    sortOrder
                    )
                    sortOrder += 1
                    item.list = list
                    modelContext.insert(item)
                }
                list.markAsUpdated()
                openListID = listID

                // Logging the import is best-effort and needn't hold up the list.
                await SupabaseManager.shared.recordRecipeImport(recipeId: recipe.id, listId: listID)
            } catch is CancellationError {
                // The account changed: the import belongs to the old one.
            } catch {
                guard isCurrentAccount else { return }
                notice = ("Couldn't Import Recipe", error.localizedDescription)
            }
        }
    }

    /// Emoji and aisle for a shared-recipe ingredient: the user's saved emoji for
    /// the item name (none otherwise, not even the recipe's); the recipe's aisle
    /// when it names a known one, else the catalog's for the normalised name.
    static func itemStyle(for ingredient: SharedRecipeIngredient, in context: ModelContext) -> (emoji: String, category: AisleCategory) {
        let emoji = CustomEmojiService.customEmoji(for: ingredient.name, in: context) ?? ""
        let category = AisleCategory(rawValue: ingredient.groceryCategory)
            ?? EmojiMatchingService.bestMatch(for: ingredient.normalizedName)?.category ?? .other
        return (emoji, category)
    }
}

/// Shown for a whole session that runs on a temporary store (see `StoreHealth`).
private struct TemporaryStoreBanner: View {
    var body: some View {
        Label {
            VStack(alignment: .leading, spacing: 2) {
                Text("Your saved lists couldn't be opened")
                    .font(.app(.subheadline, weight: .semibold))
                Text("Changes you make now won't be kept. Restart Clearlist; if this keeps happening, free up storage on this device or update the app.")
                    .font(.app(.footnote))
            }
        } icon: {
            Image(systemName: "exclamationmark.triangle.fill")
        }
        .foregroundStyle(.white)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(Color.red)
        .accessibilityElement(children: .combine)
    }
}

#Preview {
    ContentView()
        .modelContainer(.preview)
}
