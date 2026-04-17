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
#if canImport(UIKit)
import UIKit
#endif

// MARK: - Configuration

extension SupabaseManager {
    enum Config {
        static let supabaseURL     = "https://awflqeelefizohkgcopn.supabase.co"
        static let anonKey         = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImF3ZmxxZWVsZWZpem9oa2djb3BuIiwicm9sZSI6ImFub24iLCJpYXQiOjE3NzQ1NTYxMTAsImV4cCI6MjA5MDEzMjExMH0.HcuCph7ASp6ct330gjTTiL5qgTDcHUNJLToOzJfJQ5M"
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

// MARK: - Errors

enum SupabaseError: LocalizedError {
    case notAuthenticated
    case invalidURL
    case encodingFailed
    case httpError(statusCode: Int, message: String)
    case decodingFailed(String)
    case rateLimited(String)

    var errorDescription: String? {
        switch self {
        case .notAuthenticated:        return "Not signed in to Supabase."
        case .invalidURL:              return "Invalid Supabase URL."
        case .encodingFailed:          return "Failed to encode the request."
        case .httpError(let c, let m): return "Supabase error \(c): \(m)"
        case .decodingFailed(let s):   return "Could not decode Supabase response: \(s)"
        case .rateLimited(let m):      return m
        }
    }
}

// MARK: - SupabaseManager

/// Singleton that manages Supabase auth, REST calls, and Edge Function invocations.
/// All async methods are safe to call from any actor context.
@MainActor
final class SupabaseManager: ObservableObject {

    static let shared = SupabaseManager()

    // Published so Views can react to sign-in/out without explicit observation.
    @Published private(set) var session: SupabaseSession?

    private let sessionKeychainAccount = "supabaseSession"
    private let decoder = JSONDecoder()

    private init() {
        loadSessionFromKeychain()
    }

    // ── Computed ────────────────────────────────────────────────────────────

    /// True if a session exists (access token may be expired but refresh token is still valid).
    /// All API calls go through `validToken()` which silently refreshes when needed.
    var isAuthenticated: Bool { session != nil }

    var currentUserId: String? { session?.userId }

    // ── MARK: Auth ───────────────────────────────────────────────────────────

    /// Sign up with email + password. Returns the new session.
    @discardableResult
    func signUp(email: String, password: String) async throws -> SupabaseSession {
        let session = try await authRequest(
            path: "/auth/v1/signup",
            body: ["email": email, "password": password]
        )
        persist(session: session)
        return session
    }

    /// Sign in with email + password.
    @discardableResult
    func signIn(email: String, password: String) async throws -> SupabaseSession {
        let session = try await authRequest(
            path: "/auth/v1/token?grant_type=password",
            body: ["email": email, "password": password]
        )
        persist(session: session)
        return session
    }

    /// Sign out — clears the local session.
    func signOut() {
        session = nil
        KeychainService.set(nil, forAccount: sessionKeychainAccount)
        // Optionally hit the Supabase sign-out endpoint to revoke the token server-side.
        // Not strictly required — the JWT will just expire naturally.
    }

    /// Refresh the access token using the stored refresh token.
    /// Called automatically by request methods when the access token is expired.
    @discardableResult
    func refreshSession() async throws -> SupabaseSession {
        guard let current = session else { throw SupabaseError.notAuthenticated }
        let newSession = try await authRequest(
            path: "/auth/v1/token?grant_type=refresh_token",
            body: ["refresh_token": current.refreshToken]
        )
        persist(session: newSession)
        return newSession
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

        let (data, response) = try await URLSession.shared.data(for: request)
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
            persist(session: newSession)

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

        _ = try? await URLSession.shared.data(for: request)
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
        guard let userId = currentUserId else { return }
        var body: [String: Any] = [
            "id": id, "user_id": userId, "name": name, "emoji": emoji,
            "list_type": listType, "accent_color": accentColorHex,
            "is_pinned": isPinned, "is_archived": isArchived,
            "is_permanent": isPermanent,
            "updated_at": Self.iso8601.string(from: updatedAt)
        ]
        if let b = budget { body["budget"] = b }
        try? await post("grocery_lists", body: body, upsert: true)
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
        guard let userId = currentUserId else { return }
        var body: [String: Any] = [
            "id": id, "list_id": listId, "user_id": userId,
            "name": name, "emoji": emoji, "quantity": quantity,
            "unit": unit, "category": category, "is_checked": isChecked,
            "source": "manual", "sort_order": sortOrder,
            "updated_at": Self.iso8601.string(from: Date())
        ]
        if let n = notes,        !n.isEmpty { body["notes"] = n }
        if let p = price                    { body["price"] = p }
        if let r = recipeSource             { body["recipe_source"] = r }
        try? await post("list_items", body: body, upsert: true)
    }

    /// Marks a list as archived in Supabase (soft delete — preserves data for analytics).
    func deleteList(id: String) async {
        try? await patch("grocery_lists?id=eq.\(id)", body: ["is_archived": true])
    }

    // ── MARK: Receipt Parsing (Edge Function) ────────────────────────────────

    /// Sends a receipt image to the Supabase Edge Function for Claude Vision parsing.
    /// The image is resized and base64-encoded before sending; OCR text is included
    /// as supplementary context. Returns the parsed receipt response including scan counts.
    ///
    /// Throws `SupabaseError.rateLimited` if the daily limit is reached.
    /// Throws `SupabaseError.notAuthenticated` if no valid session exists.
    #if canImport(UIKit)
    func parseReceipt(image: UIImage, ocrText: String) async throws -> SupabaseReceiptResponse {
        let token = try await validToken()
        guard let url = URL(string: "\(Config.edgeFunctionURL)/parse-receipt") else {
            throw SupabaseError.invalidURL
        }

        // Resize to ≤1568px and encode as base64 JPEG
        let resized = resizeForVision(image)
        guard let jpegData = resized.jpegData(compressionQuality: 0.85) else {
            throw SupabaseError.encodingFailed
        }
        let imageBase64 = jpegData.base64EncodedString()

        var bodyDict: [String: String] = ["imageBase64": imageBase64]
        if !ocrText.isEmpty { bodyDict["ocrText"] = ocrText }
        guard let bodyData = try? JSONSerialization.data(withJSONObject: bodyDict) else {
            throw SupabaseError.encodingFailed
        }

        var request = URLRequest(url: url, timeoutInterval: 60)
        request.httpMethod = "POST"
        request.httpBody   = bodyData
        request.setValue("Bearer \(token)",  forHTTPHeaderField: "Authorization")
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        let (data, response) = try await URLSession.shared.data(for: request)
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

    private func resizeForVision(_ image: UIImage) -> UIImage {
        let maxDimension: CGFloat = 1568
        let size = image.size
        let longestSide = max(size.width, size.height)
        guard longestSide > maxDimension else { return image }
        let scale = maxDimension / longestSide
        let newSize = CGSize(width: size.width * scale, height: size.height * scale)
        let renderer = UIGraphicsImageRenderer(size: newSize)
        return renderer.image { _ in image.draw(in: CGRect(origin: .zero, size: newSize)) }
    }
    #endif

    /// Text-only overload for the offline queue (no image available).
    func parseReceipt(ocrText: String) async throws -> SupabaseReceiptResponse {
        let token = try await validToken()
        guard let url = URL(string: "\(Config.edgeFunctionURL)/parse-receipt") else {
            throw SupabaseError.invalidURL
        }

        let bodyDict: [String: String] = ["ocrText": ocrText]
        guard let bodyData = try? JSONSerialization.data(withJSONObject: bodyDict) else {
            throw SupabaseError.encodingFailed
        }

        var request = URLRequest(url: url, timeoutInterval: 60)
        request.httpMethod = "POST"
        request.httpBody   = bodyData
        request.setValue("Bearer \(token)",  forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        let (data, response) = try await URLSession.shared.data(for: request)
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

        let (data, response) = try await URLSession.shared.data(for: request)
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

        let (data, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
            throw SupabaseError.httpError(statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0, message: "Ingredients fetch failed")
        }
        return try decoder.decode([SharedRecipeIngredient].self, from: data)
    }

    /// Records that the authenticated user imported a recipe into a list.
    /// Non-fatal: if this fails, the import still succeeds — only the counter is affected.
    func recordRecipeImport(recipeId: String, listId: String?) async {
        var body: [String: Any] = ["recipe_id": recipeId]
        if let listId { body["list_id"] = listId }
        try? await post("recipe_imports", body: body)
    }

    // ── MARK: Private Helpers ────────────────────────────────────────────────

    /// Returns a valid access token, refreshing if needed.
    func validToken() async throws -> String {
        guard let s = session else { throw SupabaseError.notAuthenticated }
        if s.isExpired {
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

        let (data, response) = try await URLSession.shared.data(for: request)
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

    // ── Shared REST Helpers ────────────────────────────────────────────────

    /// Shared ISO-8601 JSON decoder used by all Supabase services.
    static let sharedDecoder: JSONDecoder = {
        let d = JSONDecoder()
        d.dateDecodingStrategy = .iso8601
        return d
    }()

    /// Shared ISO-8601 date formatter — avoids re-allocating on every API call.
    static let iso8601: ISO8601DateFormatter = ISO8601DateFormatter()

    /// Convenience: build an authenticated GET request and decode the response.
    func get<T: Decodable>(_ path: String, as type: T.Type) async throws -> T {
        let token = try await validToken()
        guard let url = URL(string: "\(Config.supabaseURL)/rest/v1/\(path)") else {
            throw SupabaseError.invalidURL
        }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")

        let (data, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw SupabaseError.httpError(
                statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0,
                message: "GET \(path) failed"
            )
        }
        return try Self.sharedDecoder.decode(type, from: data)
    }

    /// Convenience: build an authenticated POST (insert/upsert) request.
    /// Set `upsert` to true for upsert-on-conflict behavior.
    @discardableResult
    func post(_ path: String, body: [String: Any], upsert: Bool = false) async throws -> (Data, HTTPURLResponse) {
        let token = try await validToken()
        guard let url = URL(string: "\(Config.supabaseURL)/rest/v1/\(path)"),
              let bodyData = try? JSONSerialization.data(withJSONObject: body)
        else { throw SupabaseError.encodingFailed }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue(
            upsert ? "resolution=merge-duplicates,return=minimal" : "return=minimal",
            forHTTPHeaderField: "Prefer"
        )

        let (data, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw SupabaseError.httpError(
                statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0,
                message: "POST \(path) failed"
            )
        }
        return (data, http)
    }

    /// Convenience: build an authenticated PATCH (update) request.
    @discardableResult
    func patch(_ path: String, body: [String: Any]) async throws -> (Data, HTTPURLResponse) {
        let token = try await validToken()
        guard let url = URL(string: "\(Config.supabaseURL)/rest/v1/\(path)"),
              let bodyData = try? JSONSerialization.data(withJSONObject: body)
        else { throw SupabaseError.encodingFailed }

        var request = URLRequest(url: url)
        request.httpMethod = "PATCH"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("return=minimal",   forHTTPHeaderField: "Prefer")

        let (data, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw SupabaseError.httpError(
                statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0,
                message: "PATCH \(path) failed"
            )
        }
        return (data, http)
    }

    /// Convenience: build an authenticated PATCH with custom Prefer header.
    /// Returns the raw HTTPURLResponse so callers can inspect headers (e.g., Content-Range for conflict detection).
    @discardableResult
    func patchReturningResponse(_ path: String, body: [String: Any], prefer: String) async throws -> HTTPURLResponse {
        let token = try await validToken()
        guard let url = URL(string: "\(Config.supabaseURL)/rest/v1/\(path)"),
              let bodyData = try? JSONSerialization.data(withJSONObject: body)
        else { throw SupabaseError.encodingFailed }

        var request = URLRequest(url: url)
        request.httpMethod = "PATCH"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue(prefer,             forHTTPHeaderField: "Prefer")

        let (_, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw SupabaseError.httpError(statusCode: 0, message: "PATCH \(path) failed")
        }
        return http
    }

    /// Convenience: POST to a Supabase Edge Function. Fire-and-forget safe.
    @discardableResult
    func edgeFunctionPost(_ functionName: String, body: [String: Any], timeout: TimeInterval = 30) async throws -> (Data, HTTPURLResponse) {
        let token = try await validToken()
        guard let url = URL(string: "\(Config.edgeFunctionURL)/\(functionName)"),
              let bodyData = try? JSONSerialization.data(withJSONObject: body)
        else { throw SupabaseError.encodingFailed }

        var request = URLRequest(url: url, timeoutInterval: timeout)
        request.httpMethod = "POST"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        let (data, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw SupabaseError.httpError(
                statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0,
                message: "Edge function \(functionName) failed"
            )
        }
        return (data, http)
    }

    /// Convenience: build an authenticated DELETE request.
    func delete(_ path: String) async throws {
        let token = try await validToken()
        guard let url = URL(string: "\(Config.supabaseURL)/rest/v1/\(path)") else {
            throw SupabaseError.invalidURL
        }
        var request = URLRequest(url: url)
        request.httpMethod = "DELETE"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")

        let (_, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw SupabaseError.httpError(
                statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0,
                message: "DELETE \(path) failed"
            )
        }
    }

    // ── Session persistence ──────────────────────────────────────────────────

    private func persist(session: SupabaseSession) {
        self.session = session
        if let data = try? JSONEncoder().encode(session) {
            supabaseSaveData(data, account: sessionKeychainAccount)
        }
    }

    private func loadSessionFromKeychain() {
        guard let data = supabaseLoadData(account: sessionKeychainAccount),
              let stored = try? JSONDecoder().decode(SupabaseSession.self, from: data)
        else { return }
        // Always restore the session — validToken() will refresh the access token if expired.
        // Supabase refresh tokens last 30+ days; only discard if impossibly old (>60 days).
        guard stored.expiresAt > Date().addingTimeInterval(-60 * 24 * 60 * 60) else { return }
        session = stored
        // Proactively refresh in the background if the access token is already expired
        if stored.isExpired {
            Task { try? await refreshSession() }
        }
    }
}

// MARK: - KeychainService Data Helpers (file-private)

// The existing KeychainService stores/loads String. These helpers add Data
// variants for the session blob by base64-encoding, without touching the
// original UtilitiesKeychain.swift.

private func supabaseSaveData(_ data: Data, account: String) {
    KeychainService.set(data.base64EncodedString(), forAccount: account)
}

private func supabaseLoadData(account: String) -> Data? {
    guard let string = KeychainService.get(account: account) else { return nil }
    return Data(base64Encoded: string)
}
