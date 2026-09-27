//
//  ContentView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import SwiftData
import WidgetKit
import Combine

struct ContentView: View {

    @Environment(\.modelContext) private var modelContext
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var supabase = SupabaseManager.shared
    @AppStorage("clearlist.nativeGroceryListID") private var nativeGroceryListID: String = ""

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

    /// Error surfaced when a clearlist://joinList deep link can't be redeemed.
    @State private var joinErrorMessage: String?
    @State private var queueErrorMessage: String?
    @State private var companionRefreshTask: Task<Void, Never>?
    @State private var lastAIPermissions: [Bool] = []
    /// Process-wide (survives the account remount): see `endStaleLiveActivitiesOnce`.
    private static var hasEndedStaleLiveActivities = false

    var body: some View {
        TabView(selection: $selectedTab) {
            HomeView()
                .tabItem { Label("Lists",     systemImage: "list.bullet") }
                .tag(0)
            NavigationStack {
                AnalyticsView()
            }
                .tabItem { Label("Analytics", systemImage: "chart.bar.fill") }
                .tag(1)
        }
        .task {
            guard isCurrentAccount else { return }
            if scenePhase == .active { endStaleLiveActivitiesOnce() }
            do {
                try AccountDataMigration.prepare(in: modelContext, manager: supabase)
                try AppGroupService.activateAccountScope(accountScope, legacyOwnerScope: supabase.legacyOwnerScope)
            } catch {
                queueErrorMessage = error.localizedDescription
                return
            }
            ClaudeReceiptService.migrateAPIKeyFromUserDefaultsIfNeeded()
            // Cooperative lists: register the didSave observer, reconcile shared
            // lists, and replay any offline mutation queues.
            SharedListSyncEngine.shared.configure(context: modelContext)
            seedNativeGroceryListIfNeeded()
            deleteOrphanedItems()
            applyExtensionQueues()
            clearCollectedFromPermanentLists()
            resetPermanentListBudgetsIfNeeded()
            updateListCompletionDates()
            refreshCompanionData()
            // Push all local lists to Supabase as initial backup (no-op if not
            // signed in). Plain Task (not detached): ModelContext is bound to
            // the main actor and must not be fetched from off it — the await
            // points inside syncAll keep the UI free anyway.
            Task {
                await SupabaseSyncService.syncAll(context: modelContext)
            }
            // Redeem an invite captured before sign-in (cold launch via a link).
            redeemPendingInviteIfPossible()
        }
        .onChange(of: supabase.isAuthenticated) { _, isAuthed in
            // Signed in from AuthView / Settings → redeem any waiting invite.
            if isAuthed { redeemPendingInviteIfPossible() }
        }
        .onChange(of: supabase.hasPendingAccountDeletion) { _, pending in
            guard !pending, isCurrentAccount else { return }
            SharedListSyncEngine.shared.handleScenePhaseActive()
        }
        .onChange(of: scenePhase) { _, newPhase in
            guard isCurrentAccount else { return }
            if newPhase == .active {
                endStaleLiveActivitiesOnce()
                // Widget, Siri, Watch and Share Extension changes must land in
                // SwiftData before the snapshot below overwrites the App Group.
                applyExtensionQueues()
                SharedListSyncEngine.shared.handleScenePhaseActive()
                clearCollectedFromPermanentLists()
                resetPermanentListBudgetsIfNeeded()
                updateListCompletionDates()
                refreshCompanionData()
                // Supabase sync on every foreground — idempotent upserts.
                // Plain Task: keep ModelContext access on the main actor.
                Task {
                    await SupabaseSyncService.syncAll(context: modelContext)
                }
            } else {
                // Publish the final edits before iOS suspends the app; waiting
                // for another foreground leaves widgets and Watch stale.
                try? modelContext.save()
                refreshCompanionData()
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: DispatchQueue.main)) { notification in
            if let savedContext = notification.object as? ModelContext, savedContext !== modelContext { return }
            scheduleCompanionRefresh()
        }
        .onReceive(NotificationCenter.default.publisher(for: UserDefaults.didChangeNotification).receive(on: DispatchQueue.main)) { _ in
            let permissions = aiPermissions
            guard permissions != lastAIPermissions else { return }
            lastAIPermissions = permissions
            scheduleCompanionRefresh()
        }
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
        .alert("Couldn't Join List", isPresented: .init(
            get: { joinErrorMessage != nil },
            set: { if !$0 { joinErrorMessage = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(joinErrorMessage ?? "")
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

    private func seedNativeGroceryListIfNeeded() {
        guard nativeGroceryListID.isEmpty else { return }
        let list = ClearList(
            name:           "Groceries",
            emoji:          "🛒",
            listType:       .grocery,
            accentColorHex: "#34C759"
        )
        list.isPinned = true
        AccountDataMigration.bindNewPersonalList(list)
        modelContext.insert(list)
        nativeGroceryListID = list.id.uuidString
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

    // MARK: - Clear Collected Items

    /// Deletes checked items from permanent (reuse) lists on every foreground.
    /// 5-minute grace period protects against accidental taps.
    private func clearCollectedFromPermanentLists() {
        let descriptor = FetchDescriptor<ClearList>(
            predicate: #Predicate<ClearList> {
                $0.isPermanent == true && $0.isArchived == false && $0.isTemplate == false
            }
        )
        guard let permanentLists = try? modelContext.fetch(descriptor) else { return }

        let cutoff = Date().addingTimeInterval(-300) // 5 minutes ago
        var didDelete = false

        for list in permanentLists where list.isVisible(in: accountScope) && !list.isSharedViewer {
            let staleChecked = list.items.filter {
                $0.isChecked && ($0.checkedAt ?? .distantPast) < cutoff
            }
            for item in staleChecked {
                SharedListSyncEngine.shared.itemWillBeDeleted(item, from: list)
                modelContext.delete(item)
                didDelete = true
            }
        }

        if didDelete {
            WidgetCenter.shared.reloadAllTimelines()
        }
    }

    // MARK: - App Group Sync

    private var aiPermissions: [Bool] {
        [AISettings.isEnabled, AISettings.canReadLists, AISettings.canReadSpending]
    }

    private func scheduleCompanionRefresh() {
        companionRefreshTask?.cancel()
        companionRefreshTask = Task { @MainActor in
            do { try await Task.sleep(for: .milliseconds(300)) }
            catch { return }
            refreshCompanionData()
        }
    }

    private func refreshCompanionData() {
        guard isCurrentAccount else { return }
        companionRefreshTask?.cancel()
        companionRefreshTask = nil
        lastAIPermissions = aiPermissions
        syncListsToAppGroup()
        syncSpendingSummary()
        AIExportService.syncAIExport(in: modelContext, accountScope: accountScope)
    }

    /// Writes list summaries (for Share Extension / AppIntent) and full snapshots
    /// (for widget) to the shared App Group UserDefaults, then reloads widget timelines.
    private func syncListsToAppGroup() {
        let allLists = ((try? modelContext.fetch(FetchDescriptor<ClearList>())) ?? [])
            .filter { !$0.isArchived && !$0.isTemplate && $0.isVisible(in: accountScope) }

        // List summaries — Share Extension / AppIntent picker
        AppGroupService.syncLists(allLists.filter { !$0.isSharedViewer }.map {
            ListSummary(id: $0.id.uuidString, name: $0.name, emoji: $0.emoji, accentColorHex: $0.accentColorHex, accountScope: accountScope)
        }, accountScope: accountScope)

        // Full snapshots — widget rendering
        AppGroupService.writeWidgetData(allLists.map { list in
            WidgetListSnapshot(
                id:             list.id.uuidString,
                name:           list.name,
                emoji:          list.emoji,
                accentColorHex: list.accentColorHex,
                isPinned:       list.isPinned,
                budget:         list.budget,
                estimatedSpend: list.estimatedTotal,
                items:          list.items.map { item in
                    WidgetItemSnapshot(
                        id:        item.id.uuidString,
                        name:      item.name,
                        emoji:     item.emoji,
                        quantity:  item.quantity,
                        unit:      item.unit,
                        isChecked: item.isChecked,
                        category:  item.category.rawValue
                    )
                },
                accountScope: accountScope,
                isReadOnly: list.isSharedViewer
            )
        }, accountScope: accountScope)

        // Grocery list ID — used by Siri intents and Watch to find the primary grocery list
        let writableGroceries = allLists.filter { $0.listType == .grocery && !$0.isSharedViewer }
        let primaryID = writableGroceries.first { $0.id.uuidString == nativeGroceryListID }?.id.uuidString
            ?? writableGroceries.first?.id.uuidString ?? ""
        AppGroupService.writeGroceryListID(primaryID, accountScope: accountScope)

        WidgetCenter.shared.reloadAllTimelines()

        // Push latest data to Apple Watch
        WatchConnectivityService.shared.sendListsToWatch()
    }

    // MARK: - Budget Carryover

    /// For permanent lists with a budget, checks whether the weekly window has rolled over.
    /// If so, records the difference (savings or overage) into `budgetCarryover` and
    /// advances `weeklyBudgetResetDate` to the start of the current week.
    private func resetPermanentListBudgetsIfNeeded() {
        let calendar = Calendar.current
        guard let weekStart = calendar.dateInterval(of: .weekOfYear, for: .now)?.start else { return }

        let descriptor = FetchDescriptor<ClearList>(
            predicate: #Predicate<ClearList> { $0.isPermanent == true && $0.isArchived == false }
        )
        guard let permanentLists = try? modelContext.fetch(descriptor) else { return }

        for list in permanentLists where list.isVisible(in: accountScope) && !list.isSharedViewer {
            guard let budget = list.budget, budget > 0 else { continue }

            // First time setting up the reset date
            if list.weeklyBudgetResetDate == nil {
                list.weeklyBudgetResetDate = weekStart
                continue
            }

            guard let resetDate = list.weeklyBudgetResetDate,
                  resetDate < weekStart else { continue }

            // A new week has started — compute the carryover for the completed week
            let spent = list.estimatedTotal ?? 0
            let weekDelta = budget - spent  // positive = saved, negative = overspent
            let previous = list.budgetCarryover ?? 0
            list.budgetCarryover = previous + weekDelta
            list.weeklyBudgetResetDate = weekStart
        }
    }

    // MARK: - List Completion Tracking

    /// Sets `completedAt` on lists that just became 100% complete, and clears it
    /// if items have been unchecked. Skips permanent lists (they self-reset).
    private func updateListCompletionDates() {
        let descriptor = FetchDescriptor<ClearList>(
            predicate: #Predicate<ClearList> {
                $0.isArchived == false && $0.isPermanent == false && $0.isTemplate == false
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

    // MARK: - Spending Summary Sync

    /// Pre-computes spending data for Siri intents so they don't need SwiftData.
    private func syncSpendingSummary() {
        let calendar = Calendar.current
        guard let monthInterval = calendar.dateInterval(of: .month, for: .now),
              let lastMonthStart = calendar.date(byAdding: .month, value: -1, to: monthInterval.start),
              let weekInterval = calendar.dateInterval(of: .weekOfYear, for: .now)
        else { return }

        let thisMonthTotal = AnalyticsService.totalSpend(
            from: monthInterval.start, to: .now, in: modelContext
        )
        let lastMonthTotal = AnalyticsService.totalSpend(
            from: lastMonthStart, to: monthInterval.start, in: modelContext
        )
        let thisWeekTotal = AnalyticsService.totalSpend(
            from: weekInterval.start, to: .now, in: modelContext
        )
        let thisMonthTripCount = AnalyticsService.tripCount(
            from: monthInterval.start, to: .now, in: modelContext
        )

        AppGroupService.writeSpendingSummary(SpendingSummary(
            thisMonthTotal: thisMonthTotal,
            lastMonthTotal: lastMonthTotal,
            thisWeekTotal: thisWeekTotal,
            thisMonthTripCount: thisMonthTripCount,
            currency: "GBP",
            syncedAt: .now
        ), accountScope: accountScope)
    }

    // MARK: - Extension Queues

    private func applyExtensionQueues() {
        processImportQueue()
        processToggleQueue()
        processTravelImportQueue()
        processCreateListQueue()
    }

    // MARK: - Import Queue

    /// Processes items queued by the Share Extension or AppIntent into SwiftData.
    private func processImportQueue() {
        guard isCurrentAccount, let queue = readInbox({ try AppGroupService.readQueue(accountScope: accountScope) }) else { return }
        guard !queue.isEmpty else { return }
        guard prepareQueueChanges() else { return }

        guard let allLists = try? modelContext.fetch(FetchDescriptor<ClearList>()) else { return }
        guard let applied = appliedInboxIDs() else { return }
        var completed = applied.intersection(Set(queue.map(\.id)))
        for envelope in queue where !applied.contains(envelope.id) {
            let entry = envelope.payload
            guard let list = allLists.first(where: { $0.id == UUID(uuidString: entry.listID) && $0.isVisible(in: accountScope) }),
                  !list.isSharedViewer else {
                queueErrorMessage = "An import is still queued because its destination is unavailable or read-only. Restore access or export pending changes in Settings to recover the items."
                continue
            }
            modelContext.insert(AppliedInboxOperation(operationID: envelope.id, accountScope: accountScope))
            completed.insert(envelope.id)
            var sortOrder = list.nextSortOrder
            for imp in entry.items {
                // Apply remembered unit/quantity from purchase history if import uses defaults
                let remembered = imp.quantity == 1 && imp.unit == "each"
                    ? PurchaseHistoryService.resolvedDefaults(for: imp.name, in: modelContext)
                    : nil
                let item = ListItem(
                    name:         imp.name,
                    emoji:        CustomEmojiService.bestEmoji(for: imp.name, in: modelContext),
                    quantity:     remembered?.quantity ?? imp.quantity,
                    unit:         remembered?.unit ?? imp.unit,
                    category:     EmojiMatchingService.bestCategory(for: imp.name),
                    recipeSource: entry.recipeSource,
                    sortOrder:    sortOrder
                )
                sortOrder += 1
                item.list = list
                modelContext.insert(item)
            }
            list.markAsUpdated()
        }
        if commitQueueChanges() { acknowledgeInbox { try AppGroupService.clearQueue(processedIDs: completed, accountScope: accountScope) } }
    }

    // MARK: - Widget Toggle Queue

    /// Applies check/uncheck taps from the widget, Watch, Siri and Live Activity
    /// to SwiftData, keeping purchase history in step like in-app check-offs.
    private func processToggleQueue() {
        guard isCurrentAccount, let queue = readInbox({ try AppGroupService.readToggleQueue(accountScope: accountScope) }) else { return }
        guard !queue.isEmpty else { return }
        guard prepareQueueChanges() else { return }

        guard let allItems = try? modelContext.fetch(FetchDescriptor<ListItem>()) else { return }
        let itemsByID = Dictionary(allItems.filter { $0.list?.isVisible(in: accountScope) == true }.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        guard let applied = appliedInboxIDs() else { return }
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
        if commitQueueChanges() { acknowledgeInbox { try AppGroupService.clearToggleQueue(processedIDs: Set(queue.map(\.id)), accountScope: accountScope) } }
        WidgetCenter.shared.reloadAllTimelines()
    }

    // MARK: - Travel Import Queue

    /// Processes travel bookings shared from the Share Extension into DetectedTrips + packing lists.
    private func processTravelImportQueue() {
        guard isCurrentAccount, let travelItems = readInbox({ try AppGroupService.readTravelQueue(accountScope: accountScope) }) else { return }
        guard !travelItems.isEmpty else { return }
        guard prepareQueueChanges() else { return }

        guard let applied = appliedInboxIDs() else { return }
        for envelope in travelItems where !applied.contains(envelope.id) {
            modelContext.insert(AppliedInboxOperation(operationID: envelope.id, accountScope: accountScope))
            let item = envelope.payload
            let trip = DetectedTrip(
                destination: item.destination,
                startDate: item.startDate ?? .now,
                endDate: item.endDate ?? Calendar.current.date(byAdding: .day, value: 7, to: .now)!,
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

        if commitQueueChanges() { acknowledgeInbox { try AppGroupService.clearTravelQueue(processedIDs: Set(travelItems.map(\.id)), accountScope: accountScope) } }
    }

    // MARK: - Create List Queue

    /// Processes list-creation requests queued by AI intents.
    private func processCreateListQueue() {
        guard isCurrentAccount, let queue = readInbox({ try AppGroupService.readCreateListQueue(accountScope: accountScope) }) else { return }
        guard !queue.isEmpty else { return }
        guard prepareQueueChanges() else { return }

        guard let applied = appliedInboxIDs() else { return }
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
                let item = ListItem(
                    name:      itemName,
                    emoji:     CustomEmojiService.bestEmoji(for: itemName, in: modelContext),
                    category:  EmojiMatchingService.bestCategory(for: itemName),
                    sortOrder: index
                )
                item.list = list
                modelContext.insert(item)
            }
        }
        if commitQueueChanges() { acknowledgeInbox { try AppGroupService.clearCreateListQueue(processedIDs: Set(queue.map(\.id)), accountScope: accountScope) } }
    }

    /// Preserve unrelated edits before applying a queue batch, so a failed
    /// batch can be rolled back and safely retried without duplicate imports.
    private func appliedInboxIDs() -> Set<UUID>? {
        guard let receipts = readInbox({ try modelContext.fetch(FetchDescriptor<AppliedInboxOperation>()) }) else { return nil }
        return Set(receipts.filter { $0.accountScope == accountScope }.map(\.operationID))
    }

    private func readInbox<T>(_ read: () throws -> T) -> T? {
        do { return try read() }
        catch { queueErrorMessage = error.localizedDescription; return nil }
    }

    private func acknowledgeInbox(_ acknowledge: () throws -> Void) {
        do { try acknowledge() }
        catch { queueErrorMessage = error.localizedDescription }
    }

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
        guard isCurrentAccount else { return }
        if ClearlistApp.joinToken(from: url) != nil {
            guard let token = OutgoingShare.incomingToken(from: url) else { return }
            var comps = URLComponents()
            comps.queryItems = [URLQueryItem(name: "token", value: token)]
            handleJoinListLink(comps)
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
        case "joinlist": handleJoinListLink(comps)
        default: break
        }
    }

    /// `clearlist://joinList?token=XXXX` — accepts a shared-list invite,
    /// pulls the list + items from Supabase, and navigates to it.
    private func handleJoinListLink(_ comps: URLComponents) {
        var params: [String: String] = [:]
        comps.queryItems?.forEach { params[$0.name] = $0.value ?? "" }
        guard let token = params["token"], !token.isEmpty else { return }

        // Cold launches deliver onOpenURL before .task runs — make sure the
        // engine has a ModelContext (configure is idempotent).
        SharedListSyncEngine.shared.configure(context: modelContext)

        // Not signed in yet (e.g. skipped auth) — stash and prompt; the token
        // is redeemed automatically once the user signs in (Settings → Account).
        guard supabase.isAuthenticated else {
            pendingInviteToken = token
            joinErrorMessage = "Sign in to join this shared list — open Settings → Account to sign in, and you'll join automatically."
            return
        }
        redeemInvite(token: token)
    }

    /// Joins via the engine and navigates to the list on success.
    private func redeemInvite(token: String) {
        Task {
            do {
                try supabase.validate(producingLease)
                let listID = try await SharedListSyncEngine.shared.joinList(token: token)
                try supabase.validate(producingLease)
                openListID = listID.uuidString   // HomeView observes and navigates
            } catch {
                joinErrorMessage = error.localizedDescription
            }
        }
    }

    /// Redeems a token captured before authentication, once signed in.
    private func redeemPendingInviteIfPossible() {
        guard supabase.isAuthenticated, !pendingInviteToken.isEmpty else { return }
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
                let item = ListItem(
                    name:         name,
                    emoji:        CustomEmojiService.bestEmoji(for: name, in: modelContext),
                    category:     EmojiMatchingService.bestCategory(for: name),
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
        openListID = id   // HomeView observes and navigates
    }

    /// `clearlist://recipe?code=XXXXXX` — imports a shared recipe's ingredients.
    /// Fetches recipe + ingredients from Supabase and adds them to the user's
    /// primary grocery list (or prompts for list selection — Phase 2).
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

                // Find primary grocery list or first available list
                let allLists  = ((try? modelContext.fetch(FetchDescriptor<ClearList>())) ?? [])
                    .filter { !$0.isArchived && !$0.isTemplate && $0.isVisible(in: accountScope) && !$0.isSharedViewer }
                guard let list = allLists.first(where: { $0.listType == .grocery })
                    ?? allLists.first else { return }
                let listID = list.id.uuidString

                var sortOrder = list.nextSortOrder
                for ingredient in ingredients {
                    let item = ListItem(
                        name:         ingredient.name,
                        emoji:        ingredient.emoji
                            ?? EmojiMatchingService.bestEmoji(for: ingredient.normalizedName),
                        quantity:     ingredient.quantity ?? 1,
                        unit:         ingredient.unit ?? "each",
                        category:     AisleCategory(rawValue: ingredient.groceryCategory) ?? .other,
                        recipeSource: recipe.title,
                        sortOrder:    sortOrder
                    )
                    sortOrder += 1
                    item.list = list
                    modelContext.insert(item)
                }
                list.markAsUpdated()

                // Log the import and navigate to the list
                await SupabaseManager.shared.recordRecipeImport(
                    recipeId: recipe.id,
                    listId:   listID
                )

                await MainActor.run {
                    guard isCurrentAccount else { return }
                    openListID = listID
                }
            } catch {
                print("[DeepLink] Recipe import failed: \(error.localizedDescription)")
            }
        }
    }
}

#Preview {
    ContentView()
        .modelContainer(.preview)
}
