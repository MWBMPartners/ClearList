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

    @State private var pendingDelete: ClearList?
    @State private var deleteErrorMessage: String?
    /// The list shown read-only.
    @State private var openedList: ClearList?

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
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .navigationDestination(item: $openedList) { list in
                ArchivedListDetailView(
                    list: list,
                    onRestore: { withAnimation { restore(list) } },
                    onDelete: { pendingDelete = list }
                )
            }
        }
        // On the stack rather than its root so they also present over a pushed list.
        .confirmationDialog(
            "Delete \"\(pendingDelete?.name ?? "")\"?",
            isPresented: .init(
                get: { pendingDelete != nil },
                set: { if !$0 { pendingDelete = nil } }
            ),
            titleVisibility: .visible
        ) {
            Button("Delete Permanently", role: .destructive) {
                if let list = pendingDelete {
                    ListDeletion.delete(list, in: modelContext) { deleteErrorMessage = $0 }
                }
                pendingDelete = nil
            }
            Button("Cancel", role: .cancel) { pendingDelete = nil }
        } message: {
            Text(pendingDelete.map { "\($0.deletionSummary) This can't be undone." } ?? "")
        }
        .alert("Couldn't Delete List", isPresented: .init(
            get: { deleteErrorMessage != nil },
            set: { if !$0 { deleteErrorMessage = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(deleteErrorMessage ?? "")
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            // A saved deletion (sync, CloudKit) detaches the retained list; the
            // dialog must not read it afterwards.
            if let list = pendingDelete, !ListViewSafety.isAvailable(list, in: modelContext) {
                pendingDelete = nil
            }
        }
        // Restored or deleted, here or elsewhere: a list that leaves the archive pops back.
        .onChange(of: archived.map(\.id)) {
            if let list = openedList, !archived.contains(where: { $0 === list }) { openedList = nil }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    // MARK: List Content

    private var listContent: some View {
        List {
            Section {
                ForEach(archived) { list in
                    archivedRow(for: list)
                }
            } header: {
                Text("\(archived.count) archived \(archived.count == 1 ? "list" : "lists")")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(.secondary)
                    .textCase(.uppercase)
                    .tracking(0.5)
            }
            .listSectionSeparator(.hidden)
        }
        .listStyle(.plain)
        .scrollIndicators(.hidden)
    }

    // MARK: Row Builder

    @ViewBuilder
    private func archivedRow(for list: ClearList) -> some View {
        let accentColor = Color(hex: list.accentColorHex)

        HStack(spacing: 12) {
            Button {
                openedList = list
            } label: {
                HStack(spacing: 12) {
                    // Emoji badge — muted to signal archived state
                    ZStack {
                        RoundedRectangle(cornerRadius: 11, style: .continuous)
                            .fill(accentColor.opacity(0.10))
                            .frame(width: 48, height: 48)
                        Text(list.emoji)
                            .font(.system(size: 26))
                            .opacity(0.7)
                    }

                    VStack(alignment: .leading, spacing: 3) {
                        Text(list.name)
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundStyle(.primary)
                            .lineLimit(1)

                        HStack(spacing: 6) {
                            let total = list.totalCount
                            Text(total == 0 ? "No items" : "\(total) \(total == 1 ? "item" : "items")")
                                .font(.system(size: 13))
                                .foregroundStyle(.secondary)

                            if let reason = list.archiveReason {
                                Text("·")
                                    .foregroundStyle(.tertiary)
                                    .accessibilityHidden(true)
                                ArchiveReasonBadge(reason: reason, color: accentColor)
                            }
                        }

                        Text("Archived \(list.updatedAt.relativeFormatted)")
                            .font(.system(size: 11))
                            .foregroundStyle(.tertiary)
                    }

                    Spacer()
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint("Shows the list's items")
            .accessibilityIdentifier("archived-\(list.name)")

            // Restore button — inline, clearly labelled
            Button {
                withAnimation(.spring(response: 0.4, dampingFraction: 0.75)) {
                    restore(list)
                }
            } label: {
                Text("Restore")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(accentColor)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(accentColor.opacity(0.1),
                                in: Capsule())
            }
            .buttonStyle(.plain)
        }
        .padding(.vertical, 6)
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
        .listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16))
        // Swipe to delete permanently
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            Button(role: .destructive) {
                pendingDelete = list
            } label: {
                Label("Delete", systemImage: "trash")
            }
        }
        // Swipe to restore
        .swipeActions(edge: .leading, allowsFullSwipe: true) {
            Button {
                withAnimation { restore(list) }
            } label: {
                Label("Restore", systemImage: "arrow.uturn.left")
            }
            .tint(.green)
        }
    }

    // MARK: Empty State

    private var emptyState: some View {
        VStack(spacing: 16) {
            Spacer()
            Image(systemName: "archivebox")
                .font(.system(size: 52, weight: .thin))
                .foregroundStyle(.secondary)
            Text("Nothing archived")
                .font(.system(size: 20, weight: .semibold))
            Text("Swipe left on a list and tap Archive to store it here.")
                .font(.system(size: 14))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 40)
            Spacer()
            Spacer()
        }
    }

    // MARK: Actions

    /// The one restore action: the row's button and swipe, and the read-only view.
    private func restore(_ list: ClearList) {
        guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
        list.isArchived = false
        list.markAsUpdated()
        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.notification(.success)
        #endif
    }
}

// MARK: - Archive Reason Badge

/// An archived list's reason ("Seasonal"), tinted with the list's colour.
struct ArchiveReasonBadge: View {
    let reason: String
    let color: Color

    var body: some View {
        Text(reason)
            .font(.system(size: 12, weight: .medium))
            .foregroundStyle(color.opacity(0.8))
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
    ])
    .modelContainer(.preview)
}
