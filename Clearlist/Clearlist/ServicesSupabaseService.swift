//
//  ServicesSupabaseService.swift
//  Clearlist
//
//  Supplementary Supabase helpers — bulk foreground sync.
//
//  All auth, session management, and core API communication live in
//  ServicesSupabaseManager.swift (SupabaseManager singleton). This file
//  delegates to that manager and adds:
//
//    SupabaseSyncService  — bulk push of all lists + items on app foreground.
//                          Call syncAll(context:) from ContentView on launch.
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
@MainActor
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
        let lease = AccountOperation.lease ?? SupabaseManager.shared.accountLease
        guard (try? SupabaseManager.shared.validate(lease)) != nil else { return }
        await AccountOperation.$lease.withValue(lease) {

        let manager = SupabaseManager.shared
        guard manager.isAuthenticated, let userId = manager.currentUserId else { return }

        let lists = (try? context.fetch(
            FetchDescriptor<ClearList>(
                predicate: #Predicate { $0.isArchived == false && $0.isTemplate == false }
            )
        )) ?? []

        // Shared lists sync through SharedListSyncEngine. Backing them up here
        // would push stale local snapshots over collaborators' newer edits.
        let pushable = lists.filter { $0.isEligibleForBackup(in: manager.accountScope) }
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
            guard (try? manager.validate(lease)) != nil else { return }
            for list in pushable {
                await syncList(list)
            }
        }

        }
    }

    /// Convenience: sync a single list and all its items immediately.
    /// Call this right after a list or item is saved in SwiftData for write-through behaviour.
    static func syncList(_ list: ClearList) async {
        let lease = AccountOperation.lease ?? SupabaseManager.shared.accountLease
        guard (try? SupabaseManager.shared.validate(lease)) != nil else { return }
        await AccountOperation.$lease.withValue(lease) {

        let manager = SupabaseManager.shared
        guard manager.isAuthenticated, list.isEligibleForBackup(in: manager.accountScope) else { return }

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
            guard (try? manager.validate(lease)) != nil else { return }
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
}
