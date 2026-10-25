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
        }
    }
}

// MARK: - Activity Feed Sheet

struct ActivityFeedSheet: View {
    let entries: [ActivityEntry]
    let accentColor: Color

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
                            .font(.app(size: 14, weight: .semibold))
                        Text(" \(entry.description)")
                            .font(.app(size: 14))
                    }
                    Text(entry.timestamp.relativeFormatted)
                        .font(.app(size: 12))
                        .foregroundStyle(.tertiary)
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
        VStack(spacing: 12) {
            Image(systemName: "clock.arrow.circlepath")
                .font(.app(size: 44))
                .foregroundStyle(.tertiary)
                .accessibilityHidden(true)
            Text("No activity yet")
                .font(.app(size: 17, weight: .semibold))
            Text("Collaborator activity will appear here")
                .font(.app(size: 15))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
