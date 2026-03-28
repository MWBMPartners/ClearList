//
//  ServicesPresenceService.swift
//  Clearlist
//
//  Live shopping presence — tracks who is viewing/shopping a shared list.
//  Uses SupabaseManager REST helpers for all API calls.
//

import Foundation
import Combine

// MARK: - Presence Model

struct ListPresence: Identifiable, Codable {
    let id: String
    let listId: String
    let userId: String
    let displayName: String?
    let status: String
    let lastSeenAt: Date

    var isActive: Bool { abs(lastSeenAt.timeIntervalSinceNow) < 300 }
    var isShopping: Bool { status == "shopping" }

    enum CodingKeys: String, CodingKey {
        case id, status
        case listId = "list_id"
        case userId = "user_id"
        case displayName = "display_name"
        case lastSeenAt = "last_seen_at"
    }
}

// MARK: - Presence Service

@MainActor
final class PresenceService: ObservableObject {

    static let shared = PresenceService()

    @Published var activeUsers: [String: [ListPresence]] = [:]

    private let supabase = SupabaseManager.shared
    private var heartbeatTimer: Timer?

    private init() {}

    func joinList(_ listId: String, displayName: String?) async {
        await upsert(listId: listId, displayName: displayName, status: "viewing")
        startHeartbeat(listId: listId, displayName: displayName)
        await fetchPresence(for: listId)
    }

    func startShopping(listId: String) async {
        await upsert(listId: listId, displayName: nil, status: "shopping")
    }

    func leaveList(_ listId: String) async {
        heartbeatTimer?.invalidate()
        heartbeatTimer = nil
        guard let userId = supabase.currentUserId else { return }
        try? await supabase.delete("shared_list_presence?list_id=eq.\(listId)&user_id=eq.\(userId)")
        activeUsers.removeValue(forKey: listId)
    }

    func fetchPresence(for listId: String) async {
        guard let presences = try? await supabase.get(
            "shared_list_presence?list_id=eq.\(listId)&select=*",
            as: [ListPresence].self
        ) else { return }
        let currentUserId = supabase.currentUserId
        activeUsers[listId] = presences.filter { $0.isActive && $0.userId != currentUserId }
    }

    // MARK: - Private

    private func upsert(listId: String, displayName: String?, status: String) async {
        guard let userId = supabase.currentUserId else { return }
        var body: [String: Any] = [
            "list_id": listId,
            "user_id": userId,
            "status": status,
            "last_seen_at": SupabaseManager.iso8601.string(from: .now)
        ]
        if let displayName { body["display_name"] = displayName }
        try? await supabase.post("shared_list_presence", body: body, upsert: true)
    }

    private func startHeartbeat(listId: String, displayName: String?) {
        heartbeatTimer?.invalidate()
        heartbeatTimer = Timer.scheduledTimer(withTimeInterval: 60, repeats: true) { [weak self] _ in
            Task { @MainActor in
                guard let self else { return }
                await self.upsert(listId: listId, displayName: displayName, status: "viewing")
                await self.fetchPresence(for: listId)
            }
        }
    }
}
