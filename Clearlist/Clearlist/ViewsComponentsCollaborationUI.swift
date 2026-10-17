//
//  CollaborationUI.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI

// MARK: - Participant Bar

/// Thin bar shown below the navigation bar when a list is shared.
/// Displays overlapping collaborator avatars and a "Shared with..." label.
/// Tapping opens the share / manage participants sheet.
struct ParticipantBar: View {
    let participants: [Collaborator]
    let accentColor: Color
    let onTap: () -> Void

    var body: some View {
        Button(action: onTap) {
            HStack(spacing: 8) {
                CollaboratorAvatarsView(participants: participants, avatarSize: 22)

                Text(shareLabel)
                    .font(.system(size: 13))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)

                Spacer()

                Image(systemName: "chevron.right")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(.tertiary)
                    .accessibilityHidden(true)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            .glassPanel(0, tint: accentColor.opacity(0.12))
        }
        .buttonStyle(.plain)
    }

    private var shareLabel: String {
        let others = participants.filter { !$0.isCurrentUser }
        switch others.count {
        case 0:  return "Shared"
        case 1:  return "Shared with \(others[0].name)"
        case 2:  return "Shared with \(others[0].name) and \(others[1].name)"
        default: return "Shared with \(others[0].name) and \(others.count - 1) others"
        }
    }
}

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
                    Button("Done") { dismiss() }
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
                            .font(.system(size: 14, weight: .semibold))
                        Text(" \(entry.description)")
                            .font(.system(size: 14))
                    }
                    Text(entry.timestamp.relativeFormatted)
                        .font(.system(size: 12))
                        .foregroundStyle(.tertiary)
                }
            }
            .accessibilityElement(children: .combine)
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
            .listRowInsets(EdgeInsets(top: 6, leading: 16, bottom: 6, trailing: 16))
        }
        .listStyle(.plain)
        .scrollIndicators(.hidden)
    }

    // MARK: Empty State

    private var emptyState: some View {
        VStack(spacing: 12) {
            Image(systemName: "clock.arrow.circlepath")
                .font(.system(size: 44))
                .foregroundStyle(.tertiary)
                .accessibilityHidden(true)
            Text("No activity yet")
                .font(.system(size: 17, weight: .semibold))
            Text("Collaborator activity will appear here")
                .font(.system(size: 15))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
