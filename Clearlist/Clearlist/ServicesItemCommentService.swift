//
//  ServicesItemCommentService.swift
//  Clearlist
//
//  Per-item comments on shared lists. Uses SupabaseManager REST helpers.
//

import Foundation
import Combine

// MARK: - Item Comment Model

struct ItemComment: Identifiable, Codable {
    let id: String
    let listId: String
    let itemId: String
    let userId: String
    let displayName: String?
    let comment: String
    let createdAt: Date

    enum CodingKeys: String, CodingKey {
        case id, comment
        case listId = "list_id"
        case itemId = "item_id"
        case userId = "user_id"
        case displayName = "display_name"
        case createdAt = "created_at"
    }
}

// MARK: - Item Comment Service

@MainActor
final class ItemCommentService {

    static let shared = ItemCommentService()
    private let supabase = SupabaseManager.shared
    private init() {}

    func addComment(listId: String, itemId: String, comment: String, displayName: String?) async throws {
        guard let userId = supabase.currentUserId else { throw SupabaseError.notAuthenticated }
        try await supabase.post("shared_item_comments", body: [
            "list_id": listId, "item_id": itemId, "user_id": userId,
            "display_name": displayName ?? "You", "comment": comment
        ])
    }

    func fetchComments(for itemId: String) async -> [ItemComment] {
        (try? await supabase.get(
            "shared_item_comments?item_id=eq.\(itemId)&order=created_at.asc&select=*",
            as: [ItemComment].self
        )) ?? []
    }

    func fetchAllComments(for listId: String) async -> [String: [ItemComment]] {
        let comments: [ItemComment] = (try? await supabase.get(
            "shared_item_comments?list_id=eq.\(listId)&order=created_at.asc&select=*",
            as: [ItemComment].self
        )) ?? []
        return Dictionary(grouping: comments, by: \.itemId)
    }

    func deleteComment(id: String) async throws {
        try await supabase.delete("shared_item_comments?id=eq.\(id)")
    }
}
