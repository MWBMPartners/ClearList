//
//  ArchivedListDetailView.swift
//  Clearlist
//
//  A read-only look at an archived list, pushed from the Archive sheet:
//  what was on it, grouped by aisle as in list detail, without restoring it.
//

import SwiftUI
import SwiftData

struct ArchivedListDetailView: View {
    let list: ClearList
    /// The archive's own restore and delete actions (delete offers Undo).
    let onRestore: () -> Void
    let onDelete: () -> Void

    @Environment(\.modelContext) private var modelContext
    @State private var learnedLayout: LearnedStoreLayout?

    var body: some View {
        // The archive pops this screen once the list leaves it (restored or
        // deleted, here or elsewhere); until then a saved deletion must not be read.
        if ListViewSafety.isAvailable(list, in: modelContext) {
            if list.isItinerary {
                // A trip reads as its screens, with nothing to change (M5 design 6.3).
                TripRootView(rootID: list.id, readOnly: true)
                    .barsStayPut()
                    .toolbar {
                        ToolbarItemGroup(placement: .primaryAction) {
                            deleteButton
                            BarButton("Restore", systemImage: "arrow.uturn.backward", action: onRestore)
                        }
                    }
            } else {
                content
            }
        } else {
            Color.clear
        }
    }

    /// `BarIcon`: a plain label's bin was black on the dark bar.
    private var deleteButton: some View {
        Button(role: .destructive, action: onDelete) { BarIcon("Delete", systemImage: "trash") }
            .accessibilityLabel("Delete")
    }

    private var content: some View {
        let accentColor = Theme.current.listBaseColor(list.accentColorHex)
        let sections = ListDetailView.sections(
            of: list.items,
            aisleOrder: ShoppingItemOrdering.preferredOrder(storeLayout: list.storeLayout, learned: learnedLayout),
            sortOrder: .category
        )
        return List {
            header(accentColor: accentColor)

            if sections.isEmpty {
                ContentUnavailableView("No Items", systemImage: "tray")
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
            }

            ForEach(sections, id: \.category) { group in
                Section {
                    ForEach(group.items) { item in
                        ArchivedItemRow(item: item, accentColor: accentColor)
                            .listRowBackground(Color.clear)
                    }
                } header: {
                    CategorySectionHeader(category: group.category)
                }
                .listSectionSeparator(.hidden)
            }
        }
        .listStyle(.plain)
        .styledList()
        .scrollIndicators(.hidden)
        .navigationTitle(list.name)
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                deleteButton
                BarButton("Restore", systemImage: "arrow.uturn.backward", action: onRestore)
            }
        }
        .task {
            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
            learnedLayout = ShoppingTrip.learnedLayout(for: list, in: modelContext)
        }
    }

    private func header(accentColor: Color) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            if let summary = Self.summary(of: list) {
                Text(summary)
                    .font(.app(.subheadline, weight: .semibold))
            }
            HStack(spacing: 6) {
                if let reason = list.archiveReason {
                    ArchiveReasonBadge(reason: reason, color: accentColor,
                                       ink: Theme.current.listColors(list.accentColorHex).ink)
                }
                Text("Archived \(list.updatedAt.formatted(date: .abbreviated, time: .omitted))")
                    .font(.app(.footnote))
                    .foregroundStyle(.secondary)
            }
        }
        .accessibilityElement(children: .combine)
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
    }
}

// MARK: - Display Logic

extension ArchivedListDetailView {
    /// "5 items · 3 collected · £12.40 estimated"; nil when the list is empty
    /// (the empty state says so). Crossed-out items aren't counted, nor priced.
    static func summary(of list: ClearList) -> String? {
        guard list.totalCount > 0 else { return nil }
        let total = list.countedCount
        var parts = ["\(total) \(total == 1 ? "item" : "items")", "\(list.checkedCount) collected"]
        if let estimate = list.estimatedTotal {
            parts.append("\(estimate.asCurrency) estimated")
        }
        return parts.joined(separator: " · ")
    }

    /// An item's quantity and price, whichever are set: ["2 L", "£1.50"].
    static func details(of item: ListItem) -> [String] {
        [item.quantityText, item.estimatedPrice?.asCurrency ?? ""].filter { !$0.isEmpty }
    }
}

// MARK: - Item Row

/// An item as the list was left, styled like ItemRow; nothing on it responds to taps.
private struct ArchivedItemRow: View {
    let item: ListItem
    let accentColor: Color

    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast

    var body: some View {
        let fade = RowFade.opacity(isCrossedOut: item.isCrossedOut, highContrast: reduceTransparency || contrast == .increased)
        let details = ArchivedListDetailView.details(of: item)
        HStack(spacing: 12) {
            if let emoji = ItemEmoji.shown(for: item) {
                Text(emoji)
                    .font(.app(.title2))
                    .opacity(item.isChecked ? 0.45 : fade)
                    .accessibilityHidden(true)
            }

            VStack(alignment: .leading, spacing: 2) {
                Text(item.name)
                    .font(.app(.body, weight: .semibold))
                    .foregroundStyle(item.isChecked ? .secondary : .primary)
                    .strikethrough(item.isChecked || item.isCrossedOut,
                                   color: item.isCrossedOut ? .primary : .secondary)
                    .opacity(fade)
                    .lineLimit(2)
                if !details.isEmpty {
                    Text(details.joined(separator: " · "))
                        .font(.app(.footnote))
                        .foregroundStyle(.secondary)
                        .opacity(fade)
                }
            }

            Spacer(minLength: 8)

            Image(systemName: item.isChecked ? "checkmark.circle.fill" : "circle")
                .font(.app(.title2))
                .foregroundStyle(item.isChecked ? accentColor : Color.systemGray4)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(item.category.color.opacity(item.isChecked ? 0.02 : 0.05),
                    in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(([item.name] + details).joined(separator: ", "))
        .accessibilityValue(item.isChecked ? "Collected" : item.isCrossedOut ? "Crossed out" : "Not collected")
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
        .listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16))
    }
}
