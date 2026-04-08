//
//  SampleData.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import Foundation
import Combine
import SwiftData

// MARK: - Sample Data Generator

struct SampleData {

    /// Inserts three sample lists (with items) into the given context.
    /// Suitable for Xcode previews and unit tests.
    static func insertSampleData(into context: ModelContext) {
        insertWeeklyGroceries(into: context)
        insertHolidayPacking(into: context)
        insertHomeSupplies(into: context)
    }

    // MARK: - Weekly Groceries

    private static func insertWeeklyGroceries(into context: ModelContext) {
        let list = ClearList(
            name: "Weekly Groceries",
            emoji: "🛒",
            listType: .grocery,
            accentColorHex: "#34C759"
        )
        context.insert(list)

        let checkedDate = Date()
        let items: [ListItem] = [
            // Produce
            ListItem(name: "Broccoli",       emoji: "🥦", quantity: 1, unit: "bunch", category: .produce,          sortOrder: 0),
            ListItem(name: "Apples",          emoji: "🍎", quantity: 6, unit: "each",  category: .produce,          isChecked: true, checkedBy: "Me", checkedAt: checkedDate, sortOrder: 1),
            // Dairy
            ListItem(name: "Milk",            emoji: "🥛", quantity: 2, unit: "L",     category: .dairy,            isChecked: true, checkedBy: "Me", checkedAt: checkedDate, sortOrder: 2),
            ListItem(name: "Cheddar Cheese",  emoji: "🧀", quantity: 1, unit: "each",  category: .dairy,            sortOrder: 3),
            // Bakery
            ListItem(name: "Sourdough Bread", emoji: "🍞", quantity: 1, unit: "each",  category: .bakery,           isChecked: true, checkedBy: "Me", checkedAt: checkedDate, sortOrder: 4),
            // Meat & Seafood
            ListItem(name: "Chicken Breast",  emoji: "🍗", quantity: 1, unit: "kg",    category: .meatSeafood,      sortOrder: 5),
            // Canned & Pantry
            ListItem(name: "Pasta Sauce",     emoji: "🥫", quantity: 2, unit: "each",  category: .cannedPantry,     sortOrder: 6),
            ListItem(name: "Olive Oil",        emoji: "🫒", quantity: 1, unit: "each",  category: .spicesCondiments, sortOrder: 7),
            // Beverages
            ListItem(name: "Orange Juice",    emoji: "🧃", quantity: 1, unit: "L",     category: .beverages,        sortOrder: 8),
            // Snacks
            ListItem(name: "Dark Chocolate",  emoji: "🍫", quantity: 2, unit: "each",  category: .snacks,           isChecked: true, checkedBy: "Me", checkedAt: checkedDate, sortOrder: 9),
        ]

        for item in items {
            context.insert(item)
            list.items.append(item)
        }
    }

    // MARK: - Holiday Packing

    private static func insertHolidayPacking(into context: ModelContext) {
        let list = ClearList(
            name: "Holiday Packing",
            emoji: "🧳",
            listType: .packing,
            accentColorHex: "#007AFF"
        )
        context.insert(list)

        let items: [ListItem] = [
            ListItem(name: "T-Shirts",         emoji: "👕", quantity: 5, unit: "each", category: .other,           sortOrder: 0),
            ListItem(name: "Underwear",         emoji: "🩲", quantity: 7, unit: "each", category: .other,           sortOrder: 1),
            ListItem(name: "Sneakers",          emoji: "👟", quantity: 1, unit: "each", category: .other,           sortOrder: 2),
            ListItem(name: "Sunscreen SPF 50",  emoji: "🧴", quantity: 1, unit: "each", category: .healthPharmacy,  sortOrder: 3),
            ListItem(name: "Camera",            emoji: "📷", quantity: 1, unit: "each", category: .other,           sortOrder: 4),
        ]

        for item in items {
            context.insert(item)
            list.items.append(item)
        }
    }

    // MARK: - Home Supplies

    private static func insertHomeSupplies(into context: ModelContext) {
        let list = ClearList(
            name: "Home Supplies",
            emoji: "🏠",
            listType: .general,
            accentColorHex: "#FF9500"
        )
        context.insert(list)

        let items: [ListItem] = [
            ListItem(name: "Toilet Paper",      emoji: "🧻", quantity: 1, unit: "pack",  category: .household, sortOrder: 0),
            ListItem(name: "Hand Soap",          emoji: "🧼", quantity: 3, unit: "each",  category: .cleaning,  sortOrder: 1),
            ListItem(name: "Light Bulbs",        emoji: "💡", quantity: 4, unit: "each",  category: .household, sortOrder: 2),
            ListItem(name: "Plant Fertilizer",   emoji: "🪴", quantity: 1, unit: "each",  category: .other,     sortOrder: 3),
        ]

        for item in items {
            context.insert(item)
            list.items.append(item)
        }
    }
}

// MARK: - Preview Container

extension ModelContainer {
    /// An in-memory ModelContainer pre-populated with sample data.
    /// Use this in SwiftUI previews:
    ///
    ///     #Preview {
    ///         MyView()
    ///             .modelContainer(.preview)
    ///     }
    @MainActor
    static var preview: ModelContainer = {
        let schema = Schema([ClearList.self, ListItem.self, StoreLayout.self, PurchaseHistory.self,
                             Receipt.self, ReceiptItem.self,
                             LoyaltyCard.self, HouseholdMember.self,
                             TrackedBasket.self, TrackedBasketItem.self])
        let config = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)

        do {
            let container = try ModelContainer(for: schema, configurations: [config])
            SampleData.insertSampleData(into: container.mainContext)
            return container
        } catch {
            fatalError("Failed to create preview ModelContainer: \(error)")
        }
    }()
}
