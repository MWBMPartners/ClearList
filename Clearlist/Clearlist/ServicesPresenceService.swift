//
//  ServicesPresenceService.swift
//  Clearlist
//
//  Manages live shopping presence — tracks which users are currently viewing
//  or actively shopping a shared list. Broadcasts presence via Supabase
//  so collaborators see "Sarah is shopping now" in real-time.
//
//  Lifecycle:
//    1. User opens a shared list → upsert presence row (status: viewing)
//    2. User starts checking items → update status to "shopping"
//    3. User leaves the list → delete presence row
//    4. Heartbeat every 60s keeps last_seen_at fresh
//    5. Stale rows (>5 min) are considered disconnected by readers
//

import Foundation
import Combine

// MARK: - Presence Models

struct ListPresence: Identifiable, Codable {
    let id: String
    let listId: String
    let userId: String
    let displayName: String?
    let status: String          // "viewing" or "shopping"
    let lastSeenAt: Date

    var isActive: Bool {
        abs(lastSeenAt.timeIntervalSinceNow) < 300  // 5 minutes
    }

    var isShopping: Bool { status == "shopping" }

    enum CodingKeys: String, CodingKey {
        case id
        case listId = "list_id"
        case userId = "user_id"
        case displayName = "display_name"
        case status
        case lastSeenAt = "last_seen_at"
    }
}

// MARK: - Presence Service

@MainActor
final class PresenceService: ObservableObject {

    static let shared = PresenceService()

    @Published var activeUsers: [String: [ListPresence]] = [:]  // listId → users

    private let supabase = SupabaseManager.shared
    private var heartbeatTimer: Timer?
    private var currentListId: String?
    private let decoder: JSONDecoder = {
        let d = JSONDecoder()
        d.dateDecodingStrategy = .iso8601
        return d
    }()

    private init() {}

    // MARK: - Join / Leave

    /// Signal that the current user has opened a shared list.
    func joinList(_ listId: String, displayName: String?) async {
        currentListId = listId

        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId
        else { return }

        let body: [String: Any] = [
            "list_id": listId,
            "user_id": userId,
            "display_name": displayName ?? "You",
            "status": "viewing",
            "last_seen_at": ISO8601DateFormatter().string(from: .now)
        ]

        await upsertPresence(body: body, token: token)
        startHeartbeat(listId: listId, displayName: displayName)
        await fetchPresence(for: listId)
    }

    /// Signal that the user is actively checking off items (shopping).
    func startShopping(listId: String) async {
        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId
        else { return }

        let body: [String: Any] = [
            "list_id": listId,
            "user_id": userId,
            "status": "shopping",
            "last_seen_at": ISO8601DateFormatter().string(from: .now)
        ]

        await upsertPresence(body: body, token: token)
    }

    /// Signal that the user has left the shared list view.
    func leaveList(_ listId: String) async {
        heartbeatTimer?.invalidate()
        heartbeatTimer = nil
        currentListId = nil

        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId,
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_list_presence?list_id=eq.\(listId)&user_id=eq.\(userId)")
        else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "DELETE"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        _ = try? await URLSession.shared.data(for: request)
        activeUsers.removeValue(forKey: listId)
    }

    // MARK: - Fetch Presence

    /// Fetch all active users for a list.
    func fetchPresence(for listId: String) async {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_list_presence?list_id=eq.\(listId)&select=*")
        else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        guard let (data, _) = try? await URLSession.shared.data(for: request),
              let presences = try? decoder.decode([ListPresence].self, from: data)
        else { return }

        // Filter out stale entries and exclude current user
        let currentUserId = supabase.currentUserId
        activeUsers[listId] = presences.filter { $0.isActive && $0.userId != currentUserId }
    }

    // MARK: - Private

    private func upsertPresence(body: [String: Any], token: String) async {
        guard let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_list_presence"),
              let bodyData = try? JSONSerialization.data(withJSONObject: body)
        else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        // Upsert on (list_id, user_id) unique constraint
        request.setValue("resolution=merge-duplicates", forHTTPHeaderField: "Prefer")

        _ = try? await URLSession.shared.data(for: request)
    }

    private func startHeartbeat(listId: String, displayName: String?) {
        heartbeatTimer?.invalidate()
        heartbeatTimer = Timer.scheduledTimer(withTimeInterval: 60, repeats: true) { [weak self] _ in
            Task { @MainActor in
                guard let self,
                      let token = try? await self.supabase.validToken(),
                      let userId = self.supabase.currentUserId
                else { return }

                let body: [String: Any] = [
                    "list_id": listId,
                    "user_id": userId,
                    "display_name": displayName ?? "You",
                    "last_seen_at": ISO8601DateFormatter().string(from: .now)
                ]
                await self.upsertPresence(body: body, token: token)
                await self.fetchPresence(for: listId)
            }
        }
    }
}
