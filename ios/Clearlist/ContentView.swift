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

    /// Set by the join deep link / AuthView when the user isn't signed in yet.
    /// After sign-in it is shown for confirmation. It is not joined on its own.
    @State private var pendingInviteToken: String = PendingInviteStore.token() ?? ""
    /// The link write waiting for Confirm. DisplayNamePrompt is not this.
    @State private var linkGate = LinkWriteGate()

    /// Drives the TabView selection so deep links (e.g. from widgets) can switch tabs.
    private let producingLease = SupabaseManager.shared.accountLease
    private var accountScope: String { producingLease.scope }
    private var isCurrentAccount: Bool { producingLease == supabase.accountLease }
    @State private var selectedTab = ShellTab.lists
    /// ClearList V2's tabs (docs/clearlist-v2/ARCHITECTURE.md A2); V1's two when off.
    @AppStorage(V2Flags.shellKey) private var v2Stored = false
    private var isV2: Bool { V2Flags.isShellOn(stored: v2Stored) }
    @State private var showInsights = false
    /// V2's cooking, opened from the bar above the tabs, a timer's alert or Start Cooking.
    @State private var cooking: CookingRequest?
    @AppStorage(CookingEngine.openKey) private var openCooking = false
    /// V2's Ask, opened by its shortcut with the words filled in.
    @AppStorage(AskShortcut.openKey) private var openAsk = false
    @State private var ask = AskHome()
    @State private var askUnavailable: String?

    /// Written here, observed by HomeView to trigger list navigation from widgets.
    @AppStorage("clearlist.openListID") private var openListID: String = ""
    /// A Control's or a widget link's "Scan Receipt" (docs/widgets/DESIGN.md W22); HomeView opens the scanner and clears it.
    @AppStorage(ListOpenAction.scannerKey) private var openReceiptScanner = false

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
    @State private var dateReminderTask: Task<Void, Never>?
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

    private func openShortcut(_ words: String) async {
        ask.accountChanged(to: supabase.accountScope)
        // At a cold start the session may still be coming back.
        for _ in 0..<3 {
            await ask.refresh()
            if ask.available { break }
            try? await Task.sleep(for: .seconds(1))
        }
        if !ask.ask(words, actions: AskActions(context: modelContext), composes: true) { askUnavailable = words }
    }

    private func addAsked(_ words: String) {
        let writable = CompanionInboxApplier.activeLists(in: modelContext, accountScope: accountScope)
            .filter { CompanionInboxApplier.mayFile(into: $0) }
        guard let list = CompanionInboxApplier.primaryWritableList(in: writable, preferredID: nativeGroceryListID) else { return }
        _ = ask.addPlain(words, to: list, actions: AskActions(context: modelContext))
    }

    var body: some View {
        // Native keeps the system tab bar; the other styles draw their own on
        // each tab's first screen (StyleTabBar, see styleTabBarVisibility).
        // Above the tabs, not an inset over them: an inset leaves each tab's navigation bar where it was, under the bar.
        VStack(spacing: 0) {
            if storeIsTemporary { TemporaryStoreBanner() }
            if isV2 { CookingBar { cooking = CookingRequest() } }
            TabView(selection: $selectedTab) {
                if isV2 {
                    DashboardView(selectedTab: $selectedTab, tabs: ShellTab.v2)
                        .equatable()
                        .tabItem { tabLabel(.home) }
                        .tag(ShellTab.home)
                }
                HomeView(selectedTab: $selectedTab, tabs: ShellTab.shown(v2: isV2))
                    .equatable()
                    .tabItem { tabLabel(.lists) }
                    .tag(ShellTab.lists)
                if isV2 {
                    GroupsHomeView(selectedTab: $selectedTab, tabs: ShellTab.v2, invitationWaiting: !pendingInviteToken.isEmpty,
                                   onOpenInvitation: openWaitingInvite, onForgetInvitation: { rememberInvite("") })
                        .equatable()
                        .tabItem { tabLabel(.groups) }
                        .tag(ShellTab.groups)
                } else {
                    NavigationStack {
                        AnalyticsView()
                            // Its rail's tab switch, where the bars stand down the side.
                            .environment(\.styleRailTabs, StyleRailTabs(selection: $selectedTab))
                            .styleTabBarVisibility()
                            .safeAreaInset(edge: .bottom, spacing: 0) {
                                if !Theme.current.usesSystemTabBar { StyleTabBar(selection: $selectedTab) }
                            }
                    }
                        .tabItem { tabLabel(.analytics) }
                        .tag(ShellTab.analytics)
                }
            }
            .modifier(V2ShellModifier(isV2: isV2, selectedTab: $selectedTab, showInsights: $showInsights))
        }
        .stage { $0
            .overlay(alignment: .bottom) {
                if isV2 { InboxFiledNoticeView(store: InboxStore.shared).padding(.bottom, 72) }
            }
            .cookingCover($cooking)
            .modifier(AskPresenter(home: ask, isOn: false, onOpen: { openListID = $0.uuidString; select(.lists) },
                                   onAddAsItem: { addAsked($0) }))
            .onChange(of: openAsk, initial: true) {
                guard openAsk else { return }
                let words = AskShortcut.take()
                guard isV2 else { return }
                Task { await openShortcut(words) }
            }
            .alert("Ask ClearList isn't available right now", isPresented: .init(
                get: { askUnavailable != nil }, set: { if !$0 { askUnavailable = nil } }
            )) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(askUnavailable.flatMap { $0.isEmpty ? nil : "You asked: \($0)" } ?? "Check you are signed in and online.")
            }
            .onChange(of: isV2) {
                if isV2 { CookingEngine.shared.restore() } else { CookingEngine.shared.turnedOff() }
            }
        }
        .stage { $0
            .onChange(of: openCooking, initial: true) {
                guard openCooking else { return }
                openCooking = false
                if isV2 { cooking = CookingRequest() }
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
                if scenePhase == .active { endStaleLiveActivitiesOnce(); AppDelegate.inboxForeground() }
                guard !storeIsTemporary else { return }
                if isV2 {
                    CookingSurface.registerAlertActions()
                    CookingEngine.shared.restore()
                    await CookingEngine.shared.sweepAlerts()
                    #if DEBUG
                    if let demo = await CookingDemo.requested() { cooking = demo }
                    #endif
                }
                RememberedEmoji.shared.reload(from: modelContext)
                #if DEBUG
                StyleGallery.seedIfNeeded(in: modelContext)
                UITestTripSeed.seedIfRequested(in: modelContext)
                if StyleGallery.screen == "analytics" { select(.analytics) }
                #endif
                activateAccountData(reportingFailure: true)
                ClaudeReceiptService.migrateAPIKeyFromUserDefaultsIfNeeded()
                // Cooperative lists: register the didSave observer, reconcile shared
                // lists, and replay any offline mutation queues.
                installTripAIApplier()
                SharedListSyncEngine.shared.configure(context: modelContext)
                seedOrSettleStarterList()
                CompanionInboxApplier.deleteOrphanedItem(in: modelContext)
                ReceiptMaintenance.runAtLaunch(in: modelContext)
                AppGroupService.sweepBookingFiles()
                #if DEBUG
                if accountDataReady { UITestBookingSeed.enqueueInboxIfRequested(accountScope: accountScope) }
                #endif
                applyExtensionQueues()
                archiveEndedPermanentTrips()
                updateListCompletionDates()
                if accountDataReady {
                    CompanionInboxApplier(context: modelContext, accountScope: accountScope,
                                   nativeGroceryListID: nativeGroceryListID, smartSuggestions: smartSuggestions).pruneAppliedMarkers()
                }
                refreshCompanionData()
                // Push all local lists to Supabase as initial backup (no-op if not
                // signed in) once per activation: a launch that isn't active yet is
                // backed up by the activation that follows. Plain Task (not detached):
                // ModelContext is bound to the main actor and must not be fetched
                // from off it — the await points inside syncAll keep the UI free anyway.
                if scenePhase == .active {
                    Task { await SupabaseSyncService.syncAll(context: modelContext) }
                }
                // An invite captured before sign-in waits for Confirm.
                presentPendingInviteIfPossible()
                // Shared-list alerts: refresh this device's token (no prompt) and
                // send any report a closed app left behind.
                await ListAlerts.shared.enable(prompting: false)
                ListAlerts.shared.reportNow()
            }
            .onChange(of: supabase.isAuthenticated) { _, isAuthed in
                // Signed in from AuthView / Settings → ask before joining a waiting invite.
                if isAuthed {
                    presentPendingInviteIfPossible()
                    drainReviewQueue()
                }
            }
            .onChange(of: supabase.hasPendingAccountDeletion) { _, pending in
                guard !pending, isCurrentAccount, !storeIsTemporary else { return }
                SharedListSyncEngine.shared.handleScenePhaseActive()
            }
        }
        .stage { $0
            .onChange(of: scenePhase) { oldPhase, newPhase in
                ListAboutWatch.shared.isFront = newPhase == .active
                if newPhase == .background {
                    linkGate.cancel()
                }
                guard isCurrentAccount else { return }
                if newPhase == .active {
                    pendingInviteToken = PendingInviteStore.token() ?? ""
                    presentPendingInviteIfPossible()
                    endStaleLiveActivitiesOnce()
                    AppDelegate.inboxForeground()
                    guard !storeIsTemporary else { return }
                    activateAccountData(reportingFailure: false)
                    // Widget, Siri, Watch and Share Extension changes must land in
                    // SwiftData before the snapshot below overwrites the App Group.
                    #if canImport(UIKit)
                    keptBookings.removeAll()
                    #endif
                    applyExtensionQueues()
                    drainReviewQueue()
                    SharedListSyncEngine.shared.handleScenePhaseActive()
                    if isV2 { CookingEngine.shared.restore() }
                    seedOrSettleStarterList()
                    archiveEndedPermanentTrips()
                    // Run any recurring list resets that came due while closed, and
                    // re-arm reset/reminder notifications.
                    ListLocalData.sweep(in: modelContext)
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
                if changes.lists && V2Flags.shell() { scheduleDateReminders() }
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
        }
        .stage { $0
            .onReceive(NotificationCenter.default.publisher(for: .appGroupQueueFailure)) { notification in
                queueErrorMessage = notification.userInfo?["message"] as? String
            }
            .onReceive(NotificationCenter.default.publisher(for: .companionInboxChanged)) { _ in
                // Posts arrive in bursts ("check off milk, eggs, bread"): apply each,
                // publish once.
                applyExtensionQueues()
                scheduleCompanionRefresh()
                drainReviewQueue()
            }
            .onChange(of: openListID, initial: true) {
                // Widgets, Siri, deep links, joins and notifications open lists on the Lists tab.
                if !openListID.isEmpty { selectedTab = .lists }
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
        }
        .stage { $0
            .alert("Couldn't Save Changes", isPresented: .init(
                get: { queueErrorMessage != nil },
                set: { if !$0 { queueErrorMessage = nil } }
            )) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(queueErrorMessage ?? "")
            }
            // Cancel is the escape. Nothing is written until the verb for the action
            // on screen is pressed. The presented action is that button's argument,
            // so a link that arrived while the dialog was up cannot be confirmed by it.
            .confirmationDialog(
                "",
                isPresented: Binding(
                    get: { linkGate.pending != nil },
                    set: { _ in }
                ),
                titleVisibility: .hidden,
                presenting: linkGate.pending
            ) { action in
                Button(action.button) { confirmPendingLink(action) }
                    .accessibilityLabel(action.button)
                    .accessibilityIdentifier("link-confirm")
                Button(LinkConfirmationCopy.cancel, role: .cancel) { cancelPendingLink() }
                    .accessibilityLabel("Cancel")
                    .accessibilityIdentifier("link-cancel")
            } message: { action in
                LinkConfirmationMessage(summary: action.summary)
            }
        }
    }

    // MARK: - Tabs

    private func tabLabel(_ tab: ShellTab) -> some View {
        Label(tab.title, systemImage: tab.systemBarIcon).symbolRenderingMode(.monochrome)
    }

    /// Any request for a tab goes through here, so one for a tab this shell doesn't show still lands (V2 opens Insights
    /// for Analytics).
    private func select(_ tab: ShellTab) {
        let landing = ShellRouting.landing(for: tab, current: selectedTab, v2: isV2)
        selectedTab = landing.tab
        if landing.opensInsights { showInsights = true }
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
            queueErrorMessage = "Changes from Siri, widgets, the Watch and the Share sheet will be added once ClearList can open them; it will try again next time you open the app. (\(error.localizedDescription))"
        }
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

    /// V2: an edit, a sync or a changed booking replaces the reminders it was behind, once the changes settle.
    private func scheduleDateReminders() {
        dateReminderTask?.cancel()
        dateReminderTask = Task {
            try? await Task.sleep(for: .seconds(2))
            guard !Task.isCancelled else { return }
            ListLocalData.sweep(in: modelContext)
            await NotificationService.shared.refreshDueReminders(in: modelContext)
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

    /// Group roots the account can read, live and not archived (W13): a list-only member's device never stores the root
    /// (D8), so it has none, and a list there carries neither `groupName` nor `groupID`.
    static func visibleGroups(in all: [ClearList], accountScope: String) -> [ClearList] {
        all.filter { $0.isGroup && !$0.isDeleted && !$0.isArchived && $0.isVisible(in: accountScope) }
    }

    /// Group roots' names by id, for the "in {group}" line under a list in companion pickers.
    private func groupNamesByID() -> [UUID: String] {
        let all = (try? modelContext.fetch(FetchDescriptor<ClearList>())) ?? []
        return Dictionary(Self.visibleGroups(in: all, accountScope: accountScope).map { ($0.id, $0.name) },
                          uniquingKeysWith: { first, _ in first })
    }

    /// The Group widget's groups and their visible lists, in Home order (W9, W13).
    static func widgetGroups(roots: [ClearList], lists: [WidgetListSnapshot]) -> [WidgetGroupSnapshot] {
        let known = Set(lists.map(\.id))
        return ClearList.inHomeOrder(roots).map { root in
            let id = root.id.uuidString.lowercased()
            let ids = lists.filter { $0.groupID == id }.map(\.id).filter { known.contains($0) }
            return WidgetGroupSnapshot(id: id, name: root.name, emoji: root.emoji, accentColorHex: root.accentColorHex, listIDs: ids)
        }
    }

    private func activeLists() -> [ClearList] {
        CompanionInboxApplier.activeLists(in: modelContext, accountScope: accountScope)
    }

    /// What widgets, the Watch and Siri see of `lists`, in list order. Crossed-out
    /// items are left out (decision D3), so every companion row and count ignores
    /// them with no change to the snapshot format or to older Watch builds.
    ///
    /// Snapshot v2 (docs/widgets/DESIGN.md §4.2): the app works out what the person may do, with the List Rules and
    /// `actor`, and the extensions only read it (W10). `groupNames` holds only groups visible to the account (W13).
    static func widgetSnapshots(of lists: [ClearList], accountScope: String,
                                groupNames: [UUID: String] = [:],
                                actor: ((ClearList) -> ItemActor)? = nil,
                                me: String? = nil) -> [WidgetListSnapshot] {
        let me = me?.lowercased()
        return lists.map { list in
            let who = actor?(list) ?? list.itemActor(isAdmin: false, userID: me)
            let rules = list.rules
            let isAdmin = ItemRules.canReview(who)
            let groupName = list.groupID.flatMap { groupNames[$0] }
            return WidgetListSnapshot(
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
                    widgetItem(item, list: list, actor: who, rules: rules, isAdmin: isAdmin, me: me)
                },
                accountScope: accountScope,
                isReadOnly: list.isSharedViewer,
                groupName: groupName,
                groupID: groupName == nil ? nil : list.groupID?.uuidString.lowercased(),
                listType: list.listType.rawValue,
                isShared: list.isSharedRemotely,
                canAdd: ItemRules.canAdd(who, rules),
                isAdmin: isAdmin,
                needsApproval: list.isSharedRemotely && rules.tickApproval,
                isProject: list.isProject ? true : nil
            )
        }
    }

    private static func widgetItem(_ item: ListItem, list: ClearList, actor: ItemActor, rules: ListRules,
                                   isAdmin: Bool, me: String?) -> WidgetItemSnapshot {
        let facts = item.ruleFacts
        // What a tap does now (W10): the tick outcome on an unticked item, `canUntick` on a ticked one.
        let tick = ItemRules.widgetTick(actor, rules, facts)
        let pending = item.isTickPending
        let mine = pending && me != nil && item.tickPendingBy == me
        // The ticker's name goes only to an admin or to the ticker (W12).
        let pendingBy = pending && (isAdmin || mine) ? item.tickPendingName.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) } : nil
        // The adder is shown on shared lists when known to be someone else: an unknown author stays unnamed.
        let adder: String? = {
            guard list.isSharedRemotely, let by = item.addedBy, !by.isEmpty,
                  let author = item.addedByUserID, author.lowercased() != me else { return nil }
            return ServerBounds.text(by, limit: ServerBounds.displayNameLength)
        }()
        return WidgetItemSnapshot(
            id:        item.id.uuidString,
            name:      item.name,
            emoji:     ItemEmoji.shown(for: item) ?? "",
            quantity:  ServerBounds.quantity(item.quantity),
            unit:      item.unit,
            isChecked: item.isChecked,
            category:  item.category.rawValue,
            isPending: pending ? true : nil,
            sameItemID: item.sameItemID?.uuidString,
            tick:      tick,
            pendingMine: mine ? true : nil,
            pendingBy: pendingBy,
            pendingAt: pending ? item.tickPendingAt : nil,
            addedBy:   adder,
            assignee:  item.assignedTo.flatMap { $0.isEmpty ? nil : ServerBounds.text($0, limit: ServerBounds.displayNameLength) },
            assignedToMe: me != nil && item.assignedToUserID?.lowercased() == me ? true : nil,
            dueAt:     item.dueDate
        )
    }

    /// Writes list summaries (for Share Extension / AppIntent) and full snapshots
    /// (for widget and Watch) to the shared App Group.
    private func syncListsToAppGroup(_ allLists: [ClearList]) {
        // List summaries — Share Extension / AppIntent picker
        AppGroupService.syncLists(allLists.filter(CompanionInboxApplier.mayFile(into:)).map {
            ListSummary(id: $0.id.uuidString, name: $0.name, emoji: $0.emoji, accentColorHex: $0.accentColorHex, accountScope: accountScope,
                        isProject: $0.isProject ? true : nil)
        }, accountScope: accountScope)

        // Full snapshots — widget rendering
        let engine = SharedListSyncEngine.shared
        // A Chores-widget approval the server hasn't heard yet stays shown, so this write doesn't undo it (W18, W19).
        let queuedReviews = ((try? AppGroupService.readReviewQueue(accountScope: accountScope)) ?? []).map(\.payload)
        let snapshots = CompanionReviewSupport.overlay(
            Self.widgetSnapshots(of: allLists, accountScope: accountScope, groupNames: groupNamesByID(),
                                 actor: { engine.itemActor(for: $0) }, me: engine.myUserIDForRules),
            queue: queuedReviews)
        let allStored = (try? modelContext.fetch(FetchDescriptor<ClearList>())) ?? []
        let groups = Self.widgetGroups(roots: Self.visibleGroups(in: allStored, accountScope: accountScope), lists: snapshots)

        // Grocery list ID — used by Siri intents and Watch to find the primary grocery list
        let primary = CompanionInboxApplier.primaryWritableList(in: allLists, preferredID: nativeGroceryListID)
        let primaryID = primary.flatMap { $0.listType == .grocery ? $0.id.uuidString : nil } ?? ""

        // Each change reloads only the kinds it feeds (W14).
        let widgetChanged = AppGroupService.writeWidgetData(snapshots, accountScope: accountScope)
        let groceryChanged = AppGroupService.writeGroceryListID(primaryID, accountScope: accountScope)
        let groupsChanged = AppGroupService.writeWidgetGroups(groups, accountScope: accountScope)
        WidgetReloads.reload(widgetData: widgetChanged, groceryList: groceryChanged, groups: groupsChanged)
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
        drainCompanionInbox()
        presentBookingImports()
    }

    /// Sends the Chores widget's approvals that couldn't reach the server (W19). The engine's reconnect does the same.
    private func drainReviewQueue() {
        guard accountDataReady, isCurrentAccount, !storeIsTemporary else { return }
        let scope = accountScope
        Task { await CompanionReview.drain(accountScope: scope) }
    }

    private func drainCompanionInbox() {
        guard isCurrentAccount else { return }
        let result = Self.drainCompanionInbox(context: modelContext, accountScope: accountScope,
                                              nativeGroceryListID: nativeGroceryListID, smartSuggestions: smartSuggestions,
                                              reportedStuckImports: reportedStuckImports)
        reportedStuckImports = result.reportedStuckImports
        if let notice = result.notice { self.notice = notice }
        if let message = result.errorMessage { queueErrorMessage = message }
    }

    /// One drain of the companion inbox and what the view shows for it. `reportedStuckImports` goes back to the
    /// view so the "waiting for a list" alert appears once per batch, not on every activation.
    static func drainCompanionInbox(context: ModelContext, accountScope: String, nativeGroceryListID: String,
                                    smartSuggestions: Bool, reportedStuckImports: Set<UUID>,
                                    queues: CompanionInboxQueues = CompanionInboxQueues())
        -> (reportedStuckImports: Set<UUID>, notice: (String, String)?, errorMessage: String?) {
        let inbox = CompanionInboxApplier(context: context, accountScope: accountScope,
                                          nativeGroceryListID: nativeGroceryListID, smartSuggestions: smartSuggestions,
                                          reportedStuckImports: reportedStuckImports)
        inbox.queues = queues
        inbox.drainAll()
        var notice: (String, String)?
        if let (redirectedCount, fallback) = inbox.redirect {
            let count = String(AttributedString(localized: "^[\(redirectedCount) item](inflect: true)").characters)
            notice = ("Added to \(fallback.name)",
                      "\(count) from Siri or the Share sheet went to \(fallback.name): the list \(redirectedCount == 1 ? "it was" : "they were") sent to was deleted, archived or is read-only.")
        }
        return (inbox.reportedStuckImports, notice, inbox.errorMessage)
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

    private func readInbox<T>(_ read: () throws -> T) -> T? {
        do { return try read() }
        catch { queueErrorMessage = error.localizedDescription; return nil }
    }

    // MARK: - Deep Link Handler

    private func handleDeepLink(_ url: URL) {
        guard isCurrentAccount, !storeIsTemporary else { return }
        // The widget links (W21): add, shop, scan, inbox, review, group and directions. They navigate.
        if let route = DeepLinkRoute.parse(url) {
            handleRoute(route)
            return
        }
        // A new link replaces the sheet. Only a join replaces the stored token.
        switch linkGate.receive(url, listName: { id in
            if case .writable(let name) = self.linkedWrite(id: id) { return name }
            return nil
        }) {
        case nil:
            return
        case .openList(let id, let stop, let day):
            // A Now and next tap also names the trip day; the trip's screen opens it once (M9a §2.8).
            TripDayLink.record(stop: stop, day: day)
            openListID = id
        case .pending(let action):
            if case .addItems(let listID, _, _, _, _) = action {
                switch linkedWrite(id: listID) {
                case .writable:
                    break
                case .missing:
                    linkGate.cancel()
                    notice = ("Couldn't Add Items", "That list isn't on this device.")
                    return
                case .viewOnly:
                    linkGate.cancel()
                    notice = ("Couldn't Add Items", "You can only view this list.")
                    return
                case .unavailable:
                    linkGate.cancel()
                    notice = ("Couldn't Add Items", "Couldn't check that list. Nothing was added.")
                    return
                }
            }
            let kept = InviteHold.after(current: pendingInviteToken, incomingJoin: action.joinToken)
            if action.joinToken != nil {
                rememberInvite(kept)
            }
            if action.joinToken != nil, !supabase.isAuthenticated {
                linkGate.cancel()
                notice = ("Couldn't Join List", LinkConfirmationCopy.signInToJoin)
            }
        }
    }

    /// Acts on a widget link. An unknown or invisible id opens nothing, so the person stays on Home (HomeView drops
    /// the request after 30 seconds, whether or not the list ever arrives).
    private func handleRoute(_ route: DeepLinkRoute) {
        switch route {
        case .add(let list): openList(list, then: .add)
        case .shop(let list): openList(list, then: .shop)
        case .review(let list): openList(list, then: .review)
        case .scan:
            selectedTab = .lists
            openReceiptScanner = true
        case .inbox:
            // The inbox is a Smart Filing surface: with filing off the link lands on Home.
            guard InboxSmartFiling.isEnabled else { return }
            selectedTab = .lists
            UserDefaults.standard.set(true, forKey: InboxNotifyRoute.openKey)
        case .group(let id):
            let groups = Self.visibleGroups(in: (try? modelContext.fetch(FetchDescriptor<ClearList>())) ?? [], accountScope: accountScope)
            guard groups.contains(where: { $0.id.uuidString.lowercased() == id }) else { return }
            openListID = id
        case .directions(let trip, let plan):
            switch Self.directionsTarget(trip: trip, plan: plan, in: modelContext, accountScope: accountScope) {
            case .maps(let url): TravelOpener.openAppleMaps(url)
            case .day(let trip, let stop, let day):
                _ = TripDayLink.record(stop: stop, day: day)
                openListID = trip
            case .none: break
            }
        }
    }

    /// Opens `id` and asks its screen to do `action` once it is up.
    private func openList(_ id: String, then action: ListOpenAction) {
        ListOpenAction.request(action)
        openListID = id
    }

    /// Where `clearlist://directions` goes: Apple Maps when the plan has a place, else the trip's day, else Home (W21).
    static func directionsTarget(trip: String, plan: String, in context: ModelContext, accountScope: String) -> DirectionsTarget {
        guard let tripID = UUID(uuidString: trip), let planID = UUID(uuidString: plan) else { return .none }
        let all = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        guard all.contains(where: { $0.id == tripID && $0.parentListID == nil && !$0.isDeleted && !$0.isArchived && $0.isVisible(in: accountScope) })
        else { return .none }
        let items = (try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == planID }))) ?? []
        guard let item = items.first, let list = item.list, list.treeRootID == tripID, list.isVisible(in: accountScope) else {
            return .day(trip: trip, stop: trip, day: nil)
        }
        if let place = item.place,
           let url = DayMap.appleMaps(to: TravelPoint(lat: place.latitude, lng: place.longitude), mode: .walk) {
            return .maps(url)
        }
        return .day(trip: trip, stop: list.id.uuidString.lowercased(), day: item.dayDate)
    }

    /// A local trip's accepted AI suggestions become plans on this device, once each (AI trips I2).
    private func installTripAIApplier() {
        let context = modelContext
        TripAIStore.shared.onLocalState = { state in
            let lists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
            _ = try? TripAILocalApply.applyAndRecord(state, scope: TripAIStore.shared.ledgerScope, lists: lists, context: context)
        }
    }

    private func linkedWrite(id: String) -> LinkedListWrite {
        guard let uuid = UUID(uuidString: id) else { return .missing }
        var descriptor = FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == uuid })
        descriptor.fetchLimit = 1
        do {
            guard let list = try modelContext.fetch(descriptor).first else { return .missing }
            return LinkedListWrite.classify(
                isVisible: list.isVisible(in: accountScope),
                isSharedViewer: list.isSharedViewer,
                name: list.name
            )
        } catch {
            return .unavailable
        }
    }

    private func rememberInvite(_ token: String) {
        if token.isEmpty {
            PendingInviteStore.clear()
        } else {
            PendingInviteStore.store(token)
        }
        pendingInviteToken = token
    }

    /// The verb for [expected] is the only path that inserts, joins or imports.
    /// The name prompt, when one is needed, comes after this and is not the confirmation.
    /// A stored invite is presented only after sign-in, not after this.
    private func confirmPendingLink(_ expected: PendingLinkAction) {
        guard let action = linkGate.confirm(expected) else { return }
        switch action {
        case .join(let token, _):
            rememberInvite("")
            redeemInvite(token: token)
        case .addItems(let listID, let itemsParam, _, let recipe, _):
            switch linkedWrite(id: listID) {
            case .writable:
                CompanionInboxApplier.addLinkedItems(listID: listID, itemsParam: itemsParam, recipe: recipe,
                                                     accountScope: accountScope, in: modelContext)
                openListID = listID
            case .missing:
                notice = ("Couldn't Add Items", "That list isn't on this device.")
            case .viewOnly:
                notice = ("Couldn't Add Items", "You can only view this list.")
            case .unavailable:
                notice = ("Couldn't Add Items", "Couldn't check that list. Nothing was added.")
            }
        case .recipe(let code, _):
            importLinkedRecipe(code: code)
        }
    }

    private func cancelPendingLink() {
        let kept = InviteHold.afterCancel(current: pendingInviteToken, sheetWasJoin: linkGate.pending?.joinToken != nil)
        if kept != pendingInviteToken { rememberInvite(kept) }
        linkGate.cancel()
    }

    /// Joins via the engine (once the user has a name to join under, or chose
    /// not to give one) and navigates to the list on success. Only Confirm calls this.
    private func redeemInvite(token: String) {
        SharedListSyncEngine.shared.configure(context: modelContext)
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
                notice = ("Couldn't Join List", ErrorText.message(for: error))
            }
        }
    }

    /// The Groups tab's waiting invitation, tapped: the same question, or the same "sign in first".
    private func openWaitingInvite() {
        if supabase.isAuthenticated {
            presentPendingInviteIfPossible()
        } else {
            notice = ("Sign In to Join", LinkConfirmationCopy.signInToJoin)
        }
    }

    /// An invite kept before sign-in, or kept across a background, is shown for Confirm. It is not joined.
    private func presentPendingInviteIfPossible() {
        let token = PendingInviteStore.token() ?? ""
        pendingInviteToken = token
        guard isCurrentAccount, supabase.isAuthenticated, !storeIsTemporary else { return }
        guard linkGate.pending == nil, let action = StoredInviteOffer.sheet(token: token) else { return }
        linkGate.stage(action)
    }

    /// `clearlist://recipe?code=XXXXXX` — imports a shared recipe's ingredients
    /// into the primary grocery list (else the first writable list) and opens it.
    /// Only Confirm calls this.
    private func importLinkedRecipe(code: String) {
        Task {
            do {
                try supabase.validate(producingLease)
                let recipe      = try await SupabaseManager.shared.fetchRecipe(shareCode: code)
                try supabase.validate(producingLease)
                let ingredients = try await SupabaseManager.shared.fetchIngredients(for: recipe.id)
                try supabase.validate(producingLease)

                guard let list = CompanionInboxApplier.primaryWritableList(in: activeLists(), preferredID: nativeGroceryListID) else {
                    notice = ("Couldn't Import Recipe", "Create a list first, then open the recipe link again.")
                    return
                }
                let listID = list.id.uuidString

                CompanionInboxApplier.addIngredients(ingredients, recipeTitle: recipe.title, to: list, in: modelContext)
                openListID = listID

                // Logging the import is best-effort and needn't hold up the list.
                await SupabaseManager.shared.recordRecipeImport(recipeId: recipe.id, listId: listID)
            } catch is CancellationError {
                // The account changed: the import belongs to the old one.
            } catch {
                guard isCurrentAccount else { return }
                notice = ("Couldn't Import Recipe", ErrorText.message(for: error))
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

/// What V2's tabs need around them: the start screen, Insights, and the Lists tab brought forward for the requests its
/// screen answers (a scan, the inbox, Settings), as it may not have been built yet when the app opened on Home.
private struct V2ShellModifier: ViewModifier {
    let isV2: Bool
    @Binding var selectedTab: ShellTab
    @Binding var showInsights: Bool

    @AppStorage("clearlist.openListID") private var openListID = ""
    @AppStorage("clearlist.openSettingsRequest") private var openSettingsRequest = false
    @AppStorage(InboxNotifyRoute.openKey) private var openInboxRequest = false
    @AppStorage(ListOpenAction.scannerKey) private var openReceiptScanner = false
    @AppStorage(InboxIntentRequest.captureKey) private var captureRequest = ""
    /// "Show Today" (`ShowTodayIntent`).
    @AppStorage(ShowTodayIntent.openKey) private var openToday = false
    @State private var hasStarted = false
    @Environment(\.modelContext) private var modelContext
    @Environment(\.scenePhase) private var scenePhase

    private var hasOpenRequest: Bool {
        !openListID.isEmpty || openSettingsRequest || openInboxRequest || openReceiptScanner || !captureRequest.isEmpty
    }

    func body(content: Content) -> some View {
        content
            .onAppear {
                guard !hasStarted else { return }
                hasStarted = true
                if isV2 { selectedTab = openToday ? .home : ShellRouting.initial(v2: true, start: .stored(), hasOpenRequest: hasOpenRequest) }
                openToday = false
            }
            .onChange(of: openToday) {
                guard openToday else { return }
                openToday = false
                if isV2 { selectedTab = .home }
            }
            .onChange(of: hasOpenRequest) { if isV2 && hasOpenRequest { selectedTab = .lists } }
            // The switch was turned on or off: a tab that is gone gives way to one that is there.
            .onChange(of: isV2) { selectedTab = ShellRouting.landing(for: selectedTab, current: .lists, v2: isV2).tab }
            // V2's recipes are in the library, not on a list that could take them with it.
            .onChange(of: isV2 && scenePhase == .active, initial: true) { _, inUse in
                if inUse { RecipeLibrary.adopt(in: modelContext) }
            }
            .sheet(isPresented: $showInsights) { InsightsSheet() }
    }
}

/// Shown for a whole session that runs on a temporary store (see `StoreHealth`).
private struct TemporaryStoreBanner: View {
    var body: some View {
        Label {
            VStack(alignment: .leading, spacing: 2) {
                Text("Your saved lists couldn't be opened")
                    .font(.app(.subheadline, weight: .semibold))
                Text("Changes you make now won't be kept. Restart ClearList; if this keeps happening, free up storage on this device or update the app.")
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
