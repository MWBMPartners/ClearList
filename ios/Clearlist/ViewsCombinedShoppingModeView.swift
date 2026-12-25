//
//  ViewsCombinedShoppingModeView.swift
//  Clearlist
//
//  Shopping mode that operates on a CombinedShoppingSession,
//  merging items from multiple lists into a single flow.
//

import SwiftUI
import SwiftData
import Combine

struct CombinedShoppingModeView: View {
    @Bindable var session: CombinedShoppingSession

    @Environment(\.dismiss)       private var dismiss
    @Environment(\.modelContext)  private var modelContext

    @AppStorage("clearlist.keepScreenOn") private var keepScreenOn = true

    @State private var justCheckedIDs: Set<String> = []
    @State private var showSummary      = false
    @State private var activityEnded    = false
    @State private var subscribedListIDs: [UUID] = []
    @State private var checkOffSequence: [AisleCategory] = []
    /// Finish ran (aisle path recorded, collected items archived): never run it twice.
    @State private var tripFinished     = false
    @State private var learnedLayout: LearnedStoreLayout?

    private var accentColor: Color { Theme.current.listBaseColor(session.accentColorHex) }

    // MARK: Derived data

    /// Sections follow the primary (first) list's store route, like solo mode.
    /// Takes the merged items so a render merges them once (`session.allItems` merges on every read).
    private func sections(_ items: [CombinedItem], recentlyChecked: Set<String>) -> [(category: AisleCategory, items: [CombinedItem])] {
        ShoppingItemOrdering.sections(
            items,
            recentlyChecked: recentlyChecked,
            preferred: ShoppingItemOrdering.preferredOrder(
                storeLayout: session.sourceLists.first?.storeLayout,
                learned: learnedLayout.flatMap { ListViewSafety.isAvailable($0, in: modelContext) ? $0 : nil }
            )
        )
    }

    private var clearsCollected: Bool {
        session.sourceLists.contains { $0.isPermanent && $0.checkedCount > 0 }
    }

    // MARK: Body

    var body: some View {
        Group {
            // The session drops lists deleted, archived or unshared mid-shop; with none left, leave.
            if session.sourceLists.isEmpty {
                Theme.current.canvas.ignoresSafeArea().onAppear { dismiss() }
            } else {
                shoppingContent
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            if session.sourceLists.isEmpty { dismiss() }
        }
    }

    private var shoppingContent: some View {
        let items = session.allItems
        return ZStack {
            ShoppingModeScaffold(
                title: "\(session.displayEmoji) \(session.displayName)",
                accentColor: accentColor,
                ink: Theme.current.listColors(session.accentColorHex).ink,
                sections: sections(items, recentlyChecked: justCheckedIDs),
                collected: items.filter(\.isChecked),
                totalCount: items.count,
                flashingIDs: justCheckedIDs,
                subtitleFont: .app(.caption),
                canEdit: \.canEdit,
                onCheck: checkItem,
                onUncheck: uncheckItem,
                onClose: { dismiss() },
                onDone: openSummary
            )
            .onAppear {
                session.refreshMembership()
                // Subscriptions are reference-counted: exactly one release per hold.
                if subscribedListIDs.isEmpty {
                    let sharedLists = session.sourceLists.filter(\.isSharedRemotely)
                    subscribedListIDs = sharedLists.map(\.id)
                    sharedLists.forEach { SharedListSyncEngine.shared.subscribe(to: $0) }
                }
                startLiveActivity()
                #if canImport(UIKit)
                UIApplication.shared.isIdleTimerDisabled = keepScreenOn
                #endif
            }
            // Covers in-app taps, companion-queue check-offs and collaborator edits.
            .onChange(of: session.membershipFingerprint) {
                session.refreshMembership()
                justCheckedIDs.formIntersection(Set(session.allItems.map(\.id)))
                updateLiveActivity()
            }
            .onDisappear {
                subscribedListIDs.forEach { SharedListSyncEngine.shared.unsubscribe(from: $0) }
                subscribedListIDs = []
                // After Done the ended activity lingers on its own for a few seconds.
                if !activityEnded { ShoppingActivityService.shared.endAll() }
                #if canImport(UIKit)
                UIApplication.shared.isIdleTimerDisabled = false
                #endif
            }
            .task {
                if let primary = session.sourceLists.first {
                    learnedLayout = ShoppingTrip.learnedLayout(for: primary, in: modelContext)
                }
            }

            if showSummary {
                summaryOverlay
                    .transition(.opacity.combined(with: .scale(scale: 0.92, anchor: .center)))
            }
        }
        .animation(.spring(response: 0.4, dampingFraction: 0.75), value: showSummary)
    }

    // MARK: Summary

    /// Says what was collected, as solo's summary does (not "complete": some items may still be to get).
    private var summaryOverlay: some View {
        VStack(spacing: 24) {
            Spacer()

            Text("✅")
                .font(.app(size: 64))
                .accessibilityHidden(true)

            VStack(spacing: 8) {
                ShoppingSummaryCount(collectedCount: session.checkedCount, totalCount: session.totalCount)
                Text("From ^[\(session.sourceLists.count) list](inflect: true)")
                    .appFont(size: 15)
                    .foregroundStyle(.secondary)
                if clearsCollected {
                    Text("Finishing clears collected items from permanent lists. This shop is saved in Archive.")
                        .font(.app(.footnote))
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 32)
                        .padding(.top, 4)
                }
            }

            ShoppingSummaryFinishButton(accentColor: accentColor) {
                if !tripFinished {
                    tripFinished = true
                    ShoppingTrip.finish(
                        session.sourceLists,
                        checkOffSequence: checkOffSequence,
                        itemCount: session.totalCount,
                        in: modelContext
                    )
                    checkOffSequence = []
                }
                dismiss()
            }

            Button("Keep Shopping") {
                withAnimation { showSummary = false }
                startLiveActivity()
            }
            .appFont(size: 15, weight: .medium)
            .foregroundStyle(.secondary)
            .frame(minHeight: 44)

            Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        // Half-folded, the summary and its buttons sit on the flat bottom half.
        .keepingClearOfFolds(keep: .after)
        .background(.ultraThinMaterial)
        // The summary opens by itself: keep VoiceOver on it, not on the rows behind.
        .accessibilityAddTraits(.isModal)
        .onAppear { AccessibilityNotification.ScreenChanged(nil).post() }
    }

    // MARK: Actions

    /// Done Shopping, or the shopper's own swipe on the last row still to get (F3 §17): ends the Live Activity and
    /// shows the summary.
    private func openSummary() {
        ShoppingActivityService.shared.end(
            checkedCount: session.checkedCount,
            total:        session.totalCount
        )
        activityEnded = true
        withAnimation { showSummary = true }
    }

    private func checkItem(_ item: CombinedItem) {
        let itemID = item.id
        // Read before the tick: a combined row's state follows its source items.
        let wasToGet = !item.isChecked && !item.isCrossedOut
        var changedItems: [ListItem] = []
        // Haptic is handled by SwipeableShoppingRow
        withAnimation(.spring(response: 0.3, dampingFraction: 0.7)) {
            changedItems = session.checkItem(item, userName: SharedListSyncEngine.shared.myName)
            _ = justCheckedIDs.insert(itemID)
        }
        guard !changedItems.isEmpty else { return }
        for sourceItem in changedItems {
            guard let list = sourceItem.list else { continue }
            SharedListSyncEngine.shared.itemToggled(sourceItem, in: list)
            if list.listType == .grocery {
                PurchaseHistoryService.record(sourceItem, listName: list.name, in: modelContext)
            }
        }
        ItemPlaces.ticked(changedItems, in: modelContext)
        if checkOffSequence.last != item.category {
            checkOffSequence.append(item.category)
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) {
            withAnimation(.spring(response: 0.4, dampingFraction: 0.8)) {
                _ = justCheckedIDs.remove(itemID)
            }
        }
        // F3 §17: the last thing to get, collected: the summary at once (Keep Shopping or a tap outside goes back).
        if ShoppingItemOrdering.collectedTheLast(wasToGet: wasToGet, rows: session.allItems) { openSummary() }
    }

    private func uncheckItem(_ item: CombinedItem) {
        var changedItems: [ListItem] = []
        // Haptic is handled by SwipeableShoppingRow
        withAnimation(.spring(response: 0.4, dampingFraction: 0.78)) {
            changedItems = session.uncheckItem(item)
            _ = justCheckedIDs.remove(item.id)
        }
        for sourceItem in changedItems {
            guard let list = sourceItem.list else { continue }
            SharedListSyncEngine.shared.itemToggled(sourceItem, in: list)
            if list.listType == .grocery {
                PurchaseHistoryService.unrecord(sourceItem, in: modelContext)
            }
        }
        ItemPlaces.ticked(changedItems, in: modelContext)
    }

    /// (Re)starts the combined Live Activity and seeds it with the current aisle.
    private func startLiveActivity() {
        guard !session.sourceLists.isEmpty else { return }
        let items = session.allItems
        ShoppingActivityService.shared.startCombined(
            name:           session.displayName,
            emoji:          session.displayEmoji,
            totalItems:     items.count,
            checkedCount:   items.filter(\.isChecked).count,
            accentColorHex: session.accentColorHex,
            sharedListIDs:  session.sourceLists.filter(\.isSharedRemotely).map(\.id)
        )
        activityEnded = false
        updateLiveActivity()
    }

    /// Like solo mode, the island moves on as soon as an aisle's last row is ticked.
    private func updateLiveActivity() {
        guard !activityEnded else { return }
        let items = session.allItems
        ShoppingLiveActivity.update(items: items, currentSection: sections(items, recentlyChecked: []).first)
    }
}

extension CombinedItem: ShoppingModeItem {
    /// An emoji someone chose for it on any of its lists, else its drawing.
    var picture: ItemPicture? {
        let pictures = sourceItems.compactMap { ItemPicture.shown(for: $0) }
        return pictures.first { $0.emoji != nil } ?? pictures.first
    }
    var shoppingSubtitle: String? { sourceListNames.count > 1 ? sourceLabel : nil }
    var basketPrices: [Double] { sourceItems.compactMap(\.estimatedPrice) }
    /// A Live Activity tap toggles one source item to the opposite of the row's state.
    /// Target the first source still in the row's state, so on a merged row each tap
    /// ticks (or unticks) the next source and the row completes after one tap per list.
    var liveActivityIDs: (item: String, list: String) {
        let target = sourceItems.first { !$0.isDeleted && $0.isChecked == isChecked } ?? sourceItems.first
        return (target?.id.uuidString ?? id, target?.list?.id.uuidString ?? "")
    }
    var liveActivityCanTick: Bool {
        let target = sourceItems.first { !$0.isDeleted && $0.isChecked == isChecked } ?? sourceItems.first
        return target?.liveActivityCanTick ?? true
    }
}
