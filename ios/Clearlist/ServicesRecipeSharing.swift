//
//  ServicesRecipeSharing.swift
//  Clearlist
//
//  A recipe on a shared plan (ClearList V2; android/docs/API_CONTRACT.md §16.3–§16.5): its author's copy on the server,
//  what the plan's members may read of it, and the recipes a member can open. Online only, never queued. Someone else's
//  recipe is kept in memory only, never written into the library. A server without the migration (404 PGRST202) hides
//  sharing; the plan still works.
//
//  Refusal words are OWNER REVIEW.
//

import Foundation
import Observation
import SwiftData

nonisolated enum RecipeWire {
    static let savePath = "/rest/v1/rpc/clearlist_save_recipe"
    static let readPath = "/rest/v1/rpc/clearlist_read_recipe"
    static let sharePath = "/rest/v1/rpc/clearlist_share_recipe"
    static let linkedPath = "/rest/v1/rpc/clearlist_linked_recipes"
    static func deletePath(_ recipe: UUID) -> String { "/rest/v1/recipes?id=eq.\(recipe.uuidString.lowercased())" }

    /// What the plan's members may read. Nothing until the author says so.
    nonisolated enum Share: String, CaseIterable, Identifiable, Sendable {
        case none, recipe, withDietary = "with_dietary"
        var id: String { rawValue }
        // OWNER REVIEW.
        var title: String {
            switch self {
            case .none: "Nothing"
            case .recipe: "The recipe"
            case .withDietary: "The recipe and my dietary notes"
            }
        }
    }

    nonisolated struct Saved: Equatable, Sendable {
        /// Another device saved since, or the server's copy is gone (`revision` 0). Nothing was stored.
        var isConflict: Bool
        var revision: Int
    }

    nonisolated struct Read: Equatable, Sendable {
        var revision: Int
        var mine: Bool
        var document: RecipeDocument?
        var dietaryWithheld: Bool
    }

    nonisolated struct Linked: Equatable, Sendable {
        var linkID: UUID
        var recipeID: UUID
        var name: String
        var revision: Int
        var mine: Bool
        /// The author's own choice; nil on others'.
        var share: Share?
    }

    private static func lower(_ id: UUID) -> String { id.uuidString.lowercased() }
    private static func object(_ data: Data) -> [String: Any]? { (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] }

    static func saveBody(recipe: UUID, document: String, revision: Int) -> [String: Any] {
        ["p_recipe": lower(recipe), "p_document": document, "p_revision": revision]
    }

    static func readBody(recipe: UUID) -> [String: Any] { ["p_recipe": lower(recipe)] }

    static func shareBody(project: UUID, link: UUID, share: Share) -> [String: Any] {
        ["p_project": lower(project), "p_link": lower(link), "p_share": share.rawValue]
    }

    static func linkedBody(project: UUID) -> [String: Any] { ["p_project": lower(project)] }

    static func saved(_ data: Data) -> Saved? {
        guard let object = object(data), let status = object["status"] as? String, ["saved", "conflict"].contains(status),
              let revision = object["revision"] as? Int else { return nil }
        return Saved(isConflict: status == "conflict", revision: revision)
    }

    static func read(_ data: Data) -> Read? {
        guard let object = object(data), let revision = object["revision"] as? Int else { return nil }
        // The document is JSON in the reply, or its text.
        let text = (object["document"] as? String) ?? (object["document"] as? [String: Any])
            .flatMap { try? JSONSerialization.data(withJSONObject: $0) }.map { String(decoding: $0, as: UTF8.self) }
        return Read(revision: revision, mine: object["mine"] as? Bool ?? false, document: text.flatMap(RecipeDocument.decode),
                    dietaryWithheld: object["dietaryWithheld"] as? Bool ?? false)
    }

    static func linked(_ data: Data) -> [Linked]? {
        guard let rows = object(data)?["recipes"] as? [[String: Any]] else { return nil }
        return rows.compactMap { row in
            guard let link = (row["linkId"] as? String).flatMap(UUID.init(uuidString:)),
                  let recipe = (row["recipeId"] as? String).flatMap(UUID.init(uuidString:)) else { return nil }
            return Linked(linkID: link, recipeID: recipe, name: row["name"] as? String ?? "Recipe", revision: row["revision"] as? Int ?? 0,
                          mine: row["mine"] as? Bool ?? false, share: (row["share"] as? String).flatMap(Share.init(rawValue:)))
        }
    }

    enum Refusal: Equatable, Sendable {
        /// 404 PGRST202: the migration isn't live.
        case unavailable
        case accountUnavailable, forbidden, readOnly, targetUnavailable, rateLimited, invalidRequest, tooMany, conflict
        case other(Int)
    }

    static func refusal(status: Int, data: Data) -> Refusal {
        let object = object(data)
        let code = object?["code"] as? String, hint = object?["hint"] as? String
        if status == 404 && code == "PGRST202" { return .unavailable }
        switch (code, hint) {
        case ("42501", "account_unavailable"): return .accountUnavailable
        case ("42501", "read_only"): return .readOnly
        case ("42501", "target_unavailable"): return .targetUnavailable
        case ("42501", "rate_limited"): return .rateLimited
        case ("42501", _): return .forbidden
        case ("22023", _): return .invalidRequest
        case ("23514", "too_many"): return .tooMany
        default: return .other(status)
        }
    }

    // OWNER REVIEW: every refusal text. No promises.
    static func message(for refusal: Refusal) -> String {
        switch refusal {
        case .unavailable: return "Sharing recipes isn't available yet."
        case .targetUnavailable: return "That recipe can't be opened."
        case .rateLimited: return "Too many changes for now. Try again in an hour."
        case .tooMany: return "You've reached the limit of shared recipes."
        case .readOnly: return "You can only view this plan."
        case .conflict: return "This recipe changed on another device. Open it to choose which to keep."
        case .forbidden: return "You can't do this on this plan."
        case .accountUnavailable, .invalidRequest, .other: return "That didn't go through. Try again."
        }
    }
}

struct RecipeSharingError: LocalizedError {
    let refusal: RecipeWire.Refusal
    var errorDescription: String? { RecipeWire.message(for: refusal) }
}

extension SupabaseManager {
    private func recipeRequest(_ path: String, method: String = "POST", body: [String: Any]? = nil) async throws -> Data {
        let reply = try await billRequest(path: path, method: method, body: body)
        guard (200..<300).contains(reply.status) else {
            throw RecipeSharingError(refusal: RecipeWire.refusal(status: reply.status, data: reply.data))
        }
        return reply.data
    }

    func saveRecipe(_ id: UUID, document: String, revision: Int) async throws -> RecipeWire.Saved {
        let data = try await recipeRequest(RecipeWire.savePath, body: RecipeWire.saveBody(recipe: id, document: document, revision: revision))
        guard let saved = RecipeWire.saved(data) else { throw SupabaseError.decodingFailed("clearlist_save_recipe") }
        return saved
    }

    func readRecipe(_ id: UUID) async throws -> RecipeWire.Read {
        let data = try await recipeRequest(RecipeWire.readPath, body: RecipeWire.readBody(recipe: id))
        guard let read = RecipeWire.read(data) else { throw SupabaseError.decodingFailed("clearlist_read_recipe") }
        return read
    }

    func shareRecipe(project: UUID, link: UUID, share: RecipeWire.Share) async throws {
        _ = try await recipeRequest(RecipeWire.sharePath, body: RecipeWire.shareBody(project: project, link: link, share: share))
    }

    func linkedRecipes(project: UUID) async throws -> [RecipeWire.Linked] {
        let data = try await recipeRequest(RecipeWire.linkedPath, body: RecipeWire.linkedBody(project: project))
        guard let linked = RecipeWire.linked(data) else { throw SupabaseError.decodingFailed("clearlist_linked_recipes") }
        return linked
    }

    func deleteSharedRecipe(_ id: UUID) async throws {
        _ = try await recipeRequest(RecipeWire.deletePath(id), method: "DELETE")
    }
}

/// The recipes of the shared plans seen this run, and the writes of the person's own.
@MainActor
@Observable
final class RecipeShareStore {
    private(set) var linked: [UUID: [RecipeWire.Linked]] = [:]
    /// Other people's recipes, as last read. In memory only.
    private(set) var reads: [UUID: RecipeWire.Read] = [:]
    /// The server has no recipe functions: sharing stays hidden.
    private(set) var isUnavailable = false
    @ObservationIgnored private let supabase: SupabaseManager

    init(supabase: SupabaseManager) { self.supabase = supabase }

    func reset() {
        linked = [:]
        reads = [:]
        isUnavailable = false
    }

    /// The plan's recipes the person can open. Offline, what was read this run stays.
    func refresh(_ projectID: UUID) async {
        guard supabase.isAuthenticated else { return }
        let scope = supabase.accountScope
        do {
            let fetched = try await supabase.linkedRecipes(project: projectID)
            guard scope == supabase.accountScope else { return }
            linked[projectID] = fetched
            isUnavailable = false
            // A recipe no longer shared, or edited since, isn't shown from memory.
            let open = Dictionary(linked.values.joined().map { ($0.recipeID, $0.revision) }, uniquingKeysWith: max)
            reads = reads.filter { open[$0.key] == $0.value.revision }
        } catch let error as RecipeSharingError {
            if error.refusal == .unavailable { isUnavailable = true }
            if error.refusal == .unavailable || error.refusal == .forbidden { linked[projectID] = nil; reads = [:] }
        } catch {}
    }

    /// Someone's recipe, to show while the plan is open.
    func read(_ recipeID: UUID) async throws -> RecipeWire.Read {
        if let held = reads[recipeID] { return held }
        let scope = supabase.accountScope
        let read = try await supabase.readRecipe(recipeID)
        if scope == supabase.accountScope { reads[recipeID] = read }
        return read
    }

    /// Sends the author's recipe: before its first link on a shared plan, and after each edit from then on. False for a
    /// conflict: another device saved since, and the person chooses (`resolve`).
    @discardableResult
    func publish(_ recipe: Recipe) async throws -> Bool {
        guard let text = recipe.document?.encoded() else { throw RecipeSharingError(refusal: .invalidRequest) }
        let saved: RecipeWire.Saved
        do {
            saved = try await supabase.saveRecipe(recipe.id, document: text, revision: recipe.sharedRevision ?? 0)
        } catch let error as RecipeSharingError where error.refusal == .unavailable {
            isUnavailable = true
            throw error
        }
        guard !recipe.isDeleted else { return true }
        if saved.isConflict { return false }
        if recipe.sharedRevision != saved.revision { recipe.sharedRevision = saved.revision }
        return true
    }

    /// After a conflict: keep this device's recipe, or take the server's.
    func resolve(_ recipe: Recipe, keepMine: Bool) async throws {
        let server: RecipeWire.Read?
        do { server = try await supabase.readRecipe(recipe.id) } catch let error as RecipeSharingError where error.refusal == .targetUnavailable {
            server = nil   // Gone from the server.
        }
        guard !recipe.isDeleted else { return }
        if keepMine {
            recipe.sharedRevision = server?.revision ?? 0
            try await publish(recipe)
        } else if let server, let document = server.document {
            recipe.apply(document)
            recipe.sharedRevision = server.revision
        }
    }

    func share(_ share: RecipeWire.Share, project: UUID, link: UUID) async throws {
        try await supabase.shareRecipe(project: project, link: link, share: share)
        await refresh(project)
    }

    /// Deleting a recipe that was put on a plan: the server's copy first, so it can't be left behind.
    func deleteShared(_ recipe: Recipe) async throws {
        guard recipe.sharedRevision != nil, supabase.isAuthenticated else { return }
        try await supabase.deleteSharedRecipe(recipe.id)
    }
}
