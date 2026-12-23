//
//  ListDetailView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import SwiftData
import Combine

// MARK: - Sort Order

enum ItemSortOrder: String, CaseIterable, Identifiable {
    case category  = "Category"
    case name      = "Name"
    case added     = "Date Added"
    var id: String { rawValue }
}

// MARK: - List Detail View

struct ListDetailView: View {
    let list: ClearList

    @Environment(\.modelContext) private var modelContext
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dismiss) private var dismiss
    /// Open beside Lists (a wide layout) rather than pushed over it.
    @Environment(\.listsBesideList) private var isBesideLists
    @AppStorage(V2Flags.shellKey) private var v2Shell = false
    @State private var showInsights = false
    /// V2: Ask ClearList with this list chosen.
    @State private var ask = AskHome()
    /// The edge the system's bars stand on (iPhone Duo), nil across the top.
    @Environment(\.verticalBarEdge) private var verticalBarEdge
    /// The Lists/Analytics switch, for the rail while this list is beside Lists.
    @Environment(\.styleRailTabs) private var railTabs
    /// Set while this view holds its realtime subscription (released on disappear).
    @State private var subscribedListID: UUID?
    /// The chip pool, learned layout and tip count load once per view lifetime,
    /// not again each time a full-screen cover closes.
    @State private var hasLoaded = false
    @State private var isOnScreen = false

    // ── Add bar (its typing state lives in AddItemPanel) ──────────────
    /// ClearList V2: "Add from Photo or File" on this list.
    @State private var capture = InboxCaptureModel()
    @State private var addBarFocused = false
    @State private var addBarHasText = false
    /// A list just made in New List gives its add bar the keyboard, once (F3 §17, as a new trip's agenda does, F2 §1.2).
    @State private var focusAddBar = false
    /// The item just added: the list scrolls it into view above the add bar.
    @State private var lastAddedID: UUID?

    // ── UI state ──────────────────────────────────────────────────────
    @State private var isCollectedExpanded = false
    @State private var sortOrder: ItemSortOrder = .category
    /// What the rows show and how they are sorted by their details; read once the screen appears.
    @State private var detailChoice = ListDetailChoice()
    @State private var detailFilter: ListDetailFilter?
    @State private var detailItem: ListItem?
    /// The link open in the in-app browser.
    @State private var linkTarget: LinkTarget?
    @State private var editMode: EditMode = .inactive

    // ── Undo delete ───────────────────────────────────────────────────
    @State private var pendingDelete: ListItem?
    @State private var showUndoToast      = false
    @State private var showHistory = false
    @State private var showRules = false
    @State private var showPendingSheet = false
    /// A bulk clear waiting out its Undo window (the items are off the list, not yet deleted).
    @State private var pendingClear: [ListItem] = []
    @State private var clearTask: Task<Void, Never>?
    @State private var undoTask: Task<Void, Never>?

    // ── Empty state ───────────────────────────────────────────────────
    @State private var emojiBobbing = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    // ── Quick add chips ───────────────────────────────────────────────
    @State private var tappedChips: Set<String>  = []   // currently showing checkmark
    @State private var usedChipNames: Set<String> = []  // permanently removed this session

    // ── Shopping mode ─────────────────────────────────────────────────
    @State private var showShoppingMode = false
    @State private var showCombineSheet = false
    @State private var combinedSession: CombinedShoppingSession?

    // ── Who's getting what ──────────────────────────────────────────
    @State private var personFilter: PersonFilter = .everyone
    @State private var showShareOut = false
    @State private var showClearAssignments = false
    /// The item "Someone Else…" was chosen for: it goes to the person added.
    @State private var itemForNewPerson: ListItem?
    @State private var newPersonName = ""
    @Query(sort: \HouseholdMember.createdAt) private var householdMembers: [HouseholdMember]

    // ── Event details ─────────────────────────────────────────────────
    @State private var showEventSheet = false
    /// Who's coming, by user id (shared lists with an event).
    @State private var eventReplies: [String: String] = [:]
    /// The weather day whose sheet is open.
    @State private var weatherDay: WeatherDay?

    // ── Cooperative sharing (Supabase) ────────────────────────────────
    @ObservedObject private var syncEngine = SharedListSyncEngine.shared
    @State private var showShareListSheet = false
    /// ClearList V2 (A12): what the list is for, "Kept for later", and where else each item is.
    @State private var showPurpose = false
    @State private var kept = KeptForLaterModel()
    @State private var placeLines: [UUID: String] = [:]
    @State private var stillIn: String?
    @State private var showActivityFeed = false

    /// Members of this shared list mapped into the avatar UI model.
    private var shareParticipants: [Collaborator] {
        let myId = (SupabaseManager.shared.currentUserId ?? "").lowercased()
        return (syncEngine.membersByList[list.id] ?? []).map { member in
            Collaborator(
                id:            member.userId,
                name:          member.displayName ?? "Member",
                isCurrentUser: member.userId.lowercased() == myId
            )
        }
    }

    /// True when the current user can only view this shared list.
    // MARK: Item rules (docs/groups/DESIGN.md D20, D32; ModelsGroups.swift)

    /// This account's standing for the rules (the owner and admins can do everything).
    private var ruleActor: ItemActor { syncEngine.itemActor(for: list) }
    /// Press and hold ▸ Delete, swipe, clear: what the rules let this person remove.
    private func canDelete(_ item: ListItem) -> Bool { !isReadOnlyShare && ItemRules.canRemove(ruleActor, list.rules, item.ruleFacts) }
    private func joinedDetailLine(_ item: ListItem) -> String? {
        let line = [ListDetails.rowLine(item, detailChoice.rows), placeLines[item.id]].compactMap { $0 }.joined(separator: " · ")
        return line.isEmpty ? nil : line
    }

    /// The kept list is private and is never offered for sharing (V2 A12).
    private var canBeShared: Bool {
        !list.isTemplate && !InboxKeptList.isKeptPrivate(list)
    }
    private var canClearTicked: Bool { !isReadOnlyShare && !list.isTemplate && ItemRules.canClearTicked(ruleActor, list.rules) }
    private var canAddItems: Bool { !list.isSharedRemotely || ItemRules.canAdd(ruleActor, list.rules) }
    private var pendingTickCount: Int { list.isSharedRemotely ? list.items.filter(\.isTickPending).count : 0 }

    private var isReadOnlyShare: Bool {
        !ListViewSafety.isAvailable(list, in: modelContext) || list.isSharedViewer
    }

    /// True while any sheet, cover, alert or dialog from this screen is up.
    private var isPresentingSomething: Bool {
        detailItem != nil || combinedSession != nil || templateStart != nil || linkTarget != nil || [
            showQuickAddMore, showShoppingMode, showCombineSheet, showShareOut, showClearAssignments, itemForNewPerson != nil,
            showEventSheet, weatherDay != nil,
            showShareListSheet, showPurpose, kept.sharing != nil, showClearCollectedConfirm, showActivityFeed, showBulkSheet, showScanSheet,
            showBarcodeScanner, showReceiptScanner, showRecipeImport, showShakeSuggest,
            showMicPermissionAlert, showBudgetEdit, showRename, showLookSheet,
            showBillScanner, showBills, openBill != nil, showExpense, showBalances, showInsights,
        ].contains(true)
    }

    // ── Quick add chip pool ───────────────────────────────────────────
    @State private var dynamicChips: [QuickAddChip] = []
    @State private var showQuickAddMore = false

    // ── Frequently bought together ────────────────────────────────────
    /// Items that co-occur with the most recently added item across receipts.
    /// Cleared when the user starts typing a new item name.
    @State private var fbtSuggestions: [AnalyticsService.FrequentlyBoughtItem] = []
    /// The name of the item that triggered the current FBT suggestions.
    @State private var fbtSourceName: String = ""

    // ── Voice input (dictation runs in AddItemPanel) ──────────────────
    @State private var showVoiceConfirmation = false
    @State private var voiceAddedCount       = 0
    @State private var voiceConfirmationTask: Task<Void, Never>?
    @State private var showMicPermissionAlert = false

    // ── Bulk add ──────────────────────────────────────────────────────
    @State private var showBulkSheet = false
    @State private var bulkItems: [BulkItem] = []

    // ── OCR scanning ──────────────────────────────────────────────────
    @State private var showScanSheet = false

    // ── Barcode scanning ─────────────────────────────────────────────
    @State private var showBarcodeScanner = false

    // ── Receipt scanning ─────────────────────────────────────────────
    @State private var showReceiptScanner = false

    // ── Recipe import ───────────────────────────────────────────────
    @State private var showRecipeImport = false

    // ── Aisle memory ────────────────────────────────────────────────────
    @State private var learnedLayout: LearnedStoreLayout?

    // ── Shake suggest ─────────────────────────────────────────────────
    @State private var showShakeSuggest        = false
    @State private var shakeSuggestions: [ShakeSuggestion] = []
    @State private var shakeIsPersonalized     = false
    @AppStorage("clearlist.shakeLastTrigger")  private var shakeLastTrigger: Double = 0
    @AppStorage("clearlist.shakeDismissNoAdd") private var shakeDismissNoAdd: Int   = 0
    @AppStorage("clearlist.shakeEnabled")      private var shakeEnabled: Bool        = true

    // ── Bills (M7) ────────────────────────────────────────────────────
    @State private var showBillScanner = false
    @State private var showBills = false
    /// The bill whose claim screen is open, and the one just saved that opens when the scanner has closed.
    @State private var openBill: BillRef?
    @State private var pendingBill: BillRef?
    @State private var personalBillCount = 0
    @State private var personalSettlementCount = 0
    @State private var showExpense = false
    @State private var showBalances = false
    @AppStorage("clearlist.openBillID") private var openBillID: String = ""
    @State private var dismissedBillBanners = BillBannerStore.dismissed()

    // ── Budget editing ────────────────────────────────────────────────
    @State private var showBudgetEdit = false
    @State private var budgetEditText = ""
    /// More ▸ Rename (F3 §3): the "Rename List" prompt ("Rename Template" on a template), as on Lists.
    @State private var showRename = false
    @State private var renameText = ""

    // ── Schedule & reminders ──────────────────────────────────────────
    @State private var showScheduleSheet = false
    /// V2: reminders for the items' dates, and the passed items' closed section.
    @State private var showDateReminders = false
    @State private var isPassedExpanded = false
    @State private var showLookSheet = false
    @State private var showAddToTrip = false

    // ── Collected + templates ─────────────────────────────────────────
    @State private var showClearCollectedConfirm = false
    @State private var templateToast: String?
    /// The link item the "Named from the link" toast offers to rename (the last one added).
    @State private var linkToastItem: ListItem?
    @State private var linkToastTask: Task<Void, Never>?
    /// The item Item Details opens for renaming (name focused and selected).
    @State private var renameItemID: UUID?
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOverEnabled
    @State private var templateToastTask: Task<Void, Never>?
    @State private var templateStart: TemplateStartRequest?
    /// HomeView opens the list named here (used to open a list started from this template).
    @AppStorage("clearlist.openListID") private var openListID = ""

    // ── Tip label ─────────────────────────────────────────────────────
    @AppStorage("clearlist.tipShownCount") private var tipShownCount = 0
    /// Settings ▸ "Smart Quantity Suggestions": off means new items never take a remembered quantity.
    @AppStorage("clearlist.smartSuggestions") private var smartSuggestions = true
    /// Settings ▸ Lists ▸ "Cross Out With": Double Tap (the default) or the long-press menu only.
    @AppStorage("clearlist.crossOutGesture") private var crossOutGestureRaw = "doubleTap"
    /// Double Tap mode: a row's first tap waits for a second one (UtilitiesCrossOut.swift).
    @State private var tapGate = RowTapGate()

    /// The list's colour as this style draws it (Ledger: its ink).
    private var accentColor: Color { Theme.current.listBaseColor(list.accentColorHex) }

    // MARK: Derived data

    private func uncheckedSections(_ filter: PersonFilter) -> [(category: AisleCategory, items: [ListItem])] {
        groupByCategory(list.items.filter { !$0.isChecked && filter.includes($0) })
    }

    private func checkedItems(_ filter: PersonFilter) -> [ListItem] {
        ListViewSafety.uniqueByID(list.collectedItems).filter(filter.includes)
            .sorted { ($0.checkedAt ?? .distantPast) > ($1.checkedAt ?? .distantPast) }
    }

    // MARK: Who's getting what

    /// Everyone this list's items can go to, the user first.
    private var people: [AssignablePerson] {
        ListAssignments.people(for: list, members: syncEngine.membersByList[list.id] ?? [], household: householdMembers,
                               myUserID: SupabaseManager.shared.currentUserId, myName: SupabaseManager.shared.cachedDisplayName)
    }

    /// `personFilter`, unless the person it names no longer has anything.
    private var activeFilter: PersonFilter { personFilter.active(in: list.items) }

    /// The links the items carry, whose previews the screen primes.
    static func links(of items: [ListItem]) -> Set<String> { Set(items.compactMap(\.link)) }

    /// Aisle sections in the list's store order (manual, then learned, then default).
    private func groupByCategory(_ items: [ListItem]) -> [(category: AisleCategory, items: [ListItem])] {
        Self.sections(
            of: items,
            aisleOrder: ShoppingItemOrdering.preferredOrder(storeLayout: list.storeLayout, learned: learnedLayout),
            sortOrder: sortOrder
        )
    }

    /// Groups items into aisle sections following `aisleOrder` (aisles it omits
    /// follow in default order), sorting each section by `sortOrder`.
    static func sections(
        of items: [ListItem],
        aisleOrder: [AisleCategory],
        sortOrder: ItemSortOrder
    ) -> [(category: AisleCategory, items: [ListItem])] {
        let grouped = Dictionary(grouping: ListViewSafety.uniqueByID(items), by: \.category)
        return ShoppingItemOrdering.categories(preferred: aisleOrder, available: Set(grouped.keys)).map { category in
            let items = grouped[category] ?? []
            switch sortOrder {
            case .category: return (category, items.sorted { $0.sortOrder < $1.sortOrder })
            case .name:     return (category, items.sorted { $0.name.lowercased() < $1.name.lowercased() })
            case .added:    return (category, items.sorted { $0.createdAt < $1.createdAt })
            }
        }
    }

    /// Up to 8 chips from the frequency-sorted pool, excluding items already
    /// on the list or tapped this session. Recomputes live as items are added
    /// from any source (chips, text bar, voice, bulk, scan).
    private var visibleChips: [QuickAddChip] {
        let onList = Set(list.items.map { $0.name.lowercased() })
        return Array(
            dynamicChips
                .filter {
                    let norm = $0.name.lowercased()
                    return !onList.contains(norm) && !usedChipNames.contains(norm)
                }
                .prefix(8)
        )
    }

    // MARK: Body

    var body: some View {
        Group {
            if ListViewSafety.isAvailable(list, in: modelContext) {
                detailContent
            } else {
                Color.clear.onAppear { dismiss() }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            if !ListViewSafety.isAvailable(list, in: modelContext) { dismiss() }
            if let item = detailItem, !ListViewSafety.isAvailable(item, in: modelContext) { detailItem = nil }
            if let item = pendingDelete, !ListViewSafety.isAvailable(item, in: modelContext) {
                clearPendingDeleteState()
            }
        }
    }

    private var detailContent: some View {
        // Everyone the items can go to, worked out once per render for the chores
        // cheer, the filter bar, the rows and the Take Turns menu.
        let people = self.people
        let finishedChores = list.listType == .todo
            ? ListAssignments.finished(people, in: ListViewSafety.uniqueByID(list.items)) : []
        // And the filter and the links, once for the bar, the rows and the previews.
        let filter = activeFilter
        let links = Self.links(of: list.items)
        return collaborationModifiers(detailScreen(people: people, filter: filter, links: links), finishedChores: finishedChores)
    }

    /// Who's getting what, events and chores (split out of `detailScreen` to
    /// keep each modifier chain small enough to type-check).
    private func collaborationModifiers(_ content: some View, finishedChores: Set<String>) -> some View {
        content
        .stage { $0
            // A chores list cheers whoever just finished all their jobs.
            .onChange(of: finishedChores) { old, new in
                guard let person = people.first(where: { new.subtracting(old).contains($0.id) }) else { return }
                showTemplateToast(person.isMe ? "🌟 You finished all your jobs!" : "🌟 \(person.name) finished every job!")
            }
            .sheet(isPresented: $showEventSheet) {
                ListEventSheet(list: list, people: people, replies: $eventReplies)
            }
            .sheet(item: $weatherDay) { day in
                if let request = WeatherRequest.forList(list) {
                    WeatherDaySheet(day: day, request: request, placeName: list.effectivePlace?.name ?? "")
                }
            }
            .sheet(isPresented: $showLookSheet) {
                ListLookSheet(list: list)
            }
            .sheet(isPresented: $showAddToTrip) {
                AddToTripSheet(list: list)
            }
            .modifier(BillSheets(list: list, showScanner: $showBillScanner, showBills: $showBills, openBill: $openBill,
                                 pendingBill: $pendingBill, onDismiss: refreshPersonalBillCount))
        }
        .stage { $0
            .modifier(BalanceSheets(scope: .list(list), expenseList: list, routeListIDs: list.isSharedRemotely ? [list.id] : [],
                                    showBalances: $showBalances, showExpense: $showExpense,
                                    onDismiss: refreshPersonalBillCount))
            .task(id: list.id) {
                refreshPersonalBillCount()
                if list.isSharedRemotely { SharedBills.shared.open(listID: list.id) }
            }
            .task(id: openBillID) { await openRequestedBill() }
            .task(id: list.id) { await runOpenAction() }
            #if DEBUG
            .task {
                guard StyleGallery.screen != nil else { return }
                try? await Task.sleep(for: .milliseconds(500))
                switch StyleGallery.screen {
                case "item", "emoji": detailItem = list.items.filter { !$0.isChecked }.min { $0.sortOrder < $1.sortOrder }
                case "shopping": showShoppingMode = true
                case "share": showShareListSheet = true
                case "schedule": showScheduleSheet = true
                case "event": showEventSheet = true
                case "shareout": showShareOut = true
                case "more": showQuickAddMore = true
                case "combine": showCombineSheet = true
                case "recipe": showRecipeImport = true
                case "look": showLookSheet = true
                default: break
                }
            }
            #endif
            .task(id: list.isSharedRemotely && list.eventDate != nil) {
                guard list.isSharedRemotely, list.eventDate != nil || list.eventPlace != nil,
                      let replies = try? await SupabaseManager.shared.fetchRSVPs(listID: list.id) else { return }
                eventReplies = replies
            }
        }
        .stage { $0
            .sheet(isPresented: $showShareOut) {
                ShareOutSheet(list: list, people: people) { plan in applyAssignments(plan.mapValues { Optional($0) }) }
            }
            .alert("Clear Who's Getting What?", isPresented: $showClearAssignments) {
                Button("Clear", role: .destructive) {
                    // The list may have been deleted (or made view-only) while the alert was up.
                    guard !isReadOnlyShare else { return }
                    let nobody: [UUID: AssignablePerson?] = Dictionary(
                        list.items.map { ($0.id, nil) }, uniquingKeysWith: { first, _ in first })
                    applyAssignments(nobody)
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Every item goes back to nobody. Items stay on the list.")
            }
            .alert("Add Someone", isPresented: .init(
                get: { itemForNewPerson != nil },
                set: { if !$0 { itemForNewPerson = nil } }
            )) {
                TextField("Name", text: $newPersonName)
                Button("Add") {
                    if let item = itemForNewPerson,
                       let person = ListAssignments.addPerson(named: newPersonName, to: people, in: modelContext) {
                        assign(item, to: person)
                    }
                    newPersonName = ""
                }
                Button("Cancel", role: .cancel) { newPersonName = "" }
            } message: {
                Text("For someone without ClearList, like a child. Everyone on the list sees the name.")
            }
        }
    }

    /// A packing list's "For the Weather" chips, from the forecast the store holds (nil elsewhere).
    private var weatherChipOverride: [SuggestionBankItem]? {
        PackingWeather.suggestions(for: list, dark: colorScheme == .dark)
    }

    /// Builds the quick-add chip pool from SuggestionBankService (all list types); a packing list with a
    /// forecast shows the forecast's items where the month's seasonal ones go.
    private func rebuildChips(override: [SuggestionBankItem]?) {
        let onList = Set(list.items.map { $0.name.lowercased() })
        let customItems = (try? modelContext.fetch(UserCustomItem.descriptor(for: list.listType))) ?? []
        let frequent: [String] = list.listType == .grocery
            ? PurchaseHistoryService.frequentItems(limit: 20, in: modelContext)
                .filter { !onList.contains($0) }
            : []
        dynamicChips = SuggestionBankService.chips(
            for: list.listType,
            excluding: onList,
            customItems: customItems,
            frequentNames: frequent,
            limit: 20,
            seasonalOverride: override
        )
    }

    private func detailScreen(people: [AssignablePerson], filter: PersonFilter, links: Set<String>) -> some View {
        let theme = Theme.current
        return VStack(spacing: 0) {
            ListDetailHeader(list: list, participants: shareParticipants) { showShareListSheet = true }

            // Siri's phrase adds to the grocery list, so the hint shows only where it can.
            if list.listType == .grocery && !list.isTemplate && !isReadOnlyShare {
                AIHintBanner(
                    message: "Add items with Siri — try \"Add milk to my grocery list in ClearList\"",
                    dismissKey: "clearlist.ai.hint.listdetail.dismissed"
                )
            }

            if list.isTemplate {
                templateBanner
            }

            // Budget banner — tappable, inline edit via alert
            if list.budget != nil || list.estimatedTotal != nil {
                VStack(spacing: 0) {
                    budgetBanner
                    if V2Flags.isShellOn(stored: v2Shell) && list.budget != nil && list.listType == .grocery && !list.isTemplate {
                        budgetInsightsButton
                    }
                }
                .transition(.move(edge: .top).combined(with: .opacity))
            }

            if let shoppers = syncEngine.shoppersByList[list.id], !shoppers.isEmpty {
                ShoppingNowBanner(names: shoppers)
                    .transition(.move(edge: .top).combined(with: .opacity))
            }

            if let bill = billToPick {
                billPickBanner(bill)
                    .transition(.move(edge: .top).combined(with: .opacity))
            }

            if list.eventDate != nil || !(list.eventPlace ?? "").isEmpty {
                ListEventCard(list: list, replies: eventReplies, accentColor: accentColor) { showEventSheet = true }
            }

            if ruleActor.isAdmin, pendingTickCount > 0 {
                PendingTicksBanner(count: pendingTickCount) { showPendingSheet = true }
                    .padding(.vertical, 6)
            }
            if list.isSharedRemotely, let note = ItemRules.footnote(ruleActor, list.rules) {
                Text(note)
                    .appFont(size: 12)
                    .foregroundStyle(Theme.current.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 16)
                    .padding(.bottom, 4)
                    .accessibilityIdentifier("rules-footnote")
            }

            // V2: what may be running low, above the items.
            if V2Flags.isShellOn(stored: v2Shell) && list.listType == .grocery && !list.isTemplate && !isReadOnlyShare && canAddItems {
                RunningLowHints(list: list, smartSuggestions: smartSuggestions)
            }

            if let request = WeatherRequest.forList(list) {
                WeatherStrip(request: request, placeName: list.effectivePlace?.name ?? "", accentColor: accentColor) { weatherDay = $0 }
            }

            if list.items.contains(where: { $0.assigneeKey != nil }) {
                PeopleFilterBar(people: people, items: ListViewSafety.uniqueByID(list.items),
                                accentColor: accentColor, onAccent: Theme.current.listColors(list.accentColorHex).onBase,
                                isChores: list.listType == .todo,
                                selection: $personFilter, active: filter)
                    .transition(.move(edge: .top).combined(with: .opacity))
            }

            Group {
                if list.items.isEmpty {
                    // Where the whole message doesn't fit (the Duo closed, with the keyboard up), it scrolls: it can't
                    // push the add bar down under the keyboard's suggestions.
                    ViewThatFits(in: .vertical) {
                        emptyState
                        ScrollView { emptyState.frame(maxWidth: .infinity) }
                    }
                } else {
                    listContent(people: people, filter: filter)
                }
            }
            .modifier(TintSheet(isOn: theme.style == .tint))
        }
        .stage { $0
            // On a wide pane the items keep to a readable column on the list's backdrop.
            .readableWidth()
            .background(Self.screenBackground(for: list).ignoresSafeArea())
            .navigationTitle(list.name)
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            // Pushed over Lists, a list covers the tab bar. Beside Lists it leaves
            // Native's system tab bar be (the other styles draw theirs in Lists).
            .toolbar(isBesideLists && theme.usesSystemTabBar ? .automatic : .hidden, for: .tabBar)
            #endif
            .toolbar { toolbarContent(people: people) }
            .safeAreaInset(edge: .bottom, spacing: 0) { bottomBar }
            // Outside the add bar, so the rail runs the full height of the list.
            .styleRail(tabs: railTabs) { railButtons(theme, people: people) }
        }
        .stage { $0
            .alert("Set Budget", isPresented: $showBudgetEdit) {
                TextField("Budget (e.g. 80.00)", text: $budgetEditText)
                    #if canImport(UIKit)
                    .keyboardType(.decimalPad)
                    #endif
                Button("Save") {
                    guard !isReadOnlyShare else { return }
                    let val = CurrencyFormat.parseInput(budgetEditText)
                    list.budget = (val ?? 0) > 0 ? val : nil
                    list.markAsUpdated()
                }
                if list.budget != nil {
                    Button("Remove Budget", role: .destructive) {
                        guard !isReadOnlyShare else { return }
                        list.budget = nil
                        list.markAsUpdated()
                    }
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Enter a spending target for this list. Your estimated spend shows against it at the top of the list and in Shopping Mode.")
            }
            .alert(list.isTemplate ? "Rename Template" : "Rename List", isPresented: $showRename) {
                TextField(list.isTemplate ? "Template name" : "List name", text: $renameText)
                Button("Save") {
                    let name = renameText.trimmingCharacters(in: .whitespaces)
                    guard !isReadOnlyShare, !name.isEmpty else { return }
                    let old = list.name
                    list.name = name
                    ListAboutReader.shared.renamed(list, from: old)
                    list.markAsUpdated()
                }
                Button("Cancel", role: .cancel) {}
            }
            .startFromTemplateAlert($templateStart) { openListID = $0.id.uuidString }
            .linkPresenter($linkTarget)
            .task(id: links) {
                await LinkPreviews.shared.prime(links)
            }
            .sheet(item: $detailItem, onDismiss: { renameItemID = nil }) { item in
                if ListViewSafety.isAvailable(item, in: modelContext) {
                    let everyone = people
                    let canAssign = !isReadOnlyShare && !list.isTemplate && ListAssignments.offersAssigning(on: list, people: everyone)
                    ItemDetailSheet(item: item, accentColor: accentColor, people: canAssign ? everyone : [],
                                    onAssign: { assign(item, to: $0) }, startsRenaming: { renameItemID == item.id },
                                    onDelete: { deleteWithUndo($0) })
                }
            }
            .sheet(isPresented: $showQuickAddMore) {
                QuickAddMoreSheet(
                    listType: list.listType,
                    accentColor: accentColor,
                    seasonalOverride: weatherChipOverride,
                    onAdd: { quickAddFromBank($0) }
                )
            }
        }
        .stage { $0
            .fullScreenCover(isPresented: $showShoppingMode) {
                ShoppingModeView(list: list, filter: activeFilter)
            }
            .sheet(isPresented: $showCombineSheet) {
                CombineShoppingSheet(
                    primaryList: list,
                    onStartSolo: { showShoppingMode = true },
                    onStartCombined: { session in
                        combinedSession = session
                    }
                )
            }
            .fullScreenCover(item: $combinedSession) { session in
                CombinedShoppingModeView(session: session)
            }
            .sheet(isPresented: $showPurpose) { ListPurposeSheet(list: list) }
            .modifier(KeptForLaterPresentations(model: kept))
            .task(id: list.items.count) { loadPlaces() }
            .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in loadPlaces() }
        }
        .stage { $0
            .sheet(isPresented: $showShareListSheet) {
                ShareEntrySheet(list: list, onLeave: { dismiss() })
            }
            .sheet(isPresented: $showDateReminders) { ListDateRemindersSheet(list: list) }
            .sheet(isPresented: $showScheduleSheet) {
                ListScheduleSheet(list: list)
            }
            .smartCapture(capture)
            .task(id: list.isSharedRemotely) {
                // A shared list asks once for alert permission: who gave you what,
                // and who collected what.
                if list.isSharedRemotely { await ListAlerts.shared.enable(prompting: true) }
            }
            .task {
                guard !hasLoaded, ListViewSafety.isAvailable(list, in: modelContext) else { return }
                hasLoaded = true
                if tipShownCount <= 5 { tipShownCount += 1 }

                learnedLayout = ShoppingTrip.learnedLayout(for: list, in: modelContext)

                rebuildChips(override: weatherChipOverride)
            }
            .onChange(of: weatherChipOverride?.map(\.name)) {
                guard hasLoaded else { return }
                rebuildChips(override: weatherChipOverride)
            }
        }
        .stage { $0
            .onAppear {
                isOnScreen = true
                if TripStart.takeFresh(list.id) { focusAddBar = true }
                // Realtime channel for shared lists (a no-op for personal ones, but held so a
                // list shared from this screen is released on leave); also reconciles
                // changes made while closed. Balanced by the unsubscribe in onDisappear.
                if subscribedListID == nil, ListViewSafety.isAvailable(list, in: modelContext) {
                    subscribedListID = list.id
                    syncEngine.subscribe(to: list)
                }
            }
            .onDisappear {
                isOnScreen = false
                // Once: the bar's focus task runs again each time it reappears, so the request ends when this screen first goes.
                focusAddBar = false
                hideLinkToast()
                tapGate.cancel()
                commitPendingDelete()
                commitPendingClear()
                if let id = subscribedListID {
                    syncEngine.unsubscribe(from: id)
                    subscribedListID = nil
                }
            }
            .confirmationDialog(
                "Clear Collected Items?",
                isPresented: $showClearCollectedConfirm,
                titleVisibility: .visible
            ) {
                Button("Clear \(list.collectedItems.count) Collected", role: .destructive) { clearCollected() }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text((list.isSharedRemotely
                     ? "They're removed for everyone on this list. Items still to get stay put."
                     : "They're removed from this list. Items still to get stay put.")
                     + (list.isProject ? " This is a project: they also leave its progress." : ""))   // OWNER REVIEW
            }
            .modifier(ListRulesSheets(list: list, showHistory: $showHistory, showRules: $showRules,
                                      showPending: $showPendingSheet, toast: { showTemplateToast($0) }))
            .sheet(isPresented: $showActivityFeed) {
                ActivityFeedSheet(entries: syncEngine.activityByList[list.id] ?? [])
            }
            .onChange(of: addBarHasText) {
                // The frequently-bought-together strip gives way once the user types.
                if addBarHasText { fbtSuggestions = [] }
            }
            .task(id: list.id) { detailChoice = ListDetailChoice.load(list.id) }
        }
        .stage { $0
            .onChange(of: detailChoice) { _, choice in choice.save(list.id) }
            .onChange(of: sortOrder) {
                if sortOrder != .category { editMode = .inactive }
            }
            .sheet(isPresented: $showBulkSheet) {
                BulkAddSheet(items: $bulkItems, accentColor: accentColor) { names in
                    processBulkAdd(names: names)
                }
            }
        }
        #if canImport(UIKit)
        .stage { $0
            .sheet(isPresented: $showScanSheet) {
                OCRScanSheet(accentColor: accentColor) { names in
                    processBulkAdd(names: names)
                }
            }
            .fullScreenCover(isPresented: $showBarcodeScanner) {
                BarcodeScannerSheet { result in
                    addItem(name: result.name, category: result.category)
                }
            }
            .sheet(isPresented: $showReceiptScanner) {
                ReceiptScannerView(targetList: list)
            }
            .sheet(isPresented: $showInsights) { InsightsSheet(section: .spending) }
            .modifier(AskPresenter(home: ask, isOn: V2Flags.shell(),
                                   onOpen: { if $0 != list.id { UserDefaults.standard.set($0.uuidString, forKey: "clearlist.openListID") } },
                                   onAddAsItem: { _ = ask.addPlain($0, to: list, actions: AskActions(context: modelContext)) }))
            .sheet(isPresented: $showRecipeImport) {
                RecipeImportSheet(list: list)
            }
            .sheet(isPresented: $showShakeSuggest, onDismiss: {
                let added = shakeSuggestions.filter(\.isAdded).count
                if added == 0 {
                    shakeDismissNoAdd += 1
                } else {
                    shakeDismissNoAdd = 0
                }
                shakeSuggestions = []
            }) {
                ShakeSuggestSheet(
                    accentColor: accentColor,
                    items: $shakeSuggestions,
                    isPersonalized: shakeIsPersonalized,
                    onAdd: { suggestion in
                        addItem(name: suggestion.name, category: suggestion.category)
                    },
                    onDismiss: { showShakeSuggest = false }
                )
                .presentationDetents([.medium])
                .presentationDragIndicator(.hidden)
            }
        }
        .stage { $0
            .onShake { handleShake() }
        }
        #endif
        .stage { $0
            .alert("Microphone Access Required", isPresented: $showMicPermissionAlert) {
                #if canImport(UIKit)
                Button("Open Settings") {
                    if let url = URL(string: UIApplication.openSettingsURLString) {
                        UIApplication.shared.open(url)
                    }
                }
                #endif
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Allow microphone access in Settings to add items by voice.")
            }
            .onChange(of: scenePhase) { _, phase in
                // The app may be killed in the background before the undo window ends.
                if phase != .active { commitPendingDelete() }
            }
        }
    }

    // MARK: Budget Banner

    private var budgetBanner: some View {
        // Derived budget values each re-scan all items; compute once per render
        // (budgetUsageRatio and budgetStatusColor both recompute estimatedTotal).
        let spent = list.estimatedTotal
        let ratio = list.budgetUsageRatio
        let statusColor = Color(hex: list.budgetStatusColor)
        return Button {
            budgetEditText = list.budget.map { String(format: "%.2f", $0) } ?? ""
            showBudgetEdit = true
        } label: {
            HStack(spacing: 10) {
                // Left: icon + label
                HStack(spacing: 5) {
                    Image(systemName: list.budget != nil ? CurrencyFormat.symbolName + ".fill" : CurrencyFormat.symbolName)
                        .appFont(size: 13)
                        .foregroundStyle(list.budget != nil
                            ? statusColor
                            : accentColor.opacity(0.7))

                    if let spent {
                        Text("\((spent).asCurrency)")
                            .appFont(size: 13, weight: .semibold)
                            .foregroundStyle(.primary)
                    }

                    if let budget = list.budget {
                        Text("of \((budget).asCurrency) budget")
                            .appFont(size: 13)
                            .foregroundStyle(.secondary)
                    } else {
                        // Viewers can't set a budget: just label the total.
                        Text(isReadOnlyShare ? "estimated" : "Tap to set a budget")
                            .appFont(size: 13)
                            .foregroundStyle(.secondary)
                    }
                }

                Spacer()

                // Right: progress fraction or "over budget" badge
                if let ratio {
                    let barColor = statusColor
                    if ratio >= 1.0 {
                        // The warning text (house rule §8) on the card colour: 5.1:1 light, 7:1 or more dark. White on
                        // the red was 3.6:1, and an orange tint over the banner's own red tint stays under 4.5:1.
                        Text("Over budget")
                            .appFont(size: 11, weight: .semibold)
                            .foregroundStyle(Color.warningText)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .background(Theme.current.surface, in: Capsule())
                    } else {
                        ZStack(alignment: .leading) {
                            Capsule().fill(barColor.opacity(0.15)).frame(width: 60, height: 5)
                            Capsule().fill(barColor).frame(width: 60 * ListViewSafety.budgetDisplayRatio(ratio), height: 5)
                        }
                    }
                } else if !isReadOnlyShare {
                    Image(systemName: "chevron.right")
                        .appFont(size: 11)
                        .foregroundStyle(.tertiary)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 9)
            .background(
                list.budget != nil
                    ? statusColor.opacity(0.05)
                    : Theme.current.field.opacity(0.6)
            )
        }
        .buttonStyle(.plain)
        .disabled(isReadOnlyShare)
    }

    /// V2: the budget card leads to Insights' spending view, as the More menu does (receipts carry no list, so it is all
    /// grocery spending).
    private var budgetInsightsButton: some View {
        Button { showInsights = true } label: {
            HStack(spacing: 4) {
                Text("View insights")   // OWNER REVIEW
                Image(systemName: "chevron.right").appFont(size: 11)
            }
            .appFont(size: 13, weight: .semibold)
            .foregroundStyle(Theme.current.accent)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .trailing)
            .padding(.horizontal, 16)
            .background(Color(hex: list.budgetStatusColor).opacity(0.05))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("budget-view-insights")
    }

    // MARK: Template Banner

    private var templateBanner: some View {
        HStack(spacing: 10) {
            Image(systemName: "square.on.square")
                .appFont(size: 14, weight: .semibold)
                .foregroundStyle(accentColor)
            VStack(alignment: .leading, spacing: 1) {
                Text("Template")
                    .appFont(size: 14, weight: .semibold)
                Text("Edit it here. Starting a list copies these items.")
                    .appFont(size: 12)
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
            Button("Start List") { templateStart = TemplateStartRequest(list) }
            .appFont(size: 13, weight: .semibold)
            .buttonStyle(.borderedProminent)
            .tint(accentColor)
            .foregroundStyle(Theme.current.listColors(list.accentColorHex).onBase)
            .disabled(list.items.isEmpty)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(accentColor.opacity(0.08))
    }

    // MARK: Empty State

    private var emptyState: some View {
        VStack(spacing: 20) {
            Spacer()
            Image(systemName: ListIcon.symbol(for: list.emoji, type: list.listType))
                .appFont(size: 56, weight: .light)
                .foregroundStyle(accentColor)
                .offset(y: emojiBobbing ? -8 : 0)
                .animation(
                    .easeInOut(duration: 1.1).repeatForever(autoreverses: true),
                    value: emojiBobbing
                )
                .onAppear { if !reduceMotion { emojiBobbing = true } }
            Text("Your list is empty")
                .appFont(size: 22, weight: .bold)
            // A view-only member has no add bar below to point at.
            if !isReadOnlyShare {
                Text("Tap below to start adding items")
                    .appFont(size: 15)
                    .foregroundStyle(.secondary)
                Image(systemName: "arrow.down")
                    .appFont(size: 22, weight: .medium)
                    .foregroundStyle(accentColor)
            }
            Spacer()
            Spacer()
        }
        .multilineTextAlignment(.center)
    }

    // MARK: List Content

    /// The whole screen's backdrop: Tint washes it in the list's colour (the
    /// items sit on a sheet over it), Native's is white, the rest their canvas.
    static func screenBackground(for list: ClearList) -> Color {
        let theme = Theme.current
        switch theme.style {
        case .tint: return theme.listColors(list.accentColorHex).wash
        case .native: return Color(light: "#FFFFFF", dark: "#000000")
        default: return theme.canvas
        }
    }

    private func listContent(people: [AssignablePerson], filter: PersonFilter) -> some View {
        let roster = AssignmentRoster(people: people, canEdit: !isReadOnlyShare && !list.isTemplate,
                                      isShared: list.isSharedRemotely)
        return ScrollViewReader { reader in
        List {
            normalListContent(roster, filter)

            // Breathing room above the add bar
            Color.clear
                .frame(height: 8)
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
        }
        .onChange(of: lastAddedID) { _, id in
            guard let id else { return }
            withAnimation(.easeInOut(duration: 0.25)) { reader.scrollTo(id, anchor: .bottom) }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .scrollIndicators(.hidden)
        .environment(\.editMode, $editMode)
        .animation(.spring(response: 0.4, dampingFraction: 0.7), value: list.items.count)
        .animation(.easeInOut(duration: 0.25), value: isCollectedExpanded)
        }
    }

    // MARK: Normal List Content

    @ViewBuilder
    private func normalListContent(_ roster: AssignmentRoster, _ filter: PersonFilter) -> some View {
        let narrowed = V2Flags.shell() ? detailFilter : nil
        let sorted = V2Flags.shell() ? detailChoice.sort : nil
        // V2: what has passed or expired is folded away below. Only what is shown changes.
        let passed = V2Flags.shell() && !list.isTemplate ? ItemReminders.passed(list.items, in: modelContext) : []
        let passedItems = passed.isEmpty ? [] : ListDetails.filtered(
            uncheckedSections(filter).flatMap(\.items).filter { passed.contains($0.id) }, narrowed)
        let sections = uncheckedSections(filter).compactMap { group in
            let items = ListDetails.filtered(group.items, narrowed).filter { !passed.contains($0.id) }
            return items.isEmpty ? nil : (category: group.category, items: items)
        }
        let collected = ListDetails.filtered(checkedItems(filter), narrowed)
        if V2Flags.shell() && InboxKeptList.isKeptPrivate(list) { KeptForLaterSection(list: list, model: kept) }
        if narrowed != nil {
            Button { detailFilter = nil } label: {
                Label("Some items are hidden. Show All", systemImage: "line.3.horizontal.decrease.circle")
                    .appFont(size: 14, weight: .medium)
                    .frame(maxWidth: .infinity, minHeight: 44)
            }
            .buttonStyle(.borderless)
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
            .accessibilityIdentifier("list-details-showing-some")
        }
        if sections.isEmpty && collected.isEmpty && passedItems.isEmpty && filter != .everyone {
            Text(filter == .nobody ? "Everything is someone's." : "Nothing here yet. Items added now go to them.")
                .font(.app(.subheadline))
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 32)
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
        }
        // ── Active sections, grouped by aisle ────────────────────
        // Each title is the section's first row, not a header: plain-list
        // headers stick and blur over the rows.
        // By a detail, the aisles give way to one order, so similar items line up.
        if let sorted {
            ForEach(ListDetails.runs(sections.flatMap(\.items), sort: sorted, descending: detailChoice.descending)) { run in
                Section {
                    StyleSectionTitle(title: run.title)
                        .modifier(DetailTitleChrome())
                    ForEach(Array(run.items.enumerated()), id: \.element.id) { index, item in
                        itemRow(item, roster, position: RowPosition(index: index, count: run.items.count))
                    }
                }
                .listSectionSeparator(.hidden)
            }
        }
        ForEach(sorted == nil ? sections : [], id: \.category) { group in
            let renderedIDs = group.items.map(\.id)
            Section {
                CategorySectionHeader(category: group.category, count: group.items.filter { !$0.isCrossedOut }.count)
                    .modifier(DetailTitleChrome())
                ForEach(Array(group.items.enumerated()), id: \.element.id) { index, item in
                    itemRow(item, roster, position: RowPosition(index: index, count: group.items.count))
                }
                .onMove { source, destination in
                    moveItems(in: group.category, renderedIDs: renderedIDs, from: source, to: destination)
                }
            }
            .listSectionSeparator(.hidden)
        }

        passedSection(passedItems, roster)

        collectedSection(collected, roster)
    }

    @ViewBuilder
    private func passedSection(_ items: [ListItem], _ roster: AssignmentRoster) -> some View {
        if !items.isEmpty {
            Section {
                Button { withAnimation { isPassedExpanded.toggle() } } label: {
                    HStack {
                        // OWNER REVIEW
                        StyleSectionTitle(title: String(localized: "Passed or Expired (\(items.count))"))
                        Spacer()
                        Image(systemName: isPassedExpanded ? "chevron.down" : "chevron.forward")
                            .appFont(size: 13, weight: .semibold)
                            .foregroundStyle(.secondary)
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .accessibilityValue(isPassedExpanded ? Text("Expanded") : Text("Collapsed"))
                .accessibilityIdentifier("list-passed")
                .modifier(DetailTitleChrome(padded: false))
                if isPassedExpanded {
                    ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                        itemRow(item, roster, position: RowPosition(index: index, count: items.count))
                    }
                }
            }
            .listSectionSeparator(.hidden)
        }
    }

    /// The collapsible "Collected" section (items computed once per body by the caller).
    @ViewBuilder
    private func collectedSection(_ items: [ListItem], _ roster: AssignmentRoster) -> some View {
        if !items.isEmpty {
            Section {
                CollectedSectionHeader(
                    count: items.count,
                    isExpanded: $isCollectedExpanded,
                    // A template's ticked items are part of the template, not a finished shop.
                    onClear: !canClearTicked ? nil : { showClearCollectedConfirm = true }
                )
                .modifier(DetailTitleChrome(padded: false))
                if isCollectedExpanded {
                    ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                        itemRow(item, roster, position: RowPosition(index: index, count: items.count))
                    }
                }
            }
            .listSectionSeparator(.hidden)
        }
    }

    // MARK: Item Row Builder

    @ViewBuilder
    private func itemRow(_ item: ListItem, _ roster: AssignmentRoster, position: RowPosition) -> some View {
        let assignee = item.assigneeKey.flatMap { roster.byKey[$0] }
        Button {
            if usesDoubleTap(item) {
                tapGate.tap(item.id, single: {
                    if ListViewSafety.isAvailable(item, in: modelContext) { detailItem = item }
                }, double: { toggleCrossOut(item) })
            } else {
                detailItem = item
            }
        } label: {
            ItemRow(
                item: item,
                isShared: list.isSharedRemotely,
                isNewFromCollaborator: syncEngine.recentlyChangedItemIDs.contains(item.id),
                assignee: assignee,
                detailLine: V2Flags.shell()
                    ? joinedDetailLine(item)
                    : nil,
                assignControl: {
                    if roster.showsControls && !item.isChecked && !item.isCrossedOut {
                        Menu {
                            assignMenu(for: item, roster)
                        } label: {
                            AssignButtonLabel(assignee: assignee)
                        }
                        .accessibilityLabel(assignee.map { "\(item.name): \($0.displayName)" } ?? "Who's getting \(item.name)")
                        .accessibilityHint("Choose who's getting it")
                        .accessibilityIdentifier("assign-\(item.name)")
                    }
                },
                onOpenLink: { linkTarget = LinkTarget(url: $0) }
            ) {
                toggleCheck(item)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        // Distinct from the checkbox inside it, which reads the name alone.
        .accessibilityLabel("\(item.name), details")
        .accessibilityValue(item.isCrossedOut ? "Crossed out" : "")
        .modifier(CrossOutRowAccessibility(
            opensDirectly: usesDoubleTap(item),
            crossOutLabel: canCrossOut(item) ? (item.isCrossedOut ? "Restore" : "Cross Out") : nil,
            openLink: item.link.flatMap(LinkURL.openURL).map { url in { linkTarget = LinkTarget(url: url) } },
            open: { detailItem = item },
            crossOut: { toggleCrossOut(item) }
        ))
        .modifier(DetailRowChrome(position: position))
        // Swipe right → check / uncheck (green, medium haptic)
        .swipeActions(edge: .leading, allowsFullSwipe: true) {
            if !isReadOnlyShare {
                Button { toggleCheck(item) } label: {
                    Label(item.isChecked ? "Uncollect" : "Collect",
                          systemImage: item.isChecked ? "arrow.uturn.backward" : "checkmark.circle.fill")
                }
                .tint(item.isChecked ? .blue : .green)
            }
        }
        // Swipe left → delete with undo (full swipe enabled)
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            if canDelete(item) {
                Button(role: .destructive) {
                    deleteWithUndo(item)
                } label: {
                    Label("Delete", systemImage: "trash")
                }
            }
        }
        .contextMenu {
            Button { detailItem = item } label: {
                Label("View Details", systemImage: "info.circle")
            }
            if !isReadOnlyShare {
                Button { rename(item) } label: {
                    Label("Rename…", systemImage: "pencil")
                }
            }
            if !isReadOnlyShare {
                Button {
                    toggleCheck(item)
                } label: {
                    Label(item.isChecked ? "Uncollect" : "Collect",
                          systemImage: item.isChecked ? "circle" : "checkmark.circle")
                }
                if canCrossOut(item) {
                    Button { toggleCrossOut(item) } label: {
                        Label(item.isCrossedOut ? "Restore" : "Cross Out",
                              systemImage: item.isCrossedOut ? "arrow.uturn.backward" : "strikethrough")
                    }
                }
            }
            if let url = item.link.flatMap(LinkURL.openURL) {
                Button { linkTarget = LinkTarget(url: url) } label: {
                    Label("Open Link", systemImage: "safari")
                }
            }
            if !isReadOnlyShare {
                if roster.offersAssigning && !item.isCrossedOut {
                    Menu {
                        assignMenu(for: item, roster)
                    } label: {
                        Label("Who's Getting It", systemImage: "person.crop.circle")
                    }
                }
                if canDelete(item) {
                    Divider()
                    Button(role: .destructive) { deleteWithUndo(item) } label: {
                        Label("Delete", systemImage: "trash")
                    }
                }
                if item.isTickPending, item.tickPendingBy == syncEngine.myUserIDForRules {
                    Button { withdrawTick(item) } label: {
                        Label("Withdraw Tick", systemImage: "arrow.uturn.backward")   // OWNER REVIEW
                    }
                }
            }
        }
        // "Kept for later": one tap takes it out.
        if V2Flags.shell() && InboxKeptList.isKeptPrivate(list) && !item.isChecked {
            KeptMoveBar(item: item, model: kept)
        }
    }

    private func loadPlaces() {
        guard V2Flags.shell(), ListViewSafety.isAvailable(list, in: modelContext) else { return }
        placeLines = ItemPlaces.lines(for: list.items, in: modelContext)
    }

    // MARK: Toolbar

    @ToolbarContentBuilder
    private func toolbarContent(people: [AssignablePerson]) -> some ToolbarContent {
        let theme = Theme.current
        #if canImport(UIKit)
        // The header shows the title, except in Compact, whose bar carries it.
        ToolbarItem(placement: .principal) {
            if theme.style == .compact {
                Text(list.name)
                    .font(.app(size: 18, weight: .bold))
                    .lineLimit(1)
            } else {
                Color.clear.frame(width: 1, height: 1)
            }
        }
        if theme.style == .native {
            if #available(iOS 27.0, *) {
                nativeBarItems(people: people)
            } else {
                ToolbarItem(placement: .topBarTrailing) { toolbarButtons(theme, people: people) }
            }
        } else if barPlacement == .bottom {
            // Down the side (iPhone Duo) they stand in the style's rail instead.
            ToolbarItem(placement: .topBarTrailing) { toolbarButtons(theme, people: people) }
                .sharedBackgroundVisibility(.hidden)
        }
        #else
        ToolbarItem(placement: .automatic) { toolbarButtons(theme, people: people) }
        #endif
    }

    /// Where this style's header buttons go: the navigation bar, or the rail
    /// down the side where the system's bars stand vertically.
    private var barPlacement: StyleBarPlacement {
        StyleBarPlacement.resolve(style: Theme.current.style, verticalEdge: verticalBarEdge)
    }

    #if canImport(UIKit)
    /// Native's buttons as the bar's own items (iOS 27), each an icon and a
    /// title, so the bar can stand them down the side after Back (iPhone Duo)
    /// or run them across the top; More stays when space runs short.
    @available(iOS 27.0, *)
    @ToolbarContentBuilder
    private func nativeBarItems(people: [AssignablePerson]) -> some ToolbarContent {
        let accent = Theme.current.accent
        if editMode == .active {
            ToolbarItem(placement: .confirmationAction) {
                BarButton("Done", systemImage: "checkmark") {
                    withAnimation { editMode = .inactive }
                }
                .foregroundStyle(accent)
            }
        } else {
            if canBeShared {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { showShareListSheet = true } label: {
                        Label(list.isSharedRemotely ? "Sharing" : "Share",
                              systemImage: list.isSharedRemotely ? "person.2" : "square.and.arrow.up")
                    }
                    .foregroundStyle(accent)
                    .accessibilityLabel(list.isSharedRemotely ? "Manage shared list" : "Share list")
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                moreMenu(people: people) { Label("More", systemImage: "ellipsis") }
                    .foregroundStyle(accent)
            }
            .visibilityPriority(.high)
        }
    }
    #endif

    /// The custom styles' header buttons in their rail, top to bottom in the
    /// navigation bar's order, in the style's ink.
    @ViewBuilder
    private func railButtons(_ theme: Theme, people: [AssignablePerson]) -> some View {
        Group {
            if editMode == .active {
                Button("Done") {
                    withAnimation { editMode = .inactive }
                }
                .font(.app(size: 15, weight: .semibold))
                .frame(minWidth: 44, minHeight: 44)
            } else {
                if canBeShared {
                    Button { showShareListSheet = true } label: { railIcon(shareIcon(theme)) }
                        .buttonStyle(.plain)
                        .accessibilityLabel(list.isSharedRemotely ? "Manage shared list" : "Share list")
                }
                moreMenu(people: people) { railIcon(moreIcon(theme)) }
                    .buttonStyle(.plain)
            }
        }
        .font(.app(size: 17))
        .foregroundStyle(toolbarTint(theme))
    }

    /// A header icon at a rail button's size (Soft's circles already are).
    private func railIcon(_ icon: some View) -> some View {
        icon
            .frame(width: 44, height: 44)
            .contentShape(Rectangle())
    }

    private func toolbarTint(_ theme: Theme) -> Color {
        switch theme.style {
        case .native: theme.accent
        case .tint: theme.listColors(list.accentColorHex).ink
        default: theme.text
        }
    }

    private func shareIcon(_ theme: Theme) -> some View {
        Image(systemName: list.isSharedRemotely ? "person.2" : "square.and.arrow.up")
            .modifier(SoftCircle(isOn: theme.style == .soft))
    }

    private func moreIcon(_ theme: Theme) -> some View {
        Image(systemName: "ellipsis")
            .modifier(SoftCircle(isOn: theme.style == .soft))
    }

    /// Share (or manage sharing) and More, in the style's ink: one item in the
    /// navigation bar (iOS 26, and the custom styles while it runs across the top).
    private func toolbarButtons(_ theme: Theme, people: [AssignablePerson]) -> some View {
        HStack(spacing: theme.style == .soft ? 8 : 4) {
            if editMode == .active {
                Button("Done") {
                    withAnimation { editMode = .inactive }
                }
                .font(.app(size: 17, weight: .semibold))
            } else {
                if canBeShared {
                    Button {
                        showShareListSheet = true
                    } label: {
                        shareIcon(theme)
                    }
                    .accessibilityLabel(list.isSharedRemotely ? "Manage shared list" : "Share list")
                }

                moreMenu(people: people) { moreIcon(theme) }
            }
        }
        .foregroundStyle(toolbarTint(theme))
    }

    private func moreMenu(people: [AssignablePerson], @ViewBuilder label: () -> some View) -> some View {
        Menu {
            Section {
                Picker(selection: $sortOrder) {
                    ForEach(ItemSortOrder.allCases) { order in
                        Text(order.rawValue).tag(order)
                    }
                } label: {
                    Label("Sort By", systemImage: "arrow.up.arrow.down")
                }
                .pickerStyle(.menu)

                if V2Flags.shell() && ListDetails.offered(list.items) {
                    ListDetailsMenu(items: list.items, choice: $detailChoice, filter: $detailFilter)
                }

                if sortOrder == .category && !isReadOnlyShare {
                    Button {
                        withAnimation { editMode = .active }
                    } label: {
                        Label("Reorder Items", systemImage: "arrow.up.arrow.down.circle")
                    }
                }
            }

            if V2Flags.shell() && ListPurposeSheet.offered(list) {
                Button { showPurpose = true } label: {
                    Label("What This List Is For", systemImage: "text.badge.checkmark")   // OWNER REVIEW
                }
                .accessibilityIdentifier("list-purpose")
            }

            if V2Flags.shell() && ask.available {
                Button { ask.ask("", actions: AskActions(context: modelContext), pickedIDs: [AskActions.id(list.id)], composes: true) } label: {
                    Label("Ask ClearList…", systemImage: "bubble.left.and.text.bubble.right")
                }
                .accessibilityIdentifier("list-ask")
            }

            if !isReadOnlyShare {
                // A Divider, not a Section: on iOS 27 items inside a Menu's Section lose their accessibility identifiers.
                Divider()
                Group {
                    if V2Flags.shell() && canAddItems {
                        SmartCaptureButton(model: capture, origin: InboxOrigin(list), titled: true)
                    }
                    Button {
                        renameText = list.name
                        showRename = true
                    } label: {
                        Label("Rename…", systemImage: "pencil")
                    }
                    .accessibilityIdentifier("list-rename")
                    Button { showLookSheet = true } label: {
                        Label("Icon & Colour…", systemImage: ListIcon.symbol(for: list.emoji, type: list.listType))
                    }
                    Button { showRecipeImport = true } label: {
                        Label("Import Recipe…", systemImage: "fork.knife")
                    }
                    if list.listType == .grocery {
                        Button { showReceiptScanner = true } label: {
                            Label("Scan Receipt…", systemImage: "doc.text.viewfinder")
                        }
                    }
                    Button {
                        budgetEditText = list.budget.map { String(format: "%.2f", $0) } ?? ""
                        showBudgetEdit = true
                    } label: {
                        Label(list.budget == nil ? "Set Budget…" : "Edit Budget…", systemImage: CurrencyFormat.symbolName)
                    }
                }
            }

            // V2: spending is reached from the list it is about. Receipts don't say which list they were for, so Insights
            // shows all grocery spending (docs/clearlist-v2/ARCHITECTURE.md A4).
            if V2Flags.isShellOn(stored: v2Shell) && list.listType == .grocery && !list.isTemplate {
                Divider()
                Button { showInsights = true } label: { Label("View Insights", systemImage: "chart.bar") }
                    .accessibilityIdentifier("list-insights")
            }

            if (billScanShown || billCount > 0 || hasSettlements) && !list.isTemplate {
                Divider()
                Group {
                    if billScanShown {
                        Button { showBillScanner = true } label: {
                            Label("Scan Bill…", systemImage: "person.2.crop.square.stack")
                        }
                        .accessibilityIdentifier("list-scan-bill")
                    }
                    if expenseShown {
                        Button { showExpense = true } label: { Label("Add Expense…", systemImage: "plus.circle") }
                            .accessibilityIdentifier("list-add-expense")
                    }
                    if billCount > 0 {
                        Button { showBills = true } label: {
                            Label("Bills (\(billCount))", systemImage: "list.bullet.rectangle")
                        }
                        .accessibilityIdentifier("list-bills")
                    }
                    if billCount > 0 || hasSettlements {
                        Button { showBalances = true } label: { Label("Balances", systemImage: "arrow.left.arrow.right") }
                            .accessibilityIdentifier("list-balances")
                    }
                }
            }

            // V2: reminders for items' dates are each person's own, so someone who can only view may set them.
            if V2Flags.shell() && !list.isTemplate && list.items.contains(where: { $0.factsJSON?.isEmpty == false }) {
                Divider()
                Button { showDateReminders = true } label: { Label("Date Reminders…", systemImage: "calendar.badge.clock") }
                    .accessibilityIdentifier("list-date-reminders")
            }

            if !list.isTemplate && !isReadOnlyShare {
                Divider()
                Group {
                    Button { showScheduleSheet = true } label: {
                        Label("Schedule & Reminders…", systemImage: "bell.badge")
                        if list.hasSchedule { Text("On") }
                    }
                    Button { showEventSheet = true } label: {
                        Label(list.eventDate == nil && list.eventPlace == nil ? "Add Event Details…" : "Event Details…",
                              systemImage: "calendar")
                    }
                }
            }

            if !list.isTemplate && !isReadOnlyShare {
                Divider()
                Group {
                    Button { showShareOut = true } label: {
                        Label("Share Out Items…", systemImage: "person.2.badge.gearshape")
                    }
                    .disabled(list.uncheckedCount == 0)
                    if let plan = ListAssignments.takeTurns(list.items, people: people) {
                        Button { takeTurns(plan) } label: {
                            Label("Take Turns", systemImage: "arrow.triangle.2.circlepath")
                        }
                    }
                }
            }

            if tripActionsShown {
                Divider()
                Group {
                    Button { makeTrip() } label: {
                        Label("Make This a Trip", systemImage: "signpost.right.and.left")
                    }
                    .accessibilityIdentifier("list-make-trip")
                    if addToTripShown {
                        Button { showAddToTrip = true } label: {
                            Label("Add to Trip…", systemImage: "suitcase")
                        }
                        .accessibilityIdentifier("list-add-to-trip")
                    }
                }
            }

            Section {
                // A template starts a list from its banner's Start List, in plain sight.
                if !list.isTemplate && !list.items.isEmpty {
                    Button {
                        ListTemplates.saveAsTemplate(list, in: modelContext)
                        showTemplateToast("Saved \(list.name) as a template")
                    } label: {
                        Label("Save Copy as Template", systemImage: "doc.on.doc")
                    }
                }
                if list.isSharedRemotely {
                    Button { showActivityFeed = true } label: {
                        Label("Activity", systemImage: "clock.arrow.circlepath")
                    }
                    // OWNER REVIEW: "Done and removed" and "List Rules".
                    Button { showHistory = true } label: {
                        Label("Done and removed", systemImage: "arrow.uturn.backward.circle")
                    }
                    .accessibilityIdentifier("list-history")
                    Button { showRules = true } label: {
                        Label("List Rules", systemImage: "slider.horizontal.3")
                    }
                    .accessibilityIdentifier("list-rules")
                    Button { setAlertsMuted(!alertsMuted) } label: {
                        Label(alertsMuted ? "Unmute Alerts" : "Mute Alerts",
                              systemImage: alertsMuted ? "bell" : "bell.slash")
                    }
                }
            }

            // The clears, last and on their own: each asks first.
            if !isReadOnlyShare && !list.isTemplate {
                Section {
                    if !list.collectedItems.isEmpty && canClearTicked {
                        Button(role: .destructive) {
                            showClearCollectedConfirm = true
                        } label: {
                            Label("Clear Collected (\(list.collectedItems.count))", systemImage: "checkmark.circle.badge.xmark")
                        }
                    }
                    if list.items.contains(where: { $0.assigneeKey != nil }) {
                        Button(role: .destructive) { showClearAssignments = true } label: {
                            Label("Clear Who's Getting What", systemImage: "person.crop.circle.badge.xmark")
                        }
                    }
                }
            }
        } label: {
            label()
        }
        .accessibilityLabel("More options")
    }

    // MARK: Bills (M7 design 5.2)

    /// Bills can be made here: a personal list always (signed in or not), a shared list once the server has
    /// bills, for its owners and editors.
    private var billScanShown: Bool {
        guard !isReadOnlyShare, !list.isTemplate else { return false }
        return list.isSharedRemotely ? SharedBills.shared.canCreate(listID: list.id) : true
    }

    private var billCount: Int {
        list.isSharedRemotely ? SharedBills.shared.bills(listID: list.id).count : personalBillCount
    }

    /// "Add Expense" (M8 §9.2): wherever bills can be started, and on a shared list once the server has balances.
    private var expenseShown: Bool {
        guard billScanShown else { return false }
        return list.isSharedRemotely ? SharedBills.shared.balancesAvailable == true : true
    }

    /// The list has payments, so Balances is worth opening even with no bill left.
    private var hasSettlements: Bool {
        list.isSharedRemotely ? !SharedBills.shared.settlements(listID: list.id).isEmpty : personalSettlementCount > 0
    }

    private func refreshPersonalBillCount() {
        let id = list.id
        personalBillCount = (try? modelContext.fetchCount(FetchDescriptor<Bill>(predicate: #Predicate { $0.listID == id }))) ?? 0
        personalSettlementCount = LocalBillStore(context: modelContext).settlementCount(listID: id)
    }

    /// The newest open bill of this shared list that the device's user is on and has picked nothing of.
    private var billToPick: BillSnapshot? {
        guard list.isSharedRemotely else { return nil }
        return BillText.billToPick(in: SharedBills.shared.bills(listID: list.id), myUserID: SupabaseManager.shared.currentUserId,
                                   dismissed: dismissedBillBanners)
    }

    private func billPickBanner(_ bill: BillSnapshot) -> some View {
        BillPickBanner(bill: bill, accent: accentColor) {
            openBill = BillRef(id: bill.id, listID: list.id, isShared: true)
        } onDismiss: {
            withAnimation {
                dismissedBillBanners.insert(bill.id)
                BillBannerStore.dismiss(bill.id)
            }
        }
    }

    /// A notification tap stored the bill to open (`clearlist.openBillID`): open it once this list's bills have
    /// loaded, or forget it after a while.
    private func openRequestedBill() async {
        guard list.isSharedRemotely, !openBillID.isEmpty, let id = UUID(uuidString: openBillID) else { return }
        for _ in 0..<40 {
            if let bill = SharedBills.shared.bill(id: id) {
                guard bill.listID == list.id else { return }
                openBillID = ""
                openBill = BillRef(id: id, listID: list.id, isShared: true)
                return
            }
            try? await Task.sleep(for: .milliseconds(500))
            if Task.isCancelled { return }
        }
        if SharedBills.shared.bill(id: id) == nil { openBillID = "" }
    }

    // MARK: Trips (M5 design 6.2)

    /// "Make This a Trip": personal lists and the owner's shared lists that aren't templates, archived,
    /// permanent or recurring.
    private var tripActionsShown: Bool {
        !isReadOnlyShare && !list.isTemplate && !list.isArchived && !list.isPermanent && list.recurrenceFrequency == 0
            && list.canShapeTree && !list.isTripNode
    }

    /// "Add to Trip…": personal, childless lists only.
    private var addToTripShown: Bool { !list.isSharedRemotely }

    private func makeTrip() {
        guard TripTreeEdits.makeTrip(list) else { return }
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        try? modelContext.save()
    }

    private func showTemplateToast(_ message: String) {
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        hideLinkToast()
        withAnimation { templateToast = message }
        AccessibilityNotification.Announcement(message).post()
        // A newer toast restarts the timer rather than being cut short by the old one.
        templateToastTask?.cancel()
        templateToastTask = Task {
            try? await Task.sleep(for: .seconds(2.5))
            guard !Task.isCancelled else { return }
            withAnimation { templateToast = nil }
        }
    }

    /// Clear ticked items: every editor may when the rules allow, an admin always (scope 14). The items leave the list at
    /// once and the toast offers Undo for a few seconds; then each is removed on its own (so it lands in "Done and
    /// removed", one feed row for the lot, D28).
    private func clearCollected() {
        guard canClearTicked else { return }
        commitPendingDelete()
        commitPendingClear()
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        let items = list.collectedItems.filter { ListViewSafety.isAvailable($0, in: modelContext) }
        guard !items.isEmpty else { return }
        withAnimation(.spring(response: 0.4, dampingFraction: 0.8)) {
            for item in items { list.removeItem(item) }
            list.completedAt = nil
            list.markAsUpdated()
            isCollectedExpanded = false
        }
        pendingClear = items
        AccessibilityNotification.Announcement("\(Self.clearedMessage(items.count)). Undo available.").post()
        clearTask?.cancel()
        clearTask = Task {
            try? await Task.sleep(for: .seconds(Self.undoWindow))
            guard !Task.isCancelled else { return }
            await MainActor.run { commitPendingClear() }
        }
    }

    /// "Cleared 6 ticked items" (the bulk clear's Undo toast).
    static func clearedMessage(_ count: Int) -> String {
        "Cleared \(count) ticked \(count == 1 ? "item" : "items")"   // OWNER REVIEW
    }

    private func commitPendingClear() {
        clearTask?.cancel()
        clearTask = nil
        let items = pendingClear
        pendingClear = []
        guard !items.isEmpty else { return }
        var sent = 0
        ItemPlaces.handOver(items.filter { ListViewSafety.isAvailable($0, in: modelContext) }, in: modelContext)
        for item in items where ListViewSafety.isAvailable(item, in: modelContext) {
            syncEngine.itemWillBeDeleted(item, from: list, logsFeed: false)
            modelContext.delete(item)
            sent += 1
        }
        syncEngine.itemsCleared(count: sent, in: list)
    }

    private func undoClear() {
        clearTask?.cancel()
        clearTask = nil
        let items = pendingClear
        pendingClear = []
        withAnimation {
            for item in items where ListViewSafety.isAvailable(item, in: modelContext) && !list.items.contains(where: { $0 === item }) {
                list.items.append(item)
            }
        }
    }

    // MARK: Bottom Bar (chips + add panel + toasts)

    private var bottomBar: some View {
        let theme = Theme.current
        let colors = theme.listColors(list.accentColorHex)
        return VStack(spacing: 0) {
            // Start Shopping button (grocery lists, when there are unchecked items)
            if list.listType == .grocery && !list.isTemplate && !isReadOnlyShare && list.uncheckedCount > 0 {
                // F3 §2: the sheet only when there's another list to combine; otherwise straight to shopping.
                Button {
                    if CombineShoppingSheet.hasCombinable(with: list, in: modelContext) {
                        showCombineSheet = true
                    } else {
                        showShoppingMode = true
                    }
                } label: {
                    Label("Start Shopping", systemImage: "cart")
                        .appFont(size: 15, weight: .semibold)
                        .foregroundStyle(theme.style == .tint ? colors.ink : theme.style == .ledger ? theme.text : colors.base)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                }
                .buttonStyle(.plain)
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            // Quick Add chips (all list types, hidden while keyboard is up)
            if !addBarFocused && !isReadOnlyShare && canAddItems {
                QuickAddChipsRow(
                    chips: visibleChips,
                    tappedChips: tappedChips,
                    accentColor: accentColor,
                    ink: colors.ink,
                    onTap: { quickAdd(chip: $0) },
                    onMoreTap: { showQuickAddMore = true }
                )
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            // Add bar (hidden for view-only members of a shared list)
            if isReadOnlyShare {
                bottomToasts
                Divider()
                HStack(spacing: 6) {
                    Image(systemName: "eye")
                        .appFont(size: 13, weight: .semibold)
                    Text("View only — ask the owner for edit access")
                        .appFont(size: 13, weight: .medium)
                }
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 14)
            } else if !canAddItems {
                bottomToasts
                Divider()
                HStack(spacing: 6) {
                    Image(systemName: "lock")
                        .appFont(size: 13, weight: .semibold)
                    Text(ItemRules.addRefusal)   // OWNER REVIEW
                        .appFont(size: 13, weight: .medium)
                }
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 14)
                .accessibilityIdentifier("add-refused-note")
            } else {
                AddItemPanel(
                    listType: list.listType,
                    accentColor: accentColor,
                    colorHex: list.accentColorHex,
                    isFocused: $addBarFocused,
                    hasText: $addBarHasText,
                    // Only typed adds teach "Your Items"; chips, voice, scans and suggestions don't.
                    onAdd: { addItem(name: $0, category: $1, quantity: $2, learnsCustomItem: true) },
                    onVoiceItems: addVoiceItems,
                    onBulkPaste: { names in
                        bulkItems = names.map { BulkItem(name: $0) }
                        showBulkSheet = true
                    },
                    onAddLink: addLinkItem,
                    onMicPermissionDenied: { showMicPermissionAlert = true },
                    onCameraTap: { showScanSheet = true },
                    onBarcodeTap: { showBarcodeScanner = true },
                    focusRequest: focusAddBar
                ) {
                    bottomToasts
                }
            }

            // Tip label — shown the first 5 times the view is opened, to someone who can add, from the first item on
            // (an empty list's own message already points at the add bar)
            if tipShownCount <= 5 && !addBarFocused && !isReadOnlyShare && !list.items.isEmpty {
                Text("Tip: Tap \(Image(systemName: "mic")) to add multiple items at once")
                    .appFont(size: 12)
                    .foregroundStyle(.tertiary)
                    .frame(maxWidth: .infinity, alignment: .center)
                    .padding(.horizontal, 16)
                    .padding(.bottom, 6)
                    .transition(.opacity)
            }
        }
        .padding(.horizontal, theme.style == .tint ? 12 : 0)
        .background {
            // Tint carries its sheet down under the add bar.
            if theme.style == .tint {
                theme.surface.padding(.horizontal, 12).ignoresSafeArea(edges: .bottom)
            }
        }
        // As wide as the items above it, on the list's backdrop.
        .readableWidth()
        .background { Self.screenBackground(for: list).ignoresSafeArea(edges: .bottom) }
        .animation(.spring(response: 0.38, dampingFraction: 0.78), value: addBarFocused)
        .animation(.easeInOut(duration: 0.2), value: showUndoToast)
        .animation(.easeInOut(duration: 0.2), value: linkToastItem?.id)
        .animation(.easeInOut(duration: 0.2), value: showVoiceConfirmation)
    }

    /// Frequently-bought-together strip and toasts, shown just above the add bar.
    @ViewBuilder
    private var bottomToasts: some View {
        // Frequently bought together — shown after adding an item, until the next one is typed
        if !fbtSuggestions.isEmpty && !addBarHasText {
            FrequentlyBoughtStrip(
                sourceName: fbtSourceName,
                suggestions: fbtSuggestions,
                accentColor: accentColor,
                ink: Theme.current.listColors(list.accentColorHex).ink,
                onSelect: { fbt in
                    addItem(name: fbt.name)
                    _ = fbtSuggestions.firstIndex(where: { $0.id == fbt.id }).map {
                        fbtSuggestions.remove(at: $0)
                    }
                },
                onDismiss: { fbtSuggestions = [] }
            )
            .transition(.move(edge: .bottom).combined(with: .opacity))
        }

        // Voice confirmation banner
        if showVoiceConfirmation {
            HStack(spacing: 8) {
                Image(systemName: "checkmark.circle.fill")
                    .foregroundStyle(.green)
                    .appFont(size: 15)
                Text("Added ^[\(voiceAddedCount) item](inflect: true)")
                    .appFont(size: 14, weight: .medium)
                Spacer()
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .transition(.move(edge: .bottom).combined(with: .opacity))
        }

        if !pendingClear.isEmpty {
            ToastBar(message: Self.clearedMessage(pendingClear.count), action: undoClear)
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .transition(.move(edge: .bottom).combined(with: .opacity))
                .accessibilityIdentifier("clear-undo-toast")
        }

        // Undo toast (never reads a pending item a remote change has deleted
        // before the didSave handler clears it)
        if showUndoToast, let item = ListViewSafety.available(pendingDelete, in: modelContext) {
            ToastBar(message: [Self.deletedMessage(item.name), stillIn].compactMap { $0 }.joined(separator: ". "), action: undoDelete)
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .transition(.move(edge: .bottom).combined(with: .opacity))
        }

        // Link toast (the item it names may have been deleted since)
        if let item = ListViewSafety.available(linkToastItem, in: modelContext), !showUndoToast {
            LinkNamedToast(onRename: { rename(item) })
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .transition(.move(edge: .bottom).combined(with: .opacity))
        }

        if let templateToast {
            ToastBar(message: templateToast, systemImage: "checkmark.circle.fill")
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .transition(.move(edge: .bottom).combined(with: .opacity))
        }
    }

    // MARK: Add Item Logic

    /// Quantity and unit for a new item the caller gave none for: the remembered
    /// amount from purchase history when Smart Quantity Suggestions is on, else 1 each.
    static func defaultAmount(for name: String, smartSuggestions: Bool,
                              in context: ModelContext) -> (quantity: Double, unit: String) {
        guard smartSuggestions,
              let remembered = PurchaseHistoryService.resolvedDefaults(for: name, in: context),
              remembered.quantity.isFinite, remembered.quantity > 0 else { return (1, "each") }
        return (ServerBounds.quantity(remembered.quantity), remembered.unit)
    }

    /// The item a chip or "More" tap bumps instead of adding a duplicate: one still
    /// to get (or crossed out) with the same name. A collected one is left alone (a
    /// new row is added).
    static func incrementTarget(named name: String, in list: ClearList, context: ModelContext) -> ListItem? {
        let key = name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return list.items.first {
            ListViewSafety.isAvailable($0, in: context) && !$0.isChecked
                && $0.name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == key
        }
    }

    /// A chip for an item already on the list: a crossed-out one comes back as it
    /// was (decision D5), anything else gets one more.
    static func bumpOrRestore(_ item: ListItem) {
        if item.isCrossedOut {
            item.clearCrossOut()
        } else {
            item.quantity = ServerBounds.quantity(item.quantity + 1)
        }
    }

    /// Whether ticking items on `list` records purchases: grocery lists only, and
    /// never templates (ticking a template item is editing the template, not shopping).
    static func recordsPurchases(on list: ClearList) -> Bool {
        list.listType == .grocery && !list.isTemplate
    }

    /// Adds a typed item to `list` from outside its screen (Compact's quick add
    /// on Lists), with the add bar's emoji, amount, typed amount (F3 §1), sync and "Your Items".
    @discardableResult
    static func addItem(named rawName: String, to list: ClearList, smartSuggestions: Bool,
                        in context: ModelContext) -> ListItem? {
        guard !list.isSharedViewer, ListViewSafety.isAvailable(list, in: context) else { return nil }
        let typed = TypedAmount.applies(to: list.listType) ? TypedAmount.parse(rawName) : nil
        return insertItem(named: typed?.name ?? rawName, into: list,
                          quantity: typed.map { (quantity: $0.quantity, unit: $0.unit) },
                          smartSuggestions: smartSuggestions, learnsCustomItem: true, in: context)
    }

    /// Builds a new item and adds it to `list`, for every add path in and out of
    /// this screen. Its emoji is only the user's own remembered choice for the
    /// name; quantity defaults come from purchase history unless given (and unless
    /// Smart Quantity Suggestions is off). `assignee` gets it before it's inserted;
    /// so does `link` (an https link, `LinkURL`), and so does `linkPrice` (M9e), so the first push carries both;
    /// `animation` animates the append. Nil when the name is blank.
    @discardableResult
    static func insertItem(
        named rawName: String,
        into list: ClearList,
        category: AisleCategory? = nil,
        quantity: (quantity: Double, unit: String)? = nil,
        assignee: AssignablePerson? = nil,
        link: String? = nil,
        linkPrice: LinkPriceBaseline? = nil,
        smartSuggestions: Bool,
        learnsCustomItem: Bool,
        animation: Animation? = nil,
        in context: ModelContext
    ) -> ListItem? {
        let name = rawName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return nil }
        let (emoji, category) = CustomEmojiService.listItemStyle(name, category: category, in: context)
        let amount = quantity ?? defaultAmount(for: name, smartSuggestions: smartSuggestions, in: context)
        let item = ListItem(
            name: name,
            emoji: emoji,
            quantity: amount.quantity,
            unit: amount.unit,
            category: category,
            sortOrder: list.nextSortOrder
        )
        if let assignee { item.assign(to: assignee) }
        item.link = link
        item.linkPriceBaseline = linkPrice   // before itemAdded, so the first push carries it
        context.insert(item)
        if let animation {
            withAnimation(animation) { list.items.append(item) }
        } else {
            list.items.append(item)
        }
        list.markAsUpdated()
        SharedListSyncEngine.shared.itemAdded(item, in: list)
        if learnsCustomItem {
            UserCustomItem.learn(name: name, emoji: emoji, category: category, listType: list.listType, in: context)
        }
        return item
    }

    /// The one way this screen inserts an item, shared by every add path. Only
    /// typed adds pass `learnsCustomItem`, so scans and dictation don't fill
    /// "Your Items".
    @discardableResult
    private func insertItem(
        name rawName: String,
        category: AisleCategory? = nil,
        quantity: (quantity: Double, unit: String)? = nil,
        link: String? = nil,
        linkPrice: LinkPriceBaseline? = nil,
        learnsCustomItem: Bool = false
    ) -> ListItem? {
        guard !isReadOnlyShare else { return nil }
        // Added while looking at one person's items: it's theirs too.
        var assignee: AssignablePerson?
        if case .person(let key) = activeFilter { assignee = people.first { $0.id == key } }
        guard let item = Self.insertItem(
            named: rawName, into: list, category: category, quantity: quantity, assignee: assignee, link: link,
            linkPrice: linkPrice, smartSuggestions: smartSuggestions, learnsCustomItem: learnsCustomItem,
            animation: .spring(response: 0.38, dampingFraction: 0.7), in: modelContext
        ) else { return nil }
        lastAddedID = item.id
        return item
    }

    /// A single interactive add (add bar, suggestion strips, barcode, shake):
    /// inserts and offers frequently-bought-together items. False when nothing was added.
    @discardableResult
    private func addItem(
        name: String,
        category: AisleCategory? = nil,
        quantity: (quantity: Double, unit: String)? = nil,
        learnsCustomItem: Bool = false
    ) -> Bool {
        guard let item = insertItem(name: name, category: category, quantity: quantity,
                                    learnsCustomItem: learnsCustomItem) else { return false }
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif

        // Fetch FBT suggestions for grocery lists
        if list.listType == .grocery {
            let normalizedName = ProductName.canonical(item.name)
            let alreadyOnList  = Set(list.items.map { ProductName.canonical($0.name) })
            let suggestions = AnalyticsService.frequentlyBoughtTogether(
                with: normalizedName,
                limit: 5,
                in: modelContext
            ).filter { !alreadyOnList.contains($0.normalizedName) }
            if !suggestions.isEmpty {
                fbtSourceName  = item.name
                fbtSuggestions = suggestions
            }
        }
        return true
    }

    /// Adds an item for a pasted link, named after the page title when it
    /// arrives within 3 s, else after the host (a title that comes later renames
    /// it while the name is untouched). False when nothing was added.
    private func addLinkItem(_ link: String) async -> Bool {
        guard !isReadOnlyShare else { return false }
        let host = LinkURL.displayHost(link) ?? link
        let preview = await LinkPreviews.shared.within(link, limit: .seconds(3))
        // A price read within the preview cache's freshness is the price "when added" (M9e §2.4 rule 1).
        let fetchedAt = LinkPreviews.shared.fetchedAt(link)
        guard let item = insertItem(
            name: LinkItemNaming.name(title: preview?.title, host: host),
            link: link,
            linkPrice: LinkPriceRules.toSave(price: preview?.price, link: link, fetchedAt: fetchedAt, now: Date(),
                                             existing: nil, itemLink: link, isEditable: true),
            learnsCustomItem: false
        ) else { return false }
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        showLinkToast(for: item)
        if preview == nil {
            let itemID = item.id
            Task {
                let late = await LinkPreviews.shared.load(link).value
                // One write, one push.
                guard let item = Self.applyLatePreview(late, fetchedAt: LinkPreviews.shared.fetchedAt(link), link: link,
                                                       host: host, toItem: itemID, in: list, context: modelContext)
                else { return }
                if list.isSharedRemotely { syncEngine.pushItem(item, listID: list.id) }
            }
        }
        return true
    }

    /// The add bar's late task once the link's preview came (M9e §2.4 rule 1, F1): the late name (only while the item
    /// is still named after the host) and the late price, independently, in one write. The item it changed, or nil
    /// when the list is gone, left or view-only now, the item is gone, or there was nothing to write; the caller
    /// pushes it.
    @discardableResult
    static func applyLatePreview(_ late: LinkPreview?, fetchedAt: Date?, link: String, host: String, toItem itemID: UUID,
                                 in list: ClearList, context: ModelContext, now: Date = Date()) -> ListItem? {
        guard LinkItemNaming.mayApplyLateName(listAvailable: ListViewSafety.isAvailable(list, in: context),
                                              isViewer: list.isSharedViewer),
              let item = list.items.first(where: { $0.id == itemID }),
              ListViewSafety.isAvailable(item, in: context),
              case let edits = LinkPriceRules.lateEdits(
                  current: item.name, host: host, itemLink: item.link, link: link, preview: late, fetchedAt: fetchedAt,
                  now: now, existing: item.linkPriceBaseline, isEditable: true),
              edits.name != nil || edits.baseline != nil
        else { return nil }
        // The late name and the late price are independent: a rename the person made leaves no late name, and the
        // price is still saved.
        if let name = edits.name { item.name = name }
        if let baseline = edits.baseline { item.linkPriceBaseline = baseline }
        list.markAsUpdated()
        return item
    }

    /// Offers to rename the item just named from its link; a newer toast replaces it.
    private func showLinkToast(for item: ListItem) {
        commitPendingDelete()          // the newest toast wins
        templateToastTask?.cancel()
        templateToast = nil
        withAnimation { linkToastItem = item }
        AccessibilityNotification.Announcement(LinkItemNaming.toastText).post()
        linkToastTask?.cancel()
        let seconds = LinkItemNaming.toastSeconds(voiceOver: voiceOverEnabled)
        linkToastTask = Task {
            try? await Task.sleep(for: .seconds(seconds))
            guard !Task.isCancelled else { return }
            hideLinkToast()
        }
    }

    private func hideLinkToast() {
        linkToastTask?.cancel()
        linkToastTask = nil
        if linkToastItem != nil { withAnimation { linkToastItem = nil } }
    }

    /// Opens Item Details for the item with its name focused and selected.
    private func rename(_ item: ListItem) {
        guard !isReadOnlyShare, ListViewSafety.isAvailable(item, in: modelContext) else { return }
        hideLinkToast()
        renameItemID = item.id
        detailItem = item
    }

    /// Chips and the "More" sheet bump an item already on the list instead of duplicating it.
    private func addOrIncrement(name: String, category: AisleCategory) {
        guard !isReadOnlyShare else { return }
        guard let existing = Self.incrementTarget(named: name, in: list, context: modelContext) else {
            insertItem(name: name, category: category)
            return
        }
        withAnimation { Self.bumpOrRestore(existing) }
        list.markAsUpdated()
        if list.isSharedRemotely { syncEngine.pushItem(existing, listID: list.id) }
    }

    /// Adds items from the SuggestionBank "More" sheet.
    private func quickAddFromBank(_ bankItem: SuggestionBankItem) {
        addOrIncrement(name: bankItem.name, category: bankItem.category)
    }

    // MARK: Cross out

    private var crossOutGesture: CrossOutGesture { .from(crossOutGestureRaw) }

    /// Only an unchecked item, on a list you can edit.
    private func canCrossOut(_ item: ListItem) -> Bool {
        guard !isReadOnlyShare, !item.isChecked else { return false }
        guard list.isSharedRemotely else { return true }
        return item.isCrossedOut ? ItemRules.canRestoreCrossOut(ruleActor, list.rules, item.ruleFacts)
                                 : ItemRules.canCrossOut(ruleActor, list.rules, item.ruleFacts)
    }

    /// Double Tap mode defers the row's single tap; collected rows, viewers and edit mode stay instant.
    private func usesDoubleTap(_ item: ListItem) -> Bool {
        RowActivation.usesDoubleTap(gesture: crossOutGesture, isChecked: item.isChecked,
                                    isViewer: isReadOnlyShare, isEditing: editMode == .active)
    }

    /// Crosses an item out or restores it (Settings ▸ Lists ▸ Cross Out With).
    /// Signs with `myName` on a shared list, as `toggleCheck` signs `checked_by`.
    private func toggleCrossOut(_ item: ListItem) {
        guard canCrossOut(item), ListViewSafety.isAvailable(item, in: modelContext) else { return }
        #if canImport(UIKit)
        HapticFeedback.impact(.light)
        #endif
        withAnimation(.easeInOut(duration: 0.2)) {
            item.toggleCrossedOut(in: list, myName: syncEngine.myName)
            list.markAsUpdated()
        }
        if list.isSharedRemotely { syncEngine.pushItem(item, listID: list.id) }
        if list.reminderEnabled { NotificationService.shared.cancelReminderIfComplete(list) }
    }

    /// A person takes back their own waiting tick. One the server hasn't heard of is just undone here.
    private func withdrawTick(_ item: ListItem) {
        if item.tickAsked == true {
            withAnimation(.easeInOut(duration: 0.2)) { item.cancelAskedTick(); list.markAsUpdated() }
            syncEngine.pushItem(item, listID: list.id)
        } else {
            Task { try? await syncEngine.reviewTicks([item], in: list, action: .withdraw) }
        }
    }

    // MARK: Open actions (widget links, docs/widgets/DESIGN.md W21)

    /// What `clearlist://add`, `shop` or `review` asked for once this list is up: the add bar with the keyboard (or the
    /// refusal, when the rules no longer let the person add), Shopping Mode, or the Ticks to Approve sheet (admins).
    private func runOpenAction() async {
        guard let action = ListOpenAction.consume(for: list.id) else { return }
        // After the push settles: a focus or a sheet asked for during a navigation transition is dropped.
        do { try await Task.sleep(for: .milliseconds(500)) } catch { return }
        guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
        switch action {
        case .add:
            guard !isReadOnlyShare else { return }
            if canAddItems { focusAddBar = true } else { showTemplateToast(ItemRules.addRefusal) }
        case .shop:
            guard list.listType == .grocery, !list.isTemplate, !isReadOnlyShare, list.uncheckedCount > 0 else { return }
            showShoppingMode = true
        case .review:
            guard list.isSharedRemotely, ItemRules.canReview(ruleActor) else { return }
            showPendingSheet = true
        }
    }

    // MARK: Toggle Check (with purchase recording)

    /// Toggles an item's checked state; on grocery lists (not templates)
    /// checking off records a purchase and unchecking takes it back.
    private func toggleCheck(_ item: ListItem) {
        guard !isReadOnlyShare else { return }
        if !Self.toggleTick(item, in: list, actor: ruleActor, engine: syncEngine, context: modelContext) {
            showTemplateToast(ItemRules.tickRefusal)
        }
    }

    /// Ticks or unticks `item`, for this screen and a project's page. False when the List Rules refuse it.
    static func toggleTick(_ item: ListItem, in list: ClearList, actor: ItemActor, engine: SharedListSyncEngine,
                           context: ModelContext, follow: Bool = true) -> Bool {
        guard ListViewSafety.isAvailable(item, in: context) else { return true }
        let wasChecked = item.isChecked
        if list.isSharedRemotely {
            // The rules (docs/groups/DESIGN.md D32): a tick the server would drop isn't sent.
            let allowed = wasChecked
                ? ItemRules.canUntick(actor, list.rules, item.ruleFacts)
                : ItemRules.tick(actor, list.rules, item.ruleFacts) != .refused
            guard allowed else { return false }
            if item.isTickPending {
                // Waiting for an admin: an admin's tap approves it; the ticker withdraws from the row's menu.
                if actor.isAdmin { Task { try? await engine.reviewTicks([item], in: list, action: .confirm) } }
                return true
            }
            // Under approval the tick waits at once, offline too: it goes up as a tick, and the server's reply settles it.
            if !wasChecked, ItemRules.tick(actor, list.rules, item.ruleFacts) == .pending,
               let me = engine.myUserIDForRules {
                #if canImport(UIKit)
                HapticFeedback.impact(.light)
                #endif
                withAnimation(.easeInOut(duration: 0.2)) {
                    item.askTick(userID: me, name: engine.myName)
                    list.markAsUpdated()
                }
                engine.itemTickAsked(item, in: list)
                return true
            }
        }
        #if canImport(UIKit)
        HapticFeedback.impact(.medium)
        #endif
        withAnimation(.spring(response: 0.4, dampingFraction: 0.7)) {
            item.toggleChecked(by: list.isSharedRemotely ? engine.myName : nil)
            list.markAsUpdated()
        }
        engine.itemToggled(item, in: list)
        if follow { ItemPlaces.ticked([item], in: context) }
        // Silence the "check you have everything" reminder once the list is fully
        // ticked (and re-arm it if an item was just un-ticked).
        if list.reminderEnabled {
            NotificationService.shared.cancelReminderIfComplete(list)
        }
        if recordsPurchases(on: list) {
            if wasChecked {
                PurchaseHistoryService.unrecord(item, in: context)
            } else {
                PurchaseHistoryService.record(item, listName: list.name, in: context)
            }
        }
        return true
    }

    // MARK: Alerts

    /// This member muted the shared list's alerts.
    private var alertsMuted: Bool { syncEngine.alertsMuted(listID: list.id) }

    private func setAlertsMuted(_ muted: Bool) {
        let listID = list.id
        Task {
            do {
                try await syncEngine.setAlertsMuted(muted, listID: listID)
                showTemplateToast(muted ? "Alerts muted for this list" : "Alerts back on for this list")
            } catch {
                showTemplateToast("Couldn't change alerts. Check your connection.")
            }
        }
    }

    // MARK: Who's Getting What

    @ViewBuilder
    private func assignMenu(for item: ListItem, _ roster: AssignmentRoster) -> some View {
        let current = item.assigneeKey
        if let me = roster.people.first(where: \.isMe), current != me.id {
            Button { assign(item, to: me) } label: {
                Label(list.listType == .todo ? "I'll Do It" : "I'll Get It", systemImage: "hand.raised.fill")
            }
        }
        Section("Give To") {
            ForEach(roster.people.filter { !$0.isMe }) { person in
                Button { assign(item, to: person) } label: {
                    if current == person.id {
                        Label(person.name, systemImage: "checkmark")
                    } else {
                        Text(person.name)
                    }
                }
            }
            Button {
                newPersonName = ""
                itemForNewPerson = item
            } label: {
                Label("Someone Else…", systemImage: "person.badge.plus")
            }
        }
        if current != nil {
            Button(role: .destructive) { assign(item, to: nil) } label: {
                Label("Nobody", systemImage: "person.slash")
            }
        }
    }

    private func assign(_ item: ListItem, to person: AssignablePerson?) {
        guard !isReadOnlyShare, ListViewSafety.isAvailable(item, in: modelContext) else { return }
        #if canImport(UIKit)
        HapticFeedback.impact(.light)
        #endif
        withAnimation(.spring(response: 0.35, dampingFraction: 0.8)) {
            item.assign(to: person)
            list.markAsUpdated()
        }
        syncEngine.itemAssigned(item, in: list)
    }

    /// Gives several items out at once (Share Out, Take Turns, Clear); nil means nobody.
    private func applyAssignments(_ plan: [UUID: AssignablePerson?]) {
        guard !isReadOnlyShare, ListViewSafety.isAvailable(list, in: modelContext) else { return }
        var changed: [ListItem] = []
        withAnimation(.spring(response: 0.35, dampingFraction: 0.8)) {
            for item in ListViewSafety.uniqueByID(list.items) {
                guard let person = plan[item.id] else { continue }
                let before = item.assigneeKey
                item.assign(to: person)
                if item.assigneeKey != before { changed.append(item) }
            }
            if !changed.isEmpty { list.markAsUpdated() }
        }
        syncEngine.itemsAssigned(changed, in: list)
    }

    private func takeTurns(_ plan: [UUID: AssignablePerson]) {
        applyAssignments(plan.mapValues { Optional($0) })
        showTemplateToast("Everyone's moved on to the next person's items")
    }

    // MARK: Delete with Undo

    private func deleteWithUndo(_ item: ListItem) {
        guard !isReadOnlyShare, ListViewSafety.isAvailable(item, in: modelContext) else { return }
        guard canDelete(item) else { showTemplateToast(ItemRules.deleteRefusal); return }
        commitPendingDelete()          // commit any previous pending delete
        hideLinkToast()                // the newest toast wins
        #if canImport(UIKit)
        HapticFeedback.notification(.warning)
        #endif
        // Removed here only: say where else it still is.
        stillIn = V2Flags.shell() ? ItemPlaces.stillIn(item, in: modelContext) : nil
        let message = [Self.deletedMessage(item.name), stillIn].compactMap { $0 }.joined(separator: ". ")
        withAnimation {
            list.removeItem(item)      // orphans the item (not yet deleted from context)
        }
        pendingDelete = item
        PendingItemDelete.record(item.id)
        showUndoToast = true
        AccessibilityNotification.Announcement("\(message). Undo available.").post()
        undoTask?.cancel()
        undoTask = Task {
            try? await Task.sleep(for: .seconds(Self.undoWindow))
            guard !Task.isCancelled else { return }
            await MainActor.run { commitPendingDelete() }
        }
    }

    /// How long a deleted item can be brought back, in seconds. UI tests only (`-clearlist.uiTestUndoWindow <seconds>`): on a busy
    /// simulator each XCUITest step takes a second, so the 4 s window can close before the test has looked for Undo.
    private static var undoWindow: Double {
        #if DEBUG
        let override = UserDefaults.standard.double(forKey: "clearlist.uiTestUndoWindow")
        if override > 0 { return override }
        #endif
        return 4
    }

    /// The Undo toast's words for a deleted item, as a deleted list's ("Deleted “Milk”").
    static func deletedMessage(_ name: String) -> String { "Deleted \u{201C}\(name)\u{201D}" }

    private func commitPendingDelete() {
        guard let item = pendingDelete else { return }
        if ListViewSafety.isAvailable(item, in: modelContext) { ItemPlaces.handOver([item], in: modelContext) }
        ListViewSafety.commitPendingDelete(item, from: list, in: modelContext) { item, list in
            syncEngine.itemWillBeDeleted(item, from: list)   // item.list was nilled by removeItem
        }
        clearPendingDeleteState()
    }

    private func clearPendingDeleteState() {
        PendingItemDelete.clear()
        pendingDelete = nil
        showUndoToast = false
        undoTask?.cancel()
        undoTask = nil
    }

    private func undoDelete() {
        guard let item = pendingDelete else { return }
        guard ListViewSafety.isAvailable(list, in: modelContext), ListViewSafety.isAvailable(item, in: modelContext) else {
            clearPendingDeleteState()
            return
        }
        PendingItemDelete.clear()
        undoTask?.cancel()
        undoTask = nil
        if !list.items.contains(where: { $0 === item }) {
            withAnimation { list.items.append(item) }
        }
        pendingDelete = nil
        showUndoToast = false
    }

    // MARK: Reorder Items

    private func moveItems(in category: AisleCategory, renderedIDs: [UUID], from source: IndexSet, to destination: Int) {
        guard sortOrder == .category else { return }
        ListViewSafety.reorder(list, category: category, renderedIDs: renderedIDs,
                               from: source, to: destination, in: modelContext)
    }

    // MARK: Voice Input

    /// Adds dictated items; false when none were added.
    private func addVoiceItems(_ names: [String]) -> Bool {
        let addedCount = names.compactMap { insertItem(name: $0) }.count
        guard addedCount > 0 else { return false }
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        voiceAddedCount       = addedCount
        showVoiceConfirmation = true
        // A second dictation restarts the timer rather than being cut short by the first.
        voiceConfirmationTask?.cancel()
        voiceConfirmationTask = Task {
            try? await Task.sleep(for: .seconds(2))
            guard !Task.isCancelled else { return }
            showVoiceConfirmation = false
        }
        return true
    }

    // MARK: Bulk Add

    private func processBulkAdd(names: [String]) {
        for name in names { insertItem(name: name) }
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        showBulkSheet = false
    }

    // MARK: Quick Add Logic

    private func quickAdd(chip: QuickAddChip) {
        // Ignore a repeat tap while the chip is still flashing/retiring (0.75s),
        // so a double-tap can't add the item twice or race two retire timers.
        guard !isReadOnlyShare, !tappedChips.contains(chip.id) else { return }
        addOrIncrement(name: chip.name, category: chip.category)

        withAnimation(.spring(response: 0.3, dampingFraction: 0.55)) {
            _ = tappedChips.insert(chip.id)
        }
        // After the checkmark flash, permanently retire the chip and let the
        // next most-frequent item slide in from the right end of the row.
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.75) {
            withAnimation(.spring(response: 0.35, dampingFraction: 0.75)) {
                _ = tappedChips.remove(chip.id)
                _ = usedChipNames.insert(chip.name.lowercased())
            }
        }
    }

    // MARK: Shake Suggest

    #if canImport(UIKit)
    private func handleShake() {
        // Grocery lists only, for editors, while this screen is frontmost
        guard shakeEnabled, isOnScreen, !isReadOnlyShare, list.listType == .grocery, !isPresentingSomething else { return }
        // While there is typing to undo, the system's shake-to-undo owns the gesture
        guard !(addBarFocused && addBarHasText) else { return }
        // Rate limit: 60 s if the user dismissed 3× without adding; otherwise 10 s
        let cooldown: TimeInterval = shakeDismissNoAdd >= 3 ? 60.0 : 10.0
        guard Date().timeIntervalSince1970 - shakeLastTrigger >= cooldown else { return }
        shakeLastTrigger = Date().timeIntervalSince1970

        HapticFeedback.impact(.medium)

        // Try personalised suggestions from purchase history first
        let currentNames = Set(list.items.map { $0.name.lowercased() })
        let suggested = PurchaseHistoryService.suggestedItems(
            excluding: currentNames, in: modelContext
        )

        if !suggested.isEmpty {
            shakeIsPersonalized = true
            shakeSuggestions = suggested.map { name in
                let (emoji, category) = CustomEmojiService.listItemStyle(name, in: modelContext)
                return ShakeSuggestion(name: name.prefix(1).uppercased() + name.dropFirst(), emoji: emoji, category: category)
            }
        } else {
            // Fallback to hardcoded commonly-forgotten items not already on the list
            let fallback = ShakeSuggestion.commonlyForgotten.filter {
                !currentNames.contains($0.name.lowercased())
            }
            guard !fallback.isEmpty else { return }
            shakeIsPersonalized = false
            shakeSuggestions = fallback
        }

        showShakeSuggest = true
    }
    #endif
}

// MARK: - Category Section Header

/// The row's VoiceOver actions for crossing out: "Cross Out" / "Restore" as a
/// custom action, and (Double Tap mode, where the tap waits) an activate that
/// opens the item at once.
private struct CrossOutRowAccessibility: ViewModifier {
    let opensDirectly: Bool
    let crossOutLabel: String?
    /// Opens the item's link; nil when it has none (or none worth opening).
    let openLink: (() -> Void)?
    let open: () -> Void
    let crossOut: () -> Void

    func body(content: Content) -> some View {
        content
            // One block: separate `.accessibilityActions` modifiers would each be
            // a candidate set, so Open Link and Cross Out share this one.
            .accessibilityActions {
                if let crossOutLabel {
                    Button(crossOutLabel, action: crossOut)
                }
                if let openLink {
                    Button("Open Link", action: openLink)
                }
            }
            .modifier(OpensDirectlyAction(opensDirectly: opensDirectly, open: open))
    }
}

/// Adds the activate-opens action only when the tap is deferred: an
/// `.accessibilityAction(.default)` replaces the Button's own activation, so
/// every other row must not carry one.
private struct OpensDirectlyAction: ViewModifier {
    let opensDirectly: Bool
    let open: () -> Void

    @ViewBuilder func body(content: Content) -> some View {
        if opensDirectly {
            content.accessibilityAction(.default) { open() }
        } else {
            content
        }
    }
}

/// An aisle's section title in the style, with its item count; also used by
/// the read-only archived list.
struct CategorySectionHeader: View {
    let category: AisleCategory
    var count: Int?

    var body: some View {
        StyleSectionTitle(title: category.displayName, detail: count.map { "\($0)" })
    }
}

// MARK: - Collected Section Header

private struct CollectedSectionHeader: View {
    let count: Int
    @Binding var isExpanded: Bool
    var onClear: (() -> Void)?

    var body: some View {
        let theme = Theme.current
        HStack(spacing: 10) {
            Button {
                withAnimation(.easeInOut(duration: 0.25)) {
                    isExpanded.toggle()
                }
            } label: {
                HStack(spacing: 6) {
                    StyleSectionTitle(title: "Collected", detail: "\(count)")
                    Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                        .appFont(size: 11, weight: .semibold)
                        .foregroundStyle(theme.textSecondary)
                }
                // The row's own space above and below the title is the toggle's to touch.
                .padding(detailTitleInsets(theme))
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(isExpanded ? "Hide collected items" : "Show collected items")
            .accessibilityValue("\(count) collected")

            if let onClear {
                // Destructive by its role, on no tint (red on the red tint was 3.1:1). The word sits where the title's
                // padding puts it, and its 44 pt tap target takes in the row's space above and below as the title's
                // does: reaching past the row instead, the first collected row just below would take those taps. The
                // insets replace the 4 above and below the word had, so the row keeps its height at every text size.
                Button(role: .destructive, action: onClear) {
                    Text("Clear")
                        .appFont(size: 12, weight: .semibold)
                        .padding(.horizontal, 10)
                        .padding(detailTitleInsets(theme))
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(Text("Clear ^[\(count) collected item](inflect: true)"))
            }
        }
    }
}

// MARK: - Row chrome

/// How far the list screen's rows sit from the edges, by style (Soft's rows
/// sit inside a card; Tint's on a sheet already inset).
private func detailSideInset(_ theme: Theme) -> CGFloat {
    switch theme.style {
    case .native: return 20
    case .ledger: return 24
    case .tint: return 16
    case .soft: return 36
    case .compact: return 20
    }
}

/// A section title's space above and below its words, inside its row.
private func detailTitleInsets(_ theme: Theme) -> EdgeInsets {
    EdgeInsets(top: 16, leading: 0, bottom: theme.style == .ledger ? 0 : 4, trailing: 0)
}

/// A section title row: no background or separator. `padded: false` leaves the space above and below to a title that
/// pads itself (`detailTitleInsets`), so its buttons take the row's height to touch.
private struct DetailTitleChrome: ViewModifier {
    var padded = true

    func body(content: Content) -> some View {
        let theme = Theme.current
        let side = theme.style == .soft ? 24 : detailSideInset(theme)
        content
            .padding(padded ? detailTitleInsets(theme) : EdgeInsets())
            .listRowInsets(EdgeInsets(top: 0, leading: side, bottom: 0, trailing: side))
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
    }
}

/// An item row's insets, background and separators: hairlines in Native,
/// Ledger and Tint, a shared card in Soft, none in Compact.
private struct DetailRowChrome: ViewModifier {
    let position: RowPosition

    func body(content: Content) -> some View {
        let theme = Theme.current
        let side = detailSideInset(theme)
        switch theme.style {
        case .native, .ledger, .tint:
            content
                .listRowInsets(EdgeInsets(top: 0, leading: side, bottom: 0, trailing: side))
                .listRowBackground(Color.clear)
                .listRowSeparatorTint(theme.separator)
                .alignmentGuide(.listRowSeparatorTrailing) { $0[.trailing] }
        case .soft:
            content
                .listRowInsets(EdgeInsets(top: 0, leading: side, bottom: 0, trailing: side))
                .listRowBackground(position.shape(radius: theme.cardRadius).fill(theme.surface).padding(.horizontal, 20))
                .listRowSeparator(.hidden)
                .overlay(alignment: .bottom) {
                    if position == .first || position == .middle {
                        Rectangle().fill(theme.separator).frame(height: 1)
                    }
                }
        case .compact:
            content
                .listRowInsets(EdgeInsets(top: 0, leading: side, bottom: 0, trailing: side))
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
        }
    }
}

/// Tint sets the items on a sheet with rounded top corners over the list's wash.
private struct TintSheet: ViewModifier {
    let isOn: Bool

    func body(content: Content) -> some View {
        if isOn {
            let shape = UnevenRoundedRectangle(topLeadingRadius: 28, topTrailingRadius: 28, style: .continuous)
            content
                .padding(.top, 8)
                .clipShape(shape)
                // The sheet runs on under the add bar; the rows stop above it.
                .background { shape.fill(Theme.current.surface).ignoresSafeArea(edges: .bottom) }
                .padding(.horizontal, 12)
        } else {
            content
        }
    }
}

/// Soft's round white backing for toolbar icons.
private struct SoftCircle: ViewModifier {
    let isOn: Bool

    func body(content: Content) -> some View {
        if isOn {
            content
                .frame(width: 44, height: 44)
                .background(Theme.current.surface, in: Circle())
        } else {
            content
        }
    }
}

// MARK: - Header

/// The top of a list in each style: Native's title in the list's colour,
/// Ledger's quiet title, Tint's emoji tile and title on the wash, Soft's
/// progress line and title, Compact's people and progress bar (its title is in
/// the bar). Who it's shared with opens sharing.
private struct ListDetailHeader: View {
    let list: ClearList
    let participants: [Collaborator]
    let onShare: () -> Void

    var body: some View {
        let theme = Theme.current
        let colors = theme.listColors(list.accentColorHex)
        // Crossed-out items aren't part of the count (ClearList.countedCount).
        let total = list.countedCount
        let checked = list.checkedCount
        Group {
            switch theme.style {
            case .native:
                VStack(alignment: .leading, spacing: 6) {
                    title(size: 30, weight: .bold, tracking: -0.3, color: colors.title)
                    Text(nativeLine(total: total, checked: checked))
                        .appFont(size: 15)
                        .foregroundStyle(theme.textSecondary)
                }
                .padding(.horizontal, 20)
                .padding(.top, 4)
                .padding(.bottom, 8)
            case .ledger:
                VStack(alignment: .leading, spacing: 12) {
                    title(size: 30, weight: .medium, tracking: -0.5, color: theme.text)
                    if !participants.isEmpty {
                        sharedButton { avatars(size: 24); Text("With \(others)") }
                            .appFont(size: 14)
                            .foregroundStyle(theme.textSecondary)
                    }
                }
                .padding(.horizontal, 24)
                .padding(.top, 12)
                .padding(.bottom, 4)
            case .tint:
                VStack(alignment: .leading, spacing: 0) {
                    ListMarker(list: list, size: 48)
                    title(size: 28, weight: .bold, tracking: -0.5, color: theme.text)
                        .padding(.top, 14)
                    Text(tintLine(total: total, checked: checked))
                        .appFont(size: 14)
                        .foregroundStyle(colors.ink)
                        .padding(.top, 6)
                }
                .padding(.horizontal, 20)
                .padding(.top, 4)
                .padding(.bottom, 20)
            case .soft:
                VStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: 8) {
                        ListMarker(list: list)
                        Text("\(checked) of \(total) done")
                            .appFont(size: 13)
                            .foregroundStyle(theme.textSecondary)
                    }
                    title(size: 28, weight: .bold, tracking: -0.5, color: theme.text)
                    if !participants.isEmpty {
                        sharedButton { avatars(size: 28); Text("Shared with \(others)") }
                            .appFont(size: 14)
                            .foregroundStyle(theme.textSecondary)
                            .padding(.leading, 4)
                            .padding(.trailing, 12)
                            .frame(minHeight: 36)
                            .background(theme.surface, in: Capsule())
                            .padding(.top, 4)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.top, 8)
                .padding(.bottom, 4)
            case .compact:
                VStack(spacing: 6) {
                    HStack {
                        if !participants.isEmpty {
                            sharedButton { avatars(size: 22); Text("You & \(others)") }
                                .appFont(size: 13)
                                .foregroundStyle(theme.textSecondary)
                        }
                        Spacer()
                        Text("\(checked)/\(total)")
                            .appNumberFont(size: 12)
                            .foregroundStyle(theme.textSecondary)
                    }
                    StyleProgressBar(progress: total > 0 ? Double(checked) / Double(total) : 0, color: colors.base, height: 3)
                }
                .padding(.horizontal, 20)
                .padding(.top, 6)
                .padding(.bottom, 4)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func title(size: CGFloat, weight: Font.Weight, tracking: CGFloat, color: Color) -> some View {
        Text(list.name)
            .appFont(size: size, weight: weight)
            .tracking(tracking)
            .foregroundStyle(color)
            .lineLimit(3)
            .accessibilityAddTraits(.isHeader)
    }

    private func avatars(size: CGFloat) -> some View {
        CollaboratorAvatarsView(participants: participants, avatarSize: size)
    }

    private func sharedButton(@ViewBuilder label: () -> some View) -> some View {
        Button(action: onShare) {
            HStack(spacing: 8, content: label)
        }
        .buttonStyle(.plain)
        .accessibilityHint("Manage who it's shared with")
    }

    /// The other members: "Aleesha", "Aleesha and Sam", "Aleesha and 3 others".
    private var others: String {
        let names = participants.filter { !$0.isCurrentUser }.map(\.name)
        switch names.count {
        case 0: return "you"
        case 1: return names[0]
        case 2: return "\(names[0]) and \(names[1])"
        default: return "\(names[0]) and \(names.count - 1) others"
        }
    }

    private var verb: String {
        switch list.listType {
        case .todo: return "to do"
        case .general: return "left"
        default: return "to get"
        }
    }

    /// "8 items · Shared with Aleesha"
    private func nativeLine(total: Int, checked: Int) -> String {
        let remaining = max(0, total - checked)
        let items = "\(remaining) \(remaining == 1 ? "item" : "items")"
        return participants.isEmpty ? items : "\(items) · Shared with \(others)"
    }

    /// "8 to do · You and Aleesha"
    private func tintLine(total: Int, checked: Int) -> String {
        let remaining = max(0, total - checked)
        let count = total == 0 ? "Nothing yet" : remaining == 0 ? "All done" : "\(remaining) \(verb)"
        return participants.isEmpty ? count : "\(count) · You and \(others)"
    }
}

// MARK: - Who's Getting What

/// The people for one render of the list, looked up by key.
private struct AssignmentRoster {
    let people: [AssignablePerson]
    let byKey: [String: AssignablePerson]
    /// The user can give items out here (menus, Share Out).
    let offersAssigning: Bool
    /// Rows show the person button: a shared list, or someone besides the user.
    let showsControls: Bool

    init(people: [AssignablePerson], canEdit: Bool, isShared: Bool) {
        self.people = people
        byKey = Dictionary(people.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        offersAssigning = canEdit
        showsControls = canEdit && (isShared || people.contains { !$0.isMe })
    }
}

/// "James is shopping now": someone else on the shared list is in shopping mode.
private struct ShoppingNowBanner: View {
    let names: [String]

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "cart.fill")
                .foregroundStyle(.green)
            // The words in the text colour: green on the green tint was 2.0:1.
            Text(Self.text(names))
                .fontWeight(.semibold)
                .foregroundStyle(Theme.current.text)
                .lineLimit(2)
            Spacer()
        }
        .font(.app(.subheadline))
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(Color.green.opacity(0.12), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        .padding(.horizontal, 16)
        .padding(.top, 8)
        .accessibilityElement(children: .combine)
    }

    static func text(_ names: [String]) -> String {
        switch names.count {
        case 0: return ""
        case 1: return "\(names[0]) is shopping now"
        case 2: return "\(names[0]) and \(names[1]) are shopping now"
        default: return "\(names[0]) and \(names.count - 1) others are shopping now"
        }
    }
}

/// The row's person button: their avatar, or an empty slot to claim.
struct AssignButtonLabel: View {
    let assignee: AssignablePerson?

    var body: some View {
        Group {
            if let assignee {
                PersonAvatar(person: assignee, size: 26)
            } else {
                Image(systemName: "person.badge.plus")
                    .font(.app(size: 13, weight: .semibold))
                    .foregroundStyle(.secondary)
                    .frame(width: 26, height: 26)
                    .overlay(Circle().strokeBorder(Color.systemGray3, style: StrokeStyle(lineWidth: 1.2, dash: [3, 2.5])))
            }
        }
        .frame(width: 34, height: 44)
        .contentShape(Rectangle())
    }
}

/// Everyone / each person (with done of total) / up for grabs: picks whose items
/// the list shows. On a chores list each done job is a star, and whoever has
/// most wears the crown.
private struct PeopleFilterBar: View {
    let people: [AssignablePerson]
    let items: [ListItem]
    let accentColor: Color
    /// What's drawn on `accentColor` (`ListColors.onBase`).
    let onAccent: Color
    var isChores = false
    @Binding var selection: PersonFilter
    let active: PersonFilter

    var body: some View {
        let byKey = ListAssignments.progressByKey(items)
        let withItems = people.filter { byKey[$0.id] != nil }
        let open = items.filter(\.isOpen)
        let upForGrabs = open.filter { $0.assigneeKey == nil }.count
        let leader = isChores ? ListAssignments.leader(among: withItems, in: items) : nil
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                chip(.everyone, label: "Everyone", detail: "\(open.count)") { Image(systemName: "person.3.fill") }
                ForEach(withItems) { person in
                    let progress = byKey[person.id] ?? (0, 0)
                    let label = person.id == leader?.id ? "👑 \(person.displayName)" : person.displayName
                    chip(.person(person.id), label: label,
                         detail: isChores ? "⭐️\(progress.done)/\(progress.total)" : "\(progress.done)/\(progress.total)") {
                        PersonAvatar(person: person, size: 20)
                    }
                }
                if upForGrabs > 0 {
                    chip(.nobody, label: "Up for Grabs", detail: "\(upForGrabs)") { Image(systemName: "hand.raised") }
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
        }
        .scrollsInsideSafeArea()
        .accessibilityIdentifier("people-filter")
    }

    private func chip(_ filter: PersonFilter, label: String, detail: String,
                      @ViewBuilder icon: () -> some View) -> some View {
        let isSelected = active == filter
        return Button {
            #if canImport(UIKit)
            HapticFeedback.impact(.light)
            #endif
            withAnimation(.easeInOut(duration: 0.2)) { selection = isSelected ? .everyone : filter }
        } label: {
            HStack(spacing: 6) {
                icon()
                Text(label)
                    .appFont(size: 14, weight: .semibold)
                Text(detail)
                    .appFont(size: 12, weight: .medium)
                    .foregroundStyle(isSelected ? onAccent.opacity(0.85) : Theme.current.textSecondary)
            }
            .foregroundStyle(isSelected ? onAccent : .primary)
            .padding(.leading, 8)
            .padding(.trailing, 12)
            .frame(minHeight: 36)
            .background(isSelected ? accentColor : Theme.current.field, in: Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(label.replacingOccurrences(of: "👑 ", with: "Leader, ")), \(detail.replacingOccurrences(of: "⭐️", with: "stars "))")
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}

// MARK: - Add Item Panel
//
// The add bar with its autocomplete, usual-quantity and receipt-variant strips,
// plus voice dictation. It owns the typing state, so a keystroke re-renders this
// panel only, never the list above it. Items go back through `onAdd`.

private struct AddItemPanel<Toasts: View>: View {
    typealias Quantity = (quantity: Double, unit: String)

    let listType: ListType
    let accentColor: Color
    /// The list's colour, for the add bar's mic button.
    let colorHex: String
    /// Mirrors the add bar's focus, and whether it holds any text, for the list screen.
    @Binding var isFocused: Bool
    @Binding var hasText: Bool
    /// Adds one item; false when nothing was added (the typed text is then kept).
    let onAdd: (_ name: String, _ category: AisleCategory?, _ quantity: Quantity?) -> Bool
    /// Adds dictated items; false when none were added.
    let onVoiceItems: ([String]) -> Bool
    let onBulkPaste: ([String]) -> Void
    /// Adds an item for a pasted or typed https link; false when nothing was added.
    let onAddLink: (String) async -> Bool
    let onMicPermissionDenied: () -> Void
    let onCameraTap: () -> Void
    let onBarcodeTap: () -> Void
    /// Set to true to give the field the keyboard (F3 §17: a list just made in New List).
    var focusRequest = false
    /// Shown between the strips and the add bar.
    @ViewBuilder let toasts: Toasts

    @Environment(\.modelContext) private var modelContext
    @Environment(\.scenePhase) private var scenePhase
    /// The user's saved emoji, so the live preview needs no fetch per keystroke.
    @Query private var customEmojis: [CustomEmojiMapping]
    @AppStorage("clearlist.smartSuggestions") private var smartSuggestions = true
    @AppStorage("clearlist.tipShownCount") private var tipShownCount = 0

    @State private var text = ""
    /// The typed item's remembered emoji, if the user chose one for it before.
    @State private var liveEmoji = ""
    @State private var suggestions: [EmojiSuggestion] = []
    @State private var quantitySuggestion: Quantity?
    /// Distinct receipt names containing the typed text (e.g. "lamb" → "Lamb Mince 500g").
    @State private var receiptVariants: [String] = []
    @State private var lookupTask: Task<Void, Never>?
    @FocusState private var focused: Bool
    /// True while a pasted link waits (up to 3 s) for its page title.
    @State private var addingLink = false
    /// Focus returns once the field is enabled again (it is disabled while busy).
    @State private var refocusAfterLink = false
    #if canImport(UIKit)
    @StateObject private var voice = VoiceInputService()
    /// Permission prompts and start-up; cancelled if the panel goes away first.
    @State private var dictationTask: Task<Void, Never>?
    #endif

    var body: some View {
        VStack(spacing: 0) {
            // Autocomplete suggestions
            if focused && !suggestions.isEmpty {
                SuggestionStrip(suggestions: suggestions) { suggestion in
                    add(suggestion.name, category: suggestion.category)
                }
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            // Quantity suggestion (typed item has purchase history + setting is on)
            if smartSuggestions, focused, let quantity = quantitySuggestion {
                QuantitySuggestionBar(suggestion: quantity, ink: Theme.current.listColors(colorHex).ink) {
                    add(text, quantity: quantity)
                }
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            // Receipt variant suggestions (grocery lists only)
            if focused && !receiptVariants.isEmpty {
                ReceiptVariantStrip(variants: receiptVariants, accentColor: accentColor,
                                    ink: Theme.current.listColors(colorHex).ink) { variant in
                    add(variant)
                    receiptVariants = []
                }
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            toasts

            AddItemBar(
                text:         $text,
                liveEmoji:    liveEmoji,
                colorHex:     colorHex,
                focused:      _focused,
                onSubmit:     { submit() },
                isRecording:  isRecording,
                isBusy:       addingLink,
                onMicTap:     toggleDictation,
                onCameraTap:  onCameraTap,
                onBarcodeTap: onBarcodeTap
            )
        }
        .animation(.easeInOut(duration: 0.18), value: suggestions.isEmpty)
        .onAppear {
            isFocused = focused
            hasText = !text.isEmpty
        }
        .task(id: focusRequest) {
            guard focusRequest else { return }
            // After the push settles: focus asked for during a navigation transition is dropped (as `PlanAddBar` waits).
            // A cancelled wait (the screen left, or the request ended) focuses nothing.
            do { try await Task.sleep(for: .milliseconds(450)) } catch { return }
            focused = true
        }
        .onChange(of: focused) { isFocused = focused }
        .onChange(of: addingLink) {
            if !addingLink, refocusAfterLink {
                refocusAfterLink = false
                focused = true
            }
        }
        .onChange(of: text.isEmpty) { hasText = !text.isEmpty }
        .onChange(of: text) { previous, _ in textChanged(from: previous) }
        #if canImport(UIKit)
        .onChange(of: voice.transcript) {
            if voice.isRecording { text = voice.transcript }
        }
        .onChange(of: voice.isRecording) {
            if voice.isRecording { tipShownCount = 6 }
            // Auto-process when recognition completes without the user tapping the mic
            if !voice.isRecording && !voice.transcript.isEmpty {
                let transcript = voice.transcript
                voice.transcript = ""
                finishDictation(transcript)
            }
        }
        #endif
        .onDisappear {
            lookupTask?.cancel()
            lookupTask = nil
            stopDictation()
        }
        .onChange(of: scenePhase) {
            if scenePhase != .active { stopDictation() }
        }
    }

    // MARK: Adding

    /// The add bar's Return (F3 §1): an amount typed with the name ("2 milk", "500g mince", "milk x2") becomes the
    /// item's quantity, except on to-do lists. A whole link stays a link item.
    private func submit() {
        if TypedAmount.applies(to: listType), LinkURL.pastedLink(text) == nil, let typed = TypedAmount.parse(text) {
            add(typed.name, quantity: (quantity: typed.quantity, unit: typed.unit))
        } else {
            add(text)
        }
    }

    private func add(_ name: String, category: AisleCategory? = nil, quantity: Quantity? = nil) {
        if category == nil, quantity == nil, let link = LinkURL.pastedLink(name) {
            addLink(link)
            return
        }
        guard onAdd(name, category, quantity) else { return }
        // Clear the text and keep the keyboard up for rapid entry: submitting
        // would otherwise end editing and drop the keyboard after every item.
        text = ""
        focused = true
    }

    /// A whole https link becomes an item named after its page (or host).
    private func addLink(_ link: String) {
        guard !addingLink else { return }
        addingLink = true
        Task {
            let added = await onAddLink(link)
            if added {
                text = ""
                refocusAfterLink = true
            }
            addingLink = false
        }
    }

    // MARK: Typing

    private func textChanged(from previous: String) {
        let trimmed = text.trimmingCharacters(in: .whitespaces)
        lookupTask?.cancel()
        // The hint belongs to the text it was looked up for; a stale one would add
        // the next item with the previous item's usual quantity.
        quantitySuggestion = nil
        guard !trimmed.isEmpty else {
            suggestions        = []
            liveEmoji          = ""
            receiptVariants    = []
            return
        }
        // A pasted link is one item, never a bulk paste.
        if !isRecording, let link = AddBarPaste.link(from: previous, to: text) {
            addLink(link)
            return
        }
        // Bulk paste (skipped while dictating): only text that arrives in one go,
        // never a comma list being typed key by key.
        if !isRecording, let pasted = AddBarPaste.items(from: previous, to: text) {
            text = ""
            onBulkPaste(pasted)
            return
        }
        // Catalog lookups are in memory — update immediately
        suggestions = EmojiMatchingService.suggestions(for: trimmed)
        // The emoji of the name without a typed amount: "2 milk" shows milk's.
        let typedName = TypedAmount.applies(to: listType) ? TypedAmount.parse(trimmed)?.name : nil
        let key = EmojiMatchingService.key(for: typedName ?? trimmed)
        liveEmoji = customEmojis.first { $0.itemName == key }?.emoji ?? ""
        // Receipt variants only for grocery lists with 3+ characters typed
        let wantsVariants = listType == .grocery && trimmed.count >= 3
        if !wantsVariants { receiptVariants = [] }
        // Debounce the store queries
        let wantsQuantity = smartSuggestions
        lookupTask = Task {
            try? await Task.sleep(for: .milliseconds(300))
            guard !Task.isCancelled else { return }
            if wantsQuantity,
               let remembered = PurchaseHistoryService.resolvedDefaults(for: trimmed, in: modelContext),
               remembered.quantity.isFinite, remembered.quantity > 0 {
                quantitySuggestion = remembered
            }
            guard wantsVariants else { return }
            try? await Task.sleep(for: .milliseconds(100))
            guard !Task.isCancelled else { return }
            receiptVariants = fetchReceiptVariants(for: trimmed)
        }
    }

    /// Up to 5 distinct receipt product names containing `term` (via the stored
    /// lowercase normalizedName), excluding the exact text already typed.
    private func fetchReceiptVariants(for term: String) -> [String] {
        let lower = term.lowercased().trimmingCharacters(in: .whitespaces)
        guard lower.count >= 3 else { return [] }

        var fetchDescriptor = FetchDescriptor<ReceiptItem>(
            predicate: #Predicate { $0.normalizedName.contains(lower) }
        )
        fetchDescriptor.fetchLimit = 60
        guard let receiptItems = try? modelContext.fetch(fetchDescriptor) else { return [] }

        var seen = Set<String>()
        var results: [String] = []
        let currentExact = term.lowercased()
        for item in receiptItems {
            let display = item.name.trimmingCharacters(in: .whitespaces)
            let displayLower = display.lowercased()
            // Skip exact match (user already typed it) and duplicates
            guard displayLower != currentExact, seen.insert(displayLower).inserted else { continue }
            results.append(display)
            if results.count == 5 { break }
        }
        return results
    }

    // MARK: Dictation

    private var isRecording: Bool {
        #if canImport(UIKit)
        voice.isRecording
        #else
        false
        #endif
    }

    private func toggleDictation() {
        #if canImport(UIKit)
        if voice.isRecording {
            let transcript = voice.transcript
            voice.transcript = ""   // clear before stopping to prevent duplicate processing
            voice.stopRecording()
            finishDictation(transcript)
        } else {
            dictationTask?.cancel()
            dictationTask = Task {
                do {
                    try await voice.start()
                } catch VoiceInputError.permissionDenied {
                    onMicPermissionDenied()
                } catch is CancellationError {
                    // The panel went away while permission was being asked for.
                } catch {
                    HapticFeedback.notification(.error)
                }
            }
        }
        #endif
    }

    #if canImport(UIKit)
    private func finishDictation(_ transcript: String) {
        let names = VoiceInputService.parseItems(from: transcript)
        if !names.isEmpty, onVoiceItems(names) { text = "" }
    }
    #endif

    /// Stops dictation when the screen goes away or the app leaves the foreground;
    /// anything already heard is still added by the `isRecording` observer.
    private func stopDictation() {
        #if canImport(UIKit)
        // A start still waiting on a permission prompt must not open the mic afterwards.
        dictationTask?.cancel()
        dictationTask = nil
        if voice.isRecording { voice.stopRecording() }
        #endif
    }
}

// MARK: - Add Bar Paste Detection

/// Recognises a multi-item paste in the add bar. Typing grows the text one
/// character at a time, so only a jump of 2+ characters that also brings new
/// separators counts — "Bread, milk, c" typed key by key (or a predictive-text
/// word) stays one entry, while pasting "Bread, milk, eggs" opens Bulk Add.
enum AddBarPaste {
    /// The pasted item names (2+ lines, else 3+ comma-separated parts), or nil
    /// when the change from `old` to `new` looks like ordinary typing.
    static func items(from old: String, to new: String) -> [String]? {
        guard new.count - old.count > 1 else { return nil }
        let trimmed = new.trimmingCharacters(in: .whitespaces)
        let lines = parts(of: trimmed, separatedBy: .newlines)
        if lines.count >= 2 {
            return lineBreaks(in: new) > lineBreaks(in: old) ? lines : nil
        }
        let commaParts = parts(of: trimmed, separatedBy: CharacterSet(charactersIn: ","))
        guard commaParts.count >= 3, commas(in: new) > commas(in: old) else { return nil }
        return commaParts
    }

    private static func parts(of text: String, separatedBy separators: CharacterSet) -> [String] {
        text.components(separatedBy: separators)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
    }

    private static func lineBreaks(in text: String) -> Int {
        text.unicodeScalars.filter { CharacterSet.newlines.contains($0) }.count
    }

    private static func commas(in text: String) -> Int {
        text.unicodeScalars.filter { $0 == "," }.count
    }
}

// MARK: - Add Item Bar

private struct AddItemBar: View {
    @Binding var text: String
    let liveEmoji: String
    let colorHex: String
    @FocusState var focused: Bool
    let onSubmit: () -> Void
    var isRecording: Bool = false
    /// A link is being added: the field waits and the scan buttons give way to a spinner.
    var isBusy: Bool = false
    var onMicTap: () -> Void = {}
    var onCameraTap: () -> Void = {}
    var onBarcodeTap: () -> Void = {}

    @State private var micPulse: CGFloat = 1.0
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// The add field in the style: Native's grey capsule, Ledger's ruled line,
    /// Tint's and Soft's capsules with a filled mic, Compact's bordered box.
    var body: some View {
        let theme = Theme.current
        let shape = RoundedRectangle(cornerRadius: theme.style == .compact ? 12 : 100, style: .continuous)
        HStack(spacing: 2) {
            // The typed item's remembered emoji (decorative — hidden from VoiceOver), else a plus.
            Group {
                if text.isEmpty || liveEmoji.isEmpty {
                    Image(systemName: "plus")
                        .font(.app(size: 17, weight: .semibold))
                        .foregroundStyle(theme.style == .ledger ? theme.textSecondary : theme.listBaseColor(colorHex))
                } else {
                    Text(liveEmoji).font(.app(size: 20))
                }
            }
            .frame(width: 28)
            .animation(.easeInOut(duration: 0.15), value: liveEmoji)
            .accessibilityHidden(true)

            TextField(theme.style == .tint ? "Add something…" : "Add an item…", text: $text)
                .accessibilityIdentifier("add-item")
                .disabled(isBusy)
                .appFont(size: theme.style == .compact ? 15 : 16)
                .focused($focused)
                .submitLabel(.done)
                .onSubmit(onSubmit)
                .padding(.leading, 6)

            #if canImport(UIKit)
            if isBusy {
                ProgressView()
                    .controlSize(.small)
                    .frame(width: 76, height: 44)
                    .accessibilityLabel("Adding link")
                    .accessibilityIdentifier("add-item-link-progress")
            } else {
                iconButton("camera", label: "Scan text with camera", action: onCameraTap)
                iconButton("barcode.viewfinder", label: "Scan a barcode", action: onBarcodeTap)
            }
            #endif
            micButton(theme)
        }
        .padding(.leading, theme.style == .ledger ? 0 : 12)
        .padding(.trailing, theme.style == .ledger ? 0 : 6)
        // At least the style's height; taller when a large text size needs it.
        .frame(minHeight: height(theme))
        .background {
            switch theme.style {
            case .ledger: EmptyView()
            case .compact: shape.fill(theme.addBar)
            default: shape.fill(theme.style == .native ? theme.field : theme.addBar)
            }
        }
        .overlay(alignment: .top) {
            if theme.style == .ledger { Rectangle().fill(theme.rule).frame(height: 1) }
        }
        .overlay {
            if theme.style == .compact { shape.strokeBorder(theme.separator, lineWidth: 1) }
        }
        .padding(.horizontal, theme.style == .ledger ? 24 : theme.style == .soft ? 20 : 16)
        .padding(.top, 6)
        .padding(.bottom, 10)
        .onChange(of: isRecording) {
            if isRecording && reduceMotion {
                micPulse = 1.1          // a still, larger mic: no endless pulse under Reduce Motion
            } else if isRecording {
                withAnimation(.easeInOut(duration: 0.6).repeatForever(autoreverses: true)) {
                    micPulse = 1.2
                }
            } else {
                withAnimation(.spring(response: 0.3, dampingFraction: 0.6)) {
                    micPulse = 1.0
                }
            }
        }
    }

    private func height(_ theme: Theme) -> CGFloat {
        switch theme.style {
        case .native: return 48
        case .ledger, .compact: return 52
        case .tint: return 54
        case .soft: return 56
        }
    }

    /// Tint and Soft fill the mic (the list's colour, the accent), Compact in a
    /// rounded square; Native and Ledger keep a plain icon. Red while recording.
    @ViewBuilder
    private func micButton(_ theme: Theme) -> some View {
        let filled = theme.style == .tint || theme.style == .soft || theme.style == .compact
        let fill: Color = isRecording ? .red : theme.style == .tint ? theme.listBaseColor(colorHex) : theme.accentFill
        let glyph: Color = isRecording ? .white : theme.style == .tint ? theme.listColors(colorHex).onTile : theme.onAccentFill
        Button(action: onMicTap) {
            Image(systemName: isRecording ? "mic.fill" : "mic")
                .font(.app(size: 17, weight: filled ? .semibold : .regular))
                .foregroundStyle(filled ? glyph : isRecording ? .red : theme.textSecondary)
                .scaleEffect(micPulse)
                .frame(width: theme.style == .compact ? 40 : 44, height: theme.style == .compact ? 40 : 44)
                .background {
                    if filled {
                        RoundedRectangle(cornerRadius: theme.style == .compact ? 9 : 22, style: .continuous).fill(fill)
                    }
                }
        }
        .buttonStyle(.plain)
        .disabled(isBusy)   // dictation would fill the disabled field, then the link's add clears it
        .accessibilityLabel(isRecording ? "Stop voice input" : "Add items by voice")
    }

    private func iconButton(_ systemName: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemName)
                .font(.app(size: 17))
                .foregroundStyle(Theme.current.textSecondary)
                .frame(width: 38, height: 44)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}

// MARK: - Suggestion Strip

private struct SuggestionStrip: View {
    let suggestions: [EmojiSuggestion]
    let onSelect: (EmojiSuggestion) -> Void

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(suggestions) { suggestion in
                    Button {
                        onSelect(suggestion)
                    } label: {
                        Text(suggestion.name)
                            .appFont(size: 14, weight: .medium)
                            .foregroundStyle(.primary)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .glassPill()
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
        }
        .scrollsInsideSafeArea()
    }
}

// MARK: - Receipt Variant Strip
//
// Shown below the add bar when the user has 3+ characters typed and matching
// distinct product names exist in their ReceiptItem history.
// e.g. typing "lamb" surfaces: "300g Lamb Leg Steaks", "Lamb Mince 500g" …
// Tapping a chip fills the bar and immediately adds the item.
// The strip is purely optional — users can ignore it and just press return.

private struct ReceiptVariantStrip: View {
    let variants: [String]
    let accentColor: Color
    /// The list's colour as text (`ListColors.ink`).
    let ink: Color
    let onSelect: (String) -> Void

    var body: some View {
        VStack(spacing: 0) {
            Divider()
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    // Header label
                    HStack(spacing: 4) {
                        Image(systemName: "clock.arrow.circlepath")
                            .appFont(size: 11)
                        Text("From receipts:")
                            .appFont(size: 12, weight: .medium)
                    }
                    .foregroundStyle(.secondary)
                    .padding(.trailing, 2)

                    ForEach(variants, id: \.self) { variant in
                        Button { onSelect(variant) } label: {
                            Text(variant)
                                .appFont(size: 13, weight: .medium)
                                .foregroundStyle(ink)
                                .lineLimit(1)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 7)
                                .glassPill(accent: accentColor)
                                .frame(minWidth: 44, minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        // A 44 pt tap target that reaches into the strip's padding, so the strip stays its height.
                        .padding(.vertical, -6)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
            .scrollsInsideSafeArea()
        }
    }
}

// MARK: - Frequently Bought Together Strip
//
// Appears in the bottom bar immediately after the user adds an item, while the
// add-bar text field is empty. Surfaces up to 5 items that co-occur with the
// added item across the user's receipt history. Tapping a chip adds it instantly.
// Dismissed by typing the next item name, tapping ✕, or navigating away.

private struct FrequentlyBoughtStrip: View {
    let sourceName: String
    let suggestions: [AnalyticsService.FrequentlyBoughtItem]
    let accentColor: Color
    /// The list's colour as text (`ListColors.ink`).
    let ink: Color
    let onSelect: (AnalyticsService.FrequentlyBoughtItem) -> Void
    let onDismiss: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            Divider()
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    // Label
                    HStack(spacing: 4) {
                        Image(systemName: "cart.badge.plus")
                            .appFont(size: 11)
                        Text("Often with \(sourceName):")
                            .appFont(size: 12, weight: .medium)
                            .lineLimit(1)
                    }
                    .foregroundStyle(.secondary)

                    // Suggestion chips
                    ForEach(suggestions) { item in
                        Button {
                            onSelect(item)
                        } label: {
                            Text(item.name)
                                .appFont(size: 13, weight: .medium)
                                .foregroundStyle(ink)
                                .lineLimit(1)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 6)
                            .background(accentColor.opacity(0.08), in: Capsule())
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        // A 44 pt tap target that reaches into the strip's padding, so the strip stays its height.
                        .padding(.vertical, -7)
                    }

                    // Dismiss button
                    CardDismissButton(label: "Dismiss suggestions", overhang: 8, action: onDismiss)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
            .scrollsInsideSafeArea()
        }
    }
}

// MARK: - Link Named Toast

/// "Named from the link" with a Rename button, in the app's one toast (`ToastBar`).
private struct LinkNamedToast: View {
    let onRename: () -> Void

    var body: some View {
        ToastBar(message: LinkItemNaming.toastText, systemImage: "link",
                 actionTitle: "Rename", actionIdentifier: "link-toast-rename", action: onRename)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("link-toast")
    }
}

// MARK: - Quantity Suggestion Bar

/// A one-line hint shown above the divider when the typed item has purchase history.
/// Tapping adds the item immediately with the suggested quantity.
private struct QuantitySuggestionBar: View {
    let suggestion: (quantity: Double, unit: String)
    /// The list's colour as text (`ListColors.ink`): its base shade is 2.4–4.4:1 on white for light colours.
    let ink: Color
    let onTap: () -> Void

    var body: some View {
        Button(action: onTap) {
            HStack(spacing: 6) {
                Image(systemName: "clock.arrow.circlepath")
                    .appFont(size: 11, weight: .medium)
                Text("You usually buy \(quantityLabel) — tap to use")
                    .appFont(size: 13)
            }
            .foregroundStyle(ink)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            // The whole line takes the tap, at least 44 pt tall (the list above and the add bar below take their own).
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private var quantityLabel: String {
        let number = QuantityFormat.number(suggestion.quantity)
        return suggestion.unit == "each" ? number : "\(number) \(suggestion.unit)"
    }
}

// MARK: - Bulk Item

private struct BulkItem: Identifiable {
    let id   = UUID()
    let name: String
    var isSelected = true
}

// MARK: - Bulk Add Sheet

private struct BulkAddSheet: View {
    @Binding var items: [BulkItem]
    let accentColor: Color
    let onAdd: ([String]) -> Void

    @Environment(\.dismiss) private var dismiss

    private var selectedCount: Int { items.filter(\.isSelected).count }

    var body: some View {
        NavigationStack {
            List {
                Group {
                    Section {
                        // Rows go by id (not index bindings), so replacing `items` can't
                        // leave a row reading past the end of the array.
                        ForEach(items) { item in
                            HStack(spacing: 12) {
                                Button {
                                    if let index = items.firstIndex(where: { $0.id == item.id }) {
                                        items[index].isSelected.toggle()
                                    }
                                } label: {
                                    Image(systemName: item.isSelected ? "checkmark.circle.fill" : "circle")
                                        .appFont(size: 22)
                                        .foregroundStyle(item.isSelected ? accentColor : Theme.current.textSecondary)
                                }
                                .buttonStyle(.plain)
                                .animation(.spring(response: 0.3, dampingFraction: 0.6), value: item.isSelected)
                                .accessibilityLabel(item.name)
                                .accessibilityAddTraits(item.isSelected ? .isSelected : [])
    
                                Text(item.name.prefix(1).uppercased() + item.name.dropFirst())
                                    .appFont(size: 16)
                                    .strikethrough(!item.isSelected, color: .secondary)
                                    .foregroundStyle(item.isSelected ? Color.primary : Theme.current.textSecondary)
                                    .animation(.easeInOut(duration: 0.15), value: item.isSelected)
                                    .accessibilityHidden(true)   // the checkbox reads the name
                            }
                        }
                    } header: {
                        Text("Detected Items")
                    }
                }
                .styledRow()
            }
            .styledList()
            .listStyle(.insetGrouped)
            .navigationTitle("Bulk Add")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .barsStayPut()
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Add \(selectedCount)", systemImage: "plus") {
                        let selected = items.filter(\.isSelected).map(\.name)
                        onAdd(selected)
                    }
                    .disabled(selectedCount == 0)
                    .fontWeight(.semibold)
                }
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }
                }
            }
        }
    }
}

// MARK: - Previews

#Preview("Detail – with items") {
    NavigationStack {
        ListDetailView(list: {
            let list = ClearList(name: "Weekly Groceries", emoji: "🛒",
                                 listType: .grocery, accentColorHex: "#34C759")
            return list
        }())
    }
    .modelContainer(.preview)
}

#Preview("Detail – empty") {
    NavigationStack {
        ListDetailView(list: ClearList(name: "New List", listType: .general))
    }
    .modelContainer(for: ClearList.self, inMemory: true)
}
