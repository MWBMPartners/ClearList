//
//  ServicesActivityPersistenceService.swift
//  Clearlist
//
//  Persists collaboration activity to the Supabase `shared_list_activity` table.
//  Records actions like adding, checking, unchecking, removing, and editing items.
//  Also fetches activity history so collaborators can see what changed.
//

import Foundation

// MARK: - Persisted Activity

struct PersistedActivity: Identifiable, Codable {
    let id: String
    let listId: String
    let userId: String
    let action: String
    let itemName: String?
    let itemId: String?
    let metadata: String?      // JSON string — decoded by caller if needed
    let createdAt: Date

    enum CodingKeys: String, CodingKey {
        case id
        case listId = "list_id"
        case userId = "user_id"
        case action
        case itemName = "item_name"
        case itemId = "item_id"
        case metadata
        case createdAt = "created_at"
    }

    /// Human-readable description for the activity feed.
    var actionDescription: String {
        switch action {
        case "add_item":     return "added \(itemName ?? "an item")"
        case "check_item":   return "checked off \(itemName ?? "an item")"
        case "uncheck_item": return "unchecked \(itemName ?? "an item")"
        case "remove_item":  return "removed \(itemName ?? "an item")"
        case "edit_item":    return "edited \(itemName ?? "an item")"
        case "add_comment":  return "commented on \(itemName ?? "an item")"
        case "update_budget": return "updated budget spending"
        default:             return action.replacingOccurrences(of: "_", with: " ")
        }
    }
}

// MARK: - Activity Persistence Service

@MainActor
final class ActivityPersistenceService {

    static let shared = ActivityPersistenceService()

    private let supabase = SupabaseManager.shared
    private let decoder: JSONDecoder = {
        let d = JSONDecoder()
        d.dateDecodingStrategy = .iso8601
        return d
    }()

    private init() {}

    // MARK: - Record Activity

    /// Record an activity event to Supabase.
    func record(
        listId: String,
        action: String,
        itemName: String? = nil,
        itemId: String? = nil,
        metadata: [String: Any]? = nil
    ) async {
        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId,
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_list_activity")
        else { return }

        var body: [String: Any] = [
            "list_id": listId,
            "user_id": userId,
            "action": action
        ]
        if let itemName { body["item_name"] = itemName }
        if let itemId { body["item_id"] = itemId }
        if let metadata,
           let metaData = try? JSONSerialization.data(withJSONObject: metadata),
           let metaString = String(data: metaData, encoding: .utf8) {
            body["metadata"] = metaString
        }

        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("return=minimal", forHTTPHeaderField: "Prefer")

        _ = try? await URLSession.shared.data(for: request)
    }

    // MARK: - Fetch Activity

    /// Fetch recent activity for a shared list (last 50 entries).
    func fetchActivity(for listId: String, limit: Int = 50) async -> [PersistedActivity] {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_list_activity?list_id=eq.\(listId)&order=created_at.desc&limit=\(limit)&select=*")
        else { return [] }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        guard let (data, _) = try? await URLSession.shared.data(for: request),
              let activities = try? decoder.decode([PersistedActivity].self, from: data)
        else { return [] }

        return activities
    }

    /// Fetch activity since a given date (for incremental sync).
    func fetchActivitySince(listId: String, since: Date) async -> [PersistedActivity] {
        let iso = ISO8601DateFormatter().string(from: since)
        guard let token = try? await supabase.validToken(),
              let encoded = iso.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_list_activity?list_id=eq.\(listId)&created_at=gt.\(encoded)&order=created_at.desc&select=*")
        else { return [] }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        guard let (data, _) = try? await URLSession.shared.data(for: request),
              let activities = try? decoder.decode([PersistedActivity].self, from: data)
        else { return [] }

        return activities
    }

    // MARK: - Convenience

    func recordAddItem(listId: String, itemName: String, itemId: String? = nil, emoji: String? = nil) async {
        await record(
            listId: listId,
            action: "add_item",
            itemName: itemName,
            itemId: itemId,
            metadata: emoji.map { ["emoji": $0] }
        )
    }

    func recordCheckItem(listId: String, itemName: String, itemId: String? = nil) async {
        await record(listId: listId, action: "check_item", itemName: itemName, itemId: itemId)
    }

    func recordUncheckItem(listId: String, itemName: String, itemId: String? = nil) async {
        await record(listId: listId, action: "uncheck_item", itemName: itemName, itemId: itemId)
    }

    func recordRemoveItem(listId: String, itemName: String, itemId: String? = nil) async {
        await record(listId: listId, action: "remove_item", itemName: itemName, itemId: itemId)
    }

    func recordComment(listId: String, itemName: String, comment: String) async {
        await record(
            listId: listId,
            action: "add_comment",
            itemName: itemName,
            metadata: ["comment": comment]
        )
    }
}
