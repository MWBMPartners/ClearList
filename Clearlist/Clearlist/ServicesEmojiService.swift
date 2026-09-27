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

struct EmojiMatchingService {

    /// Shortest name the best-match lookups will complete by prefix. Shorter
    /// fragments are usually words of their own ("car", "pan", "tin"), so below
    /// this length only exact name/keyword matches count.
    static let minimumPrefixLength = 4

    /// Returns up to `limit` autocomplete suggestions for the query, best first.
    static func suggestions(for query: String, limit: Int = 5) -> [EmojiSuggestion] {
        rankedMatches(for: query, minimumPrefixLength: 1)
            .prefix(limit)
            .map { EmojiSuggestion(emoji: $0.emoji, name: $0.name, category: $0.category) }
    }

    /// Best single emoji for an item name, falling back to "📦".
    static func bestEmoji(for name: String) -> String {
        bestMatch(for: name)?.emoji ?? "📦"
    }

    /// Best category for an item name, falling back to `.other`.
    static func bestCategory(for name: String) -> AisleCategory {
        bestMatch(for: name)?.category ?? .other
    }

    private static func bestMatch(for name: String) -> ItemEntry? {
        rankedMatches(for: name, minimumPrefixLength: minimumPrefixLength).first
    }

    /// Matching entries ordered exact name, exact keyword, name prefix, keyword
    /// prefix; database order breaks ties within a tier.
    private static func rankedMatches(for query: String, minimumPrefixLength: Int) -> [ItemEntry] {
        let lower = query.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        guard !lower.isEmpty else { return [] }
        let allowsPrefix = lower.count >= minimumPrefixLength
        return database.enumerated()
            .compactMap { index, entry -> (tier: Int, index: Int, entry: ItemEntry)? in
                let name = entry.name.lowercased()
                let tier: Int
                if name == lower {
                    tier = 0
                } else if entry.keywords.contains(lower) {
                    tier = 1
                } else if allowsPrefix && name.hasPrefix(lower) {
                    tier = 2
                } else if allowsPrefix && entry.keywords.contains(where: { $0.hasPrefix(lower) }) {
                    tier = 3
                } else {
                    return nil
                }
                return (tier, index, entry)
            }
            .sorted { ($0.tier, $0.index) < ($1.tier, $1.index) }
            .map(\.entry)
    }
}

// MARK: - Item Database

private extension EmojiMatchingService {

    struct ItemEntry {
        let name: String
        let keywords: [String]
        let emoji: String
        let category: AisleCategory
    }

    // swiftlint:disable line_length
    static let database: [ItemEntry] = [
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
        .init(name: "Olive Oil",       keywords: ["olive oil", "oil"],                        emoji: "🫒", category: .cannedPantry),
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
        .init(name: "Crackers",        keywords: ["crackers", "biscuits"],                    emoji: "🍘", category: .snacks),
        .init(name: "Cookies",         keywords: ["cookie", "cookies"],                       emoji: "🍪", category: .snacks),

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
        .init(name: "Chocolates",       keywords: ["chocolates", "chocolate box"],               emoji: "🍫", category: .other),
        .init(name: "Champagne",        keywords: ["champagne", "prosecco"],                     emoji: "🥂", category: .other),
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
    ]
    // swiftlint:enable line_length
}
