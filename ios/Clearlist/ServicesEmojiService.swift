//
//  EmojiService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import Foundation

// MARK: - Suggestion Model

struct EmojiSuggestion: Identifiable {
    let id = UUID()
    let emoji: String
    let name: String
    let category: AisleCategory
}

// MARK: - Emoji Matching Service

/// The one item catalog: every known item name with its keywords, emoji and aisle.
/// Autocomplete, add paths, suggestion banks and receipts all resolve through it.
struct EmojiMatchingService {

    /// Shortest name the best-match lookups will complete by prefix. Shorter
    /// fragments are usually words of their own ("car", "pan", "tin"), so below
    /// this length only exact name/keyword matches count.
    static let minimumPrefixLength = 4

    /// The lookup key for an item name (also the key of saved custom emoji).
    static func key(for name: String) -> String {
        name.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Returns up to `limit` autocomplete suggestions for the query, best first.
    static func suggestions(for query: String, limit: Int = 5) -> [EmojiSuggestion] {
        rankedMatches(for: key(for: query), minimumPrefixLength: 1)
            .prefix(max(0, limit))   // prefix(_:) traps on a negative count
            .map { EmojiSuggestion(emoji: $0.emoji, name: $0.name, category: $0.category) }
    }

    /// Emoji and aisle of the best catalog match: an exact name or keyword match,
    /// else (from `minimumPrefixLength` characters) the best prefix match.
    static func bestMatch(for name: String) -> (emoji: String, category: AisleCategory)? {
        let key = key(for: name)
        if let exact = exactIndex[key] { return (exact.emoji, exact.category) }
        // A miss rules out the first two tiers (the index holds every name and keyword), so the best match is the
        // first name prefix in database order, else the first keyword prefix (`rankedMatches`' third and fourth tiers).
        guard !key.isEmpty, key.count >= minimumPrefixLength else { return nil }
        let entry = database.first { $0.key.hasPrefix(key) } ?? database.first { $0.keywords.contains { $0.hasPrefix(key) } }
        return entry.map { ($0.emoji, $0.category) }
    }

    /// Emoji and aisle of the entry an item name matches exactly (name or keyword).
    static func exactMatch(for name: String) -> (emoji: String, category: AisleCategory)? {
        exactIndex[key(for: name)].map { ($0.emoji, $0.category) }
    }

    /// Matching entries ordered exact name, exact keyword, name prefix, keyword
    /// prefix; database order breaks ties within a tier.
    private static func rankedMatches(for key: String, minimumPrefixLength: Int) -> [ItemEntry] {
        guard !key.isEmpty else { return [] }
        let allowsPrefix = key.count >= minimumPrefixLength
        var tiers: [[ItemEntry]] = [[], [], [], []]
        for entry in database {
            if entry.key == key {
                tiers[0].append(entry)
            } else if entry.keywords.contains(key) {
                tiers[1].append(entry)
            } else if allowsPrefix && entry.key.hasPrefix(key) {
                tiers[2].append(entry)
            } else if allowsPrefix && entry.keywords.contains(where: { $0.hasPrefix(key) }) {
                tiers[3].append(entry)
            }
        }
        return Array(tiers.joined())
    }

    /// Every item name, in catalog order (`ProductName` respells receipt lines with them).
    nonisolated static var itemNames: [String] { database.map(\.name) }

    /// Exact lookups by key: a name beats a keyword, and earlier entries win ties
    /// (the same winner `rankedMatches` puts first).
    private static let exactIndex: [String: ItemEntry] = {
        var index: [String: ItemEntry] = [:]
        for entry in database where index[entry.key] == nil { index[entry.key] = entry }
        for entry in database {
            for keyword in entry.keywords where index[keyword] == nil { index[keyword] = entry }
        }
        return index
    }()
}

// MARK: - Item Database

private extension EmojiMatchingService {

    nonisolated struct ItemEntry {
        let name: String
        let keywords: [String]
        let emoji: String
        let category: AisleCategory
        /// Lowercased name, computed once.
        let key: String

        init(name: String, keywords: [String], emoji: String, category: AisleCategory) {
            self.name = name
            self.keywords = keywords
            self.emoji = emoji
            self.category = category
            self.key = name.lowercased()
        }
    }

    // swiftlint:disable line_length
    nonisolated static let database: [ItemEntry] = [
        // ── Produce ──────────────────────────────────────────────────
        .init(name: "Apples",          keywords: ["apple", "apples"],                         emoji: "🍎", category: .produce),
        .init(name: "Bananas",         keywords: ["banana", "bananas"],                       emoji: "🍌", category: .produce),
        .init(name: "Broccoli",        keywords: ["broccoli"],                                emoji: "🥦", category: .produce),
        .init(name: "Carrots",         keywords: ["carrot", "carrots"],                       emoji: "🥕", category: .produce),
        .init(name: "Tomatoes",        keywords: ["tomato", "tomatoes"],                      emoji: "🍅", category: .produce),
        .init(name: "Lettuce",         keywords: ["lettuce"],                                 emoji: "🥬", category: .produce),
        .init(name: "Spinach",         keywords: ["spinach"],                                 emoji: "🥬", category: .produce),
        .init(name: "Potatoes",        keywords: ["potato", "potatoes"],                      emoji: "🥔", category: .produce),
        .init(name: "Onions",          keywords: ["onion", "onions"],                         emoji: "🧅", category: .produce),
        .init(name: "Garlic",          keywords: ["garlic"],                                  emoji: "🧄", category: .produce),
        .init(name: "Lemons",          keywords: ["lemon", "lemons"],                         emoji: "🍋", category: .produce),
        .init(name: "Oranges",         keywords: ["orange", "oranges"],                       emoji: "🍊", category: .produce),
        .init(name: "Grapes",          keywords: ["grape", "grapes"],                         emoji: "🍇", category: .produce),
        .init(name: "Avocados",        keywords: ["avocado", "avocados"],                     emoji: "🥑", category: .produce),
        .init(name: "Strawberries",    keywords: ["strawberry", "strawberries"],              emoji: "🍓", category: .produce),
        .init(name: "Blueberries",     keywords: ["blueberry", "blueberries"],                emoji: "🫐", category: .produce),
        .init(name: "Cucumber",        keywords: ["cucumber", "cucumbers"],                   emoji: "🥒", category: .produce),
        .init(name: "Corn",            keywords: ["corn", "sweetcorn"],                       emoji: "🌽", category: .produce),
        .init(name: "Mushrooms",       keywords: ["mushroom", "mushrooms"],                   emoji: "🍄", category: .produce),
        .init(name: "Bell Peppers",    keywords: ["pepper", "bell pepper", "capsicum"],       emoji: "🫑", category: .produce),
        .init(name: "Mango",           keywords: ["mango", "mangoes", "mangos"],              emoji: "🥭", category: .produce),

        // ── Meat & Seafood ────────────────────────────────────────────
        .init(name: "Chicken",         keywords: ["chicken", "chicken breast"],               emoji: "🍗", category: .meatSeafood),
        .init(name: "Ground Beef",     keywords: ["beef", "ground beef", "mince"],            emoji: "🥩", category: .meatSeafood),
        .init(name: "Steak",           keywords: ["steak"],                                   emoji: "🥩", category: .meatSeafood),
        .init(name: "Salmon",          keywords: ["salmon"],                                  emoji: "🐟", category: .meatSeafood),
        .init(name: "Tuna",            keywords: ["tuna"],                                    emoji: "🐟", category: .meatSeafood),
        .init(name: "Shrimp",          keywords: ["shrimp", "prawn", "prawns"],               emoji: "🍤", category: .meatSeafood),
        .init(name: "Bacon",           keywords: ["bacon"],                                   emoji: "🥓", category: .meatSeafood),
        .init(name: "Sausages",        keywords: ["sausage", "sausages"],                     emoji: "🌭", category: .meatSeafood),
        .init(name: "Ham",             keywords: ["ham"],                                     emoji: "🥩", category: .meatSeafood),

        // ── Dairy & Eggs ──────────────────────────────────────────────
        .init(name: "Milk",            keywords: ["milk"],                                    emoji: "🥛", category: .dairy),
        .init(name: "Eggs",            keywords: ["egg", "eggs"],                             emoji: "🥚", category: .dairy),
        .init(name: "Butter",          keywords: ["butter"],                                  emoji: "🧈", category: .dairy),
        .init(name: "Cheese",          keywords: ["cheese", "cheddar", "parmesan"],           emoji: "🧀", category: .dairy),
        .init(name: "Yogurt",          keywords: ["yogurt", "yoghurt"],                       emoji: "🥛", category: .dairy),
        .init(name: "Cream",           keywords: ["cream", "sour cream", "double cream"],     emoji: "🥛", category: .dairy),

        // ── Bakery ────────────────────────────────────────────────────
        .init(name: "Bread",           keywords: ["bread", "loaf"],                           emoji: "🍞", category: .bakery),
        .init(name: "Bagels",          keywords: ["bagel", "bagels"],                         emoji: "🥯", category: .bakery),
        .init(name: "Croissants",      keywords: ["croissant", "croissants"],                 emoji: "🥐", category: .bakery),
        .init(name: "Tortillas",       keywords: ["tortilla", "tortillas", "wrap", "wraps"],  emoji: "🫓", category: .bakery),

        // ── Canned & Pantry ───────────────────────────────────────────
        .init(name: "Pasta",           keywords: ["pasta", "spaghetti", "penne"],             emoji: "🍝", category: .cannedPantry),
        .init(name: "Rice",            keywords: ["rice"],                                    emoji: "🍚", category: .cannedPantry),
        .init(name: "Pasta Sauce",     keywords: ["pasta sauce", "marinara", "tomato sauce"], emoji: "🥫", category: .cannedPantry),
        .init(name: "Canned Tomatoes", keywords: ["canned tomatoes", "tinned tomatoes"],      emoji: "🥫", category: .cannedPantry),
        .init(name: "Beans",           keywords: ["bean", "beans", "chickpea", "lentils"],    emoji: "🫘", category: .cannedPantry),
        .init(name: "Olive Oil",       keywords: ["olive oil", "oil"],                        emoji: "🫒", category: .spicesCondiments),
        .init(name: "Flour",           keywords: ["flour"],                                   emoji: "🌾", category: .cannedPantry),
        .init(name: "Sugar",           keywords: ["sugar"],                                   emoji: "🍬", category: .cannedPantry),
        .init(name: "Honey",           keywords: ["honey"],                                   emoji: "🍯", category: .cannedPantry),
        .init(name: "Peanut Butter",   keywords: ["peanut butter", "pb"],                     emoji: "🥜", category: .cannedPantry),
        .init(name: "Cereal",          keywords: ["cereal", "oats", "granola"],               emoji: "🥣", category: .cannedPantry),

        // ── Frozen ────────────────────────────────────────────────────
        .init(name: "Ice Cream",       keywords: ["ice cream"],                               emoji: "🍦", category: .frozen),
        .init(name: "Frozen Pizza",    keywords: ["frozen pizza"],                            emoji: "🍕", category: .frozen),
        .init(name: "Frozen Peas",     keywords: ["peas", "frozen peas"],                     emoji: "🫛", category: .frozen),

        // ── Beverages ─────────────────────────────────────────────────
        .init(name: "Orange Juice",    keywords: ["orange juice", "oj", "juice"],             emoji: "🧃", category: .beverages),
        .init(name: "Coffee",          keywords: ["coffee"],                                  emoji: "☕", category: .beverages),
        .init(name: "Tea",             keywords: ["tea"],                                     emoji: "🍵", category: .beverages),
        .init(name: "Water",           keywords: ["water"],                                   emoji: "💧", category: .beverages),
        .init(name: "Soda",            keywords: ["soda", "cola", "coke", "fizzy"],           emoji: "🥤", category: .beverages),
        .init(name: "Wine",            keywords: ["wine"],                                    emoji: "🍷", category: .beverages),
        .init(name: "Beer",            keywords: ["beer", "lager"],                           emoji: "🍺", category: .beverages),

        // ── Snacks ────────────────────────────────────────────────────
        .init(name: "Chips",           keywords: ["chips", "crisps"],                         emoji: "🍿", category: .snacks),
        .init(name: "Chocolate",       keywords: ["chocolate"],                               emoji: "🍫", category: .snacks),
        .init(name: "Nuts",            keywords: ["nuts", "almonds", "cashews", "peanuts"],   emoji: "🥜", category: .snacks),
        .init(name: "Crackers",        keywords: ["crackers"],                                emoji: "🍘", category: .snacks),
        .init(name: "Cookies",         keywords: ["cookie", "cookies", "biscuit", "biscuits"], emoji: "🍪", category: .snacks),

        // ── Spices & Condiments ───────────────────────────────────────
        .init(name: "Salt",            keywords: ["salt"],                                    emoji: "🧂", category: .spicesCondiments),
        .init(name: "Pepper",          keywords: ["pepper", "black pepper"],                  emoji: "🌶️", category: .spicesCondiments),
        .init(name: "Ketchup",         keywords: ["ketchup"],                                 emoji: "🍅", category: .spicesCondiments),
        .init(name: "Mustard",         keywords: ["mustard"],                                 emoji: "🌭", category: .spicesCondiments),
        .init(name: "Soy Sauce",       keywords: ["soy sauce", "soy"],                        emoji: "🫙", category: .spicesCondiments),

        // ── Household ─────────────────────────────────────────────────
        .init(name: "Toilet Paper",    keywords: ["toilet paper", "toilet roll", "loo roll"], emoji: "🧻", category: .household),
        .init(name: "Paper Towels",    keywords: ["paper towels", "kitchen roll"],            emoji: "🧻", category: .household),
        .init(name: "Light Bulbs",     keywords: ["light bulb", "bulb", "bulbs"],             emoji: "💡", category: .household),
        .init(name: "Batteries",       keywords: ["batteries", "battery"],                    emoji: "🔋", category: .household),
        .init(name: "Bin Bags",        keywords: ["bin bags", "trash bags", "bin liners"],    emoji: "🗑️", category: .household),

        // ── Cleaning ──────────────────────────────────────────────────
        .init(name: "Dish Soap",       keywords: ["dish soap", "washing up liquid"],          emoji: "🧼", category: .cleaning),
        .init(name: "Laundry Detergent", keywords: ["laundry", "detergent", "washing powder"], emoji: "🧺", category: .cleaning),
        .init(name: "Sponges",         keywords: ["sponge", "sponges"],                       emoji: "🧽", category: .cleaning),
        .init(name: "Hand Soap",       keywords: ["hand soap", "soap"],                       emoji: "🧼", category: .cleaning),

        // ── Health & Pharmacy ─────────────────────────────────────────
        .init(name: "Vitamins",        keywords: ["vitamin", "vitamins", "supplements"],      emoji: "💊", category: .healthPharmacy),
        .init(name: "Toothpaste",      keywords: ["toothpaste"],                              emoji: "🪥", category: .healthPharmacy),
        .init(name: "Shampoo",         keywords: ["shampoo"],                                 emoji: "🧴", category: .healthPharmacy),
        .init(name: "Sunscreen",       keywords: ["sunscreen", "suncream", "spf"],            emoji: "🧴", category: .healthPharmacy),
        .init(name: "Deodorant",       keywords: ["deodorant"],                               emoji: "🧴", category: .healthPharmacy),
        .init(name: "Paracetamol",     keywords: ["paracetamol", "ibuprofen", "painkillers"], emoji: "💊", category: .healthPharmacy),

        // ── Additional Grocery ──────────────────────────────────────
        .init(name: "Oat Milk",         keywords: ["oat milk"],                                  emoji: "🥛", category: .dairy),
        .init(name: "Almond Milk",      keywords: ["almond milk"],                               emoji: "🥛", category: .dairy),
        .init(name: "Cream Cheese",     keywords: ["cream cheese", "philadelphia"],              emoji: "🧀", category: .dairy),
        .init(name: "Sour Cream",       keywords: ["sour cream"],                                emoji: "🥛", category: .dairy),
        .init(name: "Chicken Breast",   keywords: ["chicken breast"],                            emoji: "🍗", category: .meatSeafood),
        .init(name: "Chicken Thighs",   keywords: ["chicken thighs"],                            emoji: "🍗", category: .meatSeafood),
        .init(name: "Lamb",             keywords: ["lamb", "lamb chops"],                        emoji: "🍖", category: .meatSeafood),
        .init(name: "Turkey",           keywords: ["turkey"],                                    emoji: "🦃", category: .meatSeafood),
        .init(name: "Rolls",            keywords: ["rolls", "bread rolls"],                      emoji: "🍞", category: .bakery),
        .init(name: "Muffins",          keywords: ["muffin", "muffins"],                         emoji: "🧁", category: .bakery),
        .init(name: "Cooking Oil",      keywords: ["cooking oil", "vegetable oil", "sunflower oil"], emoji: "🫒", category: .cannedPantry),
        .init(name: "Canned Soup",      keywords: ["canned soup", "tinned soup", "soup"],        emoji: "🥫", category: .cannedPantry),
        .init(name: "Coconut Milk",     keywords: ["coconut milk"],                              emoji: "🥥", category: .cannedPantry),
        .init(name: "Frozen Vegetables", keywords: ["frozen vegetables", "frozen veg"],          emoji: "🥦", category: .frozen),
        .init(name: "Frozen Fruit",     keywords: ["frozen fruit", "frozen berries"],            emoji: "🍓", category: .frozen),
        .init(name: "Fish Fingers",     keywords: ["fish fingers", "fish sticks"],               emoji: "🐟", category: .frozen),
        .init(name: "Frozen Chips",     keywords: ["frozen chips", "oven chips", "fries"],       emoji: "🍟", category: .frozen),
        .init(name: "Sparkling Water",  keywords: ["sparkling water", "soda water"],             emoji: "💧", category: .beverages),
        .init(name: "Apple Juice",      keywords: ["apple juice"],                               emoji: "🧃", category: .beverages),
        .init(name: "Popcorn",          keywords: ["popcorn"],                                   emoji: "🍿", category: .snacks),
        .init(name: "Granola Bars",     keywords: ["granola bar", "granola bars", "cereal bar"], emoji: "🍫", category: .snacks),
        .init(name: "Aluminium Foil",   keywords: ["aluminium foil", "tin foil", "foil"],        emoji: "📄", category: .household),
        .init(name: "Cling Film",       keywords: ["cling film", "plastic wrap", "saran wrap"],  emoji: "📄", category: .household),
        .init(name: "Surface Cleaner",  keywords: ["surface cleaner", "spray cleaner"],          emoji: "🧹", category: .cleaning),
        .init(name: "Dishwasher Tablets", keywords: ["dishwasher tablets", "dishwasher"],         emoji: "💊", category: .cleaning),
        .init(name: "Plasters",         keywords: ["plasters", "band-aids", "bandages"],         emoji: "🩹", category: .healthPharmacy),
        .init(name: "Tissues",          keywords: ["tissues", "kleenex"],                        emoji: "🤧", category: .healthPharmacy),
        .init(name: "Body Wash",        keywords: ["body wash", "shower gel"],                   emoji: "🧼", category: .healthPharmacy),
        .init(name: "Conditioner",      keywords: ["conditioner", "hair conditioner"],           emoji: "🧴", category: .healthPharmacy),

        // ── To-Do / Tasks ───────────────────────────────────────────
        .init(name: "Vacuum",           keywords: ["vacuum", "hoover"],                          emoji: "🧹", category: .other),
        .init(name: "Mop Floors",       keywords: ["mop", "mopping"],                            emoji: "🪣", category: .other),
        .init(name: "Clean Bathroom",   keywords: ["clean bathroom"],                            emoji: "🚿", category: .other),
        .init(name: "Clean Kitchen",    keywords: ["clean kitchen"],                             emoji: "🍳", category: .other),
        .init(name: "Do Laundry",       keywords: ["laundry", "do laundry", "wash clothes"],     emoji: "👕", category: .other),
        .init(name: "Change Bed Sheets", keywords: ["bed sheets", "change sheets"],              emoji: "🛏️", category: .other),
        .init(name: "Take Out Bins",    keywords: ["take out bins", "take out trash"],           emoji: "🗑️", category: .other),
        .init(name: "Water Plants",     keywords: ["water plants"],                              emoji: "🌱", category: .other),
        .init(name: "Mow Lawn",         keywords: ["mow lawn", "mow grass"],                    emoji: "🌿", category: .other),
        .init(name: "Pay Bills",        keywords: ["pay bills", "bills"],                        emoji: "💳", category: .other),
        .init(name: "File Tax Return",  keywords: ["tax return", "taxes", "file taxes"],         emoji: "📋", category: .other),
        .init(name: "Renew Insurance",  keywords: ["renew insurance", "insurance"],              emoji: "📄", category: .other),
        .init(name: "Update Budget",    keywords: ["budget", "update budget"],                   emoji: "💰", category: .other),
        .init(name: "Cancel Subscription", keywords: ["cancel subscription"],                    emoji: "❌", category: .other),
        .init(name: "Schedule Appointment", keywords: ["schedule appointment", "appointment"],   emoji: "📅", category: .other),
        .init(name: "Haircut",          keywords: ["haircut", "hair cut"],                       emoji: "💇", category: .other),
        .init(name: "Doctor Appointment", keywords: ["doctor", "doctor appointment", "gp"],      emoji: "🏥", category: .other),
        .init(name: "Dentist",          keywords: ["dentist", "dental"],                         emoji: "🦷", category: .other),
        .init(name: "Exercise",         keywords: ["exercise", "workout", "gym"],                emoji: "🏋️", category: .other),
        .init(name: "Meditate",         keywords: ["meditate", "meditation"],                    emoji: "🧘", category: .other),
        .init(name: "Read Book",        keywords: ["read book", "reading"],                      emoji: "📚", category: .other),
        .init(name: "Reply to Emails",  keywords: ["reply emails", "emails"],                    emoji: "📧", category: .other),
        .init(name: "Prepare Presentation", keywords: ["presentation", "prepare presentation"], emoji: "📊", category: .other),
        .init(name: "Update Resume",    keywords: ["resume", "cv", "update resume"],             emoji: "📝", category: .other),
        .init(name: "Post Office",      keywords: ["post office", "post"],                       emoji: "📮", category: .other),
        .init(name: "Return Package",   keywords: ["return package", "return parcel"],           emoji: "📦", category: .other),
        .init(name: "Meal Prep",        keywords: ["meal prep"],                                 emoji: "🍱", category: .other),
        .init(name: "Declutter",        keywords: ["declutter", "tidy up"],                      emoji: "📦", category: .other),
        .init(name: "Spring Clean",     keywords: ["spring clean", "deep clean"],                emoji: "🧹", category: .other),
        .init(name: "Back Up Data",     keywords: ["backup", "back up data"],                    emoji: "💾", category: .other),

        // ── Packing / Travel ────────────────────────────────────────
        .init(name: "Passport",         keywords: ["passport"],                                  emoji: "🛂", category: .other),
        .init(name: "Wallet",           keywords: ["wallet", "purse"],                           emoji: "👛", category: .other),
        .init(name: "Phone Charger",    keywords: ["phone charger", "charger"],                  emoji: "🔌", category: .other),
        .init(name: "Keys",             keywords: ["keys"],                                      emoji: "🔑", category: .other),
        .init(name: "Travel Insurance",  keywords: ["travel insurance"],                         emoji: "📋", category: .other),
        .init(name: "Boarding Pass",    keywords: ["boarding pass"],                              emoji: "🎫", category: .other),
        .init(name: "Medications",      keywords: ["medications", "medicine"],                    emoji: "💊", category: .other),
        .init(name: "Glasses",          keywords: ["glasses", "spectacles"],                      emoji: "👓", category: .other),
        .init(name: "Toothbrush",       keywords: ["toothbrush"],                                emoji: "🪥", category: .other),
        .init(name: "Swimsuit",         keywords: ["swimsuit", "swim trunks", "bikini"],         emoji: "👙", category: .other),
        .init(name: "Sunglasses",       keywords: ["sunglasses"],                                emoji: "🕶️", category: .other),
        .init(name: "T-Shirts",         keywords: ["t-shirt", "t-shirts", "tee"],                emoji: "👕", category: .other),
        .init(name: "Underwear",        keywords: ["underwear", "pants"],                        emoji: "🩲", category: .other),
        .init(name: "Socks",            keywords: ["socks"],                                     emoji: "🧦", category: .other),
        .init(name: "Trousers",         keywords: ["trousers", "pants"],                         emoji: "👖", category: .other),
        .init(name: "Pyjamas",          keywords: ["pyjamas", "pajamas", "pjs"],                 emoji: "😴", category: .other),
        .init(name: "Headphones",       keywords: ["headphones", "earbuds"],                     emoji: "🎧", category: .other),
        .init(name: "Camera",           keywords: ["camera"],                                    emoji: "📷", category: .other),
        .init(name: "Power Bank",       keywords: ["power bank", "portable charger"],            emoji: "🔋", category: .other),
        .init(name: "Travel Adapter",   keywords: ["travel adapter", "adapter", "plug adapter"], emoji: "🔌", category: .other),
        .init(name: "Laptop",           keywords: ["laptop", "macbook"],                         emoji: "💻", category: .other),
        .init(name: "Neck Pillow",      keywords: ["neck pillow", "travel pillow"],              emoji: "💤", category: .other),
        .init(name: "Eye Mask",         keywords: ["eye mask", "sleep mask"],                    emoji: "😴", category: .other),
        .init(name: "Winter Coat",      keywords: ["winter coat", "coat"],                       emoji: "🧥", category: .other),
        .init(name: "Gloves",           keywords: ["gloves"],                                    emoji: "🧤", category: .other),
        .init(name: "Scarf",            keywords: ["scarf"],                                     emoji: "🧣", category: .other),
        .init(name: "Boots",            keywords: ["boots"],                                     emoji: "🥾", category: .other),
        .init(name: "Insect Repellent", keywords: ["insect repellent", "bug spray"],             emoji: "🦟", category: .other),

        // ── Gift Ideas ──────────────────────────────────────────────
        .init(name: "Gift Card",        keywords: ["gift card", "voucher"],                      emoji: "💳", category: .other),
        .init(name: "Flowers",          keywords: ["flowers", "bouquet"],                        emoji: "💐", category: .other),
        .init(name: "Chocolates",       keywords: ["chocolates"],                                emoji: "🍫", category: .other),
        .init(name: "Champagne",        keywords: ["champagne", "prosecco"],                     emoji: "🥂", category: .beverages),
        .init(name: "Perfume",          keywords: ["perfume", "cologne", "fragrance"],           emoji: "🌸", category: .other),
        .init(name: "Jewellery",        keywords: ["jewellery", "jewelry", "necklace", "bracelet"], emoji: "💍", category: .other),
        .init(name: "Candle",           keywords: ["candle", "candles"],                         emoji: "🕯️", category: .other),
        .init(name: "Book",             keywords: ["book"],                                      emoji: "📚", category: .other),
        .init(name: "Board Game",       keywords: ["board game"],                                emoji: "🎲", category: .other),
        .init(name: "LEGO Set",         keywords: ["lego", "lego set"],                          emoji: "🧱", category: .other),
        .init(name: "Art Supplies",     keywords: ["art supplies", "paints", "brushes"],         emoji: "🎨", category: .other),
        .init(name: "Video Game",       keywords: ["video game", "game"],                        emoji: "🎮", category: .other),
        .init(name: "Cookbook",          keywords: ["cookbook", "recipe book"],                    emoji: "📖", category: .other),
        .init(name: "Photo Frame",      keywords: ["photo frame", "picture frame"],              emoji: "🖼️", category: .other),
        .init(name: "Plant",            keywords: ["plant", "houseplant"],                       emoji: "🪴", category: .other),
        .init(name: "Concert Tickets",  keywords: ["concert tickets", "tickets"],                emoji: "🎵", category: .other),
        .init(name: "Spa Day",          keywords: ["spa day", "spa voucher"],                    emoji: "💆", category: .other),
        .init(name: "Puzzle",           keywords: ["puzzle", "jigsaw"],                          emoji: "🧩", category: .other),
        .init(name: "Stuffed Animal",   keywords: ["stuffed animal", "teddy bear", "teddy"],     emoji: "🧸", category: .other),
        .init(name: "Sports Equipment", keywords: ["sports equipment", "football", "basketball"], emoji: "⚽", category: .other),

        // ── Grocery (suggestion bank) ───────────────────────────────
        .init(name: "Soft Drinks",            keywords: [], emoji: "🥤", category: .beverages),
        .init(name: "Cranberry Sauce",        keywords: [], emoji: "🫙", category: .cannedPantry),
        .init(name: "Mince Pies",             keywords: [], emoji: "🥧", category: .bakery),
        .init(name: "Christmas Pudding",      keywords: [], emoji: "🎄", category: .bakery),
        .init(name: "Mulled Wine",            keywords: [], emoji: "🍷", category: .beverages),
        .init(name: "Selection Boxes",        keywords: [], emoji: "🍫", category: .snacks),
        .init(name: "Chocolate Box",          keywords: [], emoji: "🍫", category: .snacks),
        .init(name: "Easter Eggs",            keywords: [], emoji: "🥚", category: .snacks),
        .init(name: "Hot Cross Buns",         keywords: [], emoji: "🧁", category: .bakery),
        .init(name: "Allergy Tablets",        keywords: [], emoji: "💊", category: .healthPharmacy),
        .init(name: "BBQ Charcoal",           keywords: [], emoji: "🔥", category: .household),
        .init(name: "Burgers",                keywords: [], emoji: "🍔", category: .meatSeafood),
        .init(name: "Hot Dog Buns",           keywords: [], emoji: "🌭", category: .bakery),
        .init(name: "Ice Lollies",            keywords: [], emoji: "🍦", category: .frozen),
        .init(name: "Watermelon",             keywords: [], emoji: "🍉", category: .produce),
        .init(name: "Lemonade",               keywords: [], emoji: "🍋", category: .beverages),
        .init(name: "Pumpkin",                keywords: [], emoji: "🎃", category: .produce),
        .init(name: "Sweets",                 keywords: [], emoji: "🍬", category: .snacks),
        .init(name: "Toffee Apples",          keywords: [], emoji: "🍎", category: .snacks),
        .init(name: "Sweet Potatoes",         keywords: [], emoji: "🍠", category: .produce),
        .init(name: "Pumpkin Pie",            keywords: [], emoji: "🥧", category: .bakery),

        // ── To-Do (suggestion bank) ─────────────────────────────────
        .init(name: "Fix Leak",               keywords: [], emoji: "🔧", category: .other),
        .init(name: "Replace Light Bulb",     keywords: [], emoji: "💡", category: .other),
        .init(name: "Declutter Room",         keywords: [], emoji: "📦", category: .other),
        .init(name: "Clean Gutters",          keywords: [], emoji: "🏠", category: .other),
        .init(name: "Tidy Garage",            keywords: [], emoji: "🔧", category: .other),
        .init(name: "Organise Wardrobe",      keywords: [], emoji: "👔", category: .other),
        .init(name: "Call Bank",              keywords: [], emoji: "🏦", category: .other),
        .init(name: "Renew Passport",         keywords: [], emoji: "🛂", category: .other),
        .init(name: "Update Address",         keywords: [], emoji: "📮", category: .other),
        .init(name: "Review Contracts",       keywords: [], emoji: "📑", category: .other),
        .init(name: "Organise Documents",     keywords: [], emoji: "🗂️", category: .other),
        .init(name: "Call Family",            keywords: [], emoji: "📞", category: .other),
        .init(name: "Buy Birthday Gift",      keywords: [], emoji: "🎁", category: .other),
        .init(name: "Plan Weekend",           keywords: [], emoji: "🗓️", category: .other),
        .init(name: "Team Meeting Notes",     keywords: [], emoji: "🗒️", category: .other),
        .init(name: "Submit Report",          keywords: [], emoji: "📤", category: .other),
        .init(name: "Follow Up Client",       keywords: [], emoji: "🤝", category: .other),
        .init(name: "Clean Desk",             keywords: [], emoji: "🖥️", category: .other),
        .init(name: "Review PR",              keywords: [], emoji: "💻", category: .other),
        .init(name: "Pick Up Dry Cleaning",   keywords: [], emoji: "👔", category: .other),
        .init(name: "Get Car Washed",         keywords: [], emoji: "🚗", category: .other),
        .init(name: "Collect Prescription",   keywords: [], emoji: "💊", category: .other),
        .init(name: "Drop Off Donation",      keywords: [], emoji: "🤲", category: .other),
        .init(name: "Get Keys Cut",           keywords: [], emoji: "🔑", category: .other),
        .init(name: "Book MOT",               keywords: [], emoji: "🔧", category: .other),
        .init(name: "Garden Prep",            keywords: [], emoji: "🌱", category: .other),
        .init(name: "Set Goals",              keywords: [], emoji: "🎯", category: .other),
        .init(name: "Review Budget",          keywords: [], emoji: "💰", category: .other),
        .init(name: "Gym Membership",         keywords: [], emoji: "🏋️", category: .other),
        .init(name: "School Supplies",        keywords: [], emoji: "📚", category: .other),
        .init(name: "Label Uniform",          keywords: [], emoji: "👕", category: .other),

        // ── Packing (suggestion bank) ───────────────────────────────
        .init(name: "Cash",                   keywords: [], emoji: "💵", category: .other),
        .init(name: "ID Card",                keywords: [], emoji: "🪪", category: .other),
        .init(name: "Watch",                  keywords: [], emoji: "⌚", category: .other),
        .init(name: "Snacks",                 keywords: [], emoji: "🍫", category: .other),
        .init(name: "Razor",                  keywords: [], emoji: "🪒", category: .other),
        .init(name: "Moisturiser",            keywords: [], emoji: "🧴", category: .other),
        .init(name: "Lip Balm",               keywords: [], emoji: "💋", category: .other),
        .init(name: "Contact Lenses",         keywords: [], emoji: "👁️", category: .other),
        .init(name: "Hair Brush",             keywords: [], emoji: "💇", category: .other),
        .init(name: "Shorts",                 keywords: [], emoji: "🩳", category: .other),
        .init(name: "Jumper",                 keywords: [], emoji: "🧥", category: .other),
        .init(name: "Smart Outfit",           keywords: [], emoji: "👔", category: .other),
        .init(name: "Trainers",               keywords: [], emoji: "👟", category: .other),
        .init(name: "Sandals",                keywords: [], emoji: "🩴", category: .other),
        .init(name: "Beach Towel",            keywords: [], emoji: "🏖️", category: .other),
        .init(name: "Flip Flops",             keywords: [], emoji: "🩴", category: .other),
        .init(name: "Sun Hat",                keywords: [], emoji: "👒", category: .other),
        .init(name: "Snorkel",                keywords: [], emoji: "🤿", category: .other),
        .init(name: "Pool Float",             keywords: [], emoji: "🛟", category: .other),
        .init(name: "After Sun",              keywords: [], emoji: "🧴", category: .other),
        .init(name: "Water Bottle",           keywords: [], emoji: "🧊", category: .other),
        .init(name: "Beanie",                 keywords: [], emoji: "🧢", category: .other),
        .init(name: "Thermal Layers",         keywords: [], emoji: "🧥", category: .other),
        .init(name: "Waterproof Jacket",      keywords: [], emoji: "🌧️", category: .other),
        .init(name: "Hand Warmers",           keywords: [], emoji: "🔥", category: .other),
        .init(name: "Kindle / Book",          keywords: [], emoji: "📖", category: .other),
        .init(name: "Portable Speaker",       keywords: [], emoji: "🔊", category: .other),
        .init(name: "Charging Cables",        keywords: [], emoji: "🔌", category: .other),
        .init(name: "Ear Plugs",              keywords: [], emoji: "👂", category: .other),
        .init(name: "Travel Blanket",         keywords: [], emoji: "🛏️", category: .other),
        .init(name: "Reusable Bag",           keywords: [], emoji: "👜", category: .other),
        .init(name: "Laundry Bag",            keywords: [], emoji: "👕", category: .other),
        .init(name: "Hotel Confirmation",     keywords: [], emoji: "🏨", category: .other),
        .init(name: "Car Hire Booking",       keywords: [], emoji: "🚗", category: .other),
        .init(name: "Visa",                   keywords: [], emoji: "📄", category: .other),
        .init(name: "Vaccination Certificate",keywords: [], emoji: "💉", category: .other),
        .init(name: "Driving Licence",        keywords: [], emoji: "🪪", category: .other),
        .init(name: "Copies of Documents",    keywords: [], emoji: "📋", category: .other),
        .init(name: "Emergency Contacts",     keywords: [], emoji: "📞", category: .other),
        .init(name: "Maps / Directions",      keywords: [], emoji: "🗺️", category: .other),
        .init(name: "Extra Sunscreen",        keywords: [], emoji: "☀️", category: .other),
        .init(name: "Mosquito Net",           keywords: [], emoji: "🦟", category: .other),
        .init(name: "Cooling Towel",          keywords: [], emoji: "❄️", category: .other),
        .init(name: "Ski Goggles",            keywords: [], emoji: "🎿", category: .other),
        .init(name: "Thick Socks",            keywords: [], emoji: "🧦", category: .other),
        .init(name: "Hot Water Bottle",       keywords: [], emoji: "🔥", category: .other),

        // ── Gifts (suggestion bank) ─────────────────────────────────
        .init(name: "Spa Gift Set",           keywords: [], emoji: "🧖", category: .other),
        .init(name: "Bath Bombs",             keywords: [], emoji: "🛁", category: .other),
        .init(name: "Skincare Set",           keywords: [], emoji: "🧴", category: .other),
        .init(name: "Makeup Set",             keywords: [], emoji: "💄", category: .other),
        .init(name: "Beard Kit",              keywords: [], emoji: "🧔", category: .other),
        .init(name: "Essential Oils",         keywords: [], emoji: "🌿", category: .other),
        .init(name: "Scented Diffuser",       keywords: [], emoji: "🌺", category: .other),
        .init(name: "Mug",                    keywords: [], emoji: "☕", category: .other),
        .init(name: "Throw Blanket",          keywords: [], emoji: "🛋️", category: .other),
        .init(name: "Kitchen Gadget",         keywords: [], emoji: "🍳", category: .other),
        .init(name: "Wine Glasses",           keywords: [], emoji: "🍷", category: .other),
        .init(name: "Cutting Board",          keywords: [], emoji: "🪵", category: .other),
        .init(name: "Wireless Earbuds",       keywords: [], emoji: "🎧", category: .other),
        .init(name: "Smart Speaker",          keywords: [], emoji: "🔊", category: .other),
        .init(name: "Phone Case",             keywords: [], emoji: "📱", category: .other),
        .init(name: "Fitness Tracker",        keywords: [], emoji: "⌚", category: .other),
        .init(name: "Streaming Subscription", keywords: [], emoji: "📺", category: .other),
        .init(name: "E-Reader",               keywords: [], emoji: "📖", category: .other),
        .init(name: "Restaurant Voucher",     keywords: [], emoji: "🍽️", category: .other),
        .init(name: "Cooking Class",          keywords: [], emoji: "👨‍🍳", category: .other),
        .init(name: "Theatre Tickets",        keywords: [], emoji: "🎭", category: .other),
        .init(name: "Adventure Day",          keywords: [], emoji: "🧗", category: .other),
        .init(name: "Museum Pass",            keywords: [], emoji: "🏛️", category: .other),
        .init(name: "Wine Tasting",           keywords: [], emoji: "🍷", category: .other),
        .init(name: "Craft Kit",              keywords: [], emoji: "✂️", category: .other),
        .init(name: "Gift Voucher",           keywords: [], emoji: "🎟️", category: .other),
        .init(name: "Advent Calendar",        keywords: [], emoji: "🎄", category: .other),
        .init(name: "Christmas Hamper",       keywords: [], emoji: "🧺", category: .other),
        .init(name: "Stocking Fillers",       keywords: [], emoji: "🧦", category: .other),
        .init(name: "Personalised Ornament",  keywords: [], emoji: "🎅", category: .other),
        .init(name: "Valentine's Card",       keywords: [], emoji: "💌", category: .other),
        .init(name: "Heart Chocolates",       keywords: [], emoji: "💝", category: .other),
        .init(name: "Red Roses",              keywords: [], emoji: "🌹", category: .other),
        .init(name: "Pamper Set",             keywords: [], emoji: "💆", category: .other),
        .init(name: "BBQ Set",                keywords: [], emoji: "🔥", category: .other),
        .init(name: "Whisky",                 keywords: [], emoji: "🥃", category: .other),

        // ── General (suggestion bank) ───────────────────────────────
        .init(name: "Research",               keywords: [], emoji: "🔍", category: .other),
        .init(name: "Call",                   keywords: [], emoji: "📞", category: .other),
        .init(name: "Email",                  keywords: [], emoji: "📧", category: .other),
        .init(name: "Buy",                    keywords: [], emoji: "🛒", category: .other),
        .init(name: "Fix",                    keywords: [], emoji: "🔧", category: .other),
        .init(name: "Schedule",               keywords: [], emoji: "📅", category: .other),
        .init(name: "Review",                 keywords: [], emoji: "📋", category: .other),
        .init(name: "Organise",               keywords: [], emoji: "🗂️", category: .other),
    ]
    // swiftlint:enable line_length
}
