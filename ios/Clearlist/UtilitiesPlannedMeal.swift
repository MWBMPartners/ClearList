//
//  UtilitiesPlannedMeal.swift
//  Clearlist
//
//  The two values ClearList V2 Phase 6 keeps on a list item, each one JSON text that merges whole
//  (docs/clearlist-v2/ARCHITECTURE.md A6; android/docs/API_CONTRACT.md §15.1):
//  - `PlannedMeal`, on an item of a meal plan: the day, the slot, the servings and which of the plan's links is its recipe;
//  - `MealShoppingRecord`, on a shopping list's item: what the plan put there, so a changed plan can tell its own
//    untouched line from one a person edited.
//  Every member of the list can read both, so they hold a project link's id, never a recipe's or a list's: only the link's
//  own rule says who may know what it points to. Fields a later version adds survive being saved here. Android:
//  `core/features-logic` `PlannedMeal`; the shared vectors are in ClearlistTests/MealShoppingVectors.json.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network.
//

import Foundation

nonisolated struct PlannedMeal: Hashable, Sendable {
    /// `list_items.meal`'s CHECK, in Unicode scalars.
    static let maxLength = 1000

    /// The plan's local day, "2026-12-26".
    var date: String
    /// As written: a later version's slot reads as `.other` and is written back unless it is changed.
    private var slotID: String
    /// nil: as the recipe is written.
    var servings: Int?
    /// The project link to the recipe (lowercase). nil: a meal with no recipe, which the item's name says.
    var link: String?
    private var extra = RecipeJSON.Object()

    var slot: MealShopping.Slot {
        get { MealShopping.Slot.allCases.first { $0.id == slotID } ?? .other }
        set { if newValue != slot { slotID = newValue.id } }
    }

    init(date: String, slot: MealShopping.Slot, servings: Int? = nil, link: String? = nil) {
        self.date = date
        slotID = slot.id
        self.servings = servings
        self.link = link?.lowercased()
    }

    /// The value to store, the same bytes on both platforms. nil when something is out of bounds.
    func encoded() -> String? {
        guard isValid else { return nil }
        var object = extra
        object["date"] = .string(date)
        object["slot"] = .string(slotID)
        object["servings"] = servings.map { .int($0) }
        object["link"] = link.map { .string($0) }
        let text = RecipeJSON.object(object).text
        return RecipeDocument.fits(text, Self.maxLength) ? text : nil
    }

    /// nil for what this version can't read: the item is then shown by its name, and the text is left as it is.
    static func decode(_ text: String) -> PlannedMeal? {
        guard RecipeDocument.fits(text, maxLength), var object = RecipeJSON.parse(text, maxBytes: 4 * maxLength)?.objectValue,
              let date = object["date"]?.stringValue, let slot = object["slot"]?.stringValue else { return nil }
        var meal = PlannedMeal(date: date, slot: .other)
        meal.slotID = slot
        if let value = object["servings"] {
            guard let servings = value.intValue else { return nil }
            meal.servings = servings
        }
        if let value = object["link"] {
            guard let link = value.stringValue else { return nil }
            meal.link = link.lowercased()
        }
        for key in ["date", "slot", "servings", "link"] { object[key] = nil }
        meal.extra = object
        return meal.isValid ? meal : nil
    }

    private var isValid: Bool {
        MealValues.isDay(date) && !slotID.isEmpty && RecipeDocument.fits(slotID, 40)
            && servings.map { (1...Int(RecipeMath.maxServings)).contains($0) } ?? true && link.map(MealValues.isID) ?? true
    }
}

nonisolated struct MealShoppingRecord: Hashable, Sendable {
    /// `list_items.meal_shopping`'s CHECK, in Unicode scalars.
    static let maxLength = 10_000

    /// The entry's `key`, and what the item was given.
    var key: String
    var name: String
    var amount: RecipeMath.Amount?
    var unit: RecipeMath.Unit?
    var pack: RecipeMath.PackSize?
    /// The plan's link to this shopping list (lowercase): another plan's additions are not this one's to change.
    var link: String
    private var extra = RecipeJSON.Object()

    init(key: String, name: String, amount: RecipeMath.Amount?, unit: RecipeMath.Unit?, pack: RecipeMath.PackSize? = nil,
         link: String) {
        self.key = key
        self.name = name
        self.amount = amount
        self.unit = unit
        self.pack = pack
        self.link = link.lowercased()
    }

    /// For `MealShopping.propose`.
    func added(itemID: String) -> MealShopping.Added {
        MealShopping.Added(itemID: itemID, key: key, name: name, amount: amount, unit: unit, pack: pack)
    }

    /// The value to store, the same bytes on both platforms. nil when something is out of bounds.
    func encoded() -> String? {
        guard isValid else { return nil }
        var object = extra
        object["key"] = .string(key)
        object["name"] = .string(name)
        object["amount"] = amount.map { .string($0.text) }
        object["unit"] = unit.map { .string($0.rawValue) }
        object["pack"] = pack.map { .object(.init([("amount", .string($0.amount.text)), ("unit", .string($0.unit.rawValue))])) }
        object["link"] = .string(link)
        let text = RecipeJSON.object(object).text
        return RecipeDocument.fits(text, Self.maxLength) ? text : nil
    }

    /// nil for what this version can't read: the item is then a person's own, never proposed for change or removal.
    static func decode(_ text: String) -> MealShoppingRecord? {
        guard RecipeDocument.fits(text, maxLength), var object = RecipeJSON.parse(text, maxBytes: 4 * maxLength)?.objectValue,
              let key = object["key"]?.stringValue, let name = object["name"]?.stringValue,
              let link = object["link"]?.stringValue else { return nil }
        var record = MealShoppingRecord(key: key, name: name, amount: nil, unit: nil, link: link)
        if let value = object["amount"] {
            guard let amount = value.stringValue.flatMap(RecipeDocument.amount) else { return nil }
            record.amount = amount
        }
        if let value = object["unit"] {
            guard let unit = value.stringValue.flatMap(RecipeMath.Unit.init(rawValue:)) else { return nil }
            record.unit = unit
        }
        if let value = object["pack"] {
            guard let amount = value["amount"]?.stringValue.flatMap(RecipeDocument.amount), amount.low == amount.high,
                  let unit = value["unit"]?.stringValue.flatMap(RecipeMath.Unit.init(rawValue:)) else { return nil }
            record.pack = RecipeMath.PackSize(amount: amount.low, unit: unit)
        }
        for key in ["key", "name", "amount", "unit", "pack", "link"] { object[key] = nil }
        record.extra = object
        return record.isValid ? record : nil
    }

    private var isValid: Bool { !key.isEmpty && !name.isEmpty && MealValues.isID(link) }
}

nonisolated extension MealShopping.Slot {
    /// As stored.
    var id: String {
        switch self {
        case .breakfast: "breakfast"
        case .lunch: "lunch"
        case .dinner: "dinner"
        case .snack: "snack"
        case .other: "other"
        }
    }
}

private nonisolated enum MealValues {
    /// A real date "yyyy-MM-dd" in ASCII digits, years 1970…9999 (`ServerBounds.dayDate`'s rule).
    static func isDay(_ text: String) -> Bool {
        let parts = text.split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 3, parts.map(\.utf8.count) == [4, 2, 2],
              parts.allSatisfy({ $0.utf8.allSatisfy { (48...57).contains($0) } }),
              let year = Int(parts[0]), let month = Int(parts[1]), let day = Int(parts[2]),
              year >= 1970, (1...12).contains(month) else { return false }
        let leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
        return (1...[31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][month - 1]).contains(day)
    }

    /// A lowercase uuid.
    static func isID(_ text: String) -> Bool {
        let parts = text.split(separator: "-", omittingEmptySubsequences: false)
        return parts.map(\.utf8.count) == [8, 4, 4, 4, 12]
            && parts.allSatisfy { $0.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) } }
    }
}
