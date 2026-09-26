//
//  ServicesSharedListItemMerge.swift
//  Clearlist
//
//  The replicated fields of a shared ListItem, and the three-way merge used
//  when a collaborator's change arrives while local edits are still unsent.
//

import Foundation

struct SyncedItemFields: Equatable, Codable {
    var name: String
    var emoji: String
    var quantity: Double
    var unit: String
    var category: String
    var isChecked: Bool
    var sortOrder: Int
    var notes: String?
    var price: Double?
    var recipeSource: String?
    var checkedBy: String?
    /// Whole seconds: the server returns microseconds, so a round trip must
    /// not look like an edit.
    var checkedAt: Int?

    init(_ item: ListItem) {
        name = item.name
        emoji = item.emoji
        quantity = item.quantity
        unit = item.unit
        category = item.category.rawValue
        isChecked = item.isChecked
        sortOrder = item.sortOrder
        notes = item.notes
        price = item.estimatedPrice
        recipeSource = item.recipeSource
        checkedBy = item.checkedBy
        checkedAt = item.checkedAt.map { Int($0.timeIntervalSince1970) }
    }

    /// Remote values, keeping the local emoji/category when the server's are
    /// missing or unknown to this app version.
    init(_ remote: RemoteListItem, fallback item: ListItem) {
        name = remote.name
        emoji = remote.emoji.flatMap { $0.isEmpty ? nil : $0 } ?? item.emoji
        quantity = remote.quantity
        unit = remote.unit
        category = AisleCategory(rawValue: remote.category) != nil ? remote.category : item.category.rawValue
        isChecked = remote.isChecked
        sortOrder = remote.sortOrder
        notes = remote.notes
        price = remote.price
        recipeSource = remote.recipeSource
        checkedBy = remote.checkedBy
        checkedAt = SupabaseTimestamp.parse(remote.checkedAt).map { Int($0.timeIntervalSince1970) }
    }

    /// Remote state with every field the user changed locally since `base`
    /// kept. Without a base, remote wins outright.
    func merging(localEdits local: SyncedItemFields, since base: SyncedItemFields?) -> SyncedItemFields {
        guard let base else { return self }
        var result = self
        func keep<T: Equatable>(_ field: WritableKeyPath<SyncedItemFields, T>) {
            if local[keyPath: field] != base[keyPath: field] {
                result[keyPath: field] = local[keyPath: field]
            }
        }
        keep(\.name); keep(\.emoji); keep(\.quantity); keep(\.unit)
        keep(\.category); keep(\.sortOrder); keep(\.notes); keep(\.price)
        keep(\.recipeSource)
        // Checked state, who and when travel together.
        if local.isChecked != base.isChecked {
            result.isChecked = local.isChecked
            result.checkedBy = local.checkedBy
            result.checkedAt = local.checkedAt
        }
        return result
    }

    /// Column → value for fields that differ from `base`, ready for PATCH.
    var fullBodyFields: [String: Any] {
        ["name": name, "emoji": emoji, "quantity": quantity, "unit": unit,
         "category": category, "is_checked": isChecked, "sort_order": sortOrder,
         "notes": notes.map { $0 as Any } ?? NSNull(),
         "price": price.map { $0 as Any } ?? NSNull(),
         "recipe_source": recipeSource.map { $0 as Any } ?? NSNull(),
         "checked_by": checkedBy.map { $0 as Any } ?? NSNull(),
         "checked_at": checkedAt.map { SupabaseTimestamp.string(from: Date(timeIntervalSince1970: TimeInterval($0))) as Any } ?? NSNull()]
    }

    func changes(since base: SyncedItemFields) -> [String: Any] {
        var patch: [String: Any] = [:]
        func add<T: Equatable>(_ column: String, _ field: KeyPath<SyncedItemFields, T>, _ value: (T) -> Any) {
            if self[keyPath: field] != base[keyPath: field] { patch[column] = value(self[keyPath: field]) }
        }
        add("name", \.name) { $0 }
        add("emoji", \.emoji) { $0 }
        add("quantity", \.quantity) { $0 }
        add("unit", \.unit) { $0 }
        add("category", \.category) { $0 }
        add("sort_order", \.sortOrder) { $0 }
        add("notes", \.notes) { $0.map { $0 as Any } ?? NSNull() }
        add("price", \.price) { $0.map { $0 as Any } ?? NSNull() }
        add("recipe_source", \.recipeSource) { $0.map { $0 as Any } ?? NSNull() }
        if isChecked != base.isChecked || checkedBy != base.checkedBy || checkedAt != base.checkedAt {
            patch["is_checked"] = isChecked
            patch["checked_by"] = checkedBy ?? NSNull()
            patch["checked_at"] = checkedAt.map {
                SupabaseTimestamp.string(from: Date(timeIntervalSince1970: TimeInterval($0)))
            } ?? NSNull()
        }
        return patch
    }

    func apply(to item: ListItem) {
        if item.name != name { item.name = name }
        if item.emoji != emoji { item.emoji = emoji }
        if item.quantity != quantity { item.quantity = quantity }
        if item.unit != unit { item.unit = unit }
        if let aisle = AisleCategory(rawValue: category), item.category != aisle { item.category = aisle }
        if item.isChecked != isChecked { item.isChecked = isChecked }
        if item.sortOrder != sortOrder { item.sortOrder = sortOrder }
        if item.notes != notes { item.notes = notes }
        if item.estimatedPrice != price { item.estimatedPrice = price }
        if item.recipeSource != recipeSource { item.recipeSource = recipeSource }
        if item.checkedBy != checkedBy { item.checkedBy = checkedBy }
        let localSeconds = item.checkedAt.map { Int($0.timeIntervalSince1970) }
        if localSeconds != checkedAt {
            item.checkedAt = checkedAt.map { Date(timeIntervalSince1970: TimeInterval($0)) }
        }
    }
}
