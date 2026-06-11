//
//  ServicesSupabaseService.swift
//  Clearlist
//
//  Supplementary Supabase helpers — batch sync and recipe-share utilities.
//
//  All auth, session management, and core API communication live in
//  ServicesSupabaseManager.swift (SupabaseManager singleton). This file
//  delegates to that manager and adds:
//
//    SupabaseSyncService  — bulk push of all lists + items on app foreground.
//                          Call syncAll(context:) from ContentView on launch.
//    SupabaseRecipeService — resolves recipe share tokens for the future
//                            Recipe App cross-link flow.
//
//  NOTE: ServicesSupabaseManager.swift defines SupabaseError, SupabaseSession,
//  and all auth types. This file intentionally defines NONE of those to avoid
//  duplicate-type compile errors.
//

import Foundation
import SwiftData

// MARK: - Bulk Sync Service

/// Pushes the full local SwiftData state to Supabase in the background.
/// This is the "pull on launch / push on foreground" sync strategy described
/// in the architecture docs. CloudKit remains the authoritative real-time
/// device sync; Supabase gets an eventually-consistent cloud copy.
///
/// All operations are non-fatal. If any single row fails, the rest still proceed.
enum SupabaseSyncService {

    /// Push every non-archived list and its items to Supabase.
    /// Safe to call on every foreground — upserts are idempotent.
    ///
    /// EFFICIENCY: rows are batched into ONE bulk upsert per table (PostgREST
    /// accepts JSON arrays), so a typical foreground costs 2 requests instead
    /// of one per list + one per item. Items are chunked at 400 rows.
    /// A bulk statement is all-or-nothing, so:
    ///   • viewer-role shared lists are excluded (RLS rejects their writes,
    ///     which would poison the whole batch), and
    ///   • on any bulk failure we fall back to the per-list path so a single
    ///     bad row can't block everything else.
    static func syncAll(context: ModelContext) async {
        let manager = SupabaseManager.shared
        guard manager.isAuthenticated, let userId = manager.currentUserId else { return }

        let lists = (try? context.fetch(
            FetchDescriptor<ClearList>(
                predicate: #Predicate { $0.isArchived == false }
            )
        )) ?? []

        let pushable = lists.filter { !$0.isSharedViewer }
        guard !pushable.isEmpty else { return }

        let iso = ISO8601DateFormatter()
        let now = iso.string(from: Date())

        var listBodies:  [[String: Any]] = []
        var itemBodies:  [[String: Any]] = []

        for list in pushable {
            var listBody: [String: Any] = [
                "id":               list.id.uuidString,
                "user_id":          userId,
                "name":             list.name,
                "emoji":            list.emoji,
                "list_type":        list.listType.rawValue,
                "accent_color_hex": list.accentColorHex,
                "is_pinned":        list.isPinned,
                "is_archived":      list.isArchived,
                "is_permanent":     list.isPermanent,
                "updated_at":       iso.string(from: list.updatedAt)
            ]
            if let budget = list.budget { listBody["budget"] = budget }
            listBodies.append(listBody)

            for item in list.items {
                var itemBody: [String: Any] = [
                    "id":         item.id.uuidString,
                    "list_id":    list.id.uuidString,
                    "user_id":    userId,
                    "name":       item.name,
                    "emoji":      item.emoji,
                    "quantity":   item.quantity,
                    "unit":       item.unit,
                    "category":   item.category.rawValue,
                    "is_checked": item.isChecked,
                    "source":     "manual",
                    "sort_order": item.sortOrder,
                    "updated_at": now
                ]
                if let notes = item.notes, !notes.isEmpty { itemBody["notes"] = notes }
                if let price = item.estimatedPrice        { itemBody["price"] = price }
                if let recipe = item.recipeSource         { itemBody["recipe_source"] = recipe }
                itemBodies.append(itemBody)
            }
        }

        do {
            // Lists first — items FK-reference them.
            try await manager.upsertListRows(listBodies)
            for chunk in stride(from: 0, to: itemBodies.count, by: 400).map({
                Array(itemBodies[$0..<min($0 + 400, itemBodies.count)])
            }) {
                try await manager.upsertListItemRows(chunk)
            }
        } catch {
            // Bulk path rejected (one bad row fails the whole statement) —
            // degrade to per-list sequential sync so the rest still lands.
            for list in pushable {
                await syncList(list)
            }
        }
    }

    /// Convenience: sync a single list and all its items immediately.
    /// Call this right after a list or item is saved in SwiftData for write-through behaviour.
    static func syncList(_ list: ClearList) async {
        guard SupabaseManager.shared.isAuthenticated else { return }

        await SupabaseManager.shared.syncList(
            id:             list.id.uuidString,
            name:           list.name,
            emoji:          list.emoji,
            listType:       list.listType.rawValue,
            accentColorHex: list.accentColorHex,
            isPinned:       list.isPinned,
            isArchived:     list.isArchived,
            isPermanent:    list.isPermanent,
            budget:         list.budget,
            updatedAt:      list.updatedAt
        )

        for item in list.items {
            await SupabaseManager.shared.syncListItem(
                id:           item.id.uuidString,
                listId:       list.id.uuidString,
                name:         item.name,
                emoji:        item.emoji,
                quantity:     item.quantity,
                unit:         item.unit,
                category:     item.category.rawValue,
                isChecked:    item.isChecked,
                notes:        item.notes,
                price:        item.estimatedPrice,
                recipeSource: item.recipeSource,
                sortOrder:    item.sortOrder
            )
        }
    }
}

// MARK: - Recipe Service

/// Resolves Supabase recipe share tokens into full ingredient lists.
/// Used by the deep link handler: `clearlist://recipe?code=XXXXXX`
enum SupabaseRecipeService {

    // MARK: Models

    struct ResolvedRecipe: Decodable {
        let recipeId:    String
        let title:       String
        let description: String?
        let servings:    Int
        let cuisine:     String?
        let ingredients: [ResolvedIngredient]
        let steps:       [ResolvedStep]?
        let tags:        [String]?

        enum CodingKeys: String, CodingKey {
            case recipeId    = "recipe_id"
            case title, description, servings, cuisine, ingredients, steps, tags
        }
    }

    struct ResolvedIngredient: Decodable, Identifiable {
        let id:         String
        let name:       String
        let emoji:      String?
        let quantity:   Double
        let unit:       String
        let category:   String
        let notes:      String?
        let isOptional: Bool

        enum CodingKeys: String, CodingKey {
            case id, name, emoji, quantity, unit, category, notes
            case isOptional = "is_optional"
        }
    }

    struct ResolvedStep: Decodable {
        let stepNumber:    Int
        let instruction:   String
        let durationMins:  Int?

        enum CodingKeys: String, CodingKey {
            case stepNumber   = "step_number"
            case instruction
            case durationMins = "duration_mins"
        }
    }

    // MARK: Resolve share token

    /// Resolves a 6-8 character share code to a full recipe.
    /// Does NOT require authentication — share codes are self-authenticating.
    /// Falls back to `SupabaseManager.fetchRecipe(shareCode:)` for simple lookups.
    static func resolveShareToken(_ token: String) async throws -> ResolvedRecipe {
        struct Params: Encodable { let p_token: String }
        let body = try JSONEncoder().encode(Params(p_token: token))

        guard let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/rpc/resolve_recipe_share") else {
            throw SupabaseError.invalidURL
        }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody   = body
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json",              forHTTPHeaderField: "Content-Type")
        // Use user JWT if available, else anon
        if let session = SupabaseManager.shared.session {
            request.setValue("Bearer \(session.accessToken)", forHTTPHeaderField: "Authorization")
        } else {
            request.setValue("Bearer \(SupabaseManager.Config.anonKey)", forHTTPHeaderField: "Authorization")
        }

        let (data, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw SupabaseError.invalidURL }

        guard http.statusCode == 200 else {
            throw SupabaseError.httpError(statusCode: http.statusCode, message: "Recipe resolve failed")
        }

        do {
            return try JSONDecoder().decode(ResolvedRecipe.self, from: data)
        } catch {
            throw SupabaseError.decodingFailed(error.localizedDescription)
        }
    }
}
