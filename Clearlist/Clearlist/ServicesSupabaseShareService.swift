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
    var listName: String?
    var ownerName: String?

    var isAccepted: Bool { acceptedAt != nil }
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

    enum CodingKeys: String, CodingKey {
        case id
        case listId = "list_id"
        case name, emoji, quantity, unit, category
        case isChecked = "is_checked"
        case sortOrder = "sort_order"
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

    /// Invite a user to collaborate on a list by their Supabase user ID.
    /// The collaborator will see the invitation next time they fetch.
    func shareList(
        listId: String,
        collaboratorEmail: String,
        role: String = "editor"
    ) async throws {
        // First, look up the collaborator's user ID by email
        let collaboratorId = try await lookupUserByEmail(collaboratorEmail)

        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId,
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_lists")
        else { throw SupabaseError.notAuthenticated }

        let body: [String: Any] = [
            "list_id": listId,
            "owner_id": userId,
            "collaborator_id": collaboratorId,
            "role": role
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
            throw SupabaseError.httpError(statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0, message: "Failed to share list")
        }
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
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/list_items?list_id=eq.\(listId)&order=sort_order.asc&select=id,list_id,name,emoji,quantity,unit,category,is_checked,sort_order")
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

