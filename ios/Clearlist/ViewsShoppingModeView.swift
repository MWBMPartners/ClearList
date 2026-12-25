//
//  ShoppingModeView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import SwiftData
import Combine

/// Shared ordering rules keep partial learned routes from hiding other aisles.
enum ShoppingItemOrdering {
    /// Manual store layout first, then a confident learned route, then the default aisle order.
    static func preferredOrder(storeLayout: StoreLayout?, learned: LearnedStoreLayout?) -> [AisleCategory] {
        if let storeLayout, !storeLayout.aisleOrder.isEmpty { return storeLayout.aisleOrder }
        if let learned = confidentRoute(learned) { return learned.aisleOrder }
        return AisleCategory.defaultOrder
    }

    /// The learned route when it is confident enough to sort by and not deleted. Views keep
    /// the layout in state and should also pass it through `ListViewSafety.isAvailable`.
    static func confidentRoute(_ learned: LearnedStoreLayout?) -> LearnedStoreLayout? {
        guard let learned, !learned.isDeleted,
              learned.confidence >= AisleMemoryService.confidenceThreshold,
              !learned.aisleOrder.isEmpty else { return nil }
        return learned
    }

    /// Visible rows grouped by aisle in route order. Rows in `recentlyChecked` stay
    /// (flashing) on screen; the Live Activity passes none so it moves on at once.
    static func sections<Item: ShoppingModeItem>(
        _ items: [Item],
        recentlyChecked: Set<Item.ID>,
        preferred: [AisleCategory],
        by areInIncreasingOrder: ((Item, Item) -> Bool)? = nil
    ) -> [(category: AisleCategory, items: [Item])] {
        let grouped = Dictionary(grouping: visibleItems(items, recentlyChecked: recentlyChecked)) { $0.category }
        return categories(preferred: preferred, available: Set(grouped.keys)).compactMap { category in
            guard let rows = grouped[category], !rows.isEmpty else { return nil }
            return (category, areInIncreasingOrder.map { rows.sorted(by: $0) } ?? rows)
        }
    }

    static func categories(preferred: [AisleCategory], available: Set<AisleCategory>) -> [AisleCategory] {
        var seen = Set<AisleCategory>()
        return (preferred + AisleCategory.defaultOrder + AisleCategory.allCases).filter {
            available.contains($0) && seen.insert($0).inserted
        }
    }

    /// Unchecked rows plus rows still flashing after a check-off. Crossed-out rows
    /// stay (dimmed, still swipeable to collect).
    static func visibleItems<Item: ShoppingModeItem>(_ items: [Item], recentlyChecked: Set<Item.ID>) -> [Item] {
        items.filter { !$0.isChecked || recentlyChecked.contains($0.id) }
    }

    /// The item you're on: the first row still to get, in route order, with its
    /// aisle and the row after it. A row flashing after its tick is already
    /// got, so the next one takes over at once; a crossed-out row isn't to get.
    /// Nil when everything is got.
    static func focus<Item: ShoppingModeItem>(
        in sections: [(category: AisleCategory, items: [Item])]
    ) -> ShoppingFocus<Item>? {
        let toGet = sections.flatMap { section in
            section.items.filter { !$0.isChecked && !$0.isCrossedOut }.map { (section.category, $0) }
        }
        guard let first = toGet.first else { return nil }
        return ShoppingFocus(current: first.1, aisle: first.0, next: toGet.dropFirst().first?.1)
    }

    /// The shopper's own swipe collected the last row still to get (F3 §17): the row was still to get before it
    /// (`wasToGet`: not crossed out), and none of `rows` (what shopping mode shows, as they are after the swipe) is now.
    /// Shopping mode then opens its summary at once, as Done Shopping does. A collaborator's tick never comes through a
    /// swipe, so it never opens it.
    static func collectedTheLast<Item: ShoppingModeItem>(wasToGet: Bool, rows: [Item]) -> Bool {
        wasToGet && !rows.contains { !$0.isChecked && !$0.isCrossedOut }
    }
}

/// The row Shopping Mode shows big while half-folded, and what follows it.
struct ShoppingFocus<Item: ShoppingModeItem> {
    let current: Item
    let aisle: AisleCategory
    let next: Item?
}

/// Store routing and the Finish step shared by solo and combined shopping mode.
enum ShoppingTrip {
    /// The store a list's aisle memory is recorded under.
    private static func storeName(for list: ClearList) -> String {
        list.storeLayout?.storeName ?? list.name
    }

    /// The learned route for the list's store, unless a manual layout overrides it.
    static func learnedLayout(for list: ClearList, in context: ModelContext) -> LearnedStoreLayout? {
        guard list.storeLayout == nil else { return nil }
        return AisleMemoryService.learnedLayout(for: storeName(for: list), in: context)
    }

    /// Records the aisle path for the first (primary) list's store, then archives
    /// and clears the collected items of every permanent list the trip covered.
    static func finish(_ lists: [ClearList], checkOffSequence: [AisleCategory], itemCount: Int, in context: ModelContext) {
        let lists = lists.filter { ListViewSafety.isAvailable($0, in: context) }
        if let primary = lists.first, primary.listType == .grocery, checkOffSequence.count >= 2 {
            AisleMemoryService.recordPath(
                storeName: storeName(for: primary),
                categorySequence: checkOffSequence.map(\.rawValue),
                itemCount: itemCount,
                in: context
            )
        }
        for list in lists where list.isPermanent && !list.isSharedViewer
            && (!list.isSharedRemotely || ItemRules.canClearTicked(SharedListSyncEngine.shared.itemActor(for: list), list.rules)) {
            PermanentListCycle.archiveTripAndClear(list, in: context) { item in
                SharedListSyncEngine.shared.itemWillBeDeleted(item, from: list)
            }
        }
    }
}

// MARK: - Shopping Mode View

struct ShoppingModeView: View {
    let list: ClearList
    /// Whose items to shop for (the list's person filter); everyone's by default.
    var filter: PersonFilter = .everyone

    @Environment(\.dismiss)       private var dismiss
    @Environment(\.modelContext)  private var modelContext

    @AppStorage("clearlist.keepScreenOn") private var keepScreenOn = true

    @State private var justCheckedIDs: Set<UUID> = []
    @State private var showSummary          = false
    @State private var summaryCollected     = 0
    @State private var summaryTotal         = 0
    @State private var showReceiptScanner   = false
    @State private var activityEnded        = false
    @State private var subscribedListID: UUID?
    /// Finish ran (aisle path recorded, collected items archived): never run it twice.
    @State private var tripFinished         = false

    // ── Aisle memory ────────────────────────────────────────────────
    @State private var checkOffSequence: [AisleCategory] = []
    @State private var learnedLayout: LearnedStoreLayout?

    // ── Save store location prompt ──────────────────────────────────
    @State private var showSaveStorePrompt = false
    @State private var saveStoreName = ""

    /// The list's colour as this style draws it (Ledger: its ink).
    private var accentColor: Color { Theme.current.listBaseColor(list.accentColorHex) }

    // ── "I'm at the shop" ─────────────────────────────────────────────
    @State private var toldEveryone = false
    @State private var tellingEveryone = false

    /// One tap tells the rest of a shared list you're shopping, so they can add things.
    private var tellEveryoneAction: ShoppingHeaderAction? {
        guard list.isSharedRemotely, !list.isSharedViewer else { return nil }
        return ShoppingHeaderAction(
            title: toldEveryone ? "Everyone knows you're shopping" : "Tell everyone you're shopping",
            systemImage: toldEveryone ? "checkmark.circle.fill" : "megaphone.fill",
            isDone: toldEveryone || tellingEveryone
        ) {
            let listID = list.id
            tellingEveryone = true
            Task {
                let outcome = await ListAlerts.shared.tellShopping(in: listID)
                tellingEveryone = false
                // Sent, or already sent in the last few minutes: either way they know.
                switch outcome {
                case .done, .retry: withAnimation { toldEveryone = true }
                case .drop, .keep: break
                }
            }
        }
    }

    // MARK: Derived data

    /// Active item sections: unchecked items not yet slid away, plus items
    /// still in their "green flash" window (checked but not yet dismissed).
    private var uncheckedSections: [(category: AisleCategory, items: [ListItem])] {
        sections(recentlyChecked: justCheckedIDs)
    }

    /// The list's rows, each id once (CloudKit can briefly mirror a shared row twice).
    private var rows: [ListItem] { ListViewSafety.uniqueByID(list.items).filter(filter.includes) }

    private func sections(recentlyChecked: Set<UUID>) -> [(category: AisleCategory, items: [ListItem])] {
        ShoppingItemOrdering.sections(
            rows,
            recentlyChecked: recentlyChecked,
            preferred: ShoppingItemOrdering.preferredOrder(storeLayout: list.storeLayout, learned: storedLearnedLayout),
            by: { $0.sortOrder < $1.sortOrder }
        )
    }

    private var checkedItems: [ListItem] {
        rows
            .filter { $0.isChecked }
            .sorted { ($0.checkedAt ?? .distantPast) > ($1.checkedAt ?? .distantPast) }
    }

    // MARK: Body

    var body: some View {
        Group {
            // Sync, CloudKit or another device can delete the list mid-shop.
            if ListViewSafety.isAvailable(list, in: modelContext) {
                shoppingContent
            } else {
                Theme.current.canvas.ignoresSafeArea().onAppear { dismiss() }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            if !ListViewSafety.isAvailable(list, in: modelContext) { dismiss() }
        }
    }

    private var shoppingContent: some View {
        ZStack {
            ShoppingModeScaffold(
                title: list.name,
                accentColor: accentColor,
                ink: Theme.current.listColors(list.accentColorHex).ink,
                sections: uncheckedSections,
                collected: checkedItems,
                totalCount: list.countedCount,
                flashingIDs: justCheckedIDs,
                showsLearnedRoute: showsLearnedRoute,
                showsBasket: true,
                budget: list.budget,
                canEdit: { _ in !list.isSharedViewer },
                onCheck: checkItem,
                onUncheck: uncheckItem,
                onClose: { dismiss() },
                onDone: showTripSummary,
                headerAction: tellEveryoneAction
            )
            .onAppear {
                guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
                // Subscriptions are reference-counted: exactly one release per hold.
                if list.isSharedRemotely, subscribedListID == nil {
                    subscribedListID = list.id
                    SharedListSyncEngine.shared.subscribe(to: list)
                    // Everyone else on the list sees "… is shopping now".
                    SharedListSyncEngine.shared.setShopping(true, listID: list.id)
                }
                startLiveActivity()
                LocationService.shared.refreshCurrentLocation()
                #if canImport(UIKit)
                UIApplication.shared.isIdleTimerDisabled = keepScreenOn
                #endif
            }
            .onDisappear {
                if let subscribedListID {
                    SharedListSyncEngine.shared.setShopping(false, listID: subscribedListID)
                    SharedListSyncEngine.shared.unsubscribe(from: subscribedListID)
                    self.subscribedListID = nil
                }
                // After Done the ended activity lingers on its own for a few seconds.
                if !activityEnded { ShoppingActivityService.shared.endAll() }
                #if canImport(UIKit)
                UIApplication.shared.isIdleTimerDisabled = false
                #endif
            }
            // Also catches check-offs applied from the companion queue or by collaborators.
            .onChange(of: [list.checkedCount, list.countedCount]) {
                updateLiveActivity()
            }
            .task {
                learnedLayout = ShoppingTrip.learnedLayout(for: list, in: modelContext)
            }
            #if DEBUG
            .task {
                guard StyleGallery.screen == "tripdone" else { return }
                try? await Task.sleep(for: .seconds(1))
                showTripSummary()
            }
            #endif

            if showSummary {
                ShoppingSummaryView(
                    collectedCount: summaryCollected,
                    totalCount:     summaryTotal,
                    accentColor:    accentColor,
                    ink:            Theme.current.listColors(list.accentColorHex).ink,
                    isGrocery:      list.listType == .grocery,
                    clearsCollected: list.isPermanent && summaryCollected > 0,
                    onDismiss:      { finishShopping() },
                    onKeepShopping: {
                        withAnimation { showSummary = false }
                        startLiveActivity()
                    },
                    onScanReceipt:  {
                        withAnimation { showSummary = false }
                        showReceiptScanner = true
                    }
                )
                .transition(.opacity.combined(with: .scale(scale: 0.92, anchor: .center)))
            }
        }
        .animation(.spring(response: 0.4, dampingFraction: 0.75), value: showSummary)
        #if canImport(UIKit)
        .sheet(isPresented: $showReceiptScanner, onDismiss: {
            finishShopping()
        }) {
            ReceiptScannerView(targetList: list)
        }
        #endif
        .alert("Save Store Location?", isPresented: $showSaveStorePrompt) {
            TextField("Store name", text: $saveStoreName)
            Button("Save") {
                // The trip is already finished: every path out of this alert leaves shopping mode.
                #if canImport(UIKit)
                let storeName = saveStoreName.trimmingCharacters(in: .whitespacesAndNewlines)
                if !storeName.isEmpty {
                    let listID = ListViewSafety.isAvailable(list, in: modelContext) ? list.id : nil
                    LocationService.shared.requestCurrentLocation { location in
                        guard let location else { return }
                        LocationService.shared.saveStore(
                            name: storeName,
                            location: location,
                            linkedListID: listID
                        )
                    }
                }
                #endif
                dismiss()
            }
            .disabled(saveStoreName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            Button("Not Now", role: .cancel) {
                dismiss()
            }
        } message: {
            Text("Remember this location so we can remind you next time you're nearby.")
        }
    }

    /// A confident learned route orders the aisles (no manual layout set).
    private var showsLearnedRoute: Bool {
        list.storeLayout == nil && ShoppingItemOrdering.confidentRoute(storedLearnedLayout) != nil
    }

    /// iCloud can delete the learned layout mid-trip: never read it once it's gone.
    private var storedLearnedLayout: LearnedStoreLayout? {
        learnedLayout.flatMap { ListViewSafety.isAvailable($0, in: modelContext) ? $0 : nil }
    }

    // MARK: Actions

    /// Done Shopping, or the shopper's own swipe on the last item still to get (F3 §17): ends the Live Activity and
    /// shows the trip's summary.
    private func showTripSummary() {
        guard ListViewSafety.isAvailable(list, in: modelContext) else { dismiss(); return }
        summaryCollected = list.checkedCount
        summaryTotal     = list.countedCount
        ShoppingActivityService.shared.end(
            checkedCount: list.checkedCount,
            total:        list.countedCount
        )
        activityEnded = true
        withAnimation { showSummary = true }
    }

    private func checkItem(_ item: ListItem) {
        guard ListViewSafety.isAvailable(list, in: modelContext),
              ListViewSafety.isAvailable(item, in: modelContext),
              !list.isSharedViewer, !item.isChecked else { return }
        let itemID = item.id
        // Read before the tick, which clears a cross-out.
        let wasToGet = !item.isCrossedOut
        // Haptic is handled by SwipeableShoppingRow
        withAnimation(.spring(response: 0.3, dampingFraction: 0.7)) {
            item.toggleChecked(by: list.isSharedRemotely ? SharedListSyncEngine.shared.myName : nil)
            list.markAsUpdated()
            _ = justCheckedIDs.insert(itemID)
        }
        SharedListSyncEngine.shared.itemToggled(item, in: list)
        ItemPlaces.ticked([item], in: modelContext)
        if list.listType == .grocery {
            PurchaseHistoryService.record(item, listName: list.name, in: modelContext)
        }
        // Track category check-off sequence for aisle memory
        if checkOffSequence.last != item.category {
            checkOffSequence.append(item.category)
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) {
            withAnimation(.spring(response: 0.4, dampingFraction: 0.8)) {
                _ = justCheckedIDs.remove(itemID)
            }
        }
        // F3 §17: the last thing to get, collected: the summary at once (Keep Shopping or a tap outside goes back).
        if ShoppingItemOrdering.collectedTheLast(wasToGet: wasToGet, rows: rows) { showTripSummary() }
    }

    private func uncheckItem(_ item: ListItem) {
        guard ListViewSafety.isAvailable(list, in: modelContext),
              ListViewSafety.isAvailable(item, in: modelContext),
              !list.isSharedViewer, item.isChecked else { return }
        // Haptic is handled by SwipeableShoppingRow
        withAnimation(.spring(response: 0.4, dampingFraction: 0.78)) {
            item.toggleChecked()
            list.markAsUpdated()
            _ = justCheckedIDs.remove(item.id)
        }
        SharedListSyncEngine.shared.itemToggled(item, in: list)
        ItemPlaces.ticked([item], in: modelContext)
        if list.listType == .grocery {
            PurchaseHistoryService.unrecord(item, in: modelContext)
        }
    }

    /// (Re)starts the Live Activity and seeds it with the current aisle.
    private func startLiveActivity() {
        guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
        ShoppingActivityService.shared.start(for: list)
        activityEnded = false
        updateLiveActivity()
    }

    /// The island shows the first aisle that still has unchecked items: a row still
    /// flashing after its check-off must not hold it on a finished aisle, nor a
    /// crossed-out row (the Live Activity leaves them out).
    private func updateLiveActivity() {
        guard !activityEnded, ListViewSafety.isAvailable(list, in: modelContext) else { return }
        // Dedup/order once and reuse — fires on every check-off, so avoid the
        // extra uniqueByID + re-group `sections(_:)` would otherwise do.
        let rows = self.rows.filter { !$0.isCrossedOut }
        let currentSection = ShoppingItemOrdering.sections(
            rows,
            recentlyChecked: [],
            preferred: ShoppingItemOrdering.preferredOrder(storeLayout: list.storeLayout, learned: storedLearnedLayout),
            by: { $0.sortOrder < $1.sortOrder }
        ).first
        ShoppingLiveActivity.update(items: rows, currentSection: currentSection)
    }

    /// Called when the user taps "Finish" on the summary overlay.
    /// For permanent lists, deletes all collected items — they're already in purchase history.
    private func finishShopping() {
        guard ListViewSafety.isAvailable(list, in: modelContext) else { dismiss(); return }
        guard !tripFinished else { dismiss(); return }
        tripFinished = true
        ShoppingTrip.finish([list], checkOffSequence: checkOffSequence, itemCount: list.countedCount, in: modelContext)
        checkOffSequence = []

        // Offer to save store location if authorized and no nearby store exists
        #if canImport(UIKit)
        if LocationService.shared.isAuthorized,
           let current = LocationService.shared.currentLocation,
           LocationService.shared.nearbyStore(for: current) == nil {
            saveStoreName = ""
            showSaveStorePrompt = true
            return  // dismiss will happen from the alert buttons
        }
        #endif

        dismiss()
    }
}

// MARK: - Shared Shopping Presentation

/// A shopping-mode row: one list item (solo) or several merged ones (combined).
protocol ShoppingModeItem: Identifiable {
    var name: String { get }
    /// The chosen emoji or the drawing for its name.
    var picture: ItemPicture? { get }
    var category: AisleCategory { get }
    var isChecked: Bool { get }
    /// Shown dimmed and struck through, never counted (a combined row never is).
    var isCrossedOut: Bool { get }
    var quantityText: String { get }
    /// Secondary line under the name, if any.
    var shoppingSubtitle: String? { get }
    /// Estimated prices this row adds to the basket.
    var basketPrices: [Double] { get }
    /// The list item and list a Live Activity row toggles.
    var liveActivityIDs: (item: String, list: String) { get }
    /// False when this person's tap on the row would be refused (docs/widgets/DESIGN.md §6.1); the island then draws
    /// it as text, not a button.
    var liveActivityCanTick: Bool { get }
}

extension ListItem: ShoppingModeItem {
    var picture: ItemPicture? { .shown(for: self) }
    var shoppingSubtitle: String? { notes }
    var basketPrices: [Double] { estimatedPrice.map { [$0] } ?? [] }
    var liveActivityIDs: (item: String, list: String) { (id.uuidString, list?.id.uuidString ?? "") }
    var liveActivityCanTick: Bool {
        guard let list else { return true }
        return ItemRules.widgetTick(SharedListSyncEngine.shared.itemActor(for: list), list.rules, ruleFacts) != "refused"
    }
}

enum ShoppingLiveActivity {
    /// Pushes progress, the basket estimate and the current aisle's first five rows.
    /// Crossed-out rows are left out of every count and row.
    static func update<Item: ShoppingModeItem>(items: [Item], currentSection: (category: AisleCategory, items: [Item])?) {
        let items = items.filter { !$0.isCrossedOut }
        let currentSection = currentSection.map { (category: $0.category, items: $0.items.filter { !$0.isCrossedOut }) }
        let checked = items.filter(\.isChecked)
        let estimatedTotal = checked.flatMap(\.basketPrices).moneySum

        #if canImport(ActivityKit) && os(iOS)
        let liveItems: [LiveActivityItem]? = currentSection.map { section in
            section.items.prefix(5).map { item in
                LiveActivityItem(
                    id: item.liveActivityIDs.item,
                    listID: item.liveActivityIDs.list,
                    name: item.name,
                    emoji: item.picture?.emoji ?? "",
                    isChecked: item.isChecked,
                    canTick: item.liveActivityCanTick
                )
            }
        }
        #else
        let liveItems: [Any]? = nil
        #endif

        ShoppingActivityService.shared.update(
            checkedCount:      checked.count,
            currentAisle:      currentSection.map { "\($0.category.emoji) \($0.category.displayName)" },
            estimatedTotal:    estimatedTotal > 0 ? estimatedTotal : nil,
            aisleProgress:     completedAisles(items),
            totalAisles:       Set(items.map(\.category)).count,
            currentAisleItems: liveItems,
            totalItems:        items.count
        )
    }

    /// Aisles whose every row is checked; an aisle with one row ticked is not done yet.
    /// Crossed-out rows are left out, so they neither hold an aisle open nor make one.
    static func completedAisles<Item: ShoppingModeItem>(_ items: [Item]) -> Int {
        Dictionary(grouping: items.filter { !$0.isCrossedOut }, by: \.category).values.filter { $0.allSatisfy(\.isChecked) }.count
    }
}

/// A small action under shopping mode's title.
struct ShoppingHeaderAction {
    let title: String
    let systemImage: String
    /// Done (or in flight): shown, not tappable.
    let isDone: Bool
    let action: () -> Void
}

/// Header, progress bar, aisle sections, collected rows and the Done bar shared by
/// solo and combined shopping. Each mode supplies its own rows and actions.
///
/// Half-folded like a laptop (propped on a trolley), the upright top half shows
/// the item you're on, big, with the progress, and the flat bottom half the
/// checklist to tick; a book fold puts them side by side. Closed or open, it's
/// the one-column screen it always was, kept to a readable width.
struct ShoppingModeScaffold<Item: ShoppingModeItem>: View {
    let title: String
    let accentColor: Color
    /// The list's colour as text (`ListColors.ink`): the base shade of a light list colour is 2.4–4.4:1 on white.
    let ink: Color
    /// Unchecked rows plus rows still flashing after a check-off, by aisle.
    let sections: [(category: AisleCategory, items: [Item])]
    let collected: [Item]
    let totalCount: Int
    let flashingIDs: Set<Item.ID>
    var showsLearnedRoute = false
    /// Shows the running total of collected rows' estimated prices.
    var showsBasket = false
    var budget: Double? = nil
    var subtitleFont: Font = .app(.subheadline)
    let canEdit: (Item) -> Bool
    let onCheck: (Item) -> Void
    let onUncheck: (Item) -> Void
    let onClose: () -> Void
    let onDone: () -> Void
    /// A shared list's "Tell everyone you're shopping" button.
    var headerAction: ShoppingHeaderAction? = nil

    @State private var showCollected = false
    /// The item you're on scales with Dynamic Type from a large-title start.
    @ScaledMetric(relativeTo: .largeTitle) private var focusNameSize: CGFloat = 40
    @ScaledMetric(relativeTo: .largeTitle) private var focusEmojiSize: CGFloat = 64

    private var checkedCount: Int { collected.count }
    /// Ledger's black button, Compact's amber; the list's colour elsewhere.
    private var doneColor: Color {
        switch Theme.current.style {
        case .ledger: return Theme.current.cta
        case .compact: return Theme.current.accent
        default: return accentColor
        }
    }
    private var progress: Double { totalCount > 0 ? Double(checkedCount) / Double(totalCount) : 0 }
    private var basketPrices: [Double] { showsBasket ? collected.flatMap(\.basketPrices) : [] }

    var body: some View {
        FoldArrangement { posture in
            // What you touch: the checklist and Done (the flat bottom half).
            checklist(folded: posture.isFolded)
        } secondary: { _ in
            // What you look at: the item you're on (the upright top half).
            focusPanel
        }
        .background(Theme.current.canvas.ignoresSafeArea())
    }

    /// The screen as it always was; folded, its header moves to the focus panel.
    private func checklist(folded: Bool) -> some View {
        VStack(spacing: 0) {
            if !folded {
                headerSection.readableWidth()
                progressBar.readableWidth()
            }
            if showsLearnedRoute { learnedRouteIndicator.readableWidth() }
            itemList(current: folded ? ShoppingItemOrdering.focus(in: sections)?.current.id : nil)
            bottomBar
        }
        .background(Theme.current.canvas.ignoresSafeArea())
    }

    // MARK: Focus (half-folded)

    private var focusPanel: some View {
        VStack(spacing: 0) {
            headerSection
            Spacer(minLength: 8)
            if let focus = ShoppingItemOrdering.focus(in: sections) {
                // A short half (large text) loses the picture first, then
                // what's next, then the details: the item's name always shows.
                ViewThatFits(in: .vertical) {
                    focusCard(focus)
                    focusCard(focus, showsPicture: false)
                    focusCard(focus, showsPicture: false, showsNext: false)
                    focusCard(focus, showsPicture: false, showsNext: false, showsDetails: false)
                }
                // Offered all the room the spacers don't need, not a third of it.
                .layoutPriority(1)
            } else {
                allCollectedCard
                    .layoutPriority(1)
            }
            Spacer(minLength: 8)
            progressBar
        }
        .readableWidth()
        .background(Theme.current.canvas.ignoresSafeArea())
    }

    private func focusCard(_ focus: ShoppingFocus<Item>, showsPicture: Bool = true, showsNext: Bool = true,
                           showsDetails: Bool = true) -> some View {
        let item = focus.current
        let details = [item.quantityText, item.shoppingSubtitle ?? ""].filter { !$0.isEmpty }
        return VStack(spacing: 6) {
            if showsPicture, let picture = item.picture {
                ItemPictureView(picture, size: 72)
            }
            Label(focus.aisle.displayName, systemImage: "location.fill")
                .font(.app(.subheadline, weight: .semibold))
                .foregroundStyle(ink)
            Text(item.name)
                .font(.app(size: focusNameSize, weight: .bold))
                .foregroundStyle(Theme.current.text)
                .multilineTextAlignment(.center)
                .lineLimit(2)
                .minimumScaleFactor(0.6)
            if showsDetails, !details.isEmpty {
                Text(details.joined(separator: " · "))
                    .font(.app(.title3))
                    .foregroundStyle(Theme.current.textSecondary)
                    .lineLimit(2)
            }
            if showsNext, let next = focus.next {
                Text("Then \(next.name)")
                    .font(.app(.subheadline))
                    .foregroundStyle(Theme.current.textTertiary)
                    .lineLimit(2)
                    .padding(.top, 6)
            }
        }
        .padding(.horizontal, 24)
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("shopping-focus")
    }

    private var allCollectedCard: some View {
        VStack(spacing: 8) {
            Image(systemName: "checkmark.circle.fill")
                .font(.app(size: focusEmojiSize * 0.8))
                .foregroundStyle(.green)
                .accessibilityHidden(true)
            Text("Everything's collected")
                .font(.app(.title2, weight: .bold))
                .foregroundStyle(Theme.current.text)
            Text("Tap Done Shopping when you're ready.")
                .font(.app(.subheadline))
                .foregroundStyle(Theme.current.textSecondary)
        }
        .multilineTextAlignment(.center)
        .padding(.horizontal, 24)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("shopping-focus")
    }

    // MARK: Header

    private var headerSection: some View {
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text(title)
                    .font(.app(.title2, weight: .bold))
                    .lineLimit(2)
                Text("\(checkedCount) of ^[\(totalCount) item](inflect: true)")
                    .font(.app(.body))
                    .foregroundStyle(.secondary)
                if let headerAction {
                    Button(action: headerAction.action) {
                        Label(headerAction.title, systemImage: headerAction.systemImage)
                            .font(.app(.subheadline, weight: .semibold))
                            .padding(.horizontal, 12)
                            .frame(minHeight: 34)
                            .background(accentColor.opacity(0.12), in: Capsule())
                            .foregroundStyle(headerAction.isDone ? Theme.current.textSecondary : ink)
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    // A 44 pt tap target that reaches into the space around the pill, so the header stays its height.
                    .padding(.vertical, -5)
                    .disabled(headerAction.isDone)
                    .padding(.top, 4)
                    .accessibilityIdentifier("tell-everyone")
                }
            }

            Spacer()

            Button(action: onClose) {
                Image(systemName: "xmark.circle.fill")
                    .font(.app(size: 30))
                    // The only way out of the cover: a control's 3:1 at least (the tertiary grey at half strength was 1.7:1).
                    .foregroundStyle(Theme.current.textSecondary)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Close Shopping Mode")
        }
        .padding(.horizontal, 20)
        .padding(.top, 16)
        .padding(.bottom, 14)
    }

    // MARK: Progress Bar

    private var progressBar: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule()
                    .fill(Theme.current.track)
                Capsule()
                    .fill(Theme.current.accentFill)
                    .frame(width: geo.size.width * min(max(progress, 0), 1))
                    .animation(AppTheme.Motion.spring, value: progress)
            }
        }
        .frame(height: 8)
        .padding(.horizontal, 20)
        .padding(.bottom, 16)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Shopping progress")
        .accessibilityValue(Text("\(checkedCount) of ^[\(totalCount) item](inflect: true) collected"))
    }

    private var learnedRouteIndicator: some View {
        HStack(spacing: 6) {
            Image(systemName: "mappin.circle.fill")
                .foregroundStyle(accentColor)
            Text("Sorted by your usual path")
                .font(.app(.caption))
                .foregroundStyle(.secondary)
        }
        .padding(.horizontal, 20)
        .padding(.bottom, 8)
    }

    // MARK: Item List

    /// `current` marks the row the focus panel shows (half-folded only).
    private func itemList(current: Item.ID?) -> some View {
        ScrollView {
            LazyVStack(spacing: 0, pinnedViews: .sectionHeaders) {

                // ── Active (unchecked + flashing) sections ────────────────
                ForEach(sections, id: \.category) { group in
                    Section {
                        ForEach(group.items) { item in
                            SwipeableShoppingRow(
                                isChecked: false,
                                isEnabled: canEdit(item) && !item.isChecked,
                                onSwipeConfirm: { onCheck(item) }
                            ) {
                                ShoppingModeRow(item: item, isFlashing: flashingIDs.contains(item.id),
                                                subtitleFont: subtitleFont,
                                                currentColor: item.id == current ? accentColor : nil)
                            }
                            .transition(.asymmetric(
                                insertion: .identity,
                                removal:   .move(edge: .leading).combined(with: .opacity)
                            ))

                            Rectangle().fill(Theme.current.separator).frame(height: 1)
                                .padding(.leading, 20)
                        }
                    } header: {
                        ShoppingSectionHeader(category: group.category)
                    }
                }

                // ── Collected section ─────────────────────────────────────
                if !collected.isEmpty {
                    VStack(spacing: 0) {
                        Button {
                            withAnimation(.easeInOut(duration: 0.22)) {
                                showCollected.toggle()
                            }
                        } label: {
                            HStack(spacing: 8) {
                                Image(systemName: "checkmark.circle.fill")
                                    .foregroundStyle(.green)
                                Text(showCollected
                                     ? "Hide Collected"
                                     : "Show Collected (\(collected.count))")
                                Spacer()
                                Image(systemName: showCollected ? "chevron.up" : "chevron.down")
                            }
                            .appFont(size: 15, weight: .medium)
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 20)
                            .padding(.vertical, 14)
                        }
                        .buttonStyle(.plain)
                        .accessibilityValue(showCollected ? "Expanded" : "Collapsed")
                        .accessibilityHint("Shows or hides the collected items")

                        if showCollected {
                            ForEach(collected) { item in
                                SwipeableShoppingRow(
                                    isChecked: true,
                                    isEnabled: canEdit(item),
                                    onSwipeConfirm: { onUncheck(item) }
                                ) {
                                    ShoppingModeRow(item: item, isFlashing: false, subtitleFont: subtitleFont)
                                }

                                Rectangle().fill(Theme.current.separator).frame(height: 1)
                                    .padding(.leading, 20)
                            }
                        }
                    }
                    .background(Theme.current.canvas)
                }

                Color.clear.frame(height: 100)   // breathing room above bottom bar
            }
            .animation(.spring(response: 0.4, dampingFraction: 0.78), value: sections.map(\.category))
            .animation(.easeInOut(duration: 0.22), value: showCollected)
            .readableWidth()
        }
        .scrollIndicators(.hidden)
    }

    // MARK: Bottom Bar

    private var bottomBar: some View {
        let prices = basketPrices
        return VStack(spacing: 0) {
            Rectangle().fill(Theme.current.separator).frame(height: 1)

            // Live basket subtotal — only shown when at least one collected row has a price
            if !prices.isEmpty {
                let subtotal = prices.moneySum
                HStack {
                    Label("Basket", systemImage: "cart.fill")
                        .appFont(size: 14, weight: .medium)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Text(subtotal.asCurrency)
                        .appFont(size: 22, weight: .bold)
                        .monospacedDigit()
                        .contentTransition(.numericText())
                        .animation(.spring(response: 0.3, dampingFraction: 0.7), value: subtotal)

                    if let budget, budget > 0 {
                        Text("of \(budget.asCurrencyWhole)")
                            .appFont(size: 14)
                            .foregroundStyle(.secondary)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.top, 12)
                .padding(.bottom, 4)
            }

            Button(action: onDone) {
                Label("Done Shopping", systemImage: "checkmark.circle.fill")
                    .accentButton(color: doneColor)
            }
            .padding(.horizontal, 20)
            .padding(.top, prices.isEmpty ? 14 : 8)
            .padding(.bottom, 28)
        }
        .readableWidth()
        .background(Theme.current.surface)
    }
}

private struct ShoppingModeRow<Item: ShoppingModeItem>: View {
    let item: Item
    let isFlashing: Bool
    let subtitleFont: Font
    /// Set on the row the focus panel shows: a bar in the list's colour links the halves.
    var currentColor: Color? = nil

    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast
    /// At the largest text the amount goes under the name, as on the list.
    @Environment(\.dynamicTypeSize) private var typeSize

    /// Crossed out: struck through and faded, still on the list (UtilitiesCrossOut.swift).
    private var fade: Double { RowFade.opacity(isCrossedOut: item.isCrossedOut, highContrast: reduceTransparency || contrast == .increased) }

    var body: some View {
        HStack(spacing: 16) {
            if let picture = item.picture {
                ItemPictureView(picture, size: 44)
                    .opacity(item.isChecked ? 0.45 : fade)
            }

            VStack(alignment: .leading, spacing: 4) {
                Text(item.name)
                    .font(.app(.title3, weight: .bold))
                    .foregroundStyle(item.isChecked ? Theme.current.textSecondary : Color.primary)
                    .strikethrough(item.isChecked || item.isCrossedOut,
                                   color: item.isCrossedOut ? .primary : .secondary)
                    .opacity(fade)
                    .lineLimit(2)

                if let subtitle = item.shoppingSubtitle {
                    Text(subtitle)
                        .font(subtitleFont)
                        // `.tertiary` in this cover is UIKit's tertiary label (1.7:1), not the style's.
                        .foregroundStyle(Theme.current.textSecondary)
                        .lineLimit(2)
                        .opacity(fade)
                }
                if typeSize.isAccessibilitySize { quantity }
            }

            Spacer()

            if !typeSize.isAccessibilitySize { quantity }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 16)
        .contentShape(Rectangle())
        .background(isFlashing ? Color.green.opacity(0.15) : Theme.current.surface)
        .overlay(alignment: .leading) {
            if let currentColor {
                Rectangle().fill(currentColor).frame(width: 5).accessibilityHidden(true)
            }
        }
        .animation(.easeOut(duration: 0.3), value: isFlashing)
    }

    @ViewBuilder private var quantity: some View {
        if !item.quantityText.isEmpty {
            Text(item.quantityText)
                .font(.app(.body, weight: .medium))
                .foregroundStyle(.secondary)
                .monospacedDigit()
                .opacity(fade)
        }
    }
}

private struct ShoppingSectionHeader: View {
    let category: AisleCategory

    var body: some View {
        HStack(spacing: 10) {
            Text(category.displayName)
                .appFont(size: 20, weight: .bold)
            Spacer()
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .background(Theme.current.canvas)
    }
}

// MARK: - Shopping Summary View

private struct ShoppingSummaryView: View {
    let collectedCount: Int
    let totalCount: Int
    let accentColor: Color
    /// Text and icons on the list's wash (Scan Receipt's capsule): the list's `ink`.
    let ink: Color
    let isGrocery: Bool
    let clearsCollected: Bool
    let onDismiss: () -> Void
    let onKeepShopping: () -> Void
    let onScanReceipt: () -> Void

    @State private var appeared = false

    var body: some View {
        ZStack {
            Color.black.opacity(0.45)
                .ignoresSafeArea()
                .onTapGesture { onKeepShopping() }
                // The real Keep Shopping is on the card; a screen reader doesn't need the dim as a second one.
                .accessibilityHidden(true)

            // Half-folded, the card sits on the flat bottom half, off the
            // crease; a short half gets the tighter card.
            ViewThatFits(in: .vertical) {
                card(compact: false)
                card(compact: true)
                // At the largest text sizes even the compact card is taller than the screen: it scrolls.
                ScrollView { card(compact: true) }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .keepingClearOfFolds(keep: .after)
        }
        .onAppear { appeared = true }
        // The summary opens by itself when the last item is collected: say so, and keep VoiceOver on it (not on the
        // list behind).
        .accessibilityAddTraits(.isModal)
        .onAppear { AccessibilityNotification.ScreenChanged(nil).post() }
    }

    private func card(compact: Bool) -> some View {
        VStack(spacing: compact ? 14 : 24) {
            Text("✅")
                .accessibilityHidden(true)
                .font(.app(size: compact ? 48 : 80))
                .scaleEffect(appeared ? 1 : 0.3)
                .animation(.spring(response: 0.5, dampingFraction: 0.6), value: appeared)

            VStack(spacing: 8) {
                ShoppingSummaryCount(collectedCount: collectedCount, totalCount: totalCount)
                if clearsCollected {
                    Text("Finishing clears collected items from this list. This shop is saved in Archive.")
                        .font(.app(.footnote))
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .padding(.top, 4)
                }
            }
            .opacity(appeared ? 1 : 0)
            .animation(.easeOut(duration: 0.3).delay(0.18), value: appeared)

            VStack(spacing: 12) {
                if isGrocery {
                    Button(action: onScanReceipt) {
                        Label("Scan Receipt…", systemImage: "doc.text.viewfinder")
                            .appFont(size: 16, weight: .semibold)
                            .foregroundStyle(ink)
                            .padding(.horizontal, 32)
                            .padding(.vertical, 12)
                            .background(accentColor.opacity(0.12), in: Capsule())
                    }
                    .buttonStyle(.plain)
                }

                ShoppingSummaryFinishButton(accentColor: accentColor, action: onDismiss)

                Button("Keep Shopping", action: onKeepShopping)
                    .appFont(size: 15, weight: .medium)
                    .foregroundStyle(.secondary)
                    .frame(minHeight: 44)
            }
            .opacity(appeared ? 1 : 0)
            .animation(.easeOut(duration: 0.3).delay(0.32), value: appeared)
        }
        .padding(compact ? 24 : 40)
        .background(
            Theme.current.surface,
            in: RoundedRectangle(cornerRadius: 24, style: .continuous)
        )
        .padding(.horizontal, 32)
        .padding(.vertical, compact ? 12 : 0)
        .scaleEffect(appeared ? 1 : 0.88)
        .animation(.spring(response: 0.45, dampingFraction: 0.72), value: appeared)
    }
}

// MARK: - Summary Parts (solo and combined alike)

/// The summary's count: "3 of 4" over "items collected". Solo and combined shopping both say it this way.
struct ShoppingSummaryCount: View {
    let collectedCount: Int
    let totalCount: Int

    var body: some View {
        VStack(spacing: 8) {
            Text("\(collectedCount) of \(totalCount)")
                .appFont(size: 32, weight: .bold)
            Text(totalCount == 1 ? "item collected" : "items collected")
                .appFont(size: 18)
                .foregroundStyle(.secondary)
        }
    }
}

/// The summary's Finish: a capsule in the list's colour with its own ink. Solo and combined shopping alike.
struct ShoppingSummaryFinishButton: View {
    let accentColor: Color
    let action: () -> Void

    @Environment(\.self) private var environment

    var body: some View {
        Button(action: action) {
            Text("Finish")
                .appFont(size: 17, weight: .semibold)
                // White or black, whichever reads on the list's colour (a light teal or yellow can't take white).
                .foregroundStyle(Theme.current.style == .ledger ? Theme.current.onCTA : accentColor.textOnFill(in: environment))
                .padding(.horizontal, 52)
                .padding(.vertical, 14)
                .background(accentColor, in: Capsule())
        }
        .buttonStyle(.plain)
    }
}

// MARK: - Preview

#Preview("Shopping Mode") {
    ShoppingModeView(list: {
        let list = ClearList(name: "Weekly Groceries", emoji: "🛒",
                             listType: .grocery, accentColorHex: "#34C759")
        return list
    }())
    .modelContainer(.preview)
}
