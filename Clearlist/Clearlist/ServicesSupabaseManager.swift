//
//  ServicesSupabaseManager.swift
//  Clearlist
//
//  Created by Xavi Manasse on 26/03/2026.
//
//  Centralises all Supabase communication: auth, list sync, the receipt-parsing
//  Edge Function, and recipe import by share code.
//
//  ARCHITECTURE
//  ─────────────
//  Supabase is additive to CloudKit — it is NOT a replacement.
//
//    CloudKit (.automatic)  → real-time device sync (iPhone ↔ iPad ↔ Mac ↔ Watch)
//    Supabase               → AI proxy, receipt backup, analytics, recipes, web
//
//  When a user authenticates with Supabase, ClaudeReceiptService routes through
//  the Supabase Edge Function instead of Cloudflare Worker or direct API.
//  When no Supabase session exists, the app falls back to the existing paths.
//
//  DEPENDENCY-FREE
//  ────────────────
//  This file uses only URLSession and Foundation — no Supabase Swift package
//  dependency is required. The package can be added later for real-time
//  subscriptions and storage, but for auth + REST + Edge Functions the REST API
//  is sufficient and keeps the binary lean.
//
//  To add the official package later:
//    File → Add Package Dependency → https://github.com/supabase/supabase-swift
//    Version: >= 2.0.0
//

import Foundation
import Combine
import WidgetKit

// MARK: - Configuration

extension SupabaseManager {
    enum Config {
        static let supabaseURL     = "https://awflqeelefizohkgcopn.supabase.co"
        static let anonKey         = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImF3ZmxxZWVsZWZpem9oa2djb3BuIiwicm9sZSI6ImFub24iLCJpYXQiOjE3NzQ1NTYxMTAsImV4cCI6MjA5MDEzMjExMH0.HcuCph7ASp6ct330gjTTiL5qgTDcHUNJLToOzJfJQ5M" // gitleaks:allow -- public Supabase anon key; authorization enforced by RLS
        static let edgeFunctionURL = "\(supabaseURL)/functions/v1"
    }
}

// MARK: - Session Model

struct SupabaseSession: Codable {
    let accessToken:  String
    let refreshToken: String
    let expiresAt:    Date
    let userId:       String

    var isExpired: Bool { expiresAt < Date() }
}

// MARK: - Auth Response Models (Supabase REST)

private struct AuthResponse: Decodable {
    let accessToken:  String
    let refreshToken: String
    let expiresIn:    Int
    let user:         AuthUser

    enum CodingKeys: String, CodingKey {
        case accessToken  = "access_token"
        case refreshToken = "refresh_token"
        case expiresIn    = "expires_in"
        case user
    }
}

private struct AuthUser: Decodable {
    let id:    String
    let email: String?
}

private struct SupabaseErrorBody: Decodable {
    let message: String?
    let error:   String?
    let msg:     String?

    var displayMessage: String {
        message ?? error ?? msg ?? "Unknown Supabase error"
    }
}

// MARK: - Recipe Models

struct SharedRecipe: Decodable, Identifiable {
    let id:          String
    let title:       String
    let description: String?
    let emoji:       String?
    let cuisine:     String?
    let servings:    Int
    let shareCode:   String
    let authorId:    String
    let saveCount:   Int
    let importCount: Int

    enum CodingKeys: String, CodingKey {
        case id, title, description, emoji, cuisine, servings
        case shareCode  = "share_code"
        case authorId   = "author_id"
        case saveCount  = "save_count"
        case importCount = "import_count"
    }
}

struct SharedRecipeIngredient: Decodable, Identifiable {
    let id:              String
    let name:            String
    let normalizedName:  String
    let emoji:           String?
    let quantity:        Double?
    let unit:            String?
    let groceryCategory: String
    let isOptional:      Bool
    let sortOrder:       Int

    enum CodingKeys: String, CodingKey {
        case id, name, emoji, quantity, unit
        case normalizedName  = "normalized_name"
        case groceryCategory = "grocery_category"
        case isOptional      = "is_optional"
        case sortOrder       = "sort_order"
    }
}

// MARK: - Edge Function Receipt Response

struct SupabaseReceiptResponse: Decodable {
    let receipt:       SupabaseReceipt
    let scansUsedToday: Int
    let scansRemaining: Int

    enum CodingKeys: String, CodingKey {
        case receipt
        case scansUsedToday = "scansUsedToday"
        case scansRemaining = "scansRemaining"
    }
}

struct SupabaseReceipt: Decodable {
    let storeName:     String
    let date:          String?
    let paymentMethod: String?
    let subtotal:      Double?
    let tax:           Double?
    let total:         Double?
    let items:         [SupabaseReceiptItem]

    enum CodingKeys: String, CodingKey {
        case storeName     = "storeName"
        case date
        case paymentMethod = "paymentMethod"
        case subtotal, tax, total, items
    }
}

struct SupabaseReceiptItem: Decodable {
    let name:           String
    let normalizedName: String
    let quantity:       Int
    let unitPrice:      Double
    let totalPrice:     Double
    let confidence:     Double

    enum CodingKeys: String, CodingKey {
        case name
        case normalizedName = "normalizedName"
        case quantity, unitPrice, totalPrice, confidence
    }
}

// MARK: - Cooperative Sharing Models
//
// These mirror the Supabase tables behind shared lists:
//   list_shares    — membership rows (one per member incl. the owner)
//   share_invites  — single-use join tokens (clearlist://joinList?token=…)
//   list_activity  — human-readable event feed per shared list
// plus the row shapes used by SharedListSyncEngine for pull/reconcile.

/// One member of a shared list (a `list_shares` row).
struct ListShareMember: Decodable, Identifiable, Equatable {
    let id:          String
    let listId:      String
    let userId:      String
    let role:        String          // "owner" | "editor" | "viewer"
    let displayName: String?
    let joinedAt:    String?

    enum CodingKeys: String, CodingKey {
        case id, role
        case listId      = "list_id"
        case userId      = "user_id"
        case displayName = "display_name"
        case joinedAt    = "joined_at"
    }
}

/// A single-use share invite (a `share_invites` row).
struct ShareInvite: Decodable, Identifiable {
    let id:        String
    let listId:    String
    let role:      String
    let expiresAt: String
    let usedBy:    String?
    /// Only rows created before migration 017 still carry the raw token.
    private let legacyToken: String?

    enum CodingKeys: String, CodingKey {
        case id, role
        case listId      = "list_id"
        case expiresAt   = "expires_at"
        case usedBy      = "used_by"
        case legacyToken = "token"
    }

    /// The link a recipient taps to join. `clearl1st.mwbm.io` opens ClearList.
    /// The server stores only a hash of the token, so the link exists only on
    /// the device that created the invite.
    @MainActor var joinURLString: String? {
        (InviteTokenStore.token(forInvite: id) ?? legacyToken).map(ShareLinks.listInvite(token:))
    }
}

/// Raw invite tokens, kept in the Keychain of the device that created them.
enum InviteTokenStore {
    private static func account(_ inviteID: String) -> String { "inviteToken.\(inviteID.lowercased())" }

    static func save(_ token: String, forInvite inviteID: String) {
        KeychainService.set(token, forAccount: account(inviteID))
    }

    static func token(forInvite inviteID: String) -> String? {
        KeychainService.get(account: account(inviteID))
    }

    static func remove(forInvite inviteID: String) {
        KeychainService.set(nil, forAccount: account(inviteID))
    }
}

/// HTTPS links handed out from the app. The host opens ClearList when it is
/// installed, and the same page lets someone join in the browser.
enum ShareLinks {
    static let origin = "https://clearl1st.mwbm.io"

    /// Share the app itself.
    static let app = "\(origin)/get"

    /// Share one list so the other person can join the cooperative list.
    static func listInvite(token: String) -> String {
        var parts = URLComponents(string: "\(origin)/join")
        parts?.queryItems = [URLQueryItem(name: "token", value: token)]
        return parts?.string ?? "\(origin)/join?token=\(token)"
    }
}

/// Response from `rpc/accept_invite`.
struct AcceptInviteResult: Decodable {
    let success:        Bool?
    let error:          String?
    let alreadyMember:  Bool?
    let role:           String?
    let listId:         String?
    let listName:       String?
    let listEmoji:      String?
    let listType:       String?
    let accentColorHex: String?
    let budget:         Double?
    let ownerId:        String?

    enum CodingKeys: String, CodingKey {
        case success, error, role, budget
        case alreadyMember  = "already_member"
        case listId         = "list_id"
        case listName       = "list_name"
        case listEmoji      = "list_emoji"
        case listType       = "list_type"
        case accentColorHex = "accent_color_hex"
        case ownerId        = "owner_id"
    }
}

/// Response from `rpc/preview_invite`.
struct InvitePreview: Decodable {
    let error:       String?
    let listName:    String?
    let listEmoji:   String?
    let role:        String?
    let inviterName: String?
    let itemCount:   Int?

    enum CodingKeys: String, CodingKey {
        case error, role
        case listName    = "list_name"
        case listEmoji   = "list_emoji"
        case inviterName = "inviter_name"
        case itemCount   = "item_count"
    }
}

/// A `list_activity` row.
struct ListActivityRow: Decodable, Identifiable {
    let id:        String
    let userId:    String
    let userName:  String
    let action:    String          // added|checked|unchecked|deleted|joined|left
    let itemName:  String?
    let itemEmoji: String?
    let createdAt: String

    enum CodingKeys: String, CodingKey {
        case id, action
        case userId    = "user_id"
        case userName  = "user_name"
        case itemName  = "item_name"
        case itemEmoji = "item_emoji"
        case createdAt = "created_at"
    }
}

/// A `list_items` row as fetched for reconcile / received over realtime.
struct RemoteListItem: Decodable {
    let id:             String
    let listId:         String
    let name:           String
    let emoji:          String?
    let quantity:       Double
    let unit:           String
    let category:       String
    let sortOrder:      Int
    let isChecked:      Bool
    let checkedAt:      String?
    let checkedBy:      String?
    let notes:          String?
    let price:          Double?
    let recipeSource:   String?
    let deletedAt:      String?
    let updatedAt:      String
    let lastModifiedBy: String?

    enum CodingKeys: String, CodingKey {
        case id, name, emoji, quantity, unit, category, notes, price
        case listId         = "list_id"
        case sortOrder      = "sort_order"
        case isChecked      = "is_checked"
        case checkedAt      = "checked_at"
        case checkedBy      = "checked_by"
        case recipeSource   = "recipe_source"
        case deletedAt      = "deleted_at"
        case updatedAt      = "updated_at"
        case lastModifiedBy = "last_modified_by"
    }
}

/// A `grocery_lists` row as fetched for reconcile / received over realtime.
struct RemoteList: Decodable {
    let id:             String
    let userId:         String
    let name:           String
    let emoji:          String
    let listType:       String
    let accentColorHex: String
    let budget:         Double?
    let deletedAt:      String?
    let updatedAt:      String
    let lastModifiedBy: String?

    enum CodingKeys: String, CodingKey {
        case id, name, emoji, budget
        case userId         = "user_id"
        case listType       = "list_type"
        case accentColorHex = "accent_color_hex"
        case deletedAt      = "deleted_at"
        case updatedAt      = "updated_at"
        case lastModifiedBy = "last_modified_by"
    }
}

/// Robust Postgres timestamptz parsing/formatting (microseconds + offsets).
enum SupabaseTimestamp {
    private static let isoFractional: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()
    private static let isoPlain = ISO8601DateFormatter()
    private static let microFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd'T'HH:mm:ss.SSSSSSxxxxx"
        return f
    }()
    private static let secondsFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd'T'HH:mm:ssxxxxx"
        return f
    }()

    static func parse(_ string: String?) -> Date? {
        guard let s = string else { return nil }
        return isoFractional.date(from: s)
            ?? isoPlain.date(from: s)
            ?? microFormatter.date(from: s)
            ?? secondsFormatter.date(from: s)
    }

    /// UTC "Z" form — deliberately avoids '+' so values are query-string safe.
    static func string(from date: Date) -> String {
        isoPlain.string(from: date)
    }
}

// MARK: - Errors

enum SupabaseError: LocalizedError {
    case notAuthenticated
    case invalidURL
    case encodingFailed
    case httpError(statusCode: Int, message: String)
    case decodingFailed(String)
    case rateLimited(String)
    case missingConfig

    var errorDescription: String? {
        switch self {
        case .notAuthenticated:        return "Not signed in to Supabase."
        case .invalidURL:              return "Invalid Supabase URL."
        case .encodingFailed:          return "Failed to encode the request."
        case .httpError(let c, let m): return "Supabase error \(c): \(m)"
        case .decodingFailed(let s):   return "Could not decode Supabase response: \(s)"
        case .rateLimited(let m):      return m
        case .missingConfig:           return "Supabase anon key is not configured."
        }
    }
}

// MARK: - SupabaseManager

/// Singleton that manages Supabase auth, REST calls, and Edge Function invocations.
/// All async methods are safe to call from any actor context.
extension Notification.Name {
    static let supabaseSessionRefreshed = Notification.Name("clearlist.supabaseSessionRefreshed")
}

@MainActor
final class SupabaseManager: ObservableObject {

    static let shared = SupabaseManager()

    // Published so Views can react to sign-in/out without explicit observation.
    @Published private(set) var session: SupabaseSession?
    @Published private(set) var accountGeneration = UUID()
    private let identity = AccountRequestGate()
    private(set) var initialAccountScope = "guest"
    @Published private(set) var pendingDeletionAttempt: AccountDeletionAttempt?
    var hasPendingAccountDeletion: Bool { pendingDeletionAttempt?.scope == accountScope }
    private let deletionAttemptKey = "pendingAccountDeletionV1"
    private let deletionFlight = AccountDeletionFlight()

    var accountScope: String { identity.lease.scope }
    var accountLease: AccountLease { identity.lease }
    /// Only a previously persisted ownership marker can assign legacy queues.
    let legacyOwnerScope: String? = {
        let key = "legacySharedOwnerV1"
        let captured = KeychainService.get(account: key)
            ?? KeychainService.get(account: "collaborationDataOwner") ?? "unassigned"
        KeychainService.set(captured, forAccount: key)
        return captured == "unassigned" ? nil : captured
    }()

    func validate(_ lease: AccountLease) throws {
        try identity.validate(lease)
        try Task.checkCancellation()
        if let inherited = AccountOperation.lease { try identity.validate(inherited) }
    }

    private func prepareIdentityTransition(completingDeletion: Bool = false) throws {
        guard completingDeletion || !hasPendingAccountDeletion else {
            throw SupabaseError.httpError(statusCode: 409, message: "Account deletion is in progress. Retry deletion before signing out or changing accounts; your personal data remains available.")
        }
        try SharedListSyncEngine.shared.saveBeforeAccountTransition()
        try AppGroupService.deactivateAccountScope()
        UserDefaults.standard.removeObject(forKey: "clearlist.openListID")
        WidgetCenter.shared.reloadAllTimelines()
        ShoppingActivityService.shared.endAll()
        WatchConnectivityService.shared.sendListsToWatch()
    }

    /// No fallible work belongs after the secure auth-state commit.
    private func commitIdentityTransition(to scope: String) {
        SharedListSyncEngine.shared.resetForAccountTransition()
        refreshTask?.cancel()
        refreshTask = nil
        proactiveRefresh?.cancel()
        proactiveRefresh = nil
        cachedDisplayName = nil
        identity.transition(to: scope)
        accountGeneration = identity.lease.generation
    }

    private let sessionKeychainAccount = "supabaseSession"
    private let decoder = JSONDecoder()

    /// Single in-flight token refresh shared by concurrent callers.
    private var refreshTask: Task<SupabaseSession, Error>?

    /// Cached `clearlist_profiles.display_name` for the signed-in user.
    /// Used for presence, activity attribution, and `checked_by` stamping.
    private(set) var cachedDisplayName: String?

    private init() {
        loadSessionFromKeychain()
        initialAccountScope = accountScope
    }

    // ── Computed ────────────────────────────────────────────────────────────

    /// A stored session counts as signed in even after the access token lapses:
    /// the refresh token stays valid until the server revokes it, and every
    /// authenticated request refreshes on demand.
    var isAuthenticated: Bool { session != nil }

    var currentUserId: String? { session?.userId }

    // ── MARK: Auth ───────────────────────────────────────────────────────────

    /// Sign up with email + password. Returns the new session.
    @discardableResult
    func signUp(email: String, password: String) async throws -> SupabaseSession {
        let lease = accountLease
        let session = try await authRequest(
            path: "/auth/v1/signup",
            body: ["email": email, "password": password]
        )
        try validate(lease)
        try persist(session: session)
        return session
    }

    /// Sign in with email + password.
    @discardableResult
    func signIn(email: String, password: String) async throws -> SupabaseSession {
        let lease = accountLease
        let session = try await authRequest(
            path: "/auth/v1/token?grant_type=password",
            body: ["email": email, "password": password]
        )
        try validate(lease)
        try persist(session: session)
        return session
    }

    /// Sign out — clears the local session.
    func signOut() throws {
        try prepareIdentityTransition()
        try saveAuthState(PersistedAuthState(session: nil, deletionAttempt: nil))
        commitIdentityTransition(to: "guest")
        session = nil
    }

    /// Refresh the access token using the stored refresh token.
    /// Called automatically by request methods when the access token is expired.
    ///
    /// Coalesced: concurrent callers (e.g. SupabaseSyncService's task group)
    /// share one in-flight refresh. Supabase rotates refresh tokens, so firing
    /// several refreshes at once would invalidate all but the first.
    @discardableResult
    func refreshSession() async throws -> SupabaseSession {
        let lease = accountLease
        try validate(lease)
        guard !hasPendingAccountDeletion else { throw CancellationError() }
        if let inFlight = refreshTask {
            let refreshed = try await inFlight.value
            try validate(lease)
            return refreshed
        }
        guard let current = session else { throw SupabaseError.notAuthenticated }

        let task = Task<SupabaseSession, Error> {
            try await self.authRequest(
                path: "/auth/v1/token?grant_type=refresh_token",
                body: ["refresh_token": current.refreshToken]
            )
        }
        refreshTask = task
        defer { if accountLease == lease { refreshTask = nil } }

        do {
            let newSession = try await task.value
            try validate(lease)
            try persist(session: newSession)
            return newSession
        } catch SupabaseError.httpError(let status, let message) where (400...401).contains(status) {
            // The refresh token was revoked or already rotated elsewhere.
            if accountLease == lease, session?.refreshToken == current.refreshToken { try signOut() }
            throw SupabaseError.httpError(statusCode: status, message: message)
        }
    }

    /// Refreshes the access token when it has expired or is about to.
    /// Network failures keep the session so the next attempt can succeed.
    @discardableResult
    func refreshIfNeeded() async -> String? {
        try? await validToken()
    }

    // ── MARK: Apple Sign-In ──────────────────────────────────────────────────

    /// Sign in with Apple ID via Supabase OIDC token exchange.
    ///
    /// - Parameters:
    ///   - identityToken: The raw JWT Apple provides in `ASAuthorizationAppleIDCredential.identityToken`.
    ///   - rawNonce:      The *unhasked* nonce string you generated before the Apple request.
    ///                    Apple embeds `sha256(rawNonce)` in the JWT; Supabase reverifies it.
    ///   - fullName:      Name components from Apple (only non-nil on first sign-in).
    @discardableResult
    func signInWithApple(
        identityToken: String,
        rawNonce: String,
        fullName: PersonNameComponents? = nil
    ) async throws -> SupabaseSession {
        let lease = accountLease
        guard let url = URL(string: Config.supabaseURL + "/auth/v1/token?grant_type=id_token") else {
            throw SupabaseError.invalidURL
        }

        let body: [String: Any] = [
            "provider":  "apple",
            "id_token":  identityToken,
            "nonce":     rawNonce
        ]
        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else {
            throw SupabaseError.encodingFailed
        }

        var request = URLRequest(url: url, timeoutInterval: 30)
        request.httpMethod = "POST"
        request.httpBody   = bodyData
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        let (data, response) = try await checkedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw SupabaseError.invalidURL }

        guard http.statusCode == 200 else {
            let msg = (try? decoder.decode(SupabaseErrorBody.self, from: data))?.displayMessage
                ?? "HTTP \(http.statusCode)"
            throw SupabaseError.httpError(statusCode: http.statusCode, message: msg)
        }

        do {
            let auth = try decoder.decode(AuthResponse.self, from: data)
            let newSession = SupabaseSession(
                accessToken:  auth.accessToken,
                refreshToken: auth.refreshToken,
                expiresAt:    Date().addingTimeInterval(TimeInterval(auth.expiresIn)),
                userId:       auth.user.id
            )
            try validate(lease)
            try persist(session: newSession)

            // Upsert the profile with Apple's display name (non-nil only on first sign-in)
            let displayName: String? = fullName.flatMap { parts in
                let joined = [parts.givenName, parts.familyName]
                    .compactMap { $0 }
                    .joined(separator: " ")
                    .trimmingCharacters(in: .whitespaces)
                return joined.isEmpty ? nil : joined
            }
            await createOrUpdateProfile(
                userId:      auth.user.id,
                displayName: displayName,
                email:       auth.user.email,
                token:       auth.accessToken
            )
            return newSession
        } catch {
            throw SupabaseError.decodingFailed(error.localizedDescription)
        }
    }

    // ── MARK: Profile ─────────────────────────────────────────────────────────

    /// Upserts the user's `clearlist_profiles` row.
    /// The row is auto-created by a Supabase DB trigger; this call adds display name / email.
    /// Non-fatal — if it fails the user is still signed in.
    private func createOrUpdateProfile(
        userId:      String,
        displayName: String?,
        email:       String?,
        token:       String
    ) async {
        guard let url = URL(string: "\(Config.supabaseURL)/rest/v1/clearlist_profiles") else { return }

        // clearlist_profiles' primary key is `id` (FK to auth.users). The row is
        // auto-created by the handle_new_user trigger; this upsert enriches it.
        var body: [String: Any] = ["id": userId]
        if let name = displayName, !name.isEmpty { body["display_name"] = name }
        if let email, !email.isEmpty              { body["email"] = email }
        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody   = bodyData
        request.setValue("Bearer \(token)",  forHTTPHeaderField: "Authorization")
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("resolution=merge-duplicates,return=minimal", forHTTPHeaderField: "Prefer")

        _ = try? await checkedData(for: request)
    }

    // ── MARK: List Sync ───────────────────────────────────────────────────────
    //
    // These write-through helpers let the app sync SwiftData state to Supabase
    // on every save. CloudKit remains the authoritative real-time device sync;
    // Supabase stores a cloud-accessible copy for analytics, sharing, and web.
    //
    // All methods are non-fatal — they return silently on error so that the
    // local-first UX is never blocked by network issues.

    /// Upserts a list to `grocery_lists`. Call after any list save.
    func syncList(
        id:             String,
        name:           String,
        emoji:          String,
        listType:       String,
        accentColorHex: String,
        isPinned:       Bool,
        isArchived:     Bool,
        isPermanent:    Bool,
        budget:         Double?,
        updatedAt:      Date
    ) async {
        guard let token  = try? await validToken(),
              let userId = currentUserId,
              let url    = URL(string: "\(Config.supabaseURL)/rest/v1/grocery_lists") else { return }

        let iso = ISO8601DateFormatter()
        var body: [String: Any] = [
            "id":           id,
            "user_id":      userId,
            "name":         name,
            "emoji":        emoji,
            "list_type":    listType,
            "accent_color_hex": accentColorHex,
            "is_pinned":    isPinned,
            "is_archived":  isArchived,
            "is_permanent": isPermanent,
            "updated_at":   iso.string(from: updatedAt)
        ]
        if let b = budget { body["budget"] = b }

        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody   = bodyData
        request.setValue("Bearer \(token)",  forHTTPHeaderField: "Authorization")
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("resolution=merge-duplicates,return=minimal", forHTTPHeaderField: "Prefer")

        _ = try? await checkedData(for: request)
    }

    /// Upserts a list item to `list_items`. Call after any item save or check-off.
    func syncListItem(
        id:           String,
        listId:       String,
        name:         String,
        emoji:        String,
        quantity:     Double,
        unit:         String,
        category:     String,
        isChecked:    Bool,
        notes:        String?,
        price:        Double?,
        recipeSource: String?,
        sortOrder:    Int
    ) async {
        guard let token  = try? await validToken(),
              let userId = currentUserId,
              let url    = URL(string: "\(Config.supabaseURL)/rest/v1/list_items") else { return }

        let iso = ISO8601DateFormatter()
        var body: [String: Any] = [
            "id":         id,
            "list_id":    listId,
            "user_id":    userId,
            "name":       name,
            "emoji":      emoji,
            "quantity":   quantity,
            "unit":       unit,
            "category":   category,
            "is_checked": isChecked,
            "source":     "manual",
            "sort_order": sortOrder,
            "updated_at": iso.string(from: Date())
        ]
        if let n = notes,        !n.isEmpty { body["notes"] = n }
        if let p = price                    { body["price"] = p }
        if let r = recipeSource             { body["recipe_source"] = r }

        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody   = bodyData
        request.setValue("Bearer \(token)",  forHTTPHeaderField: "Authorization")
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("resolution=merge-duplicates,return=minimal", forHTTPHeaderField: "Prefer")

        _ = try? await checkedData(for: request)
    }

    /// Marks a list as archived in Supabase (soft delete — preserves data for analytics).
    func deleteList(id: String) async {
        guard let token = try? await validToken(),
              let url   = URL(string: "\(Config.supabaseURL)/rest/v1/grocery_lists?id=eq.\(id)") else { return }

        let body = ["is_archived": true]
        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "PATCH"
        request.httpBody   = bodyData
        request.setValue("Bearer \(token)",  forHTTPHeaderField: "Authorization")
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        _ = try? await checkedData(for: request)
    }

    /// Hard-deletes a list item from Supabase.
    func deleteListItem(id: String) async {
        guard let token = try? await validToken(),
              let url   = URL(string: "\(Config.supabaseURL)/rest/v1/list_items?id=eq.\(id)") else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "DELETE"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(Config.anonKey,    forHTTPHeaderField: "apikey")

        _ = try? await checkedData(for: request)
    }

    // ── MARK: Receipt Parsing (Edge Function) ────────────────────────────────

    /// Sends a base64 receipt image to the Supabase Edge Function.
    /// Returns the parsed receipt response including scan counts.
    ///
    /// Throws `SupabaseError.rateLimited` if the daily limit is reached.
    /// Throws `SupabaseError.notAuthenticated` if no valid session exists.
    func parseReceipt(imageBase64: String, mimeType: String = "image/jpeg") async throws -> SupabaseReceiptResponse {
        let token = try await validToken()
        guard let url = URL(string: "\(Config.edgeFunctionURL)/parse-receipt") else {
            throw SupabaseError.invalidURL
        }

        let bodyDict: [String: String] = ["imageBase64": imageBase64, "mimeType": mimeType]
        guard let bodyData = try? JSONSerialization.data(withJSONObject: bodyDict) else {
            throw SupabaseError.encodingFailed
        }

        var request = URLRequest(url: url, timeoutInterval: 90)
        request.httpMethod = "POST"
        request.httpBody   = bodyData
        request.setValue("Bearer \(token)",  forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        let (data, response) = try await checkedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw SupabaseError.invalidURL }

        if http.statusCode == 429 {
            let msg = (try? decoder.decode(SupabaseErrorBody.self, from: data))?.displayMessage ?? "Daily scan limit reached"
            throw SupabaseError.rateLimited(msg)
        }

        guard http.statusCode == 200 else {
            let msg = (try? decoder.decode(SupabaseErrorBody.self, from: data))?.displayMessage ?? "HTTP \(http.statusCode)"
            throw SupabaseError.httpError(statusCode: http.statusCode, message: msg)
        }

        do {
            return try decoder.decode(SupabaseReceiptResponse.self, from: data)
        } catch {
            throw SupabaseError.decodingFailed(error.localizedDescription)
        }
    }

    // ── MARK: Recipe Import ──────────────────────────────────────────────────

    /// Fetches a recipe by its 8-character share code.
    /// Works for public recipes even without authentication (anon key).
    func fetchRecipe(shareCode: String) async throws -> SharedRecipe {
        guard let url = URL(string: "\(Config.supabaseURL)/rest/v1/recipes?share_code=eq.\(shareCode)&select=*") else {
            throw SupabaseError.invalidURL
        }
        var request = URLRequest(url: url)
        request.setValue(Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let token = session?.accessToken {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        } else {
            request.setValue("Bearer \(Config.anonKey)", forHTTPHeaderField: "Authorization")
        }

        let (data, response) = try await checkedData(for: request)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
            throw SupabaseError.httpError(statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0, message: "Recipe fetch failed")
        }

        let recipes = try decoder.decode([SharedRecipe].self, from: data)
        guard let recipe = recipes.first else {
            throw SupabaseError.httpError(statusCode: 404, message: "Recipe not found (code: \(shareCode))")
        }
        return recipe
    }

    /// Fetches ingredients for a recipe by recipe ID.
    func fetchIngredients(for recipeId: String) async throws -> [SharedRecipeIngredient] {
        guard let url = URL(string: "\(Config.supabaseURL)/rest/v1/recipe_ingredients?recipe_id=eq.\(recipeId)&order=sort_order.asc&select=*") else {
            throw SupabaseError.invalidURL
        }
        var request = URLRequest(url: url)
        request.setValue(Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let token = session?.accessToken {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        } else {
            request.setValue("Bearer \(Config.anonKey)", forHTTPHeaderField: "Authorization")
        }

        let (data, response) = try await checkedData(for: request)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
            throw SupabaseError.httpError(statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0, message: "Ingredients fetch failed")
        }
        return try decoder.decode([SharedRecipeIngredient].self, from: data)
    }

    /// Records that the authenticated user imported a recipe into a list.
    /// Non-fatal: if this fails, the import still succeeds — only the counter is affected.
    func recordRecipeImport(recipeId: String, listId: String?) async {
        guard let token = try? await validToken() else { return }
        guard let url = URL(string: "\(Config.supabaseURL)/rest/v1/recipe_imports") else { return }

        var body: [String: Any] = ["recipe_id": recipeId]
        if let listId { body["list_id"] = listId }
        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody   = bodyData
        request.setValue("Bearer \(token)",  forHTTPHeaderField: "Authorization")
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("return=minimal",   forHTTPHeaderField: "Prefer")

        _ = try? await checkedData(for: request)
    }

    // ── MARK: List Sync (Backup to Supabase) ─────────────────────────────────
    //
    // These methods are intentionally minimal — CloudKit is the authoritative sync.
    // Supabase sync is opt-in backup. The pattern is:
    //   1. User enables "Backup to cloud" in Settings.
    //   2. After every successful receipt scan, the parsed receipt is upserted here.
    //   3. iOS-to-iOS sync still happens via CloudKit exclusively.

    /// Upserts a receipt record to Supabase after a successful scan.
    /// Returns silently on error — this is a non-critical backup operation.
    func backupReceipt(
        cloudkitRecordId: String,
        storeName: String,
        receiptDate: Date,
        total: Double?,
        paymentMethod: String?
    ) async {
        guard let token  = try? await validToken(),
              let userId = currentUserId else { return }
        guard let url = URL(string: "\(Config.supabaseURL)/rest/v1/purchase_history") else { return }

        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withFullDate]

        let body: [String: Any?] = [
            "user_id":            userId,
            "cloudkit_record_id": cloudkitRecordId,
            "store_name":         storeName,
            "receipt_date":       formatter.string(from: receiptDate),
            "total":              total,
            "payment_method":     paymentMethod
        ]
        let bodyClean = body.compactMapValues { $0 }
        guard let bodyData = try? JSONSerialization.data(withJSONObject: bodyClean) else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody   = bodyData
        request.setValue("Bearer \(token)",  forHTTPHeaderField: "Authorization")
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        // Upsert on CloudKit record ID — idempotent
        request.setValue("resolution=merge-duplicates", forHTTPHeaderField: "Prefer")

        _ = try? await checkedData(for: request)
    }

    // ── MARK: Cooperative Sharing (list_shares / share_invites / list_activity)
    //
    // Backed by migration 009_cooperative_lists_hardening. Flow:
    //   owner:  pushList+items → bootstrapOwnerMembership → createShareInvite
    //   invitee: previewInvite → acceptInvite (RPC) → pull list + items
    //   both:   SharedListSyncEngine keeps everything live over Realtime.

    /// Inserts (or refreshes) the owner's own `list_shares` row.
    /// Must exist before invites can be created (RLS enforces role='owner').
    func bootstrapOwnerMembership(listId: String, displayName: String?) async throws {
        guard let userId = currentUserId else { throw SupabaseError.notAuthenticated }
        var body: [String: Any] = [
            "list_id": listId,
            "user_id": userId,
            "role":    "owner"
        ]
        if let displayName, !displayName.isEmpty { body["display_name"] = displayName }
        _ = try await sharingRequest(
            path:   "/rest/v1/list_shares?on_conflict=list_id,user_id",
            method: "POST",
            body:   body,
            prefer: "resolution=merge-duplicates,return=minimal"
        )
    }

    /// 32 hex characters. Sending one means the share sheet always has a token.
    private static func newInviteToken() -> String {
        UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased()
    }

    /// Creates a single-use invite link for a list the caller owns.
    func createShareInvite(listId: String, role: String) async throws -> ShareInvite {
        guard let userId = currentUserId else { throw SupabaseError.notAuthenticated }
        let expires = SupabaseTimestamp.string(from: Date().addingTimeInterval(7 * 24 * 3600))
        let token = Self.newInviteToken()
        let body: [String: Any] = [
            "list_id":    listId,
            "invited_by": userId,
            "role":       role,
            "token":      token,
            "expires_at": expires
        ]
        let data = try await sharingRequest(
            path:   "/rest/v1/share_invites",
            method: "POST",
            body:   body,
            prefer: "return=representation"
        )
        guard let invite = (try? decoder.decode([ShareInvite].self, from: data))?.first else {
            throw SupabaseError.decodingFailed("share_invites insert returned no row")
        }
        InviteTokenStore.save(token, forInvite: invite.id)
        return invite
    }

    /// Active (unused, unexpired) invites for a list. Owner-only by RLS.
    func fetchShareInvites(listId: String) async throws -> [ShareInvite] {
        let now = SupabaseTimestamp.string(from: Date())
        let data = try await sharingRequest(
            path: "/rest/v1/share_invites?list_id=eq.\(listId)&used_by=is.null&revoked_at=is.null&expires_at=gt.\(now)&order=created_at.desc&select=*",
            method: "GET"
        )
        return try decoder.decode([ShareInvite].self, from: data)
    }

    func revokeShareInvite(id: String) async throws {
        _ = try await sharingRequest(
            path: "/rest/v1/share_invites?id=eq.\(id)",
            method: "PATCH",
            body: ["revoked_at": SupabaseTimestamp.string(from: Date())],
            prefer: "return=minimal"
        )
        InviteTokenStore.remove(forInvite: id)
    }

    /// Previews an invite before joining. Works without a session (token is the secret).
    func previewInvite(token: String) async throws -> InvitePreview {
        let data = try await sharingRequest(
            path:        "/rest/v1/rpc/preview_invite",
            method:      "POST",
            body:        ["p_token": token],
            requiresAuth: false
        )
        return try decoder.decode(InvitePreview.self, from: data)
    }

    /// Accepts an invite. The server checks auth, token hash, expiry, revocation,
    /// and the use limit, then adds a `list_shares` row and returns the list id.
    func acceptInvite(token: String) async throws -> AcceptInviteResult {
        let data = try await sharingRequest(
            path:   "/rest/v1/rpc/accept_invite",
            method: "POST",
            body:   ["p_token": token]
        )
        return try decoder.decode(AcceptInviteResult.self, from: data)
    }

    /// Memberships for the signed-in user, used to import lists created on the web.
    func fetchMyShares() async throws -> [ListShareMember] {
        guard let userId = currentUserId else { throw SupabaseError.notAuthenticated }
        let data = try await sharingRequest(
            path:   "/rest/v1/list_shares?user_id=eq.\(userId)&select=*",
            method: "GET"
        )
        return try decoder.decode([ListShareMember].self, from: data)
    }

    /// All members of a list (the owner appears with role "owner").
    func fetchListMembers(listId: String) async throws -> [ListShareMember] {
        let data = try await sharingRequest(
            path:   "/rest/v1/list_shares?list_id=eq.\(listId)&order=joined_at.asc&select=*",
            method: "GET"
        )
        return try decoder.decode([ListShareMember].self, from: data)
    }

    func updateMemberRole(listId: String, userId: String, role: String) async throws {
        _ = try await sharingRequest(
            path:   "/rest/v1/list_shares?list_id=eq.\(listId)&user_id=eq.\(userId)",
            method: "PATCH",
            body:   ["role": role]
        )
    }

    func removeMember(listId: String, userId: String) async throws {
        _ = try await sharingRequest(
            path:   "/rest/v1/list_shares?list_id=eq.\(listId)&user_id=eq.\(userId)",
            method: "DELETE"
        )
    }

    /// Leaves a shared list (deletes own membership). Logs 'left' first —
    /// after the row is gone, RLS no longer allows the activity insert.
    func leaveSharedList(listId: String) async throws {
        guard let userId = currentUserId else { throw SupabaseError.notAuthenticated }
        await logActivity(listId: listId, action: "left", itemName: nil, itemEmoji: nil)
        _ = try await sharingRequest(
            path:   "/rest/v1/list_shares?list_id=eq.\(listId)&user_id=eq.\(userId)",
            method: "DELETE"
        )
    }

    /// Owner tears the share down: revokes invites and removes every member.
    func unshareList(listId: String) async throws {
        _ = try? await sharingRequest(path: "/rest/v1/share_invites?list_id=eq.\(listId)", method: "DELETE")
        _ = try await sharingRequest(path: "/rest/v1/list_shares?list_id=eq.\(listId)", method: "DELETE")
    }

    /// Appends a feed entry. Non-fatal — the feed is best-effort.
    func logActivity(listId: String, action: String, itemName: String?, itemEmoji: String?) async {
        guard let userId = currentUserId else { return }
        var body: [String: Any] = [
            "list_id":   listId,
            "user_id":   userId,
            "user_name": cachedDisplayName ?? "Someone",
            "action":    action
        ]
        if let itemName  { body["item_name"]  = itemName }
        if let itemEmoji { body["item_emoji"] = itemEmoji }
        _ = try? await sharingRequest(path: "/rest/v1/list_activity", method: "POST", body: body, prefer: "return=minimal")
    }

    func fetchActivity(listId: String, limit: Int = 50) async throws -> [ListActivityRow] {
        let data = try await sharingRequest(
            path:   "/rest/v1/list_activity?list_id=eq.\(listId)&order=created_at.desc&limit=\(limit)&select=*",
            method: "GET"
        )
        return try decoder.decode([ListActivityRow].self, from: data)
    }

    // ── Pull / reconcile primitives ──────────────────────────────────────────

    func fetchRemoteList(listId: String) async throws -> RemoteList? {
        let data = try await sharingRequest(
            path:   "/rest/v1/grocery_lists?id=eq.\(listId)&select=*",
            method: "GET"
        )
        return (try decoder.decode([RemoteList].self, from: data)).first
    }

    /// Items for a list, INCLUDING tombstones (rows whose deleted_at is set),
    /// so a first pull drops local copies of deleted items instead of
    /// re-uploading them. With `since`, returns only the delta.
    func fetchRemoteListItems(listId: String, since: Date?) async throws -> [RemoteListItem] {
        var path = "/rest/v1/list_items?list_id=eq.\(listId)&select=*&order=updated_at.asc"
        if let since {
            path += "&updated_at=gt.\(SupabaseTimestamp.string(from: since))"
        }
        let data = try await sharingRequest(path: path, method: "GET")
        return try decoder.decode([RemoteListItem].self, from: data)
    }

    /// Soft-deletes an item (sets deleted_at) so other members receive a
    /// tombstone instead of silently losing the row.
    func softDeleteListItem(id: String) async throws {
        _ = try await sharingRequest(
            path:   "/rest/v1/list_items?id=eq.\(id)",
            method: "PATCH",
            body:   ["deleted_at": SupabaseTimestamp.string(from: Date())]
        )
    }

    /// Throwing upsert used by SharedListSyncEngine (offline queue needs the
    /// failure signal that the fire-and-forget sync methods swallow).
    func upsertListItemRow(_ body: [String: Any]) async throws {
        _ = try await sharingRequest(
            path:   "/rest/v1/list_items",
            method: "POST",
            body:   body,
            prefer: "resolution=merge-duplicates,return=minimal"
        )
    }

    /// Updates only the given columns of a live item. Returns false when no
    /// live row matched (never uploaded, or deleted by a collaborator).
    func patchListItemRow(id: String, fields: [String: Any]) async throws -> Bool {
        let data = try await sharingRequest(
            path:   "/rest/v1/list_items?id=eq.\(id)&deleted_at=is.null&select=id",
            method: "PATCH",
            body:   fields,
            prefer: "return=representation"
        )
        let rows = (try? JSONSerialization.jsonObject(with: data)) as? [Any]
        return !(rows?.isEmpty ?? true)
    }

    func upsertListRow(_ body: [String: Any]) async throws {
        _ = try await sharingRequest(
            path:   "/rest/v1/grocery_lists",
            method: "POST",
            body:   body,
            prefer: "resolution=merge-duplicates,return=minimal"
        )
    }

    /// Shared metadata patches exclude ownership and personal pin/archive flags.
    func patchListMetadataRow(id: String, fields: [String: Any]) async throws {
        let data = try await sharingRequest(
            path: "/rest/v1/grocery_lists?id=eq.\(id)&deleted_at=is.null&select=id",
            method: "PATCH", body: fields, prefer: "return=representation"
        )
        guard let rows = try JSONSerialization.jsonObject(with: data) as? [[String: Any]], !rows.isEmpty else {
            throw SupabaseError.httpError(statusCode: 403, message: "This shared list is no longer editable.")
        }
    }

    // ── Bulk upserts ─────────────────────────────────────────────────────────
    // PostgREST accepts a JSON array on POST, turning N row syncs into one
    // round-trip. Used by SupabaseSyncService.syncAll — the foreground sync
    // previously fired one request per list AND per item.
    // Caveat: a bulk upsert is a single statement — if any row is rejected
    // (e.g. RLS), the whole batch fails. Callers must pre-filter rows the
    // user can't write and keep a per-row fallback.

    func upsertListRows(_ bodies: [[String: Any]]) async throws {
        guard !bodies.isEmpty else { return }
        _ = try await sharingRequest(
            path:   "/rest/v1/grocery_lists",
            method: "POST",
            body:   bodies,
            prefer: "resolution=merge-duplicates,return=minimal"
        )
    }

    func upsertListItemRows(_ bodies: [[String: Any]]) async throws {
        guard !bodies.isEmpty else { return }
        _ = try await sharingRequest(
            path:   "/rest/v1/list_items",
            method: "POST",
            body:   bodies,
            prefer: "resolution=merge-duplicates,return=minimal"
        )
    }

    /// Updates the user's display name everywhere it appears (profile +
    /// their `list_shares` membership rows) via the atomic
    /// `set_display_name` RPC, then refreshes the local cache.
    func setDisplayName(_ name: String) async throws {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { throw SupabaseError.encodingFailed }
        _ = try await sharingRequest(
            path:   "/rest/v1/rpc/set_display_name",
            method: "POST",
            body:   ["p_name": trimmed]
        )
        cachedDisplayName = trimmed
    }

    /// Loads (and caches) the signed-in user's profile display name.
    @discardableResult
    func loadMyDisplayName() async -> String? {
        if let cached = cachedDisplayName { return cached }
        guard let userId = currentUserId else { return nil }
        struct ProfileName: Decodable { let display_name: String? }
        guard let data = try? await sharingRequest(
            path:   "/rest/v1/clearlist_profiles?id=eq.\(userId)&select=display_name",
            method: "GET"
        ), let name = (try? decoder.decode([ProfileName].self, from: data))?.first?.display_name,
           !name.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }
        cachedDisplayName = name
        return name
    }

    /// Shared request runner for the sharing endpoints. Throws on non-2xx.
    private func sharingRequest(
        path: String,
        method: String,
        body: Any? = nil,
        prefer: String? = nil,
        requiresAuth: Bool = true
    ) async throws -> Data {
        let lease = accountLease
        try validate(lease)
        guard let url = URL(string: Config.supabaseURL + path) else { throw SupabaseError.invalidURL }

        var request = URLRequest(url: url, timeoutInterval: 30)
        request.httpMethod = method
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        if let prefer { request.setValue(prefer, forHTTPHeaderField: "Prefer") }

        if requiresAuth {
            let token = try await validToken()
            try validate(lease)
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        } else if let token = session?.accessToken, !(session?.isExpired ?? true) {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        } else {
            request.setValue("Bearer \(Config.anonKey)", forHTTPHeaderField: "Authorization")
        }

        if let body {
            guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else {
                throw SupabaseError.encodingFailed
            }
            request.httpBody = bodyData
        }

        let (data, response) = try await checkedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw SupabaseError.invalidURL }
        guard (200..<300).contains(http.statusCode) else {
            let msg = (try? decoder.decode(SupabaseErrorBody.self, from: data))?.displayMessage
                ?? "HTTP \(http.statusCode)"
            throw SupabaseError.httpError(statusCode: http.statusCode, message: msg)
        }
        return data
    }

    private func checkedData(for request: URLRequest) async throws -> (Data, URLResponse) {
        try await identity.send(request)
    }

    /// The fresh code is single use. Persist the exact bearer/proof before the
    /// first request, so retries survive server-side session revocation.
    func deleteAccount(authorizationCode: String, identityToken: String, nonce: String) async throws {
        try await deletionFlight.run {
            guard !hasPendingAccountDeletion else {
                throw SupabaseError.httpError(statusCode: 409, message: "Account deletion is already in progress. Use Retry Account Deletion to resume it.")
            }
            let lease = accountLease
            let token = try await validToken()
            try validate(lease)
            let attempt = AccountDeletionAttempt(scope: lease.scope, bearer: token,
                authorizationCode: authorizationCode, identityToken: identityToken, nonce: nonce)
            try storeDeletionAttempt(attempt)
            try await sendPendingAccountDeletion()
        }
    }

    func retryAccountDeletion() async throws {
        try await deletionFlight.run { try await sendPendingAccountDeletion() }
    }

    private func sendPendingAccountDeletion() async throws {
        let lease = accountLease
        guard let attempt = pendingDeletionAttempt, attempt.scope == lease.scope else {
            throw SupabaseError.notAuthenticated
        }
        let (data, response) = try await checkedData(for: attempt.request(baseURL: Config.supabaseURL, anonKey: Config.anonKey))
        try validate(lease)
        guard pendingDeletionAttempt == attempt else { throw CancellationError() }
        guard let http = response as? HTTPURLResponse else { throw SupabaseError.invalidURL }
        guard http.statusCode == 200 else {
            struct Failure: Decodable { let error: String; let retryWithFreshAppleAuthorization: Bool? }
            let failure = try? decoder.decode(Failure.self, from: data)
            if failure?.retryWithFreshAppleAuthorization == true { try storeDeletionAttempt(nil) }
            throw SupabaseError.httpError(statusCode: http.statusCode,
                message: failure?.error ?? "Deletion could not be completed. Retry to continue.")
        }
        struct Result: Decodable { let deleted: Bool }
        guard try decoder.decode(Result.self, from: data).deleted else {
            throw SupabaseError.decodingFailed("Account deletion was not confirmed.")
        }
        try validate(lease)
        try AccountDeletionFinalizer.finish(prepare: {
            try SharedListSyncEngine.shared.removeDeletedAccountData(scope: lease.scope)
            try AppGroupService.removeAccountData(scope: lease.scope)
            try prepareIdentityTransition(completingDeletion: true)
        }, persistSignedOutState: {
            try saveAuthState(PersistedAuthState(session: nil, deletionAttempt: nil))
        }, commit: {
            pendingDeletionAttempt = nil
            commitIdentityTransition(to: "guest")
            session = nil
        })
    }

    private func storeDeletionAttempt(_ attempt: AccountDeletionAttempt?) throws {
        try saveAuthState(PersistedAuthState(session: session, deletionAttempt: attempt))
        pendingDeletionAttempt = attempt
        if attempt != nil {
            proactiveRefresh?.cancel()
            refreshTask?.cancel()
            refreshTask = nil
            SharedListSyncEngine.shared.suspendNetworking()
        } else if let session { scheduleProactiveRefresh(for: session) }
    }

    /// One Keychain item makes session/proof changes atomic, including signout.
    /// An explicit signed-out envelope prevents fallback to an older session.
    private func saveAuthState(_ state: PersistedAuthState) throws {
        let encoded = try JSONEncoder().encode(state).base64EncodedString()
        guard KeychainService.set(encoded, forAccount: sessionKeychainAccount) else {
            throw SupabaseError.httpError(statusCode: 500, message: "Secure account storage could not be updated. Your previous session and deletion retry have been retained; try again.")
        }
    }

    // ── MARK: Private Helpers ────────────────────────────────────────────────

    /// Returns a valid access token, refreshing if needed.
    private func validToken() async throws -> String {
        guard !hasPendingAccountDeletion else {
            throw SupabaseError.httpError(statusCode: 409, message: "Account deletion is in progress. Open Settings to retry deletion.")
        }
        try validate(accountLease)
        guard let s = session else { throw SupabaseError.notAuthenticated }
        if s.expiresAt < Date().addingTimeInterval(60) {
            return try await refreshSession().accessToken
        }
        return s.accessToken
    }

    private func authRequest(path: String, body: [String: String]) async throws -> SupabaseSession {
        guard let url = URL(string: Config.supabaseURL + path) else { throw SupabaseError.invalidURL }
        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else { throw SupabaseError.encodingFailed }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody   = bodyData
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        let (data, response) = try await checkedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw SupabaseError.invalidURL }

        guard http.statusCode == 200 else {
            let msg = (try? decoder.decode(SupabaseErrorBody.self, from: data))?.displayMessage ?? "HTTP \(http.statusCode)"
            throw SupabaseError.httpError(statusCode: http.statusCode, message: msg)
        }

        do {
            let auth = try decoder.decode(AuthResponse.self, from: data)
            return SupabaseSession(
                accessToken:  auth.accessToken,
                refreshToken: auth.refreshToken,
                expiresAt:    Date().addingTimeInterval(TimeInterval(auth.expiresIn)),
                userId:       auth.user.id
            )
        } catch {
            throw SupabaseError.decodingFailed(error.localizedDescription)
        }
    }

    // ── Session persistence ──────────────────────────────────────────────────

    private func persist(session: SupabaseSession) throws {
        let scope = session.userId.lowercased()
        let changesAccount = scope != accountScope
        if changesAccount { try prepareIdentityTransition() }
        try saveAuthState(PersistedAuthState(session: session, deletionAttempt: pendingDeletionAttempt))
        if changesAccount { commitIdentityTransition(to: scope) }
        self.session = session
        NotificationCenter.default.post(name: .supabaseSessionRefreshed, object: nil)
        scheduleProactiveRefresh(for: session)
    }

    private var proactiveRefresh: Task<Void, Never>?

    /// Realtime sockets hold the JWT they joined with, so refresh shortly
    /// before expiry instead of waiting for the next REST call.
    private func scheduleProactiveRefresh(for session: SupabaseSession) {
        proactiveRefresh?.cancel()
        let delay = max(session.expiresAt.timeIntervalSinceNow - 120, 30)
        proactiveRefresh = Task { [weak self] in
            try? await Task.sleep(for: .seconds(delay))
            guard !Task.isCancelled, let self,
                  self.session?.refreshToken == session.refreshToken else { return }
            _ = try? await self.refreshSession()
        }
    }

    private func loadSessionFromKeychain() {
        guard let data = supabaseLoadData(account: sessionKeychainAccount) else { return }
        if let stored = try? JSONDecoder().decode(PersistedAuthState.self, from: data) {
            session = stored.session
            pendingDeletionAttempt = stored.deletionAttempt
        } else if let legacy = try? JSONDecoder().decode(SupabaseSession.self, from: data) {
            session = legacy
            if let proof = supabaseLoadData(account: deletionAttemptKey),
               let attempt = try? JSONDecoder().decode(AccountDeletionAttempt.self, from: proof),
               attempt.scope == legacy.userId.lowercased() { pendingDeletionAttempt = attempt }
        }
        guard let session else { return }
        identity.transition(to: session.userId.lowercased())
        accountGeneration = identity.lease.generation
        if !hasPendingAccountDeletion { scheduleProactiveRefresh(for: session) }
    }

}

// MARK: - KeychainService Data Helpers (file-private)

// The existing KeychainService stores/loads String. These helpers add Data
// variants for the session blob by base64-encoding, without touching the
// original UtilitiesKeychain.swift.

private func supabaseLoadData(account: String) -> Data? {
    guard let string = KeychainService.get(account: account) else { return nil }
    return Data(base64Encoded: string)
}
