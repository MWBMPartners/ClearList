//
//  CollaborationService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//
//  LEGACY — CloudKit CKShare path, superseded by Supabase cooperative lists
//  (SharedListSyncEngine: full bidirectional sync, presence, roles, activity).
//
//  This file retains only what's still referenced:
//    • `Collaborator` — the UI model behind ParticipantBar / avatar views
//      (now populated from Supabase list_shares membership).
//    • `CollaborationService.accept(shareMetadata:)` — drains any CKShare
//      invitations still in flight from builds prior to Session 13
//      (ClearlistApp's AppDelegate hook).
//
//  The CKShare creation flow (shareOrFetch / participants /
//  UICloudSharingController) was removed in Session 16 — the share button
//  opens ShareListSheet instead.
//

import CloudKit
import SwiftUI

// MARK: - Collaborator

/// A participant in a shared ClearList.
struct Collaborator: Identifiable {
    let id: String           // Supabase user id (formerly CKShare participant record name)
    let name: String
    let isCurrentUser: Bool

    var initial: String { String(name.prefix(1)).uppercased() }

    // Consistent avatar color within this process (Swift hashes are randomized).
    static let avatarPalette = ["#2DD4BF", "#007AFF", "#5856D6", "#AF52DE", "#FF6B6B", "#34C759", "#FF9500"]
    var avatarColorHex: String {
        Collaborator.avatarPalette[Collaborator.avatarPaletteIndex(forHash: id.hashValue)]
    }

    /// Color from a display name — used in activity feed where only the name is known.
    static func avatarColorHex(for name: String) -> String {
        avatarPalette[avatarPaletteIndex(forHash: name.hashValue)]
    }

    /// Unsigned magnitude is defined even for Int.min, unlike abs(_:).
    static func avatarPaletteIndex(forHash hash: Int) -> Int {
        Int(hash.magnitude % UInt(avatarPalette.count))
    }
}

#if canImport(UIKit)
extension Collaborator {
    init?(participant: CKShare.Participant) {
        guard let recordID = participant.userIdentity.userRecordID else { return nil }
        self.id = recordID.recordName
        let components = participant.userIdentity.nameComponents
        self.name = components.map { PersonNameComponentsFormatter().string(from: $0) } ?? "Collaborator"
        self.isCurrentUser = participant.role == .owner
    }
}
#endif

// MARK: - CollaborationService (legacy invite acceptance only)

actor CollaborationService {
    static let shared = CollaborationService()

    // Computed to avoid calling CKContainer.default() at actor init time,
    // which can crash before the CloudKit subsystem is ready.
    private var container: CKContainer { .default() }

    /// Called from ClearlistApp's AppDelegate when the OS delivers a
    /// CKShare.Metadata (legacy invitations from pre-Session-13 builds).
    #if canImport(UIKit)
    func accept(shareMetadata: CKShare.Metadata) async throws {
        try await container.accept(shareMetadata)
    }
    #endif
}
