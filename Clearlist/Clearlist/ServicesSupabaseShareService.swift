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
        case id = "user_id"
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
    private let decoder: JSONDecoder = {
        let d = JSONDecoder()
        d.dateDecodingStrategy = .iso8601
        return d
    }()

    private init() {}

    // MARK: - Share a List

    /// Invite a user to collaborate on a list by their email.
    /// Includes optional message and 7-day expiry.
    func shareList(
        listId: String,
        collaboratorEmail: String,
        role: String = "editor",
        message: String? = nil
    ) async throws {
        let collaboratorId = try await lookupUserByEmail(collaboratorEmail)

        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId,
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_lists")
        else { throw SupabaseError.notAuthenticated }

        let iso = ISO8601DateFormatter()
        let expiry = Calendar.current.date(byAdding: .day, value: 7, to: .now) ?? .now

        var body: [String: Any] = [
            "list_id": listId,
            "owner_id": userId,
            "collaborator_id": collaboratorId,
            "role": role,
            "expires_at": iso.string(from: expiry)
        ]
        if let message, !message.isEmpty {
            body["invite_message"] = message
        }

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
            throw SupabaseError.httpError(statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0, message: "Failed to share list")
        }
    }

    // MARK: - Decline Invitation

    /// Decline a pending invitation. Sets `declined_at` to now.
    func declineInvitation(id: String) async throws {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_lists?id=eq.\(id)")
        else { throw SupabaseError.notAuthenticated }

        let iso = ISO8601DateFormatter()
        let body: [String: Any] = ["declined_at": iso.string(from: .now)]
        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else {
            throw SupabaseError.encodingFailed
        }

        var request = URLRequest(url: url)
        request.httpMethod = "PATCH"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        _ = try await URLSession.shared.data(for: request)
        await fetchPendingInvitations()
    }

    // MARK: - Resend Invitation

    /// Resend a pending invitation — resets expiry to 7 days from now.
    func resendInvitation(id: String) async throws {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_lists?id=eq.\(id)")
        else { throw SupabaseError.notAuthenticated }

        let iso = ISO8601DateFormatter()
        let newExpiry = Calendar.current.date(byAdding: .day, value: 7, to: .now) ?? .now
        let body: [String: Any] = [
            "expires_at": iso.string(from: newExpiry),
            "last_resent_at": iso.string(from: .now),
            "declined_at": NSNull()  // Clear declined state if re-inviting
        ]
        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else {
            throw SupabaseError.encodingFailed
        }

        var request = URLRequest(url: url)
        request.httpMethod = "PATCH"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        _ = try await URLSession.shared.data(for: request)
        await fetchActiveShares()
    }

    // MARK: - Revoke Access

    /// Revoke a collaborator's access (owner removes an accepted share).
    func revokeAccess(id: String) async throws {
        try await removeShare(id: id)
    }

    // MARK: - Update Role

    /// Change a collaborator's role (editor ↔ viewer).
    func updateRole(id: String, newRole: String) async throws {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_lists?id=eq.\(id)")
        else { throw SupabaseError.notAuthenticated }

        let body: [String: Any] = ["role": newRole]
        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else {
            throw SupabaseError.encodingFailed
        }

        var request = URLRequest(url: url)
        request.httpMethod = "PATCH"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        _ = try await URLSession.shared.data(for: request)
        await fetchActiveShares()
    }

    // MARK: - Fetch Pending Invitations Sent (Owner)

    /// Fetch invitations the current user sent that are still pending.
    func fetchSentInvitations() async -> [SharedListInvitation] {
        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId,
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_lists?owner_id=eq.\(userId)&accepted_at=is.null&declined_at=is.null&select=*")
        else { return [] }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        guard let (data, _) = try? await URLSession.shared.data(for: request),
              let invitations = try? decoder.decode([SharedListInvitation].self, from: data)
        else { return [] }

        return invitations.filter { !$0.isExpired }
    }

    // MARK: - Fetch Invitations

    /// Fetch pending invitations for the current user (collaborator side).
    func fetchPendingInvitations() async {
        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId,
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_lists?collaborator_id=eq.\(userId)&accepted_at=is.null&select=*")
        else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        guard let (data, _) = try? await URLSession.shared.data(for: request),
              let invitations = try? decoder.decode([SharedListInvitation].self, from: data)
        else { return }

        pendingInvitations = invitations
    }

    // MARK: - Fetch Active Shares

    /// Fetch all lists shared with or by the current user (accepted invitations).
    func fetchActiveShares() async {
        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId
        else { return }

        // Fetch as collaborator (accepted)
        guard let url1 = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_lists?collaborator_id=eq.\(userId)&accepted_at=not.is.null&select=*")
        else { return }

        var req1 = URLRequest(url: url1)
        req1.httpMethod = "GET"
        req1.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req1.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        // Fetch as owner
        guard let url2 = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_lists?owner_id=eq.\(userId)&select=*")
        else { return }

        var req2 = URLRequest(url: url2)
        req2.httpMethod = "GET"
        req2.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req2.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        async let result1 = URLSession.shared.data(for: req1)
        async let result2 = URLSession.shared.data(for: req2)

        var allShares: [SharedListInvitation] = []

        if let (data1, _) = try? await result1,
           let shares1 = try? decoder.decode([SharedListInvitation].self, from: data1) {
            allShares.append(contentsOf: shares1)
        }
        if let (data2, _) = try? await result2,
           let shares2 = try? decoder.decode([SharedListInvitation].self, from: data2) {
            allShares.append(contentsOf: shares2)
        }

        // Deduplicate by ID
        var seen = Set<String>()
        activeShares = allShares.filter { seen.insert($0.id).inserted }
    }

    // MARK: - Accept Invitation

    /// Accept a pending invitation. Sets `accepted_at` to now.
    func acceptInvitation(id: String) async throws {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_lists?id=eq.\(id)")
        else { throw SupabaseError.notAuthenticated }

        let iso = ISO8601DateFormatter()
        let body: [String: Any] = ["accepted_at": iso.string(from: .now)]
        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else {
            throw SupabaseError.encodingFailed
        }

        var request = URLRequest(url: url)
        request.httpMethod = "PATCH"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        let (_, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw SupabaseError.httpError(statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0, message: "Failed to accept invitation")
        }

        // Refresh lists
        await fetchPendingInvitations()
        await fetchActiveShares()
    }

    // MARK: - Remove Share

    /// Remove a collaborator from a shared list (owner action) or leave a shared list (collaborator action).
    func removeShare(id: String) async throws {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_lists?id=eq.\(id)")
        else { throw SupabaseError.notAuthenticated }

        var request = URLRequest(url: url)
        request.httpMethod = "DELETE"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        let (_, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw SupabaseError.httpError(statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0, message: "Failed to remove share")
        }

        await fetchActiveShares()
    }

    // MARK: - Fetch Shared List Items

    /// Fetch items for a shared list (collaborator reading owner's items).
    func fetchSharedListItems(listId: String) async throws -> [SharedListItem] {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/list_items?list_id=eq.\(listId)&order=sort_order.asc&select=id,list_id,name,emoji,quantity,unit,category,is_checked,sort_order,version,last_modified_by,last_modified_at")
        else { throw SupabaseError.notAuthenticated }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        let (data, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw SupabaseError.httpError(statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0, message: "Failed to fetch shared items")
        }

        return try decoder.decode([SharedListItem].self, from: data)
    }

    // MARK: - Update Shared Item (Collaborator writes)

    /// Toggle check state of a shared list item (editor role required).
    func toggleSharedItem(itemId: String, isChecked: Bool) async throws {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/list_items?id=eq.\(itemId)")
        else { throw SupabaseError.notAuthenticated }

        let body: [String: Any] = ["is_checked": isChecked]
        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else {
            throw SupabaseError.encodingFailed
        }

        var request = URLRequest(url: url)
        request.httpMethod = "PATCH"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        _ = try await URLSession.shared.data(for: request)
    }

    // MARK: - Add Item to Shared List (Editor)

    /// Add a new item to a shared list (editor role).
    func addItemToSharedList(
        listId: String,
        name: String,
        emoji: String,
        quantity: Double = 1,
        unit: String = "each",
        category: String = "other"
    ) async throws {
        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId,
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/list_items")
        else { throw SupabaseError.notAuthenticated }

        let body: [String: Any] = [
            "id": UUID().uuidString,
            "list_id": listId,
            "name": name,
            "emoji": emoji,
            "quantity": quantity,
            "unit": unit,
            "category": category,
            "is_checked": false,
            "sort_order": 0,
            "version": 1,
            "last_modified_by": userId,
            "last_modified_at": ISO8601DateFormatter().string(from: .now)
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
                message: "Failed to add item"
            )
        }

        // Record activity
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
        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId,
              // Only update if version matches (optimistic concurrency)
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/list_items?id=eq.\(itemId)&version=eq.\(currentVersion)")
        else { throw SupabaseError.notAuthenticated }

        let body: [String: Any] = [
            "is_checked": isChecked,
            "version": currentVersion + 1,
            "last_modified_by": userId,
            "last_modified_at": ISO8601DateFormatter().string(from: .now)
        ]

        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else {
            throw SupabaseError.encodingFailed
        }

        var request = URLRequest(url: url)
        request.httpMethod = "PATCH"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("return=headers-only", forHTTPHeaderField: "Prefer")

        let (_, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse else { return false }

        // If no rows were updated, version has changed (conflict)
        let contentRange = http.value(forHTTPHeaderField: "Content-Range")
        let isConflict = contentRange?.contains("0/0") == true || contentRange?.hasPrefix("*/0") == true

        if isConflict {
            return false
        }

        // Record activity
        let action = isChecked ? "check_item" : "uncheck_item"
        await ActivityPersistenceService.shared.record(
            listId: listId,
            action: action,
            itemName: itemName,
            itemId: itemId
        )

        return true
    }

    // MARK: - Fetch Collaborators

    /// Fetch profiles of all collaborators for a given list.
    func fetchCollaborators(for listId: String) async -> [CollaboratorProfile] {
        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId,
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_lists?list_id=eq.\(listId)&select=collaborator_id")
        else { return [] }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        guard let (data, _) = try? await URLSession.shared.data(for: request),
              let rows = try? JSONSerialization.jsonObject(with: data) as? [[String: Any]]
        else { return [] }

        let collaboratorIds = rows.compactMap { $0["collaborator_id"] as? String }
            .filter { $0 != userId }

        var profiles: [CollaboratorProfile] = []
        for collabId in collaboratorIds {
            if let profile = await fetchProfile(userId: collabId) {
                profiles.append(profile)
            }
        }
        return profiles
    }

    // MARK: - Private

    private func lookupUserByEmail(_ email: String) async throws -> String {
        // Use the profiles table to find user by email
        guard let token = try? await supabase.validToken(),
              let encoded = email.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/clearlist_profiles?email=eq.\(encoded)&select=user_id&limit=1")
        else { throw SupabaseError.notAuthenticated }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        let (data, _) = try await URLSession.shared.data(for: request)
        guard let rows = try? JSONSerialization.jsonObject(with: data) as? [[String: Any]],
              let first = rows.first,
              let userId = first["user_id"] as? String
        else { throw SupabaseError.httpError(statusCode: 404, message: "No user found with email \(email)") }

        return userId
    }

    private func fetchProfile(userId: String) async -> CollaboratorProfile? {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/clearlist_profiles?user_id=eq.\(userId)&select=user_id,display_name,email&limit=1")
        else { return nil }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        guard let (data, _) = try? await URLSession.shared.data(for: request),
              let profiles = try? decoder.decode([CollaboratorProfile].self, from: data),
              let profile = profiles.first
        else { return nil }

        return profile
    }
}

