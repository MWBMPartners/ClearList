//
//  CollaborationService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//
//  `Collaborator` — the UI model behind ParticipantBar / avatar views,
//  populated from Supabase list_shares membership (SharedListSyncEngine).
//

import Foundation

// MARK: - Collaborator

/// A participant in a shared ClearList.
struct Collaborator: Identifiable {
    let id: String           // Supabase user id
    let name: String
    let isCurrentUser: Bool

    var initial: String { String(name.prefix(1)).uppercased() }
    var avatarColorHex: String { Collaborator.avatarColorHex(for: id) }

    static let avatarPalette = ["#2DD4BF", "#007AFF", "#5856D6", "#AF52DE", "#FF6B6B", "#34C759", "#FF9500"]

    /// Palette colour for a user id — or a display name where only the name is
    /// known (activity feed). The same key gets the same colour on every launch and device.
    static func avatarColorHex(for key: String) -> String {
        avatarPalette[avatarPaletteIndex(forHash: stableHash(key))]
    }

    /// 64-bit FNV-1a over the UTF-8 bytes. Unlike `hashValue`, it isn't reseeded per launch.
    static func stableHash(_ key: String) -> Int {
        var hash: UInt64 = 0xcbf2_9ce4_8422_2325
        for byte in key.utf8 {
            hash = (hash ^ UInt64(byte)) &* 0x0000_0100_0000_01b3
        }
        return Int(truncatingIfNeeded: hash)
    }

    /// Unsigned magnitude is defined even for Int.min, unlike abs(_:).
    static func avatarPaletteIndex(forHash hash: Int) -> Int {
        Int(hash.magnitude % UInt(avatarPalette.count))
    }
}
