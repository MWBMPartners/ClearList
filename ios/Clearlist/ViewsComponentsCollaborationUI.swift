//
//  CollaborationUI.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI

// MARK: - Activity Entry

/// A log entry for collaborator activity on a shared list.
/// Populated by SharedListSyncEngine from Supabase `list_activity` rows
/// (initial fetch + live realtime inserts).
struct ActivityEntry: Identifiable {
    enum Kind {
        case addedItem(emoji: String, name: String)
        case checkedItem(emoji: String, name: String)
        case uncheckedItem(emoji: String, name: String)
        case deletedItem(emoji: String, name: String)
        case claimedItem(emoji: String, name: String)
        case assignedItem(emoji: String, name: String, to: String)
        case unassignedItem(emoji: String, name: String)
        case joined
        case left
        /// A trip admin was added or removed (`admin_added` / `admin_removed`, written by the server); `target` is the member.
        case adminAdded(target: String)
        case adminRemoved(target: String)
        /// Ownership was transferred (`owner_changed`); `target` is the new owner.
        case ownerChanged(target: String)
        /// The owner left and this member took over (`became_owner`, written by the server).
        case becameOwner
        // Item rules and history (docs/groups/DESIGN.md D28; OWNER REVIEW for every phrase below).
        /// A bulk clear: one row for `count` ticked items.
        case cleared(count: Int)
        case restoredItem(emoji: String, name: String)
        case rulesChanged
        /// An admin approved or rejected waiting ticks; `count` is how many.
        case ticksApproved(count: Int)
        case ticksRejected(count: Int)
        case historyEmptied
    }

    let id = UUID()
    let collaboratorName: String
    let kind: Kind
    let timestamp: Date

    var description: String {
        switch kind {
        case .addedItem(let emoji, let name):     return "added \(emoji) \(name)"
        case .checkedItem(let emoji, let name):   return "checked off \(emoji) \(name)"
        case .uncheckedItem(let emoji, let name): return "unchecked \(emoji) \(name)"
        case .deletedItem(let emoji, let name):   return "removed \(emoji) \(name)"
        case .claimedItem(let emoji, let name):   return "is getting \(emoji) \(name)"
        case .assignedItem(let emoji, let name, let person): return "gave \(emoji) \(name) to \(person)"
        case .unassignedItem(let emoji, let name): return "unassigned \(emoji) \(name)"
        case .joined:                             return "joined the list"
        case .left:                               return "left the list"
        case .adminAdded(let target):             return TripAIText.madeAdminPhrase(target)
        case .adminRemoved(let target):           return TripAIText.removedAdminPhrase(target)
        case .ownerChanged(let target):           return TripAIText.madeOwnerPhrase(target)
        case .becameOwner:                        return TripAIText.becameOwnerPhrase
        case .cleared(let count):                 return "cleared \(count) ticked \(count == 1 ? "item" : "items")"
        case .restoredItem(let emoji, let name):  return "restored \(emoji) \(name)"
        case .rulesChanged:                       return "changed the list rules"
        case .ticksApproved(let count):           return "approved \(count) \(count == 1 ? "tick" : "ticks")"
        case .ticksRejected(let count):           return "rejected \(count) \(count == 1 ? "tick" : "ticks")"
        case .historyEmptied:                     return "emptied the history"
        }
    }
}

// MARK: - Activity Feed Sheet

struct ActivityFeedSheet: View {
    let entries: [ActivityEntry]

    @Environment(\.dismiss) private var dismiss

    private var sorted: [ActivityEntry] {
        entries.sorted { $0.timestamp > $1.timestamp }
    }

    var body: some View {
        NavigationStack {
            Group {
                if sorted.isEmpty {
                    emptyState
                } else {
                    feedList
                }
            }
            .navigationTitle("Activity")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    // MARK: Feed List

    private var feedList: some View {
        List(sorted) { entry in
            HStack(alignment: .top, spacing: 10) {
                AvatarCircle(name: entry.collaboratorName,
                             colorHex: Collaborator.avatarColorHex(for: entry.collaboratorName),
                             size: 28)

                // Description + timestamp
                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 0) {
                        Text(entry.collaboratorName)
                            .appFont(size: 14, weight: .semibold)
                        Text(" \(entry.description)")
                            .appFont(size: 14)
                    }
                    Text(entry.timestamp.relativeFormatted)
                        .appFont(size: 12)
                        .foregroundStyle(Theme.current.textTertiary)
                }
            }
            .accessibilityElement(children: .combine)
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
            .listRowInsets(EdgeInsets(top: 6, leading: 16, bottom: 6, trailing: 16))
        }
        .listStyle(.plain)
        .styledList()
        .scrollIndicators(.hidden)
    }

    // MARK: Empty State

    private var emptyState: some View {
        ContentUnavailableView("No Activity Yet", systemImage: "clock.arrow.circlepath",
                               description: Text("Collaborator activity will appear here."))
    }
}
