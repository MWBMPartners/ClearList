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

    @State private var showCollected    = false
    @State private var justCheckedIDs: Set<String> = []
    @State private var showSummary      = false
    @State private var activityEnded    = false
    @State private var subscribedListIDs: [UUID] = []
    @State private var checkOffSequence: [AisleCategory] = []
    @State private var learnedLayout: LearnedStoreLayout?

    private var accentColor: Color { Color(hex: session.accentColorHex) }

    // MARK: Derived data

    /// Sections follow the primary (first) list's store route, like solo mode.
    private var uncheckedSections: [(category: AisleCategory, items: [CombinedItem])] {
        let visible = session.allItems.filter {
            !$0.isChecked || justCheckedIDs.contains($0.id)
        }
        let grouped = Dictionary(grouping: visible) { $0.category }
        let order = ShoppingItemOrdering.preferredOrder(
            storeLayout: session.sourceLists.first?.storeLayout, learned: learnedLayout
        )
        return ShoppingItemOrdering.categories(preferred: order, available: Set(grouped.keys)).compactMap { cat in
            guard let items = grouped[cat], !items.isEmpty else { return nil }
            return (cat, items)
        }
    }

    private var clearsCollected: Bool {
        session.sourceLists.contains { $0.isPermanent && $0.checkedCount > 0 }
    }

    private var checkedItems: [CombinedItem] {
        session.allItems.filter(\.isChecked)
    }

    // MARK: Body

    var body: some View {
        Group {
            // The session drops lists deleted, archived or unshared mid-shop; with none left, leave.
            if session.sourceLists.isEmpty {
                Color.systemGroupedBackground.ignoresSafeArea().onAppear { dismiss() }
            } else {
                shoppingContent
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            if session.sourceLists.isEmpty { dismiss() }
        }
    }

    private var shoppingContent: some View {
        ZStack {
            VStack(spacing: 0) {
                headerSection
                progressBar
                itemList
                bottomBar
            }
            .background(Color.systemGroupedBackground.ignoresSafeArea())
            .onAppear {
                session.refreshMembership()
                // Subscriptions are reference-counted: exactly one release per hold.
                if subscribedListIDs.isEmpty {
                    let sharedLists = session.sourceLists.filter(\.isSharedRemotely)
                    subscribedListIDs = sharedLists.map(\.id)
                    sharedLists.forEach { SharedListSyncEngine.shared.subscribe(to: $0) }
                }
                ShoppingActivityService.shared.startCombined(
                    name:           session.displayName,
                    emoji:          session.displayEmoji,
                    totalItems:     session.totalCount,
                    checkedCount:   session.checkedCount,
                    accentColorHex: session.accentColorHex
                )
                updateLiveActivity()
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

    // MARK: Header

    private var headerSection: some View {
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text("\(session.displayEmoji) \(session.displayName)")
                    .font(.title2.bold())
                    .lineLimit(2)
                Text("\(session.checkedCount) of \(session.totalCount) items")
                    .font(.body)
                    .foregroundStyle(.secondary)
            }

            Spacer()

            Button {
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
                    .frame(width: geo.size.width * min(max(session.progress, 0), 1))
                    .animation(.spring(response: 0.5, dampingFraction: 0.8), value: session.progress)
            }
        }
        .frame(height: 8)
        .padding(.horizontal, 20)
        .padding(.bottom, 16)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Shopping progress")
        .accessibilityValue("\(session.checkedCount) of \(session.totalCount) items collected")
    }

    // MARK: Item List

    private var itemList: some View {
        ScrollView {
            LazyVStack(spacing: 0, pinnedViews: .sectionHeaders) {

                ForEach(uncheckedSections, id: \.category) { group in
                    Section {
                        ForEach(group.items) { item in
                            SwipeableShoppingRow(
                                isChecked: false,
                                isEnabled: item.canEdit && !item.isChecked,
                                onSwipeConfirm: { checkItem(item) }
                            ) {
                                CombinedItemRow(
                                    item: item,
                                    isFlashing: justCheckedIDs.contains(item.id)
                                )
                            }
                            .transition(.asymmetric(
                                insertion: .identity,
                                removal: .move(edge: .leading).combined(with: .opacity)
                            ))

                            Divider().padding(.leading, 84)
                        }
                    } header: {
                        CombinedSectionHeader(category: group.category)
                    }
                }

                // Collected section
                if !checkedItems.isEmpty {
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
                                    isEnabled: item.canEdit,
                                    onSwipeConfirm: { uncheckItem(item) }
                                ) {
                                    CombinedItemRow(
                                        item: item,
                                        isFlashing: false
                                    )
                                }
                                Divider().padding(.leading, 84)
                            }
                        }
                    }
                    .background(Color.systemGroupedBackground)
                }

                Color.clear.frame(height: 100)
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

            Button {
                ShoppingActivityService.shared.end(
                    checkedCount: session.checkedCount,
                    total:        session.totalCount
                )
                activityEnded = true
                withAnimation { showSummary = true }
            } label: {
                Label("Done Shopping", systemImage: "checkmark.circle.fill")
                    .accentButton(color: accentColor)
            }
            .padding(.horizontal, 20)
            .padding(.top, 14)
            .padding(.bottom, 28)
        }
        .background(.regularMaterial)
    }

    // MARK: Summary

    private var summaryOverlay: some View {
        VStack(spacing: 24) {
            Spacer()

            Text("🎉")
                .font(.system(size: 64))

            Text("Shopping Complete!")
                .font(.system(size: 24, weight: .bold))

            VStack(spacing: 8) {
                Text("\(session.checkedCount) of \(session.totalCount) items collected")
                    .font(.system(size: 17))
                    .foregroundStyle(.secondary)
                Text("From \(session.sourceLists.count) lists")
                    .font(.system(size: 15))
                    .foregroundStyle(.tertiary)
                if clearsCollected {
                    Text("Finishing clears collected items from permanent lists. The trip is saved in Archive.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 32)
                        .padding(.top, 4)
                }
            }

            Button {
                ShoppingTrip.finish(
                    session.sourceLists,
                    checkOffSequence: checkOffSequence,
                    itemCount: session.totalCount,
                    in: modelContext
                )
                dismiss()
            } label: {
                Text("Finish")
                    .accentButton(color: accentColor)
            }
            .padding(.horizontal, 20)

            Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(.ultraThinMaterial)
    }

    // MARK: Actions

    private func checkItem(_ item: CombinedItem) {
        let itemID = item.id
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
        if checkOffSequence.last != item.category {
            checkOffSequence.append(item.category)
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) {
            withAnimation(.spring(response: 0.4, dampingFraction: 0.8)) {
                _ = justCheckedIDs.remove(itemID)
            }
        }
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
    }

    private func updateLiveActivity() {
        guard !activityEnded else { return }
        let checkedItems = session.allItems.filter(\.isChecked)
        let estimatedTotal = checkedItems.flatMap(\.sourceItems).compactMap(\.estimatedPrice).moneySum
        let completedAisles = Set(checkedItems.map(\.category)).count
        let totalAisles = Set(session.allItems.map(\.category)).count
        let currentSection = uncheckedSections.first

        #if canImport(ActivityKit) && os(iOS)
        let primaryListID = session.sourceLists.first?.id.uuidString ?? ""
        let liveItems: [LiveActivityItem]? = currentSection.map { section in
            section.items.prefix(5).map { item in
                LiveActivityItem(
                    id: item.sourceItems.first?.id.uuidString ?? item.id,
                    listID: item.sourceItems.first?.list?.id.uuidString ?? primaryListID,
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
            checkedCount:      session.checkedCount,
            currentAisle:      currentSection.map { "\($0.category.emoji) \($0.category.displayName)" },
            estimatedTotal:    estimatedTotal > 0 ? estimatedTotal : nil,
            aisleProgress:     completedAisles,
            totalAisles:       totalAisles,
            currentAisleItems: liveItems,
            totalItems: session.totalCount
        )
    }
}

// MARK: - Combined Item Row

private struct CombinedItemRow: View {
    let item: CombinedItem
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

                if item.sourceListNames.count > 1 {
                    Text(item.sourceLabel)
                        .font(.caption)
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
        .background(isFlashing ? Color.green.opacity(0.15) : Color.systemBackground)
        .animation(.easeOut(duration: 0.3), value: isFlashing)
    }
}

// MARK: - Combined Section Header

private struct CombinedSectionHeader: View {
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
