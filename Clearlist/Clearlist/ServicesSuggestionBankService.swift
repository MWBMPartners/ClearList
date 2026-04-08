//
//  ServicesSuggestionBankService.swift
//  Clearlist
//
//  Central curated item banks for every list type,
//  seasonal suggestions, and chip selection logic.
//

import Foundation
import Combine
import SwiftData

// MARK: - Data Types

struct SuggestionBankItem {
    let name: String
    let emoji: String
    let category: AisleCategory
    let subcategory: String
    let isSeasonal: Bool

    init(name: String, emoji: String, category: AisleCategory = .other, subcategory: String, isSeasonal: Bool = false) {
        self.name = name
        self.emoji = emoji
        self.category = category
        self.subcategory = subcategory
        self.isSeasonal = isSeasonal
    }
}

/// Chip model used by the Quick Add chips UI.
struct QuickAddChip: Identifiable {
    var id: String { name }
    let emoji: String
    let name: String
    let category: AisleCategory
    let isSeasonal: Bool
    let isCustom: Bool

    init(emoji: String, name: String, category: AisleCategory = .other, isSeasonal: Bool = false, isCustom: Bool = false) {
        self.emoji = emoji
        self.name = name
        self.category = category
        self.isSeasonal = isSeasonal
        self.isCustom = isCustom
    }
}

// MARK: - Suggestion Bank Service

struct SuggestionBankService {

    // MARK: - Public API

    /// Returns prioritised chips for the given list type.
    /// Priority: custom items (useCount >= 2) → purchase history → seasonal → bank defaults.
    static func chips(
        for listType: ListType,
        excluding onList: Set<String>,
        customItems: [UserCustomItem],
        frequentNames: [String] = [],
        limit: Int = 20
    ) -> [QuickAddChip] {
        var result: [QuickAddChip] = []
        var seen = onList

        // 1. Custom items (useCount >= 2)
        let eligible = customItems
            .filter { $0.useCount >= 2 && $0.listType == listType }
            .sorted { $0.useCount > $1.useCount }
        for item in eligible {
            let norm = item.name.lowercased()
            guard !seen.contains(norm) else { continue }
            seen.insert(norm)
            result.append(QuickAddChip(emoji: item.emoji, name: item.name, category: item.category, isCustom: true))
            if result.count >= limit { return result }
        }

        // 2. Purchase history frequent items (grocery only)
        for name in frequentNames {
            let norm = name.lowercased()
            guard !seen.contains(norm) else { continue }
            seen.insert(norm)
            let emoji = EmojiMatchingService.bestEmoji(for: name)
            let cat = EmojiMatchingService.bestCategory(for: name)
            result.append(QuickAddChip(emoji: emoji, name: name, category: cat))
            if result.count >= limit { return result }
        }

        // 3. Seasonal
        let month = Calendar.current.component(.month, from: .now)
        let seasonal = seasonalItems(for: listType, month: month)
        for item in seasonal {
            let norm = item.name.lowercased()
            guard !seen.contains(norm) else { continue }
            seen.insert(norm)
            result.append(QuickAddChip(emoji: item.emoji, name: item.name, category: item.category, isSeasonal: true))
            if result.count >= limit { return result }
        }

        // 4. Bank defaults
        let bank = items(for: listType)
        for item in bank {
            let norm = item.name.lowercased()
            guard !seen.contains(norm) else { continue }
            seen.insert(norm)
            result.append(QuickAddChip(emoji: item.emoji, name: item.name, category: item.category))
            if result.count >= limit { return result }
        }

        return result
    }

    /// All items grouped by subcategory for the "More" sheet.
    static func allItems(
        for listType: ListType,
        customItems: [UserCustomItem] = []
    ) -> [(subcategory: String, items: [SuggestionBankItem])] {
        var groups: [(subcategory: String, items: [SuggestionBankItem])] = []

        // Custom items first
        let custom = customItems.filter { $0.listType == listType }
        if !custom.isEmpty {
            let bankItems = custom.map {
                SuggestionBankItem(name: $0.name, emoji: $0.emoji, category: $0.category, subcategory: "Your Items")
            }
            groups.append(("Your Items", bankItems))
        }

        // Seasonal
        let month = Calendar.current.component(.month, from: .now)
        let seasonal = seasonalItems(for: listType, month: month)
        if !seasonal.isEmpty {
            groups.append(("Seasonal", seasonal))
        }

        // Bank items grouped by subcategory
        let bank = items(for: listType)
        let grouped = Dictionary(grouping: bank) { $0.subcategory }
        let subcategoryOrder = subcategoryOrdering(for: listType)
        let ordered = subcategoryOrder.filter { grouped[$0] != nil }
        let extra = grouped.keys.filter { !subcategoryOrder.contains($0) }.sorted()
        for sub in ordered + extra {
            if let items = grouped[sub] {
                groups.append((sub, items))
            }
        }

        return groups
    }

    /// Whether a name exists in the bank for the given list type.
    static func contains(name: String, for listType: ListType) -> Bool {
        let norm = name.lowercased()
        return items(for: listType).contains { $0.name.lowercased() == norm }
    }

    // MARK: - Bank Items by List Type

    static func items(for listType: ListType) -> [SuggestionBankItem] {
        switch listType {
        case .grocery:  return groceryItems
        case .todo:     return todoItems
        case .packing:  return packingItems
        case .gift:     return giftItems
        case .general:  return generalItems
        }
    }

    // MARK: - Seasonal Items

    static func seasonalItems(for listType: ListType, month: Int) -> [SuggestionBankItem] {
        switch listType {
        case .grocery:  return grocerySeasonalItems(month: month)
        case .packing:  return packingSeasonalItems(month: month)
        case .gift:     return giftSeasonalItems(month: month)
        case .todo:     return todoSeasonalItems(month: month)
        default:        return []
        }
    }

    // MARK: - Subcategory Ordering

    private static func subcategoryOrdering(for listType: ListType) -> [String] {
        switch listType {
        case .grocery:
            return ["Produce", "Dairy & Eggs", "Meat & Seafood", "Bakery", "Canned & Pantry",
                    "Frozen", "Beverages", "Snacks", "Spices & Condiments", "Household", "Cleaning"]
        case .todo:
            return ["Home Maintenance", "Administrative", "Personal", "Work", "Errands"]
        case .packing:
            return ["Essentials", "Toiletries", "Clothing", "Beach & Summer", "Cold Weather",
                    "Tech & Entertainment", "Travel Comfort", "Documents"]
        case .gift:
            return ["Classic Gifts", "Personal Care", "Home & Kitchen", "Tech & Gadgets", "Experiences", "Kids & Teens"]
        case .general:
            return []
        }
    }
}

// MARK: - Grocery Bank (~85 items)

private extension SuggestionBankService {

    static let groceryItems: [SuggestionBankItem] = [
        // ── Produce ──
        .init(name: "Apples",          emoji: "🍎", category: .produce,          subcategory: "Produce"),
        .init(name: "Bananas",         emoji: "🍌", category: .produce,          subcategory: "Produce"),
        .init(name: "Oranges",         emoji: "🍊", category: .produce,          subcategory: "Produce"),
        .init(name: "Lemons",          emoji: "🍋", category: .produce,          subcategory: "Produce"),
        .init(name: "Strawberries",    emoji: "🍓", category: .produce,          subcategory: "Produce"),
        .init(name: "Blueberries",     emoji: "🫐", category: .produce,          subcategory: "Produce"),
        .init(name: "Grapes",          emoji: "🍇", category: .produce,          subcategory: "Produce"),
        .init(name: "Avocados",        emoji: "🥑", category: .produce,          subcategory: "Produce"),
        .init(name: "Tomatoes",        emoji: "🍅", category: .produce,          subcategory: "Produce"),
        .init(name: "Potatoes",        emoji: "🥔", category: .produce,          subcategory: "Produce"),
        .init(name: "Onions",          emoji: "🧅", category: .produce,          subcategory: "Produce"),
        .init(name: "Garlic",          emoji: "🧄", category: .produce,          subcategory: "Produce"),
        .init(name: "Carrots",         emoji: "🥕", category: .produce,          subcategory: "Produce"),
        .init(name: "Broccoli",        emoji: "🥦", category: .produce,          subcategory: "Produce"),
        .init(name: "Spinach",         emoji: "🥬", category: .produce,          subcategory: "Produce"),
        .init(name: "Lettuce",         emoji: "🥬", category: .produce,          subcategory: "Produce"),
        .init(name: "Cucumber",        emoji: "🥒", category: .produce,          subcategory: "Produce"),
        .init(name: "Bell Peppers",    emoji: "🫑", category: .produce,          subcategory: "Produce"),
        .init(name: "Mushrooms",       emoji: "🍄", category: .produce,          subcategory: "Produce"),
        .init(name: "Corn",            emoji: "🌽", category: .produce,          subcategory: "Produce"),

        // ── Dairy & Eggs ──
        .init(name: "Milk",            emoji: "🥛", category: .dairy,            subcategory: "Dairy & Eggs"),
        .init(name: "Eggs",            emoji: "🥚", category: .dairy,            subcategory: "Dairy & Eggs"),
        .init(name: "Cheese",          emoji: "🧀", category: .dairy,            subcategory: "Dairy & Eggs"),
        .init(name: "Butter",          emoji: "🧈", category: .dairy,            subcategory: "Dairy & Eggs"),
        .init(name: "Yogurt",          emoji: "🥛", category: .dairy,            subcategory: "Dairy & Eggs"),
        .init(name: "Cream",           emoji: "🥛", category: .dairy,            subcategory: "Dairy & Eggs"),
        .init(name: "Cream Cheese",    emoji: "🧀", category: .dairy,            subcategory: "Dairy & Eggs"),
        .init(name: "Sour Cream",      emoji: "🥛", category: .dairy,            subcategory: "Dairy & Eggs"),
        .init(name: "Oat Milk",        emoji: "🥛", category: .dairy,            subcategory: "Dairy & Eggs"),
        .init(name: "Almond Milk",     emoji: "🥛", category: .dairy,            subcategory: "Dairy & Eggs"),

        // ── Meat & Seafood ──
        .init(name: "Chicken Breast",  emoji: "🍗", category: .meatSeafood,      subcategory: "Meat & Seafood"),
        .init(name: "Chicken Thighs",  emoji: "🍗", category: .meatSeafood,      subcategory: "Meat & Seafood"),
        .init(name: "Ground Beef",     emoji: "🥩", category: .meatSeafood,      subcategory: "Meat & Seafood"),
        .init(name: "Salmon",          emoji: "🐟", category: .meatSeafood,      subcategory: "Meat & Seafood"),
        .init(name: "Shrimp",          emoji: "🦐", category: .meatSeafood,      subcategory: "Meat & Seafood"),
        .init(name: "Bacon",           emoji: "🥓", category: .meatSeafood,      subcategory: "Meat & Seafood"),
        .init(name: "Sausages",        emoji: "🌭", category: .meatSeafood,      subcategory: "Meat & Seafood"),
        .init(name: "Tuna",            emoji: "🐟", category: .meatSeafood,      subcategory: "Meat & Seafood"),

        // ── Bakery ──
        .init(name: "Bread",           emoji: "🍞", category: .bakery,           subcategory: "Bakery"),
        .init(name: "Bagels",          emoji: "🥯", category: .bakery,           subcategory: "Bakery"),
        .init(name: "Tortillas",       emoji: "🫓", category: .bakery,           subcategory: "Bakery"),
        .init(name: "Croissants",      emoji: "🥐", category: .bakery,           subcategory: "Bakery"),
        .init(name: "Rolls",           emoji: "🍞", category: .bakery,           subcategory: "Bakery"),
        .init(name: "Muffins",         emoji: "🧁", category: .bakery,           subcategory: "Bakery"),

        // ── Canned & Pantry ──
        .init(name: "Rice",            emoji: "🍚", category: .cannedPantry,     subcategory: "Canned & Pantry"),
        .init(name: "Pasta",           emoji: "🍝", category: .cannedPantry,     subcategory: "Canned & Pantry"),
        .init(name: "Canned Tomatoes", emoji: "🥫", category: .cannedPantry,     subcategory: "Canned & Pantry"),
        .init(name: "Beans",           emoji: "🫘", category: .cannedPantry,     subcategory: "Canned & Pantry"),
        .init(name: "Pasta Sauce",     emoji: "🫙", category: .cannedPantry,     subcategory: "Canned & Pantry"),
        .init(name: "Peanut Butter",   emoji: "🥜", category: .cannedPantry,     subcategory: "Canned & Pantry"),
        .init(name: "Cereal",          emoji: "🥣", category: .cannedPantry,     subcategory: "Canned & Pantry"),
        .init(name: "Flour",           emoji: "🌾", category: .cannedPantry,     subcategory: "Canned & Pantry"),
        .init(name: "Sugar",           emoji: "🍬", category: .cannedPantry,     subcategory: "Canned & Pantry"),
        .init(name: "Cooking Oil",     emoji: "🫒", category: .cannedPantry,     subcategory: "Canned & Pantry"),

        // ── Frozen ──
        .init(name: "Frozen Pizza",    emoji: "🍕", category: .frozen,           subcategory: "Frozen"),
        .init(name: "Ice Cream",       emoji: "🍦", category: .frozen,           subcategory: "Frozen"),
        .init(name: "Frozen Vegetables", emoji: "🥦", category: .frozen,         subcategory: "Frozen"),
        .init(name: "Frozen Fruit",    emoji: "🍓", category: .frozen,           subcategory: "Frozen"),
        .init(name: "Fish Fingers",    emoji: "🐟", category: .frozen,           subcategory: "Frozen"),
        .init(name: "Frozen Chips",    emoji: "🍟", category: .frozen,           subcategory: "Frozen"),

        // ── Beverages ──
        .init(name: "Water",           emoji: "💧", category: .beverages,        subcategory: "Beverages"),
        .init(name: "Orange Juice",    emoji: "🧃", category: .beverages,        subcategory: "Beverages"),
        .init(name: "Apple Juice",     emoji: "🧃", category: .beverages,        subcategory: "Beverages"),
        .init(name: "Coffee",          emoji: "☕", category: .beverages,        subcategory: "Beverages"),
        .init(name: "Tea",             emoji: "🍵", category: .beverages,        subcategory: "Beverages"),
        .init(name: "Sparkling Water", emoji: "💧", category: .beverages,        subcategory: "Beverages"),
        .init(name: "Soft Drinks",     emoji: "🥤", category: .beverages,        subcategory: "Beverages"),
        .init(name: "Beer",            emoji: "🍺", category: .beverages,        subcategory: "Beverages"),

        // ── Snacks ──
        .init(name: "Crisps",          emoji: "🥨", category: .snacks,           subcategory: "Snacks"),
        .init(name: "Chocolate",       emoji: "🍫", category: .snacks,           subcategory: "Snacks"),
        .init(name: "Biscuits",        emoji: "🍪", category: .snacks,           subcategory: "Snacks"),
        .init(name: "Nuts",            emoji: "🥜", category: .snacks,           subcategory: "Snacks"),
        .init(name: "Popcorn",         emoji: "🍿", category: .snacks,           subcategory: "Snacks"),
        .init(name: "Granola Bars",    emoji: "🍫", category: .snacks,           subcategory: "Snacks"),

        // ── Spices & Condiments ──
        .init(name: "Olive Oil",       emoji: "🫒", category: .spicesCondiments, subcategory: "Spices & Condiments"),
        .init(name: "Salt",            emoji: "🧂", category: .spicesCondiments, subcategory: "Spices & Condiments"),
        .init(name: "Pepper",          emoji: "🧂", category: .spicesCondiments, subcategory: "Spices & Condiments"),
        .init(name: "Ketchup",         emoji: "🍅", category: .spicesCondiments, subcategory: "Spices & Condiments"),
        .init(name: "Mustard",         emoji: "🟡", category: .spicesCondiments, subcategory: "Spices & Condiments"),
        .init(name: "Soy Sauce",       emoji: "🫙", category: .spicesCondiments, subcategory: "Spices & Condiments"),

        // ── Household ──
        .init(name: "Paper Towels",    emoji: "🧻", category: .household,        subcategory: "Household"),
        .init(name: "Toilet Paper",    emoji: "🧻", category: .household,        subcategory: "Household"),
        .init(name: "Bin Bags",        emoji: "🗑️", category: .household,        subcategory: "Household"),
        .init(name: "Aluminium Foil",  emoji: "📄", category: .household,        subcategory: "Household"),
        .init(name: "Cling Film",      emoji: "📄", category: .household,        subcategory: "Household"),

        // ── Cleaning ──
        .init(name: "Washing Up Liquid", emoji: "🧴", category: .cleaning,       subcategory: "Cleaning"),
        .init(name: "Laundry Detergent", emoji: "🧴", category: .cleaning,       subcategory: "Cleaning"),
        .init(name: "Surface Cleaner",   emoji: "🧹", category: .cleaning,       subcategory: "Cleaning"),
        .init(name: "Sponges",           emoji: "🧽", category: .cleaning,       subcategory: "Cleaning"),
        .init(name: "Dishwasher Tablets", emoji: "💊", category: .cleaning,      subcategory: "Cleaning"),
    ]
}

// MARK: - To-Do Bank (~60 items)

private extension SuggestionBankService {

    static let todoItems: [SuggestionBankItem] = [
        // ── Home Maintenance ──
        .init(name: "Vacuum",               emoji: "🧹", subcategory: "Home Maintenance"),
        .init(name: "Mop Floors",           emoji: "🪣", subcategory: "Home Maintenance"),
        .init(name: "Clean Bathroom",       emoji: "🚿", subcategory: "Home Maintenance"),
        .init(name: "Clean Kitchen",        emoji: "🍳", subcategory: "Home Maintenance"),
        .init(name: "Do Laundry",           emoji: "👕", subcategory: "Home Maintenance"),
        .init(name: "Change Bed Sheets",    emoji: "🛏️", subcategory: "Home Maintenance"),
        .init(name: "Take Out Bins",        emoji: "🗑️", subcategory: "Home Maintenance"),
        .init(name: "Water Plants",         emoji: "🌱", subcategory: "Home Maintenance"),
        .init(name: "Mow Lawn",             emoji: "🌿", subcategory: "Home Maintenance"),
        .init(name: "Fix Leak",             emoji: "🔧", subcategory: "Home Maintenance"),
        .init(name: "Replace Light Bulb",   emoji: "💡", subcategory: "Home Maintenance"),
        .init(name: "Declutter Room",       emoji: "📦", subcategory: "Home Maintenance"),
        .init(name: "Clean Gutters",        emoji: "🏠", subcategory: "Home Maintenance"),
        .init(name: "Tidy Garage",          emoji: "🔧", subcategory: "Home Maintenance"),
        .init(name: "Organise Wardrobe",    emoji: "👔", subcategory: "Home Maintenance"),

        // ── Administrative ──
        .init(name: "Pay Bills",            emoji: "💳", subcategory: "Administrative"),
        .init(name: "File Tax Return",      emoji: "📋", subcategory: "Administrative"),
        .init(name: "Renew Insurance",      emoji: "📄", subcategory: "Administrative"),
        .init(name: "Update Budget",        emoji: "💰", subcategory: "Administrative"),
        .init(name: "Cancel Subscription",  emoji: "❌", subcategory: "Administrative"),
        .init(name: "Call Bank",            emoji: "🏦", subcategory: "Administrative"),
        .init(name: "Schedule Appointment", emoji: "📅", subcategory: "Administrative"),
        .init(name: "Renew Passport",       emoji: "🛂", subcategory: "Administrative"),
        .init(name: "Update Address",       emoji: "📮", subcategory: "Administrative"),
        .init(name: "Review Contracts",     emoji: "📑", subcategory: "Administrative"),
        .init(name: "Organise Documents",   emoji: "🗂️", subcategory: "Administrative"),
        .init(name: "Back Up Data",         emoji: "💾", subcategory: "Administrative"),

        // ── Personal ──
        .init(name: "Haircut",              emoji: "💇", subcategory: "Personal"),
        .init(name: "Doctor Appointment",   emoji: "🏥", subcategory: "Personal"),
        .init(name: "Dentist",              emoji: "🦷", subcategory: "Personal"),
        .init(name: "Exercise",             emoji: "🏋️", subcategory: "Personal"),
        .init(name: "Meditate",             emoji: "🧘", subcategory: "Personal"),
        .init(name: "Read Book",            emoji: "📚", subcategory: "Personal"),
        .init(name: "Call Family",          emoji: "📞", subcategory: "Personal"),
        .init(name: "Buy Birthday Gift",   emoji: "🎁", subcategory: "Personal"),
        .init(name: "Plan Weekend",         emoji: "🗓️", subcategory: "Personal"),
        .init(name: "Meal Prep",            emoji: "🍱", subcategory: "Personal"),

        // ── Work ──
        .init(name: "Reply to Emails",      emoji: "📧", subcategory: "Work"),
        .init(name: "Prepare Presentation", emoji: "📊", subcategory: "Work"),
        .init(name: "Update Resume",        emoji: "📝", subcategory: "Work"),
        .init(name: "Team Meeting Notes",   emoji: "🗒️", subcategory: "Work"),
        .init(name: "Submit Report",        emoji: "📤", subcategory: "Work"),
        .init(name: "Follow Up Client",     emoji: "🤝", subcategory: "Work"),
        .init(name: "Clean Desk",           emoji: "🖥️", subcategory: "Work"),
        .init(name: "Review PR",            emoji: "💻", subcategory: "Work"),

        // ── Errands ──
        .init(name: "Post Office",          emoji: "📮", subcategory: "Errands"),
        .init(name: "Return Package",       emoji: "📦", subcategory: "Errands"),
        .init(name: "Pick Up Dry Cleaning", emoji: "👔", subcategory: "Errands"),
        .init(name: "Get Car Washed",       emoji: "🚗", subcategory: "Errands"),
        .init(name: "Collect Prescription", emoji: "💊", subcategory: "Errands"),
        .init(name: "Drop Off Donation",    emoji: "🤲", subcategory: "Errands"),
        .init(name: "Get Keys Cut",         emoji: "🔑", subcategory: "Errands"),
        .init(name: "Book MOT",             emoji: "🔧", subcategory: "Errands"),
    ]
}

// MARK: - Packing Bank (~80 items)

private extension SuggestionBankService {

    static let packingItems: [SuggestionBankItem] = [
        // ── Essentials ──
        .init(name: "Passport",             emoji: "🛂", subcategory: "Essentials"),
        .init(name: "Wallet",               emoji: "👛", subcategory: "Essentials"),
        .init(name: "Phone Charger",        emoji: "🔌", subcategory: "Essentials"),
        .init(name: "Keys",                 emoji: "🔑", subcategory: "Essentials"),
        .init(name: "Travel Insurance",     emoji: "📋", subcategory: "Essentials"),
        .init(name: "Cash",                 emoji: "💵", subcategory: "Essentials"),
        .init(name: "Boarding Pass",        emoji: "🎫", subcategory: "Essentials"),
        .init(name: "ID Card",              emoji: "🪪", subcategory: "Essentials"),
        .init(name: "Medications",          emoji: "💊", subcategory: "Essentials"),
        .init(name: "Glasses",              emoji: "👓", subcategory: "Essentials"),
        .init(name: "Watch",                emoji: "⌚", subcategory: "Essentials"),
        .init(name: "Snacks",               emoji: "🍫", subcategory: "Essentials"),

        // ── Toiletries ──
        .init(name: "Toothbrush",           emoji: "🪥", subcategory: "Toiletries"),
        .init(name: "Toothpaste",           emoji: "🪥", subcategory: "Toiletries"),
        .init(name: "Shampoo",              emoji: "🧴", subcategory: "Toiletries"),
        .init(name: "Conditioner",          emoji: "🧴", subcategory: "Toiletries"),
        .init(name: "Body Wash",            emoji: "🧼", subcategory: "Toiletries"),
        .init(name: "Deodorant",            emoji: "🧴", subcategory: "Toiletries"),
        .init(name: "Sunscreen",            emoji: "🧴", subcategory: "Toiletries"),
        .init(name: "Razor",                emoji: "🪒", subcategory: "Toiletries"),
        .init(name: "Moisturiser",          emoji: "🧴", subcategory: "Toiletries"),
        .init(name: "Lip Balm",             emoji: "💋", subcategory: "Toiletries"),
        .init(name: "Contact Lenses",       emoji: "👁️", subcategory: "Toiletries"),
        .init(name: "Hair Brush",           emoji: "💇", subcategory: "Toiletries"),

        // ── Clothing ──
        .init(name: "T-Shirts",             emoji: "👕", subcategory: "Clothing"),
        .init(name: "Underwear",            emoji: "🩲", subcategory: "Clothing"),
        .init(name: "Socks",                emoji: "🧦", subcategory: "Clothing"),
        .init(name: "Trousers",             emoji: "👖", subcategory: "Clothing"),
        .init(name: "Shorts",               emoji: "🩳", subcategory: "Clothing"),
        .init(name: "Pyjamas",              emoji: "😴", subcategory: "Clothing"),
        .init(name: "Jumper",               emoji: "🧥", subcategory: "Clothing"),
        .init(name: "Smart Outfit",         emoji: "👔", subcategory: "Clothing"),
        .init(name: "Trainers",             emoji: "👟", subcategory: "Clothing"),
        .init(name: "Sandals",              emoji: "🩴", subcategory: "Clothing"),

        // ── Beach & Summer ──
        .init(name: "Swimsuit",             emoji: "👙", subcategory: "Beach & Summer"),
        .init(name: "Sunglasses",           emoji: "🕶️", subcategory: "Beach & Summer"),
        .init(name: "Beach Towel",          emoji: "🏖️", subcategory: "Beach & Summer"),
        .init(name: "Flip Flops",           emoji: "🩴", subcategory: "Beach & Summer"),
        .init(name: "Sun Hat",              emoji: "👒", subcategory: "Beach & Summer"),
        .init(name: "Insect Repellent",     emoji: "🦟", subcategory: "Beach & Summer"),
        .init(name: "Snorkel",              emoji: "🤿", subcategory: "Beach & Summer"),
        .init(name: "Pool Float",           emoji: "🛟", subcategory: "Beach & Summer"),
        .init(name: "After Sun",            emoji: "🧴", subcategory: "Beach & Summer"),
        .init(name: "Water Bottle",         emoji: "🧊", subcategory: "Beach & Summer"),

        // ── Cold Weather ──
        .init(name: "Winter Coat",          emoji: "🧥", subcategory: "Cold Weather"),
        .init(name: "Gloves",               emoji: "🧤", subcategory: "Cold Weather"),
        .init(name: "Scarf",                emoji: "🧣", subcategory: "Cold Weather"),
        .init(name: "Beanie",               emoji: "🧢", subcategory: "Cold Weather"),
        .init(name: "Thermal Layers",       emoji: "🧥", subcategory: "Cold Weather"),
        .init(name: "Waterproof Jacket",    emoji: "🌧️", subcategory: "Cold Weather"),
        .init(name: "Boots",                emoji: "🥾", subcategory: "Cold Weather"),
        .init(name: "Hand Warmers",         emoji: "🔥", subcategory: "Cold Weather"),

        // ── Tech & Entertainment ──
        .init(name: "Laptop",               emoji: "💻", subcategory: "Tech & Entertainment"),
        .init(name: "Headphones",           emoji: "🎧", subcategory: "Tech & Entertainment"),
        .init(name: "Camera",               emoji: "📷", subcategory: "Tech & Entertainment"),
        .init(name: "Power Bank",           emoji: "🔋", subcategory: "Tech & Entertainment"),
        .init(name: "Travel Adapter",       emoji: "🔌", subcategory: "Tech & Entertainment"),
        .init(name: "Kindle / Book",        emoji: "📖", subcategory: "Tech & Entertainment"),
        .init(name: "Portable Speaker",     emoji: "🔊", subcategory: "Tech & Entertainment"),
        .init(name: "Charging Cables",      emoji: "🔌", subcategory: "Tech & Entertainment"),

        // ── Travel Comfort ──
        .init(name: "Neck Pillow",          emoji: "💤", subcategory: "Travel Comfort"),
        .init(name: "Eye Mask",             emoji: "😴", subcategory: "Travel Comfort"),
        .init(name: "Ear Plugs",            emoji: "👂", subcategory: "Travel Comfort"),
        .init(name: "Travel Blanket",       emoji: "🛏️", subcategory: "Travel Comfort"),
        .init(name: "Reusable Bag",         emoji: "👜", subcategory: "Travel Comfort"),
        .init(name: "Laundry Bag",          emoji: "👕", subcategory: "Travel Comfort"),

        // ── Documents ──
        .init(name: "Hotel Confirmation",   emoji: "🏨", subcategory: "Documents"),
        .init(name: "Car Hire Booking",     emoji: "🚗", subcategory: "Documents"),
        .init(name: "Visa",                 emoji: "📄", subcategory: "Documents"),
        .init(name: "Vaccination Certificate", emoji: "💉", subcategory: "Documents"),
        .init(name: "Driving Licence",      emoji: "🪪", subcategory: "Documents"),
        .init(name: "Copies of Documents",  emoji: "📋", subcategory: "Documents"),
        .init(name: "Emergency Contacts",   emoji: "📞", subcategory: "Documents"),
        .init(name: "Maps / Directions",    emoji: "🗺️", subcategory: "Documents"),
    ]
}

// MARK: - Gift Bank (~50 items)

private extension SuggestionBankService {

    static let giftItems: [SuggestionBankItem] = [
        // ── Classic Gifts ──
        .init(name: "Gift Card",            emoji: "💳", subcategory: "Classic Gifts"),
        .init(name: "Flowers",              emoji: "💐", subcategory: "Classic Gifts"),
        .init(name: "Chocolates",           emoji: "🍫", subcategory: "Classic Gifts"),
        .init(name: "Wine",                 emoji: "🍷", subcategory: "Classic Gifts"),
        .init(name: "Champagne",            emoji: "🥂", subcategory: "Classic Gifts"),
        .init(name: "Perfume",              emoji: "🌸", subcategory: "Classic Gifts"),
        .init(name: "Jewellery",            emoji: "💍", subcategory: "Classic Gifts"),
        .init(name: "Watch",                emoji: "⌚", subcategory: "Classic Gifts"),

        // ── Personal Care ──
        .init(name: "Spa Gift Set",         emoji: "🧖", subcategory: "Personal Care"),
        .init(name: "Candle",               emoji: "🕯️", subcategory: "Personal Care"),
        .init(name: "Bath Bombs",           emoji: "🛁", subcategory: "Personal Care"),
        .init(name: "Skincare Set",         emoji: "🧴", subcategory: "Personal Care"),
        .init(name: "Makeup Set",           emoji: "💄", subcategory: "Personal Care"),
        .init(name: "Beard Kit",            emoji: "🧔", subcategory: "Personal Care"),
        .init(name: "Essential Oils",       emoji: "🌿", subcategory: "Personal Care"),
        .init(name: "Scented Diffuser",     emoji: "🌺", subcategory: "Personal Care"),

        // ── Home & Kitchen ──
        .init(name: "Cookbook",              emoji: "📖", subcategory: "Home & Kitchen"),
        .init(name: "Mug",                  emoji: "☕", subcategory: "Home & Kitchen"),
        .init(name: "Throw Blanket",        emoji: "🛋️", subcategory: "Home & Kitchen"),
        .init(name: "Photo Frame",          emoji: "🖼️", subcategory: "Home & Kitchen"),
        .init(name: "Plant",                emoji: "🪴", subcategory: "Home & Kitchen"),
        .init(name: "Kitchen Gadget",       emoji: "🍳", subcategory: "Home & Kitchen"),
        .init(name: "Wine Glasses",         emoji: "🍷", subcategory: "Home & Kitchen"),
        .init(name: "Cutting Board",        emoji: "🪵", subcategory: "Home & Kitchen"),

        // ── Tech & Gadgets ──
        .init(name: "Wireless Earbuds",     emoji: "🎧", subcategory: "Tech & Gadgets"),
        .init(name: "Smart Speaker",        emoji: "🔊", subcategory: "Tech & Gadgets"),
        .init(name: "Phone Case",           emoji: "📱", subcategory: "Tech & Gadgets"),
        .init(name: "Power Bank",           emoji: "🔋", subcategory: "Tech & Gadgets"),
        .init(name: "Fitness Tracker",      emoji: "⌚", subcategory: "Tech & Gadgets"),
        .init(name: "Streaming Subscription", emoji: "📺", subcategory: "Tech & Gadgets"),
        .init(name: "Portable Charger",     emoji: "🔌", subcategory: "Tech & Gadgets"),
        .init(name: "E-Reader",             emoji: "📖", subcategory: "Tech & Gadgets"),

        // ── Experiences ──
        .init(name: "Concert Tickets",      emoji: "🎵", subcategory: "Experiences"),
        .init(name: "Restaurant Voucher",   emoji: "🍽️", subcategory: "Experiences"),
        .init(name: "Spa Day",              emoji: "💆", subcategory: "Experiences"),
        .init(name: "Cooking Class",        emoji: "👨‍🍳", subcategory: "Experiences"),
        .init(name: "Theatre Tickets",      emoji: "🎭", subcategory: "Experiences"),
        .init(name: "Adventure Day",        emoji: "🧗", subcategory: "Experiences"),
        .init(name: "Museum Pass",          emoji: "🏛️", subcategory: "Experiences"),
        .init(name: "Wine Tasting",         emoji: "🍷", subcategory: "Experiences"),

        // ── Kids & Teens ──
        .init(name: "Board Game",           emoji: "🎲", subcategory: "Kids & Teens"),
        .init(name: "LEGO Set",             emoji: "🧱", subcategory: "Kids & Teens"),
        .init(name: "Book",                 emoji: "📚", subcategory: "Kids & Teens"),
        .init(name: "Art Supplies",         emoji: "🎨", subcategory: "Kids & Teens"),
        .init(name: "Video Game",           emoji: "🎮", subcategory: "Kids & Teens"),
        .init(name: "Stuffed Animal",       emoji: "🧸", subcategory: "Kids & Teens"),
        .init(name: "Puzzle",               emoji: "🧩", subcategory: "Kids & Teens"),
        .init(name: "Craft Kit",            emoji: "✂️", subcategory: "Kids & Teens"),
        .init(name: "Sports Equipment",     emoji: "⚽", subcategory: "Kids & Teens"),
        .init(name: "Gift Voucher",         emoji: "🎟️", subcategory: "Kids & Teens"),
    ]
}

// MARK: - General Bank (light defaults)

private extension SuggestionBankService {

    static let generalItems: [SuggestionBankItem] = [
        .init(name: "Research",     emoji: "🔍", subcategory: "General"),
        .init(name: "Call",         emoji: "📞", subcategory: "General"),
        .init(name: "Email",        emoji: "📧", subcategory: "General"),
        .init(name: "Buy",          emoji: "🛒", subcategory: "General"),
        .init(name: "Fix",          emoji: "🔧", subcategory: "General"),
        .init(name: "Schedule",     emoji: "📅", subcategory: "General"),
        .init(name: "Review",       emoji: "📋", subcategory: "General"),
        .init(name: "Organise",     emoji: "🗂️", subcategory: "General"),
    ]
}

// MARK: - Seasonal Items

private extension SuggestionBankService {

    static func grocerySeasonalItems(month: Int) -> [SuggestionBankItem] {
        var items: [SuggestionBankItem] = []

        switch month {
        case 12, 1: // Christmas / New Year
            items += [
                .init(name: "Turkey", emoji: "🦃", category: .meatSeafood, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Cranberry Sauce", emoji: "🫙", category: .cannedPantry, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Mince Pies", emoji: "🥧", category: .bakery, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Christmas Pudding", emoji: "🎄", category: .bakery, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Mulled Wine", emoji: "🍷", category: .beverages, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Selection Boxes", emoji: "🍫", category: .snacks, subcategory: "Seasonal", isSeasonal: true),
            ]
        case 2: // Valentine's
            items += [
                .init(name: "Strawberries", emoji: "🍓", category: .produce, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Champagne", emoji: "🥂", category: .beverages, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Chocolate Box", emoji: "🍫", category: .snacks, subcategory: "Seasonal", isSeasonal: true),
            ]
        case 3, 4: // Easter / Spring
            items += [
                .init(name: "Easter Eggs", emoji: "🥚", category: .snacks, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Hot Cross Buns", emoji: "🧁", category: .bakery, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Lamb", emoji: "🍖", category: .meatSeafood, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Allergy Tablets", emoji: "💊", category: .healthPharmacy, subcategory: "Seasonal", isSeasonal: true),
            ]
        case 6, 7, 8: // BBQ / Summer
            items += [
                .init(name: "BBQ Charcoal", emoji: "🔥", category: .household, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Burgers", emoji: "🍔", category: .meatSeafood, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Hot Dog Buns", emoji: "🌭", category: .bakery, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Ice Lollies", emoji: "🍦", category: .frozen, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Watermelon", emoji: "🍉", category: .produce, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Lemonade", emoji: "🍋", category: .beverages, subcategory: "Seasonal", isSeasonal: true),
            ]
        case 10: // Halloween
            items += [
                .init(name: "Pumpkin", emoji: "🎃", category: .produce, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Sweets", emoji: "🍬", category: .snacks, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Toffee Apples", emoji: "🍎", category: .snacks, subcategory: "Seasonal", isSeasonal: true),
            ]
        case 11: // Thanksgiving (US)
            items += [
                .init(name: "Turkey", emoji: "🦃", category: .meatSeafood, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Sweet Potatoes", emoji: "🍠", category: .produce, subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Pumpkin Pie", emoji: "🥧", category: .bakery, subcategory: "Seasonal", isSeasonal: true),
            ]
        default:
            break
        }

        return items
    }

    static func packingSeasonalItems(month: Int) -> [SuggestionBankItem] {
        switch month {
        case 6, 7, 8: // Summer
            return [
                .init(name: "Extra Sunscreen", emoji: "☀️", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Mosquito Net", emoji: "🦟", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Cooling Towel", emoji: "❄️", subcategory: "Seasonal", isSeasonal: true),
            ]
        case 12, 1, 2: // Winter
            return [
                .init(name: "Ski Goggles", emoji: "🎿", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Thick Socks", emoji: "🧦", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Hot Water Bottle", emoji: "🔥", subcategory: "Seasonal", isSeasonal: true),
            ]
        default:
            return []
        }
    }

    static func giftSeasonalItems(month: Int) -> [SuggestionBankItem] {
        switch month {
        case 12, 1: // Christmas
            return [
                .init(name: "Advent Calendar", emoji: "🎄", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Christmas Hamper", emoji: "🧺", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Stocking Fillers", emoji: "🧦", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Personalised Ornament", emoji: "🎅", subcategory: "Seasonal", isSeasonal: true),
            ]
        case 2: // Valentine's
            return [
                .init(name: "Valentine's Card", emoji: "💌", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Heart Chocolates", emoji: "💝", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Red Roses", emoji: "🌹", subcategory: "Seasonal", isSeasonal: true),
            ]
        case 5: // Mother's Day
            return [
                .init(name: "Pamper Set", emoji: "💆", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Bouquet", emoji: "💐", subcategory: "Seasonal", isSeasonal: true),
            ]
        case 6: // Father's Day
            return [
                .init(name: "BBQ Set", emoji: "🔥", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Whisky", emoji: "🥃", subcategory: "Seasonal", isSeasonal: true),
            ]
        default:
            return []
        }
    }

    static func todoSeasonalItems(month: Int) -> [SuggestionBankItem] {
        switch month {
        case 3, 4: // Spring
            return [
                .init(name: "Spring Clean", emoji: "🧹", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Garden Prep", emoji: "🌱", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Declutter", emoji: "📦", subcategory: "Seasonal", isSeasonal: true),
            ]
        case 1: // New Year
            return [
                .init(name: "Set Goals", emoji: "🎯", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Review Budget", emoji: "💰", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Gym Membership", emoji: "🏋️", subcategory: "Seasonal", isSeasonal: true),
            ]
        case 9: // Back to school
            return [
                .init(name: "School Supplies", emoji: "📚", subcategory: "Seasonal", isSeasonal: true),
                .init(name: "Label Uniform", emoji: "👕", subcategory: "Seasonal", isSeasonal: true),
            ]
        default:
            return []
        }
    }
}
