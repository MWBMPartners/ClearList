//
//  ServicesSupabaseShareService.swift
//  Clearlist
//
//  Supabase-native list sharing — Phase 2 collaboration that works cross-platform.
//  Uses the existing `shared_lists` table and RLS policies from the DB schema.
//
//  Flow:
//    1. Owner shares a list → creates a `shared_lists` row with collaborator email
//    2. Collaborator signs in → sees pending invitations → accepts
//    3. Both parties see real-time list items via Supabase REST polling
//
//  This supplements CloudKit sharing (Phase 1) by enabling sharing with
//  non-Apple users via Supabase auth.
//

import Foundation
import Combine

// MARK: - Models

struct SharedListInvitation: Identifiable, Codable {
    let id: String
    let listId: String
    let ownerId: String
    let collaboratorId: String
    let role: String
    let invitedAt: Date
    let acceptedAt: Date?
    let declinedAt: Date?
    let expiresAt: Date?
    let inviteMessage: String?
    let lastResentAt: Date?
    var listName: String?
    var ownerName: String?

    var isAccepted: Bool { acceptedAt != nil }
    var isDeclined: Bool { declinedAt != nil }
    var isExpired: Bool {
        guard let exp = expiresAt else { return false }
        return exp < Date()
    }
    var isPending: Bool { acceptedAt == nil && declinedAt == nil && !isExpired }
    var isEditor: Bool { role == "editor" }
    var isViewer: Bool { role == "viewer" }

    enum CodingKeys: String, CodingKey {
        case id
        case listId = "list_id"
        case ownerId = "owner_id"
        case collaboratorId = "collaborator_id"
        case role
        case invitedAt = "invited_at"
        case acceptedAt = "accepted_at"
        case declinedAt = "declined_at"
        case expiresAt = "expires_at"
        case inviteMessage = "invite_message"
        case lastResentAt = "last_resent_at"
    }
}

struct SharedListItem: Identifiable, Codable {
    let id: String
    let listId: String
    let name: String
    let emoji: String
    let quantity: Double
    let unit: String
    let category: String
    let isChecked: Bool
    let sortOrder: Int
    let version: Int?
    let lastModifiedBy: String?
    let lastModifiedAt: Date?

    enum CodingKeys: String, CodingKey {
        case id
        case listId = "list_id"
        case name, emoji, quantity, unit, category
        case isChecked = "is_checked"
        case sortOrder = "sort_order"
        case version
        case lastModifiedBy = "last_modified_by"
        case lastModifiedAt = "last_modified_at"
    }
}

struct CollaboratorProfile: Identifiable, Codable {
    let id: String
    let displayName: String?
    let email: String?

    var nameOrEmail: String {
        displayName ?? email ?? "Unknown"
    }

    enum CodingKeys: String, CodingKey {
        case id
        case displayName = "display_name"
        case email
    }
}

// MARK: - Supabase Share Service

@MainActor
final class SupabaseShareService: ObservableObject {

    static let shared = SupabaseShareService()

    @Published var pendingInvitations: [SharedListInvitation] = []
    @Published var activeShares: [SharedListInvitation] = []
    @Published var isLoading = false

    private let supabase = SupabaseManager.shared

    private init() {}

    // MARK: - Share a List

    /// Invite a user to collaborate on a list by their email.
    /// Includes optional message and 7-day expiry.
    func shareList(
        listId: String,
        collaboratorEmail: String,
        role: String = "editor",
        message: String? = nil,
        listName: String? = nil,
        listEmoji: String? = nil
    ) async throws {
        let collaboratorId = try await lookupUserByEmail(collaboratorEmail)
        guard let userId = supabase.currentUserId else { throw SupabaseError.notAuthenticated }

        // Ensure the list exists in Supabase (FK on shared_lists requires it)
        try await supabase.post("grocery_lists", body: [
            "id": listId,
            "user_id": userId,
            "name": listName ?? "Shared List",
            "emoji": listEmoji ?? "📝"
        ], upsert: true)

        let expiry = Calendar.current.date(byAdding: .day, value: 7, to: .now) ?? .now

        var body: [String: Any] = [
            "list_id": listId, "owner_id": userId,
            "collaborator_id": collaboratorId, "role": role,
            "expires_at": SupabaseManager.iso8601.string(from: expiry)
        ]
        if let message, !message.isEmpty { body["invite_message"] = message }
        try await supabase.post("shared_lists", body: body, upsert: true)
    }

    // MARK: - Share via Link

    /// Ensures the list exists in Supabase and returns a deep link URL for sharing.
    /// The recipient opens the link, which triggers `acceptShareLink` on their device.
    func createShareLink(
        listId: String,
        listName: String,
        listEmoji: String
    ) async throws -> URL {
        guard let userId = supabase.currentUserId else { throw SupabaseError.notAuthenticated }

        // Ensure the list exists in Supabase (FK on shared_lists requires it)
        try await supabase.post("grocery_lists", body: [
            "id": listId,
            "user_id": userId,
            "name": listName,
            "emoji": listEmoji
        ], upsert: true)

        guard let url = URL(string: "clearlist://share?listId=\(listId)&ownerId=\(userId)") else {
            throw SupabaseError.encodingFailed
        }
        return url
    }

    /// Result of accepting a share link — includes list metadata so the caller
    /// can hydrate the local SwiftData store.
    struct AcceptedShareInfo {
        let listId: String
        let listName: String
        let listEmoji: String
        let listColorHex: String
    }

    /// Called when the recipient opens a share link. Creates a `shared_lists` row
    /// making the current user a collaborator on the list, then fetches the list
    /// metadata so the caller can mirror it into local SwiftData.
    func acceptShareLink(listId: String, ownerId: String) async throws -> AcceptedShareInfo {
        guard let userId = supabase.currentUserId else { throw SupabaseError.notAuthenticated }

        // Don't add yourself as a collaborator on your own list
        guard ownerId != userId else {
            throw SupabaseError.httpError(statusCode: 400, message: "You can't join your own list.")
        }

        let now = SupabaseManager.iso8601.string(from: .now)

        // Try to insert first
        var insertSucceeded = false
        do {
            try await supabase.post("shared_lists", body: [
                "list_id": listId,
                "owner_id": ownerId,
                "collaborator_id": userId,
                "role": "editor",
                "accepted_at": now
            ])
            insertSucceeded = true
            print("[ShareLink] INSERT succeeded for list \(listId)")
        } catch {
            print("[ShareLink] INSERT failed: \(error.localizedDescription) — trying PATCH")
        }

        // If INSERT failed (most likely 409 conflict — row already exists),
        // PATCH the existing row to set accepted_at. Verify rows were actually
        // updated by checking Content-Range — otherwise RLS blocked us.
        if !insertSucceeded {
            let http = try await supabase.patchReturningResponse(
                "shared_lists?list_id=eq.\(listId)&collaborator_id=eq.\(userId)",
                body: ["accepted_at": now, "declined_at": NSNull()],
                prefer: "return=headers-only"
            )
            let contentRange = http.value(forHTTPHeaderField: "Content-Range") ?? ""
            print("[ShareLink] PATCH Content-Range: \(contentRange)")
            if contentRange.contains("0/0") || contentRange.hasPrefix("*/0") {
                throw SupabaseError.httpError(
                    statusCode: 403,
                    message: "Could not join — the database blocked the join. Check RLS policy on shared_lists allows INSERT where collaborator_id = auth.uid()."
                )
            }
        }

        // Fetch list metadata so the caller can hydrate local SwiftData
        struct RemoteList: Decodable {
            let id: String
            let name: String
            let emoji: String
            let accent_color_hex: String?
        }
        let lists = try await supabase.get(
            "grocery_lists?id=eq.\(listId)&select=id,name,emoji,accent_color_hex&limit=1",
            as: [RemoteList].self
        )
        guard let remote = lists.first else {
            throw SupabaseError.httpError(statusCode: 404, message: "Joined the list, but couldn't load it. Open the app again to see it.")
        }
        return AcceptedShareInfo(
            listId: remote.id,
            listName: remote.name,
            listEmoji: remote.emoji,
            listColorHex: remote.accent_color_hex ?? "#34C759"
        )
    }

    // MARK: - Decline Invitation

    /// Decline a pending invitation. Sets `declined_at` to now.
    func declineInvitation(id: String) async throws {
        try await supabase.patch("shared_lists?id=eq.\(id)", body: [
            "declined_at": SupabaseManager.iso8601.string(from: .now)
        ])
        await fetchPendingInvitations()
    }

    func resendInvitation(id: String) async throws {
        let newExpiry = Calendar.current.date(byAdding: .day, value: 7, to: .now) ?? .now
        try await supabase.patch("shared_lists?id=eq.\(id)", body: [
            "expires_at": SupabaseManager.iso8601.string(from: newExpiry),
            "last_resent_at": SupabaseManager.iso8601.string(from: .now),
            "declined_at": NSNull()
        ])
        await fetchActiveShares()
    }

    func revokeAccess(id: String) async throws {
        try await removeShare(id: id)
    }

    func updateRole(id: String, newRole: String) async throws {
        try await supabase.patch("shared_lists?id=eq.\(id)", body: ["role": newRole])
        await fetchActiveShares()
    }

    func fetchSentInvitations() async -> [SharedListInvitation] {
        guard let userId = supabase.currentUserId else { return [] }
        let invitations: [SharedListInvitation] = (try? await supabase.get(
            "shared_lists?owner_id=eq.\(userId)&accepted_at=is.null&declined_at=is.null&select=*",
            as: [SharedListInvitation].self
        )) ?? []
        return invitations.filter { !$0.isExpired }
    }

    // MARK: - Fetch Invitations

    func fetchPendingInvitations() async {
        guard let userId = supabase.currentUserId else { return }
        pendingInvitations = (try? await supabase.get(
            "shared_lists?collaborator_id=eq.\(userId)&accepted_at=is.null&select=*",
            as: [SharedListInvitation].self
        )) ?? []
    }

    func fetchActiveShares() async {
        guard let userId = supabase.currentUserId else { return }

        async let asCollaborator: [SharedListInvitation]? = try? supabase.get(
            "shared_lists?collaborator_id=eq.\(userId)&accepted_at=not.is.null&select=*",
            as: [SharedListInvitation].self
        )
        async let asOwner: [SharedListInvitation]? = try? supabase.get(
            "shared_lists?owner_id=eq.\(userId)&select=*",
            as: [SharedListInvitation].self
        )

        let all = (await asCollaborator ?? []) + (await asOwner ?? [])
        var seen = Set<String>()
        activeShares = all.filter { seen.insert($0.id).inserted }
    }

    func acceptInvitation(id: String) async throws {
        try await supabase.patch("shared_lists?id=eq.\(id)", body: [
            "accepted_at": SupabaseManager.iso8601.string(from: .now)
        ])
        await fetchPendingInvitations()
        await fetchActiveShares()
    }

    func removeShare(id: String) async throws {
        try await supabase.delete("shared_lists?id=eq.\(id)")
        await fetchActiveShares()
    }

    func fetchSharedListItems(listId: String) async throws -> [SharedListItem] {
        try await supabase.get(
            "list_items?list_id=eq.\(listId)&order=sort_order.asc&select=id,list_id,name,emoji,quantity,unit,category,is_checked,sort_order,version,last_modified_by,last_modified_at",
            as: [SharedListItem].self
        )
    }

    func toggleSharedItem(itemId: String, isChecked: Bool) async throws {
        try await supabase.patch("list_items?id=eq.\(itemId)", body: ["is_checked": isChecked])
    }

    func addItemToSharedList(
        listId: String, name: String, emoji: String,
        quantity: Double = 1, unit: String = "each", category: String = "other"
    ) async throws {
        guard let userId = supabase.currentUserId else { throw SupabaseError.notAuthenticated }
        try await supabase.post("list_items", body: [
            "id": UUID().uuidString, "list_id": listId,
            "name": name, "emoji": emoji, "quantity": quantity,
            "unit": unit, "category": category,
            "is_checked": false, "sort_order": 0, "version": 1,
            "last_modified_by": userId,
            "last_modified_at": SupabaseManager.iso8601.string(from: .now)
        ])
        await ActivityPersistenceService.shared.recordAddItem(
            listId: listId, itemName: name, emoji: emoji
        )
    }

    // MARK: - Toggle With Conflict Resolution

    /// Toggle check state with optimistic concurrency — includes version check.
    /// Returns true if successful, false if a conflict was detected.
    @discardableResult
    func toggleSharedItemWithVersion(
        itemId: String,
        isChecked: Bool,
        currentVersion: Int,
        listId: String,
        itemName: String
    ) async throws -> Bool {
        guard let userId = supabase.currentUserId else { throw SupabaseError.notAuthenticated }

        let http = try await supabase.patchReturningResponse(
            "list_items?id=eq.\(itemId)&version=eq.\(currentVersion)",
            body: [
                "is_checked": isChecked,
                "version": currentVersion + 1,
                "last_modified_by": userId,
                "last_modified_at": SupabaseManager.iso8601.string(from: .now)
            ],
            prefer: "return=headers-only"
        )

        // If no rows were updated, version has changed (conflict)
        let contentRange = http.value(forHTTPHeaderField: "Content-Range")
        let isConflict = contentRange?.contains("0/0") == true || contentRange?.hasPrefix("*/0") == true
        guard !isConflict else { return false }

        let action = isChecked ? "check_item" : "uncheck_item"
        await ActivityPersistenceService.shared.record(
            listId: listId, action: action, itemName: itemName, itemId: itemId
        )
        return true
    }

    // MARK: - Fetch Collaborators

    func fetchCollaborators(for listId: String) async -> [CollaboratorProfile] {
        guard let userId = supabase.currentUserId else { return [] }

        struct CollabRow: Decodable { let collaborator_id: String }
        let rows: [CollabRow] = (try? await supabase.get(
            "shared_lists?list_id=eq.\(listId)&select=collaborator_id",
            as: [CollabRow].self
        )) ?? []

        let ids = rows.map(\.collaborator_id).filter { $0 != userId }
        var profiles: [CollaboratorProfile] = []
        for collabId in ids {
            if let profile = await fetchProfile(userId: collabId) {
                profiles.append(profile)
            }
        }
        return profiles
    }

    // MARK: - Private Helpers

    private func lookupUserByEmail(_ email: String) async throws -> String {
        guard let encoded = email.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed)
        else { throw SupabaseError.encodingFailed }

        struct Row: Decodable { let id: String }
        let rows = try await supabase.get(
            "clearlist_profiles?email=eq.\(encoded)&select=id&limit=1",
            as: [Row].self
        )
        guard let first = rows.first else {
            throw SupabaseError.httpError(statusCode: 404, message: "No user found with that email. They need to sign in to Clearlist first.")
        }
        return first.id
    }

    private func fetchProfile(userId: String) async -> CollaboratorProfile? {
        let profiles: [CollaboratorProfile]? = try? await supabase.get(
            "clearlist_profiles?id=eq.\(userId)&select=id,display_name,email&limit=1",
            as: [CollaboratorProfile].self
        )
        return profiles?.first
    }
}

