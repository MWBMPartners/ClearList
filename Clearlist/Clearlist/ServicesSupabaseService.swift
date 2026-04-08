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
import Combine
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
    static func syncAll(context: ModelContext) async {
        guard await SupabaseManager.shared.isAuthenticated else { return }

        let lists = (try? context.fetch(
            FetchDescriptor<ClearList>(
                predicate: #Predicate { $0.isArchived == false }
            )
        )) ?? []

        await withTaskGroup(of: Void.self) { group in
            for list in lists {
                let lid   = list.id.uuidString
                let lname = list.name
                let lemo  = list.emoji
                let ltype = list.listType.rawValue
                let lhex  = list.accentColorHex
                let lpin  = list.isPinned
                let larc  = list.isArchived
                let lperm = list.isPermanent
                let lbud  = list.budget
                let lupd  = list.updatedAt

                group.addTask {
                    await SupabaseManager.shared.syncList(
                        id:             lid,
                        name:           lname,
                        emoji:          lemo,
                        listType:       ltype,
                        accentColorHex: lhex,
                        isPinned:       lpin,
                        isArchived:     larc,
                        isPermanent:    lperm,
                        budget:         lbud,
                        updatedAt:      lupd
                    )
                }

                for item in list.items {
                    let iid  = item.id.uuidString
                    let inam = item.name
                    let iemo = item.emoji
                    let iqty = item.quantity
                    let iunt = item.unit
                    let icat = item.category.rawValue
                    let ichk = item.isChecked
                    let inot = item.notes
                    let iprc = item.estimatedPrice
                    let irec = item.recipeSource
                    let iord = item.sortOrder

                    group.addTask {
                        await SupabaseManager.shared.syncListItem(
                            id:           iid,
                            listId:       lid,
                            name:         inam,
                            emoji:        iemo,
                            quantity:     iqty,
                            unit:         iunt,
                            category:     icat,
                            isChecked:    ichk,
                            notes:        inot,
                            price:        iprc,
                            recipeSource: irec,
                            sortOrder:    iord
                        )
                    }
                }
            }
        }
    }

    /// Convenience: sync a single list and all its items immediately.
    /// Call this right after a list or item is saved in SwiftData for write-through behaviour.
    static func syncList(_ list: ClearList) async {
        guard await SupabaseManager.shared.isAuthenticated else { return }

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
        if let session = await SupabaseManager.shared.session {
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
