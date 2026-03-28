//
//  ServicesHouseholdSyncService.swift
//  Clearlist
//
//  Syncs local SwiftData HouseholdMember records to the Supabase
//  `household_members` table. This enables collaborators to see each
//  other's household members for split shopping and attribution.
//

import Foundation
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
        case id
        case userId = "user_id"
        case name, emoji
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
    private let decoder: JSONDecoder = {
        let d = JSONDecoder()
        d.dateDecodingStrategy = .iso8601
        return d
    }()

    private init() {}

    // MARK: - Upload Local → Supabase

    /// Push all local HouseholdMembers to Supabase (upsert).
    func syncLocalToRemote(in context: ModelContext) async {
        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId
        else { return }

        let members = (try? context.fetch(FetchDescriptor<HouseholdMember>())) ?? []
        guard !members.isEmpty else { return }

        for member in members {
            let body: [String: Any] = [
                "id": member.id.uuidString,
                "user_id": userId,
                "name": member.name,
                "emoji": member.emoji,
                "color_hex": member.colorHex,
                "is_current_user": member.isCurrentUser,
                "created_at": ISO8601DateFormatter().string(from: member.createdAt)
            ]

            guard let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/household_members"),
                  let bodyData = try? JSONSerialization.data(withJSONObject: body)
            else { continue }

            var request = URLRequest(url: url)
            request.httpMethod = "POST"
            request.httpBody = bodyData
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.setValue("resolution=merge-duplicates", forHTTPHeaderField: "Prefer")

            _ = try? await URLSession.shared.data(for: request)
        }
    }

    // MARK: - Fetch Collaborator's Household

    /// Fetch household members belonging to a specific user (collaborator).
    func fetchHousehold(for userId: String) async -> [RemoteHouseholdMember] {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/household_members?user_id=eq.\(userId)&select=*")
        else { return [] }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        guard let (data, _) = try? await URLSession.shared.data(for: request),
              let members = try? decoder.decode([RemoteHouseholdMember].self, from: data)
        else { return [] }

        return members
    }

    // MARK: - Delete Remote

    /// Remove a household member from Supabase (when deleted locally).
    func deleteRemote(id: UUID) async {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/household_members?id=eq.\(id.uuidString)")
        else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "DELETE"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        _ = try? await URLSession.shared.data(for: request)
    }
}
