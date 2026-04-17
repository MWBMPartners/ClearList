//
//  Enums.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import Combine

// MARK: - ListType

enum ListType: String, Codable, CaseIterable, Identifiable {
    case grocery
    case todo
    case packing
    case gift
    case general

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .grocery: return "Grocery / Shopping"
        case .todo: return "To-Do"
        case .packing: return "Packing"
        case .gift: return "Gift Ideas"
        case .general: return "General"
        }
    }

    var defaultEmoji: String {
        switch self {
        case .grocery: return "🛒"
        case .todo: return "✅"
        case .packing: return "🧳"
        case .gift: return "🎁"
        case .general: return "📝"
        }
    }
}

// MARK: - AisleCategory

enum AisleCategory: String, Codable, CaseIterable, Identifiable {
    case produce
    case meatSeafood
    case dairy
    case bakery
    case cannedPantry
    case frozen
    case beverages
    case snacks
    case spicesCondiments
    case household
    case cleaning
    case healthPharmacy
    case other
    
    var id: String { rawValue }
    
    var displayName: String {
        switch self {
        case .produce: return "Produce"
        case .meatSeafood: return "Meat & Seafood"
        case .dairy: return "Dairy & Eggs"
        case .bakery: return "Bakery"
        case .cannedPantry: return "Canned & Pantry"
        case .frozen: return "Frozen"
        case .beverages: return "Beverages"
        case .snacks: return "Snacks"
        case .spicesCondiments: return "Spices & Condiments"
        case .household: return "Household"
        case .cleaning: return "Cleaning"
        case .healthPharmacy: return "Health & Pharmacy"
        case .other: return "Other"
        }
    }
    
    var emoji: String {
        switch self {
        case .produce: return "🥬"
        case .meatSeafood: return "🍗"
        case .dairy: return "🥛"
        case .bakery: return "🍞"
        case .cannedPantry: return "🥫"
        case .frozen: return "🧊"
        case .beverages: return "🥤"
        case .snacks: return "🍿"
        case .spicesCondiments: return "🧂"
        case .household: return "🏠"
        case .cleaning: return "🧹"
        case .healthPharmacy: return "💊"
        case .other: return "📦"
        }
    }
    
    var color: Color {
        switch self {
        case .produce:          return Color(hex: "#34C759")
        case .meatSeafood:      return Color(hex: "#FF3B30")
        case .dairy:            return Color(hex: "#007AFF")
        case .bakery:           return Color(hex: "#FF9500")
        case .cannedPantry:     return Color(hex: "#A2845E")
        case .frozen:           return Color(hex: "#32ADE6")
        case .beverages:        return Color(hex: "#AF52DE")
        case .snacks:           return Color(hex: "#FFCC00")
        case .spicesCondiments: return Color(hex: "#FF2D55")
        case .household:        return Color(hex: "#8E8E93")
        case .cleaning:         return Color(hex: "#00C7BE")
        case .healthPharmacy:   return Color(hex: "#30B0C7")
        case .other:            return Color(hex: "#8E8E93")
        }
    }
}

// MARK: - TripType

enum TripType: String, Codable, CaseIterable, Identifiable {
    case beach
    case city
    case business
    case adventure
    case ski
    case camping
    case roadTrip
    case cruise
    case family
    case general

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .beach:     return "Beach"
        case .city:      return "City"
        case .business:  return "Business"
        case .adventure: return "Adventure"
        case .ski:       return "Ski"
        case .camping:   return "Camping"
        case .roadTrip:  return "Road Trip"
        case .cruise:    return "Cruise"
        case .family:    return "Family"
        case .general:   return "General"
        }
    }

    var emoji: String {
        switch self {
        case .beach:     return "🏖️"
        case .city:      return "🏙️"
        case .business:  return "💼"
        case .adventure: return "🏔️"
        case .ski:       return "⛷️"
        case .camping:   return "🏕️"
        case .roadTrip:  return "🚗"
        case .cruise:    return "🚢"
        case .family:    return "👨‍👩‍👧‍👦"
        case .general:   return "✈️"
        }
    }
}

// MARK: - WeatherCategory

enum WeatherCategory: String, Codable, CaseIterable {
    case tropical
    case warm
    case mild
    case cold
    case arctic

    var displayName: String {
        switch self {
        case .tropical: return "Tropical"
        case .warm:     return "Warm"
        case .mild:     return "Mild"
        case .cold:     return "Cold"
        case .arctic:   return "Arctic"
        }
    }
}

// MARK: - RecurringInterval

enum RecurringInterval: String, Codable, CaseIterable, Identifiable {
    case weekly
    case biweekly
    case monthly
    
    var id: String { rawValue }
    
    var displayName: String {
        switch self {
        case .weekly: return "Weekly"
        case .biweekly: return "Every 2 Weeks"
        case .monthly: return "Monthly"
        }
    }

    var days: Int {
        switch self {
        case .weekly:   return 7
        case .biweekly: return 14
        case .monthly:  return 30
        }
    }
}

// MARK: - ItemUnit

enum ItemUnit: String, Codable, CaseIterable, Identifiable {
    case each
    case kg
    case lb
    case g
    case oz
    case L
    case ml
    case pack
    case bunch
    case dozen
    
    var id: String { rawValue }
    
    var displayName: String {
        switch self {
        case .each: return "Each"
        case .kg: return "Kilogram"
        case .lb: return "Pound"
        case .g: return "Gram"
        case .oz: return "Ounce"
        case .L: return "Liter"
        case .ml: return "Milliliter"
        case .pack: return "Pack"
        case .bunch: return "Bunch"
        case .dozen: return "Dozen"
        }
    }
    
    var abbreviation: String {
        switch self {
        case .each: return "ea"
        case .kg: return "kg"
        case .lb: return "lb"
        case .g: return "g"
        case .oz: return "oz"
        case .L: return "L"
        case .ml: return "ml"
        case .pack: return "pk"
        case .bunch: return "bn"
        case .dozen: return "dz"
        }
    }
}

// MARK: - NutriScore

enum NutriScore: String, Codable, CaseIterable, Identifiable {
    case a, b, c, d, e, unknown

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .a: return "A"
        case .b: return "B"
        case .c: return "C"
        case .d: return "D"
        case .e: return "E"
        case .unknown: return "—"
        }
    }

    var colorHex: String {
        switch self {
        case .a: return "#1E8F4E"
        case .b: return "#85BB2F"
        case .c: return "#FECB02"
        case .d: return "#EE8100"
        case .e: return "#E63E11"
        case .unknown: return "#8E8E93"
        }
    }

    var numericValue: Int {
        switch self {
        case .a: return 5
        case .b: return 4
        case .c: return 3
        case .d: return 2
        case .e: return 1
        case .unknown: return 0
        }
    }

    init(fromAPI string: String?) {
        guard let s = string?.lowercased() else { self = .unknown; return }
        self = NutriScore(rawValue: s) ?? .unknown
    }
}

// MARK: - NOVA Group

enum NOVAGroup: Int, Codable, CaseIterable, Identifiable {
    case group1 = 1
    case group2 = 2
    case group3 = 3
    case group4 = 4

    var id: Int { rawValue }

    var displayName: String {
        switch self {
        case .group1: return "NOVA 1"
        case .group2: return "NOVA 2"
        case .group3: return "NOVA 3"
        case .group4: return "NOVA 4"
        }
    }

    var description: String {
        switch self {
        case .group1: return "Unprocessed or minimally processed"
        case .group2: return "Processed culinary ingredients"
        case .group3: return "Processed foods"
        case .group4: return "Ultra-processed food and drink products"
        }
    }

    var colorHex: String {
        switch self {
        case .group1: return "#1E8F4E"
        case .group2: return "#85BB2F"
        case .group3: return "#EE8100"
        case .group4: return "#E63E11"
        }
    }

    var emoji: String {
        switch self {
        case .group1: return "🥬"
        case .group2: return "🧂"
        case .group3: return "🥫"
        case .group4: return "🏭"
        }
    }

    init?(fromAPI value: Int?) {
        guard let v = value else { return nil }
        self.init(rawValue: v)
    }
}

// MARK: - Split Strategy

enum SplitStrategy: String, CaseIterable, Identifiable {
    case byCategory
    case evenSplit
    case manual

    var id: String { rawValue }

    func displayName(for listType: ListType) -> String {
        switch self {
        case .byCategory:
            return listType == .grocery ? "By Aisle" : "By Category"
        case .evenSplit:
            return "Even Split"
        case .manual:
            return "Custom"
        }
    }

    func description(for listType: ListType) -> String {
        switch self {
        case .byCategory:
            let groupName = listType == .grocery ? "aisle" : "category"
            return "Automatically divide \(groupName) groups between people"
        case .evenSplit:
            return "Distribute items evenly one by one"
        case .manual:
            return "Manually assign each item to a person"
        }
    }

    var icon: String {
        switch self {
        case .byCategory: return "square.grid.2x2"
        case .evenSplit:   return "arrow.triangle.branch"
        case .manual:      return "hand.draw"
        }
    }
}
