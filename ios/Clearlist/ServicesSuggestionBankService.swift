//
//  ServicesSuggestionBankService.swift
//  Clearlist
//
//  Curated item banks for every list type, seasonal suggestions, and chip
//  selection logic. Banks list item names only: emoji and aisle come from the
//  one item catalog (EmojiMatchingService).
//

import Foundation
import SwiftData

// MARK: - Data Types

struct SuggestionBankItem: Identifiable {
    /// Unique within a section: the item name, or the learned item's id for "Your Items".
    let id: String
    let name: String
    let emoji: String
    let category: AisleCategory
    let subcategory: String
    let isSeasonal: Bool

    /// A bank item whose emoji and aisle come from the item catalog.
    init(catalogName name: String, subcategory: String, isSeasonal: Bool = false) {
        let match = EmojiMatchingService.exactMatch(for: name)
        self.init(id: name, name: name, emoji: match?.emoji ?? "📦", category: match?.category ?? .other,
                  subcategory: subcategory, isSeasonal: isSeasonal)
    }

    init(id: String, name: String, emoji: String, category: AisleCategory, subcategory: String, isSeasonal: Bool = false) {
        self.id = id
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

    init(emoji: String, name: String, category: AisleCategory = .other, isSeasonal: Bool = false) {
        self.emoji = emoji
        self.name = name
        self.category = category
        self.isSeasonal = isSeasonal
    }
}

// MARK: - Suggestion Bank Service

struct SuggestionBankService {

    typealias Section = (subcategory: String, items: [SuggestionBankItem])

    // MARK: - Public API

    /// Returns prioritised chips for the given list type.
    /// Priority: custom items (useCount >= 2) → purchase history → seasonal → bank defaults.
    /// A non-nil `seasonalOverride` (a packing list's forecast, `PackingWeather.suggestions`)
    /// replaces the month's seasonal items.
    static func chips(
        for listType: ListType,
        excluding onList: Set<String>,
        customItems: [UserCustomItem],
        frequentNames: [String] = [],
        limit: Int = 20,
        seasonalOverride: [SuggestionBankItem]? = nil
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
            result.append(QuickAddChip(emoji: item.emoji, name: item.name, category: item.category))
            if result.count >= limit { return result }
        }

        // 2. Purchase history frequent items (grocery only)
        for name in frequentNames {
            let norm = name.lowercased()
            guard !seen.contains(norm) else { continue }
            seen.insert(norm)
            let match = EmojiMatchingService.bestMatch(for: name)
            result.append(QuickAddChip(emoji: match?.emoji ?? "📦", name: name, category: match?.category ?? .other))
            if result.count >= limit { return result }
        }

        // 3. Seasonal (or the forecast's items)
        let month = Calendar.current.component(.month, from: .now)
        let seasonal = seasonalOverride ?? seasonalItems(for: listType, month: month)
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

    /// All items grouped by subcategory for the "More" sheet: the user's learned
    /// items, then this month's seasonal items, then the bank in aisle order.
    /// A non-nil `seasonalOverride` replaces the seasonal group with "For the Weather".
    static func allItems(for listType: ListType, customItems: [UserCustomItem] = [],
                         seasonalOverride: [SuggestionBankItem]? = nil) -> [Section] {
        var groups: [Section] = []

        // One row per name (two devices can each learn "Oat Biscuits"), and never a
        // repeated id: CloudKit can mirror a duplicate record, and a repeated id
        // inside a List section breaks its diffing.
        var seenIDs: Set<UUID> = []
        var seenNames: Set<String> = []
        let custom = customItems.filter {
            $0.listType == listType
                && seenIDs.insert($0.id).inserted
                && seenNames.insert($0.name.lowercased()).inserted
        }
        if !custom.isEmpty {
            groups.append(("Your Items", custom.map {
                SuggestionBankItem(id: $0.id.uuidString, name: $0.name, emoji: $0.emoji,
                                   category: $0.category, subcategory: "Your Items")
            }))
        }

        if let seasonalOverride {
            if !seasonalOverride.isEmpty { groups.append((PackingWeather.subcategory, seasonalOverride)) }
        } else {
            let month = Calendar.current.component(.month, from: .now)
            let seasonal = seasonalItems(for: listType, month: month)
            if !seasonal.isEmpty {
                groups.append(("Seasonal", seasonal))
            }
        }

        return groups + sections(for: listType)
    }

    /// Whether a name exists in the bank for the given list type.
    static func contains(name: String, for listType: ListType) -> Bool {
        let norm = name.lowercased()
        return items(for: listType).contains { $0.name.lowercased() == norm }
    }

    // MARK: - Bank Items by List Type

    static func items(for listType: ListType) -> [SuggestionBankItem] {
        sections(for: listType).flatMap(\.items)
    }

    private static func sections(for listType: ListType) -> [Section] {
        switch listType {
        case .grocery:  return groceryGroups
        case .todo:     return todoGroups
        case .packing:  return packingGroups
        case .gift:     return giftGroups
        case .general:  return generalGroups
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

    // MARK: - Building Banks

    private static func bank(_ groups: [(subcategory: String, names: [String])]) -> [Section] {
        groups.map { group in
            (group.subcategory, group.names.map { SuggestionBankItem(catalogName: $0, subcategory: group.subcategory) })
        }
    }

    private static func seasonal(_ names: [String]) -> [SuggestionBankItem] {
        names.map { SuggestionBankItem(catalogName: $0, subcategory: "Seasonal", isSeasonal: true) }
    }
}

// MARK: - Grocery Bank

private extension SuggestionBankService {

    static let groceryGroups = bank([
        ("Produce", [
            "Apples", "Bananas", "Oranges", "Lemons", "Strawberries", "Blueberries", "Grapes", "Avocados",
            "Tomatoes", "Potatoes", "Onions", "Garlic", "Carrots", "Broccoli", "Spinach", "Lettuce", "Cucumber",
            "Bell Peppers", "Mushrooms", "Corn"
        ]),
        ("Dairy & Eggs", [
            "Milk", "Eggs", "Cheese", "Butter", "Yogurt", "Cream", "Cream Cheese", "Sour Cream", "Oat Milk",
            "Almond Milk"
        ]),
        ("Meat & Seafood", [
            "Chicken Breast", "Chicken Thighs", "Ground Beef", "Salmon", "Shrimp", "Bacon", "Sausages", "Tuna"
        ]),
        ("Bakery", ["Bread", "Bagels", "Tortillas", "Croissants", "Rolls", "Muffins"]),
        ("Canned & Pantry", [
            "Rice", "Pasta", "Canned Tomatoes", "Beans", "Pasta Sauce", "Peanut Butter", "Cereal", "Flour", "Sugar",
            "Cooking Oil"
        ]),
        ("Frozen", [
            "Frozen Pizza", "Ice Cream", "Frozen Vegetables", "Frozen Fruit", "Fish Fingers", "Frozen Chips"
        ]),
        ("Beverages", [
            "Water", "Orange Juice", "Apple Juice", "Coffee", "Tea", "Sparkling Water", "Soft Drinks", "Beer"
        ]),
        ("Snacks", ["Crisps", "Chocolate", "Biscuits", "Nuts", "Popcorn", "Granola Bars"]),
        ("Spices & Condiments", ["Olive Oil", "Salt", "Pepper", "Ketchup", "Mustard", "Soy Sauce"]),
        ("Household", ["Paper Towels", "Toilet Paper", "Bin Bags", "Aluminium Foil", "Cling Film"]),
        ("Cleaning", [
            "Washing Up Liquid", "Laundry Detergent", "Surface Cleaner", "Sponges", "Dishwasher Tablets"
        ]),
    ])
}

// MARK: - To-Do Bank

private extension SuggestionBankService {

    static let todoGroups = bank([
        ("Home Maintenance", [
            "Vacuum", "Mop Floors", "Clean Bathroom", "Clean Kitchen", "Do Laundry", "Change Bed Sheets",
            "Take Out Bins", "Water Plants", "Mow Lawn", "Fix Leak", "Replace Light Bulb", "Declutter Room",
            "Clean Gutters", "Tidy Garage", "Organise Wardrobe"
        ]),
        ("Administrative", [
            "Pay Bills", "File Tax Return", "Renew Insurance", "Update Budget", "Cancel Subscription", "Call Bank",
            "Schedule Appointment", "Renew Passport", "Update Address", "Review Contracts", "Organise Documents",
            "Back Up Data"
        ]),
        ("Personal", [
            "Haircut", "Doctor Appointment", "Dentist", "Exercise", "Meditate", "Read Book", "Call Family",
            "Buy Birthday Gift", "Plan Weekend", "Meal Prep"
        ]),
        ("Work", [
            "Reply to Emails", "Prepare Presentation", "Update Resume", "Team Meeting Notes", "Submit Report",
            "Follow Up Client", "Clean Desk", "Review PR"
        ]),
        ("Errands", [
            "Post Office", "Return Package", "Pick Up Dry Cleaning", "Get Car Washed", "Collect Prescription",
            "Drop Off Donation", "Get Keys Cut", "Book MOT"
        ]),
    ])
}

// MARK: - Packing Bank

private extension SuggestionBankService {

    static let packingGroups = bank([
        ("Essentials", [
            "Passport", "Wallet", "Phone Charger", "Keys", "Travel Insurance", "Cash", "Boarding Pass", "ID Card",
            "Medications", "Glasses", "Watch", "Snacks"
        ]),
        ("Toiletries", [
            "Toothbrush", "Toothpaste", "Shampoo", "Conditioner", "Body Wash", "Deodorant", "Sunscreen", "Razor",
            "Moisturiser", "Lip Balm", "Contact Lenses", "Hair Brush"
        ]),
        ("Clothing", [
            "T-Shirts", "Underwear", "Socks", "Trousers", "Shorts", "Pyjamas", "Jumper", "Smart Outfit", "Trainers",
            "Sandals"
        ]),
        ("Beach & Summer", [
            "Swimsuit", "Sunglasses", "Beach Towel", "Flip Flops", "Sun Hat", "Insect Repellent", "Snorkel",
            "Pool Float", "After Sun", "Water Bottle"
        ]),
        ("Cold Weather", [
            "Winter Coat", "Gloves", "Scarf", "Beanie", "Thermal Layers", "Waterproof Jacket", "Boots",
            "Hand Warmers"
        ]),
        ("Tech & Entertainment", [
            "Laptop", "Headphones", "Camera", "Power Bank", "Travel Adapter", "Kindle / Book", "Portable Speaker",
            "Charging Cables"
        ]),
        ("Travel Comfort", [
            "Neck Pillow", "Eye Mask", "Ear Plugs", "Travel Blanket", "Reusable Bag", "Laundry Bag"
        ]),
        ("Documents", [
            "Hotel Confirmation", "Car Hire Booking", "Visa", "Vaccination Certificate", "Driving Licence",
            "Copies of Documents", "Emergency Contacts", "Maps / Directions"
        ]),
    ])
}

// MARK: - Gift Bank

private extension SuggestionBankService {

    static let giftGroups = bank([
        ("Classic Gifts", [
            "Gift Card", "Flowers", "Chocolates", "Wine", "Champagne", "Perfume", "Jewellery", "Watch"
        ]),
        ("Personal Care", [
            "Spa Gift Set", "Candle", "Bath Bombs", "Skincare Set", "Makeup Set", "Beard Kit", "Essential Oils",
            "Scented Diffuser"
        ]),
        ("Home & Kitchen", [
            "Cookbook", "Mug", "Throw Blanket", "Photo Frame", "Plant", "Kitchen Gadget", "Wine Glasses",
            "Cutting Board"
        ]),
        ("Tech & Gadgets", [
            "Wireless Earbuds", "Smart Speaker", "Phone Case", "Power Bank", "Fitness Tracker",
            "Streaming Subscription", "Portable Charger", "E-Reader"
        ]),
        ("Experiences", [
            "Concert Tickets", "Restaurant Voucher", "Spa Day", "Cooking Class", "Theatre Tickets", "Adventure Day",
            "Museum Pass", "Wine Tasting"
        ]),
        ("Kids & Teens", [
            "Board Game", "LEGO Set", "Book", "Art Supplies", "Video Game", "Stuffed Animal", "Puzzle", "Craft Kit",
            "Sports Equipment", "Gift Voucher"
        ]),
    ])
}

// MARK: - General Bank (light defaults)

private extension SuggestionBankService {

    static let generalGroups = bank([
        ("General", ["Research", "Call", "Email", "Buy", "Fix", "Schedule", "Review", "Organise"]),
    ])
}

// MARK: - Seasonal Items

private extension SuggestionBankService {

    static func grocerySeasonalItems(month: Int) -> [SuggestionBankItem] {
        switch month {
        case 12, 1: // Christmas / New Year
            return seasonal([
                "Turkey", "Cranberry Sauce", "Mince Pies", "Christmas Pudding", "Mulled Wine", "Selection Boxes"
            ])
        case 2: // Valentine's
            return seasonal(["Strawberries", "Champagne", "Chocolate Box"])
        case 3, 4: // Easter / Spring
            return seasonal(["Easter Eggs", "Hot Cross Buns", "Lamb", "Allergy Tablets"])
        case 6, 7, 8: // BBQ / Summer
            return seasonal(["BBQ Charcoal", "Burgers", "Hot Dog Buns", "Ice Lollies", "Watermelon", "Lemonade"])
        case 10: // Halloween
            return seasonal(["Pumpkin", "Sweets", "Toffee Apples"])
        case 11: // Thanksgiving (US)
            return seasonal(["Turkey", "Sweet Potatoes", "Pumpkin Pie"])
        default:
            return []
        }
    }

    static func packingSeasonalItems(month: Int) -> [SuggestionBankItem] {
        switch month {
        case 6, 7, 8: // Summer
            return seasonal(["Extra Sunscreen", "Mosquito Net", "Cooling Towel"])
        case 12, 1, 2: // Winter
            return seasonal(["Ski Goggles", "Thick Socks", "Hot Water Bottle"])
        default:
            return []
        }
    }

    static func giftSeasonalItems(month: Int) -> [SuggestionBankItem] {
        switch month {
        case 12, 1: // Christmas
            return seasonal(["Advent Calendar", "Christmas Hamper", "Stocking Fillers", "Personalised Ornament"])
        case 2: // Valentine's
            return seasonal(["Valentine's Card", "Heart Chocolates", "Red Roses"])
        case 5: // Mother's Day
            return seasonal(["Pamper Set", "Bouquet"])
        case 6: // Father's Day
            return seasonal(["BBQ Set", "Whisky"])
        default:
            return []
        }
    }

    static func todoSeasonalItems(month: Int) -> [SuggestionBankItem] {
        switch month {
        case 3, 4: // Spring
            return seasonal(["Spring Clean", "Garden Prep", "Declutter"])
        case 1: // New Year
            return seasonal(["Set Goals", "Review Budget", "Gym Membership"])
        case 9: // Back to school
            return seasonal(["School Supplies", "Label Uniform"])
        default:
            return []
        }
    }
}
