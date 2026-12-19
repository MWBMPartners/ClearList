//
//  ArchivedListsView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//
//  Fills the UX gap where users can archive a list (swipe action / context menu)
//  but previously had no way to retrieve or permanently delete archived lists.
//

import SwiftUI
import SwiftData
import Combine

// MARK: - Archived Lists View

struct ArchivedListsView: View {
    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss

    /// Visible archived lists, newest first — HomeView's query, which also drives its badge.
    let archived: [ClearList]
    /// Home's, so a list deleted here stays hidden there during its Undo window.
    let deleter: ListDeleter
    /// Opens a list on Home: Restore in the read-only view brings the list back and opens it (F3 §17).
    let onOpen: (ClearList) -> Void

    /// The list shown read-only.
    @State private var openedList: ClearList?
    /// Every list, so a group's lists show under it (D16).
    @Query private var everyList: [ClearList]

    // MARK: Body

    var body: some View {
        NavigationStack {
            Group {
                if archived.isEmpty {
                    emptyState
                } else {
                    listContent
                }
            }
            .navigationTitle("Archive")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.large)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }
                }
            }
            .navigationDestination(item: $openedList) { list in
                ArchivedListDetailView(
                    list: list,
                    // F3 §17: restored from the view of it, the list opens (Archive closes); the row's Restore stays here.
                    onRestore: {
                        let restored = withAnimation { restore(list) }
                        guard restored else { return }
                        dismiss()
                        onOpen(list)
                    },
                    onDelete: { withAnimation { deleter.delete(list, in: modelContext) } }
                )
            }
        }
        // On the stack rather than its root so it also shows over a pushed list.
        .listDeletionUndo(deleter)
        // Restored or deleted, here or elsewhere: a list that leaves the archive pops back.
        .onChange(of: archived.map(\.id)) {
            if let list = openedList, !archived.contains(where: { $0 === list }) { openedList = nil }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    // MARK: List Content

    private var sections: [ArchiveSection] { GroupTree.archiveSections(archived: archived, all: everyList) }

    private var listContent: some View {
        List {
            ForEach(Array(sections.enumerated()), id: \.offset) { _, section in
                Section {
                    if let group = section.group, section.groupIsArchived {
                        archivedRow(for: group)
                    }
                    ForEach(section.lists, id: \.persistentModelID) { list in
                        // The lists of an archived group come back with it; they aren't archived themselves.
                        archivedRow(for: list, inGroup: section.group != nil, restorable: list.isArchived)
                    }
                } header: {
                    if let group = section.group {
                        StyleSectionTitle(title: "\(group.emoji) \(group.name)",
                                          detail: section.groupIsArchived ? "Archived group" : nil)   // OWNER REVIEW
                            .accessibilityIdentifier("archive-group-\(group.name)")
                    } else {
                        Text("^[\(section.lists.count) archived list](inflect: true)")
                            .appFont(size: 12, weight: .semibold)
                            .foregroundStyle(.secondary)
                            .textCase(.uppercase)
                            .tracking(0.5)
                    }
                }
                .listSectionSeparator(.hidden)
            }
        }
        .styledList()
        .listStyle(.plain)
        .scrollIndicators(.hidden)
    }

    // MARK: Row Builder

    @ViewBuilder
    private func archivedRow(for list: ClearList, inGroup: Bool = false, restorable: Bool = true) -> some View {
        let accentColor = Theme.current.listBaseColor(list.accentColorHex)
        let ink = Theme.current.listColors(list.accentColorHex).ink

        HStack(spacing: 12) {
            Button {
                openedList = list
            } label: {
                HStack(spacing: 12) {
                    // Icon badge — muted to signal archived state. As on Lists (`ListMarker`), a row built after sync
                    // or iCloud deleted its list draws none: a saved deletion leaves its type unloadable.
                    if ListViewSafety.isAvailable(list, in: modelContext) {
                        Image(systemName: ListIcon.symbol(for: list.emoji, type: list.listType))
                            .font(.app(size: 20, weight: .semibold))
                            .foregroundStyle(accentColor.opacity(0.8))
                            .frame(width: 48, height: 48)
                            .background(accentColor.opacity(0.10), in: RoundedRectangle(cornerRadius: 11, style: .continuous))
                    }

                    VStack(alignment: .leading, spacing: 3) {
                        Text(list.name)
                            .appFont(size: 15, weight: .semibold)
                            .foregroundStyle(.primary)
                            .lineLimit(2)

                        HStack(spacing: 6) {
                            let total = list.countedCount
                            (total == 0 ? Text("No items") : Text("^[\(total) item](inflect: true)"))
                                .appFont(size: 13)
                                .foregroundStyle(.secondary)

                            if let reason = list.archiveReason {
                                Text("·")
                                    .foregroundStyle(.tertiary)
                                    .accessibilityHidden(true)
                                ArchiveReasonBadge(reason: reason, color: accentColor, ink: ink)
                            }
                        }

                        Text(restorable ? "Archived \(list.updatedAt.relativeFormatted)" : "Comes back with its group")   // OWNER REVIEW
                            .appFont(size: 11)
                            .foregroundStyle(.secondary)
                    }

                    Spacer()
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint("Shows the list's items")
            .accessibilityIdentifier("archived-\(list.name)")

            // Restore button — inline, clearly labelled
            if restorable {
            Button {
                withAnimation(.spring(response: 0.4, dampingFraction: 0.75)) {
                    _ = restore(list)
                }
            } label: {
                Text("Restore")
                    .appFont(size: 13, weight: .semibold)
                    .foregroundStyle(ink)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(accentColor.opacity(0.1),
                                in: Capsule())
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            // Each row's button says whose it is, so a swipe through the Archive isn't "Restore" 12 times.
            .accessibilityLabel("Restore \(list.name)")
            }
        }
        .padding(.vertical, 6)
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
        .listRowInsets(EdgeInsets(top: 4, leading: inGroup ? 32 : 16, bottom: 4, trailing: 16))
        // Swipe all the way to delete (with Undo)
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            // Not role: .destructive — SwiftUI's own row removal leaves a row restored by Undo unswipeable.
            Button {
                withAnimation { deleter.delete(list, in: modelContext) }
            } label: {
                Label("Delete", systemImage: "trash")
            }
            .tint(.red)
        }
        // Swipe to restore
        .swipeActions(edge: .leading, allowsFullSwipe: true) {
            if restorable { Button {
                withAnimation { _ = restore(list) }
            } label: {
                Label("Restore", systemImage: "arrow.uturn.left")
            }
            .tint(.green) }
        }
    }

    // MARK: Empty State

    private var emptyState: some View {
        ContentUnavailableView("Nothing Archived", systemImage: "archivebox",
                               description: Text("Swipe left on a list and tap Archive to store it here."))
    }

    // MARK: Actions

    /// The one restore action: the row's button and swipe, and the read-only view. False when it stays archived.
    private func restore(_ list: ClearList) -> Bool {
        guard ListViewSafety.isAvailable(list, in: modelContext) else { return false }
        // An orphaned stop (its trip isn't on this device) is restored as a list of its own (M5 design 3.3).
        if list.parentListID != nil {
            let all = (try? modelContext.fetch(FetchDescriptor<ClearList>())) ?? []
            // Refused (it has sub-stops, or isn't the owner's to reshape): leave it archived rather than strip it.
            guard TripTreeEdits.moveOutOfTrip(list, lists: all) else { return false }
        }
        list.restoreFromArchive()
        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.notification(.success)
        #endif
        return true
    }
}

// MARK: - Archive Reason Badge

/// An archived list's reason ("Seasonal"), tinted with the list's colour; the words in its ink
/// (`ListColors.ink`), as the base shade at 80% was under 3:1 for light colours.
struct ArchiveReasonBadge: View {
    let reason: String
    let color: Color
    let ink: Color

    var body: some View {
        Text(reason)
            .appFont(size: 12, weight: .medium)
            .foregroundStyle(ink)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(color.opacity(0.08), in: Capsule())
    }
}

// MARK: - Preview

#Preview("Archived Lists") {
    ArchivedListsView(archived: [
        ClearList(name: "Christmas Shopping", emoji: "🎄", listType: .gift, accentColorHex: "#FF2D55"),
        ClearList(name: "Camping Trip", emoji: "🏕️", listType: .packing, accentColorHex: "#5856D6"),
    ], deleter: ListDeleter(), onOpen: { _ in })
    .modelContainer(.preview)
}
