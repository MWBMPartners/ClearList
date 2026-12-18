//
//  ViewsItemHistoryView.swift
//  Clearlist
//
//  "Done and removed" (docs/groups/DESIGN.md §5.3 9; scope 15): everything removed from a shared list in the last
//  30 days. Each row says who added it, who ticked it and who removed it, and when; the person who added it and the
//  admins restore it with one tap. Admins can empty the history. The footer promises nothing about erasure (OWNER
//  REVIEW). `ItemHistoryContent` is the pure view; `ItemHistoryView` loads and acts through `SupabaseManager`.
//
//  Identifiers: `item-history-list`, `item-history-empty`, `item-history-row-<id>`, `item-history-restore-<id>`,
//  `item-history-empty-button`, `item-history-footer`.
//

import SwiftUI

struct ItemHistoryContent: View {
    var entries: [HistoryEntry]
    var restorable: Set<String>
    var canEmpty: Bool
    var isLoaded = true
    var message: String?
    var onRestore: (HistoryEntry) -> Void = { _ in }
    var onEmpty: () -> Void = {}

    var body: some View {
        let theme = Theme.current
        List {
            if let message {
                Section { Text(message).appFont(size: 13).foregroundStyle(Color.warningText) }.styledRow()
            }
            Section {
                if isLoaded && entries.isEmpty {
                    // OWNER REVIEW
                    Text("Nothing has been removed lately.")
                        .appFont(size: 15)
                        .foregroundStyle(theme.textSecondary)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .accessibilityIdentifier("item-history-empty")
                }
                ForEach(entries) { entry in row(entry, theme: theme) }
            } footer: {
                // OWNER REVIEW: no promise of erasure.
                Text("Removed items show here for \(GroupLayout.historyDays) days.")
                    .accessibilityIdentifier("item-history-footer")
            }
            .styledRow()
            if canEmpty && !entries.isEmpty {
                Section {
                    Button("Empty history", role: .destructive, action: onEmpty)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("item-history-empty-button")
                }
                .styledRow()
            }
        }
        .styledList()
        .accessibilityIdentifier("item-history-list")
    }

    private func row(_ entry: HistoryEntry, theme: Theme) -> some View {
        HStack(alignment: .top, spacing: 10) {
            VStack(alignment: .leading, spacing: 3) {
                Text(entry.emoji.isEmpty ? entry.name : "\(entry.emoji) \(entry.name)")
                    .appFont(size: 16, weight: .semibold)
                    .strikethrough(entry.kind != "not_added", color: theme.textTertiary)
                Text(entry.detail())
                    .appFont(size: 12)
                    .foregroundStyle(theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 8)
            if restorable.contains(entry.id) {
                Button(entry.wasNotAdded ? "Add" : "Restore") { onRestore(entry) }   // OWNER REVIEW
                    .appFont(size: 14, weight: .semibold)
                    .buttonStyle(.bordered)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("item-history-restore-\(entry.id)")
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("item-history-row-\(entry.id)")
    }
}

/// List menu ▸ "Done and removed".
struct ItemHistoryView: View {
    let list: ClearList
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @Environment(\.dismiss) private var dismiss
    @State private var entries: [HistoryEntry] = []
    @State private var restorable: Set<String> = []
    @State private var canEmpty = false
    @State private var loaded = false
    @State private var message: String?
    @State private var confirmEmpty = false

    var body: some View {
        ItemHistoryContent(entries: entries, restorable: restorable, canEmpty: canEmpty, isLoaded: loaded, message: message,
                           onRestore: { restore($0) }, onEmpty: { confirmEmpty = true })
            .navigationTitle("Done and removed")   // OWNER REVIEW
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .task { await load() }
            .refreshable { await load() }
            .confirmationDialog("Empty the history?", isPresented: $confirmEmpty, titleVisibility: .visible) {
                Button("Empty history", role: .destructive) { empty() }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Items removed so far can't be restored afterwards.")   // OWNER REVIEW
            }
    }

    private func load() async {
        do {
            let reply = try await SupabaseManager.shared.fetchItemHistory(listID: list.id)
            entries = reply.entries
            restorable = reply.restorable
            canEmpty = reply.canEmpty
            message = nil
        } catch {
            message = error.localizedDescription
        }
        loaded = true
    }

    private func restore(_ entry: HistoryEntry) {
        guard let id = UUID(uuidString: entry.id) else { return }
        Task {
            do {
                try await engine.restoreHistory([id], in: list)
                entries.removeAll { $0.id == entry.id }
            } catch { message = error.localizedDescription }
        }
    }

    private func empty() {
        Task {
            do {
                try await SupabaseManager.shared.emptyItemHistory(listID: list.id)
                entries = []
                await engine.refreshActivity(listID: list.id)
            } catch { message = error.localizedDescription }
        }
    }
}
