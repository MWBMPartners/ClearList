//
//  ServicesHouseholdSyncService.swift
//  Clearlist
//
//  Syncs local HouseholdMember records to Supabase. Uses REST helpers.
//

import Foundation
import Combine
import SwiftData

// MARK: - Remote Household Member

struct RemoteHouseholdMember: Identifiable, Codable {
    let id: String
    let userId: String
    let name: String
    let emoji: String
    let colorHex: String
    let isCurrentUser: Bool
    let createdAt: Date

    enum CodingKeys: String, CodingKey {
        case id, name, emoji
        case userId = "user_id"
        case colorHex = "color_hex"
        case isCurrentUser = "is_current_user"
        case createdAt = "created_at"
    }
}

// MARK: - Household Sync Service

@MainActor
final class HouseholdSyncService {

    static let shared = HouseholdSyncService()
    private let supabase = SupabaseManager.shared
    private init() {}

    func syncLocalToRemote(in context: ModelContext) async {
        guard let userId = supabase.currentUserId else { return }
        let members = (try? context.fetch(FetchDescriptor<HouseholdMember>())) ?? []

        for member in members {
            try? await supabase.post("household_members", body: [
                "id": member.id.uuidString, "user_id": userId,
                "name": member.name, "emoji": member.emoji,
                "color_hex": member.colorHex,
                "is_current_user": member.isCurrentUser,
                "created_at": SupabaseManager.iso8601.string(from: member.createdAt)
            ], upsert: true)
        }
    }

    func fetchHousehold(for userId: String) async -> [RemoteHouseholdMember] {
        (try? await supabase.get(
            "household_members?user_id=eq.\(userId)&select=*",
            as: [RemoteHouseholdMember].self
        )) ?? []
    }

    func deleteRemote(id: UUID) async {
        try? await supabase.delete("household_members?id=eq.\(id.uuidString)")
    }
}
