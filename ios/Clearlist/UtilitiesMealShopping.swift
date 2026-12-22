//
//  UtilitiesMealShopping.swift
//  Clearlist
//
//  A week of meals to one shopping proposal (ClearList V2 Phase 6, BRIEF §2.7): scaled, combined where `RecipeMath` can
//  do it exactly, each line saying which meals it is for. Nothing is changed here: every entry is a suggestion, and
//  what a person wrote or edited is never proposed for change or removal. Android: `core/features-logic`
//  `MealShopping`; the shared vectors are ClearlistTests/MealShoppingVectors.json.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network.
//

import Foundation

nonisolated enum MealShopping {
    static let maxMeals = 100

    /// In the order of the day.
    nonisolated enum Slot: Int, CaseIterable, Sendable {
        case breakfast, lunch, dinner, snack, other
    }

    nonisolated struct Meal: Hashable, Sendable {
        let id: String
        /// "2026-12-26".
        let date: String
        let slot: Slot
        let document: RecipeDocument
        /// nil: as the recipe is written.
        var servings: Int?
    }

    /// An item on the chosen list.
    nonisolated struct Item: Hashable, Sendable {
        let id: String
        let name: String
        let amount: RecipeMath.Amount?
        let unit: RecipeMath.Unit?
        var pack: RecipeMath.PackSize? = nil
        /// The person typed or changed it.
        var userEdited = false
        /// Ticked off.
        var done = false
    }

    /// What this feature put on the list, saved by the app when an entry is accepted.
    nonisolated struct Added: Hashable, Sendable {
        let itemID: String
        /// The entry's `key`.
        let key: String
        let name: String
        let amount: RecipeMath.Amount?
        let unit: RecipeMath.Unit?
        var pack: RecipeMath.PackSize? = nil
    }

    nonisolated enum Kind: String, Sendable {
        /// Not on the list.
        case add
        /// On the list with what is needed, or more than one person's way of saying it: nothing to do.
        case onList
        /// An item this feature added, untouched since, now needs another amount.
        case change
        /// A person's item with another amount: it stays, and what the meals need is shown beside it.
        case keepEdited
        /// An item this feature added that no meal needs now.
        case remove
    }

    nonisolated struct Entry: Hashable, Sendable {
        let kind: Kind
        let itemID: String?
        let key: String
        let name: String
        /// What the meals need; nil for `remove`, or when the recipes give no amount.
        var amount: RecipeMath.Amount?
        var unit: RecipeMath.Unit?
        var pack: RecipeMath.PackSize?
        var optional = false
        /// Part of the total rests on an assumed cup, pint or spoon.
        var approximate = false
        /// What the item has now, when that differs.
        var was: RecipeMath.Amount?
        var wasUnit: RecipeMath.Unit?
        /// Meal ids, in date order.
        var meals: [String] = []
        /// Added before and since taken off the list by someone: offer it unticked.
        var removedBefore = false
    }

    nonisolated struct Result: Hashable, Sendable {
        /// The meals' lines in the order first needed, then removals.
        let entries: [Entry]
        /// Meals used as written because servings couldn't be worked out.
        let unscaled: [String]
    }

    /// nil for more than `maxMeals`.
    static func propose(_ meals: [Meal], items: [Item], added: [Added], assumed: RecipeMath.Convention) -> Result? {
        guard meals.count <= maxMeals else { return nil }
        let ordered = meals.sorted {
            if $0.date != $1.date { return precedes($0.date, $1.date) }
            if $0.slot != $1.slot { return $0.slot.rawValue < $1.slot.rawValue }
            return precedes($0.id, $1.id)
        }
        var sources: [RecipeMath.Source] = []
        var unscaled: [String] = []
        for meal in ordered {
            var short = false
            for ingredient in meal.document.ingredients where !ingredient.name.isEmpty {
                var read = ingredient.read
                if let wanted = meal.servings, meal.document.servings != wanted {
                    if let from = meal.document.servings,
                       let scaled = RecipeMath.scale(read, from: Int64(from), to: Int64(wanted)) {
                        read = scaled
                    } else {
                        short = true
                    }
                }
                sources.append(RecipeMath.Source(recipe: meal.id, ingredient: read))
            }
            if short { unscaled.append(meal.id) }
        }

        let records = added.sorted { precedes($0.itemID, $1.itemID) }
        let byID = Dictionary(items.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let featureItems = Set(records.map(\.itemID))
        var used = Set<String>()
        var entries: [Entry] = []

        func untouched(_ item: Item, _ record: Added) -> Bool {
            !item.userEdited && !item.done && item.name.utf8.elementsEqual(record.name.utf8)
                && item.amount == record.amount && item.unit == record.unit && item.pack == record.pack
        }

        for line in RecipeMath.combine(sources, assumed: assumed) {
            var mealIDs: [String] = []
            for source in line.sources where !mealIDs.contains(source.recipe) { mealIDs.append(source.recipe) }
            func entry(_ kind: Kind, _ item: Item?, removedBefore: Bool = false) -> Entry {
                let differs = item.map { $0.amount != line.amount || $0.unit != line.unit } ?? false
                return Entry(kind: kind, itemID: item?.id, key: line.key, name: line.name, amount: line.amount,
                             unit: line.unit, pack: line.pack, optional: line.optional, approximate: line.approximate,
                             was: differs ? item?.amount : nil, wasUnit: differs ? item?.unit : nil, meals: mealIDs,
                             removedBefore: removedBefore)
            }
            let mine = records.filter { $0.key.utf8.elementsEqual(line.key.utf8) && !used.contains($0.itemID) }
            if let record = mine.first(where: { byID[$0.itemID] != nil }), let item = byID[record.itemID] {
                used.insert(item.id)
                if item.amount == line.amount && item.unit == line.unit {
                    entries.append(entry(.onList, item))
                } else {
                    entries.append(entry(untouched(item, record) ? .change : .keepEdited, item))
                }
                continue
            }
            // A person's own item of the same thing.
            let wanted = RecipeMath.itemKey(line.name, unit: line.unit, hasAmount: line.amount != nil, pack: line.pack)
            let free = items.filter { !used.contains($0.id) && !featureItems.contains($0.id) }
            let name = RecipeMath.normalisedName(line.name)
            // Else the same name measured another way ("Rice" for 200 g of rice): it is on the list all the same.
            if let item = free.first(where: {
                RecipeMath.itemKey($0.name, unit: $0.unit, hasAmount: $0.amount != nil, pack: $0.pack)
                    .utf8.elementsEqual(wanted.utf8)
            }) ?? free.first(where: { RecipeMath.normalisedName($0.name).utf8.elementsEqual(name.utf8) }) {
                used.insert(item.id)
                entries.append(entry(item.amount == line.amount && item.unit == line.unit ? .onList : .keepEdited, item))
                continue
            }
            entries.append(entry(.add, nil, removedBefore: !mine.isEmpty))
        }

        for record in records where !used.contains(record.itemID) {
            guard let item = byID[record.itemID], untouched(item, record) else { continue }
            used.insert(item.id)
            entries.append(Entry(kind: .remove, itemID: item.id, key: record.key, name: item.name, was: item.amount,
                                 wasUnit: item.unit))
        }
        return Result(entries: entries, unscaled: unscaled)
    }

    private static func precedes(_ a: String, _ b: String) -> Bool { a.utf8.lexicographicallyPrecedes(b.utf8) }
}
