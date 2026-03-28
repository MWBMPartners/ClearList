//
//  ServicesActivityPersistenceService.swift
//  Clearlist
//
//  Persists collaboration activity to Supabase `shared_list_activity`.
//  Uses SupabaseManager REST helpers for all API calls.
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
    let metadata: String?
    let createdAt: Date

    enum CodingKeys: String, CodingKey {
        case id, action, metadata
        case listId = "list_id"
        case userId = "user_id"
        case itemName = "item_name"
        case itemId = "item_id"
        case createdAt = "created_at"
    }

    var actionDescription: String {
        let name = itemName ?? "an item"
        switch action {
        case "add_item":      return "added \(name)"
        case "check_item":    return "checked off \(name)"
        case "uncheck_item":  return "unchecked \(name)"
        case "remove_item":   return "removed \(name)"
        case "edit_item":     return "edited \(name)"
        case "add_comment":   return "commented on \(name)"
        case "update_budget": return "updated budget spending"
        default:              return action.replacingOccurrences(of: "_", with: " ")
        }
    }
}

// MARK: - Activity Persistence Service

@MainActor
final class ActivityPersistenceService {

    static let shared = ActivityPersistenceService()
    private let supabase = SupabaseManager.shared
    private init() {}

    // MARK: - Record

    func record(listId: String, action: String, itemName: String? = nil,
                itemId: String? = nil, metadata: [String: Any]? = nil) async {
        guard let userId = supabase.currentUserId else { return }
        var body: [String: Any] = ["list_id": listId, "user_id": userId, "action": action]
        if let itemName { body["item_name"] = itemName }
        if let itemId { body["item_id"] = itemId }
        if let metadata, let data = try? JSONSerialization.data(withJSONObject: metadata),
           let str = String(data: data, encoding: .utf8) {
            body["metadata"] = str
        }
        try? await supabase.post("shared_list_activity", body: body)
    }

    // MARK: - Fetch

    func fetchActivity(for listId: String, limit: Int = 50) async -> [PersistedActivity] {
        (try? await supabase.get(
            "shared_list_activity?list_id=eq.\(listId)&order=created_at.desc&limit=\(limit)&select=*",
            as: [PersistedActivity].self
        )) ?? []
    }

    func fetchActivitySince(listId: String, since: Date) async -> [PersistedActivity] {
        let iso = SupabaseManager.iso8601.string(from: since)
        guard let encoded = iso.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) else { return [] }
        return (try? await supabase.get(
            "shared_list_activity?list_id=eq.\(listId)&created_at=gt.\(encoded)&order=created_at.desc&select=*",
            as: [PersistedActivity].self
        )) ?? []
    }

    // MARK: - Convenience

    func recordAddItem(listId: String, itemName: String, itemId: String? = nil, emoji: String? = nil) async {
        await record(listId: listId, action: "add_item", itemName: itemName, itemId: itemId,
                     metadata: emoji.map { ["emoji": $0] })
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
        await record(listId: listId, action: "add_comment", itemName: itemName,
                     metadata: ["comment": comment])
    }
}
