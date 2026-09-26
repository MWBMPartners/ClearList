//
//  ShoppingModeView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import SwiftData

/// Shared ordering rules keep partial learned routes from hiding other aisles.
enum ShoppingItemOrdering {
    static func categories(preferred: [AisleCategory], available: Set<AisleCategory>) -> [AisleCategory] {
        var seen = Set<AisleCategory>()
        return (preferred + AisleCategory.defaultOrder + AisleCategory.allCases).filter {
            available.contains($0) && seen.insert($0).inserted
        }
    }

    static func visibleItems(_ items: [ListItem], recentlyChecked: Set<UUID>) -> [ListItem] {
        items.filter { !$0.isChecked || recentlyChecked.contains($0.id) }
    }
}

// MARK: - Shopping Mode View

struct ShoppingModeView: View {
    let list: ClearList

    @Environment(\.dismiss)       private var dismiss
    @Environment(\.modelContext)  private var modelContext

    @AppStorage("clearlist.keepScreenOn") private var keepScreenOn = true

    @State private var showCollected        = false
    @State private var justCheckedIDs: Set<UUID> = []
    @State private var showSummary          = false
    @State private var summaryCollected     = 0
    @State private var summaryTotal         = 0
    @State private var showReceiptScanner   = false

    // ── Aisle memory ────────────────────────────────────────────────
    @State private var checkOffSequence: [AisleCategory] = []
    @State private var learnedLayout: LearnedStoreLayout?

    // ── Save store location prompt ──────────────────────────────────
    @State private var showSaveStorePrompt = false
    @State private var saveStoreName = ""

    private var accentColor: Color { Color(hex: list.accentColorHex) }

    // MARK: Derived data

    /// Active item sections: unchecked items not yet slid away, plus items
    /// still in their "green flash" window (checked but not yet dismissed).
    private var uncheckedSections: [(category: AisleCategory, items: [ListItem])] {
        let visible = ShoppingItemOrdering.visibleItems(list.items, recentlyChecked: justCheckedIDs)
        let grouped = Dictionary(grouping: visible) { $0.category }

        let order: [AisleCategory]
        if let layout = list.storeLayout, !layout.aisleOrder.isEmpty {
            // 1. Manual store layout takes priority
            order = layout.aisleOrder
        } else if let learned = learnedLayout,
                  learned.confidence >= AisleMemoryService.confidenceThreshold,
                  !learned.aisleOrder.isEmpty {
            // 2. Learned layout (confidence > threshold)
            order = learned.aisleOrder
        } else {
            // 3. Default order
            order = AisleCategory.defaultOrder
        }

        return ShoppingItemOrdering.categories(preferred: order, available: Set(grouped.keys))
            .compactMap { cat -> (AisleCategory, [ListItem])? in
                guard let items = grouped[cat], !items.isEmpty else { return nil }
                return (cat, items.sorted { $0.sortOrder < $1.sortOrder })
            }
    }

    private var checkedItems: [ListItem] {
        list.items
            .filter { $0.isChecked }
            .sorted { ($0.checkedAt ?? .distantPast) > ($1.checkedAt ?? .distantPast) }
    }

    /// Running basket total from checked items that have an estimated price.
    private var basketSubtotal: Double {
        list.items.filter(\.isChecked).compactMap(\.estimatedPrice).moneySum
    }

    private var hasBasketPrices: Bool {
        list.items.contains { $0.isChecked && $0.estimatedPrice != nil }
    }

    // MARK: Body

    var body: some View {
        ZStack {
            VStack(spacing: 0) {
                headerSection
                progressBar
                learnedLayoutIndicator
                itemList
                bottomBar
            }
            .background(Color.systemGroupedBackground.ignoresSafeArea())
            .onAppear {
                ShoppingActivityService.shared.start(for: list)
                #if canImport(UIKit)
                UIApplication.shared.isIdleTimerDisabled = keepScreenOn
                #endif
            }
            .onDisappear {
                ShoppingActivityService.shared.endAll()
                #if canImport(UIKit)
                UIApplication.shared.isIdleTimerDisabled = false
                #endif
            }
            .task {
                // Load learned layout for this store (if no manual layout exists)
                if list.storeLayout == nil {
                    let storeName = list.storeLayout?.storeName ?? list.name
                    learnedLayout = AisleMemoryService.learnedLayout(for: storeName, in: modelContext)
                }
            }

            if showSummary {
                ShoppingSummaryView(
                    collectedCount: summaryCollected,
                    totalCount:     summaryTotal,
                    accentColor:    accentColor,
                    isGrocery:      list.listType == .grocery,
                    clearsCollected: list.isPermanent && summaryCollected > 0,
                    onDismiss:      { finishShopping() },
                    onKeepShopping: { withAnimation { showSummary = false } },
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
            ReceiptScannerView()
        }
        #endif
        .alert("Save Store Location?", isPresented: $showSaveStorePrompt) {
            TextField("Store name", text: $saveStoreName)
            Button("Save") {
                #if canImport(UIKit)
                let storeName = saveStoreName.trimmingCharacters(in: .whitespaces)
                guard !storeName.isEmpty else { return }
                LocationService.shared.requestCurrentLocation { location in
                    guard let location else { return }
                    LocationService.shared.saveStore(
                        name: storeName,
                        location: location,
                        linkedListID: list.id
                    )
                }
                #endif
                dismiss()
            }
            Button("Not Now", role: .cancel) {
                dismiss()
            }
        } message: {
            Text("Remember this location so we can remind you next time you're nearby.")
        }
    }

    // MARK: Header

    private var headerSection: some View {
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text("\(list.emoji) \(list.name)")
                    .font(.title2.bold())
                    .lineLimit(2)
                Text("\(list.checkedCount) of \(list.totalCount) items")
                    .font(.body)
                    .foregroundStyle(.secondary)
            }

            Spacer()

            Button {
                ShoppingActivityService.shared.endAll()
                dismiss()
            } label: {
                Image(systemName: "xmark.circle.fill")
                    .font(.system(size: 30))
                    .foregroundStyle(Color.systemGray4)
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
                RoundedRectangle(cornerRadius: 4, style: .continuous)
                    .fill(accentColor.opacity(0.15))
                RoundedRectangle(cornerRadius: 4, style: .continuous)
                    .fill(accentColor)
                    .frame(width: geo.size.width * min(max(list.progress, 0), 1))
                    .animation(.spring(response: 0.5, dampingFraction: 0.8), value: list.progress)
            }
        }
        .frame(height: 8)
        .padding(.horizontal, 20)
        .padding(.bottom, 16)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Shopping progress")
        .accessibilityValue("\(list.checkedCount) of \(list.totalCount) items collected")
    }

    // MARK: Learned Layout Indicator

    @ViewBuilder
    private var learnedLayoutIndicator: some View {
        if let learnedLayout,
           learnedLayout.confidence >= AisleMemoryService.confidenceThreshold,
           !learnedLayout.aisleOrder.isEmpty, list.storeLayout == nil {
            HStack(spacing: 6) {
                Image(systemName: "mappin.circle.fill")
                    .foregroundStyle(accentColor)
                Text("Sorted by your usual path")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            .padding(.horizontal, 20)
            .padding(.bottom, 8)
        }
    }

    // MARK: Item List

    private var itemList: some View {
        ScrollView {
            LazyVStack(spacing: 0, pinnedViews: .sectionHeaders) {

                // ── Active (unchecked + flashing) sections ────────────────
                ForEach(uncheckedSections, id: \.category) { group in
                    Section {
                        ForEach(group.items) { item in
                            SwipeableShoppingRow(
                                isChecked: false,
                                isEnabled: !list.isSharedViewer,
                                onSwipeConfirm: { checkItem(item) }
                            ) {
                                ShoppingItemRow(
                                    item:       item,
                                    isFlashing: justCheckedIDs.contains(item.id)
                                )
                            }
                            .transition(.asymmetric(
                                insertion: .identity,
                                removal:   .move(edge: .leading).combined(with: .opacity)
                            ))

                            Divider()
                                .padding(.leading, 84)
                        }
                    } header: {
                        ShoppingSectionHeader(category: group.category)
                    }
                }

                // ── Collected section ─────────────────────────────────────
                if !checkedItems.isEmpty {
                    VStack(spacing: 0) {
                        // Toggle row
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
                                     : "Show Collected (\(checkedItems.count))")
                                Spacer()
                                Image(systemName: showCollected ? "chevron.up" : "chevron.down")
                            }
                            .font(.system(size: 15, weight: .medium))
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 20)
                            .padding(.vertical, 14)
                        }
                        .buttonStyle(.plain)

                        if showCollected {
                            ForEach(checkedItems) { item in
                                SwipeableShoppingRow(
                                    isChecked: true,
                                    isEnabled: !list.isSharedViewer,
                                    onSwipeConfirm: { uncheckItem(item) }
                                ) {
                                    ShoppingItemRow(
                                        item:       item,
                                        isFlashing: false
                                    )
                                }

                                Divider()
                                    .padding(.leading, 84)
                            }
                        }
                    }
                    .background(Color.systemGroupedBackground)
                }

                Color.clear.frame(height: 100)   // breathing room above bottom bar
            }
            .animation(.spring(response: 0.4, dampingFraction: 0.78), value: uncheckedSections.map(\.category))
            .animation(.easeInOut(duration: 0.22), value: showCollected)
        }
        .scrollIndicators(.hidden)
    }

    // MARK: Bottom Bar

    private var bottomBar: some View {
        VStack(spacing: 0) {
            Divider()

            // Live basket subtotal — only shown when at least one checked item has a price
            if hasBasketPrices {
                HStack {
                    Label("Basket", systemImage: "cart.fill")
                        .font(.system(size: 14, weight: .medium))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Text("\((basketSubtotal).asCurrency)")
                        .font(.system(size: 22, weight: .bold))
                        .monospacedDigit()
                        .contentTransition(.numericText())
                        .animation(.spring(response: 0.3, dampingFraction: 0.7), value: basketSubtotal)

                    if let budget = list.budget, budget > 0 {
                        Text("of \((budget).asCurrencyWhole)")
                            .font(.system(size: 14))
                            .foregroundStyle(.secondary)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.top, 12)
                .padding(.bottom, 4)
            }

            Button {
                summaryCollected = list.checkedCount
                summaryTotal     = list.totalCount
                ShoppingActivityService.shared.end(
                    checkedCount: list.checkedCount,
                    total:        list.totalCount
                )
                withAnimation { showSummary = true }
            } label: {
                Label("Done Shopping", systemImage: "checkmark.circle.fill")
                    .accentButton(color: accentColor)
            }
            .padding(.horizontal, 20)
            .padding(.top, hasBasketPrices ? 8 : 14)
            .padding(.bottom, 28)
        }
        .background(.regularMaterial)
    }

    // MARK: Actions

    private func checkItem(_ item: ListItem) {
        guard !list.isSharedViewer, !item.isChecked else { return }
        // Capture current aisle before the item moves out of uncheckedSections
        let aisleText = uncheckedSections.first.map { "\($0.category.emoji) \($0.category.displayName)" }
        // Haptic is handled by SwipeableShoppingRow
        withAnimation(.spring(response: 0.3, dampingFraction: 0.7)) {
            item.toggleChecked(by: list.isSharedRemotely ? SharedListSyncEngine.shared.myName : nil)
            list.markAsUpdated()
            _ = justCheckedIDs.insert(item.id)
        }
        SharedListSyncEngine.shared.itemToggled(item, in: list)
        // Record purchase history for grocery lists
        if list.listType == .grocery {
            PurchaseHistoryService.record(item, listName: list.name, in: modelContext)
        }
        // Track category check-off sequence for aisle memory
        if checkOffSequence.last != item.category {
            checkOffSequence.append(item.category)
        }
        updateLiveActivity(currentAisle: aisleText)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) {
            withAnimation(.spring(response: 0.4, dampingFraction: 0.8)) {
                _ = justCheckedIDs.remove(item.id)
            }
        }
    }

    private func uncheckItem(_ item: ListItem) {
        guard !list.isSharedViewer, item.isChecked else { return }
        // Haptic is handled by SwipeableShoppingRow
        withAnimation(.spring(response: 0.4, dampingFraction: 0.78)) {
            item.toggleChecked()
            list.markAsUpdated()
            _ = justCheckedIDs.remove(item.id)
        }
        SharedListSyncEngine.shared.itemToggled(item, in: list)
        let aisleText = uncheckedSections.first.map { "\($0.category.emoji) \($0.category.displayName)" }
        updateLiveActivity(currentAisle: aisleText)
    }

    private func updateLiveActivity(currentAisle: String?) {
        let checkedItems = list.items.filter(\.isChecked)
        let estimatedTotal = checkedItems.compactMap(\.estimatedPrice).moneySum
        let completedAisles = Set(checkedItems.map(\.category)).count
        let totalAisles = Set(list.items.map(\.category)).count

        #if canImport(ActivityKit) && os(iOS)
        let liveItems: [LiveActivityItem]? = uncheckedSections.first.map { section in
            section.items.prefix(5).map { item in
                LiveActivityItem(
                    id: item.id.uuidString,
                    listID: list.id.uuidString,
                    name: item.name,
                    emoji: item.emoji,
                    isChecked: item.isChecked
                )
            }
        }
        #else
        let liveItems: [Any]? = nil
        #endif

        ShoppingActivityService.shared.update(
            checkedCount:      list.checkedCount,
            currentAisle:      currentAisle,
            estimatedTotal:    estimatedTotal > 0 ? estimatedTotal : nil,
            aisleProgress:     completedAisles,
            totalAisles:       totalAisles,
            currentAisleItems: liveItems
        )
    }

    /// Called when the user taps "Finish" on the summary overlay.
    /// For permanent lists, deletes all collected items — they're already in purchase history.
    private func finishShopping() {
        // Record aisle memory path for grocery lists
        if list.listType == .grocery && checkOffSequence.count >= 2 {
            let storeName = list.storeLayout?.storeName ?? list.name
            let sequence = checkOffSequence.map(\.rawValue)
            AisleMemoryService.recordPath(
                storeName: storeName,
                categorySequence: sequence,
                itemCount: list.totalCount,
                in: modelContext
            )
        }

        if list.isPermanent && !list.isSharedViewer {
            let list = list
            PermanentListCycle.archiveTripAndClear(list, in: modelContext) { item in
                SharedListSyncEngine.shared.itemWillBeDeleted(item, from: list)
            }
        }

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

// MARK: - Shopping Item Row

private struct ShoppingItemRow: View {
    let item: ListItem
    let isFlashing: Bool

    var body: some View {
        HStack(spacing: 16) {
            Text(item.emoji)
                .font(.system(size: 48))
                .frame(width: 60)
                .opacity(item.isChecked ? 0.45 : 1)

            VStack(alignment: .leading, spacing: 4) {
                Text(item.name)
                    .font(.title3.bold())
                    .foregroundStyle(item.isChecked ? Color.secondary : Color.primary)
                    .strikethrough(item.isChecked, color: .secondary)
                    .lineLimit(2)

                if let notes = item.notes {
                    Text(notes)
                        .font(.subheadline)
                        .foregroundStyle(.tertiary)
                        .lineLimit(1)
                }
            }

            Spacer()

            if !item.quantityText.isEmpty {
                Text(item.quantityText)
                    .font(.body.weight(.medium))
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 16)
        .contentShape(Rectangle())
        .background(
            isFlashing
                ? Color.green.opacity(0.15)
                : Color.systemBackground
        )
        .animation(.easeOut(duration: 0.3), value: isFlashing)
    }
}

// MARK: - Shopping Section Header

private struct ShoppingSectionHeader: View {
    let category: AisleCategory

    var body: some View {
        HStack(spacing: 10) {
            Text(category.emoji)
                .font(.system(size: 20))
            Text(category.displayName)
                .font(.system(size: 20, weight: .bold))
            Spacer()
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .background(Color.systemGroupedBackground)
    }
}

// MARK: - Shopping Summary View

private struct ShoppingSummaryView: View {
    let collectedCount: Int
    let totalCount: Int
    let accentColor: Color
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
                .accessibilityLabel("Keep Shopping")
                .accessibilityAddTraits(.isButton)

            VStack(spacing: 24) {
                Text("✅")
                    .font(.system(size: 80))
                    .scaleEffect(appeared ? 1 : 0.3)
                    .animation(.spring(response: 0.5, dampingFraction: 0.6), value: appeared)

                VStack(spacing: 8) {
                    Text("\(collectedCount) of \(totalCount)")
                        .font(.system(size: 32, weight: .bold))
                    Text("items collected")
                        .font(.system(size: 18))
                        .foregroundStyle(.secondary)
                    if clearsCollected {
                        Text("Finishing clears collected items from this list. The trip is saved in Archive.")
                            .font(.footnote)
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
                            Label("Scan Receipt", systemImage: "doc.text.viewfinder")
                                .font(.system(size: 16, weight: .semibold))
                                .foregroundStyle(accentColor)
                                .padding(.horizontal, 32)
                                .padding(.vertical, 12)
                                .background(accentColor.opacity(0.12), in: Capsule())
                        }
                        .buttonStyle(.plain)
                    }

                    Button(action: onDismiss) {
                        Text("Finish")
                            .font(.system(size: 17, weight: .semibold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 52)
                            .padding(.vertical, 14)
                            .background(accentColor, in: Capsule())
                    }
                    .buttonStyle(.plain)

                    Button("Keep Shopping", action: onKeepShopping)
                        .font(.system(size: 15, weight: .medium))
                        .foregroundStyle(.secondary)
                        .frame(minHeight: 44)
                }
                .opacity(appeared ? 1 : 0)
                .animation(.easeOut(duration: 0.3).delay(0.32), value: appeared)
            }
            .padding(40)
            .background(
                Color.systemBackground,
                in: RoundedRectangle(cornerRadius: 24, style: .continuous)
            )
            .padding(.horizontal, 32)
            .scaleEffect(appeared ? 1 : 0.88)
            .animation(.spring(response: 0.45, dampingFraction: 0.72), value: appeared)
        }
        .onAppear { appeared = true }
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
