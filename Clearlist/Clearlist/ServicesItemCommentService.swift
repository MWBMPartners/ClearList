//
//  ServicesItemCommentService.swift
//  Clearlist
//
//  Per-item comments on shared lists — "get the organic one", "any brand is fine".
//  Stores comments in the Supabase `shared_item_comments` table.
//

import Foundation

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
        case id
        case listId = "list_id"
        case itemId = "item_id"
        case userId = "user_id"
        case displayName = "display_name"
        case comment
        case createdAt = "created_at"
    }
}

// MARK: - Item Comment Service

@MainActor
final class ItemCommentService {

    static let shared = ItemCommentService()

    private let supabase = SupabaseManager.shared
    private let decoder: JSONDecoder = {
        let d = JSONDecoder()
        d.dateDecodingStrategy = .iso8601
        return d
    }()

    private init() {}

    // MARK: - Add Comment

    /// Add a comment to a specific item on a shared list.
    func addComment(
        listId: String,
        itemId: String,
        comment: String,
        displayName: String?
    ) async throws {
        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId,
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_item_comments")
        else { throw SupabaseError.notAuthenticated }

        let body: [String: Any] = [
            "list_id": listId,
            "item_id": itemId,
            "user_id": userId,
            "display_name": displayName ?? "You",
            "comment": comment
        ]
        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else {
            throw SupabaseError.encodingFailed
        }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("return=minimal", forHTTPHeaderField: "Prefer")

        let (_, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw SupabaseError.httpError(
                statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0,
                message: "Failed to add comment"
            )
        }
    }

    // MARK: - Fetch Comments

    /// Fetch all comments for a specific item.
    func fetchComments(for itemId: String) async -> [ItemComment] {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_item_comments?item_id=eq.\(itemId)&order=created_at.asc&select=*")
        else { return [] }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        guard let (data, _) = try? await URLSession.shared.data(for: request),
              let comments = try? decoder.decode([ItemComment].self, from: data)
        else { return [] }

        return comments
    }

    /// Fetch all comments for all items in a list.
    func fetchAllComments(for listId: String) async -> [String: [ItemComment]] {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_item_comments?list_id=eq.\(listId)&order=created_at.asc&select=*")
        else { return [:] }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        guard let (data, _) = try? await URLSession.shared.data(for: request),
              let comments = try? decoder.decode([ItemComment].self, from: data)
        else { return [:] }

        return Dictionary(grouping: comments, by: \.itemId)
    }

    // MARK: - Delete Comment

    /// Delete a comment (only the author can delete their own).
    func deleteComment(id: String) async throws {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_item_comments?id=eq.\(id)")
        else { throw SupabaseError.notAuthenticated }

        var request = URLRequest(url: url)
        request.httpMethod = "DELETE"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        _ = try await URLSession.shared.data(for: request)
    }
}
