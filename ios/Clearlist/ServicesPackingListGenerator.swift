//
//  ServicesPackingListGenerator.swift
//  Clearlist
//
//  Generates smart packing lists based on detected trip details.
//  Items are selected by weather, trip type, and duration.
//

import Foundation
import SwiftData

struct PackingListGenerator {

    // MARK: - Public API

    @discardableResult
    static func generate(for trip: DetectedTrip, in modelContext: ModelContext) -> ClearList {
        let list = ClearList(
            name: "Trip to \(trip.destination)",
            emoji: trip.tripType.emoji,
            listType: .packing,
            accentColorHex: "#007AFF"
        )
        AccountDataMigration.bindNewPersonalList(list)
        modelContext.insert(list)

        let packItems = items(days: trip.durationDays, weather: trip.weatherCategory, tripType: trip.tripType)
        for (order, packItem) in packItems.enumerated() {
            let item = ListItem(
                name: packItem.name,
                emoji: CustomEmojiService.customEmoji(for: packItem.name, in: modelContext) ?? "",
                quantity: packItem.quantity,
                unit: "each",
                category: .other,
                sortOrder: order
            )
            modelContext.insert(item)
            list.items.append(item)
        }

        list.markAsUpdated()
        return list
    }

    /// Trip length the generator plans for; Siri can pass any number of days.
    static let dayRange = 1...60

    /// Essentials, clothing, weather, trip-type and long-trip items in list order, with
    /// items named by more than one group (e.g. Swimsuit for warm weather and cruises) listed once.
    static func items(days: Int, weather: WeatherCategory, tripType: TripType) -> [PackItem] {
        let days = min(max(days, dayRange.lowerBound), dayRange.upperBound)
        var items = coreEssentials(days: days)
        items += clothingItems(days: days, tripType: tripType)
        items += weatherItems(for: weather)
        items += tripTypeItems(for: tripType)
        if days > 5 {
            items += longTripExtras
        }
        return deduplicated(items)
    }

    /// Keeps the first occurrence of each name (case-insensitive) with the largest quantity requested.
    static func deduplicated(_ items: [PackItem]) -> [PackItem] {
        var result: [PackItem] = []
        var indexByName: [String: Int] = [:]
        for item in items {
            let key = item.name.lowercased()
            if let index = indexByName[key] {
                result[index] = PackItem(result[index].name, quantity: max(result[index].quantity, item.quantity))
            } else {
                indexByName[key] = result.count
                result.append(item)
            }
        }
        return result
    }

    // MARK: - Pack Item Type

    struct PackItem: Equatable {
        let name: String
        let quantity: Double

        init(_ name: String, quantity: Double = 1) {
            self.name = name
            self.quantity = quantity
        }
    }

    // MARK: - Core Essentials

    /// Underwear and socks: one per day plus a spare, capped at 10 (long trips add laundry items).
    private static func coreEssentials(days: Int) -> [PackItem] {
        let daily = Double(min(days + 1, 10))
        return [
            PackItem("Passport"),
            PackItem("Phone Charger"),
            PackItem("Wallet"),
            PackItem("Keys"),
            PackItem("Headphones"),
            PackItem("Medications"),
            PackItem("Toothbrush"),
            PackItem("Toothpaste"),
            PackItem("Deodorant"),
            PackItem("Shampoo"),
            PackItem("Underwear", quantity: daily),
            PackItem("Socks", quantity: daily),
            PackItem("Pajamas"),
            PackItem("Travel Pillow"),
        ]
    }

    // MARK: - Clothing (Duration Scaled)

    private static func clothingItems(days: Int, tripType: TripType) -> [PackItem] {
        var items: [PackItem] = []

        let tShirtCount = max(2, Double((days + 1) / 2))
        let pantsCount = max(1, Double((days + 2) / 3))

        items.append(PackItem("T-Shirts", quantity: tShirtCount))
        items.append(PackItem("Pants", quantity: pantsCount))

        if tripType == .business {
            let outfitCount = Double(min(days, 5))
            items.append(PackItem("Dress Shirts", quantity: outfitCount))
        }

        return items
    }

    // MARK: - Weather Items

    /// Also the packing chips' "For the Weather" group (`PackingWeather.suggestions`).
    static func weatherItems(for weather: WeatherCategory) -> [PackItem] {
        switch weather {
        case .tropical, .warm:
            return [
                PackItem("Sunscreen"),
                PackItem("Sunglasses"),
                PackItem("Swimsuit"),
                PackItem("Flip Flops"),
                PackItem("Hat"),
                PackItem("Aloe Vera"),
                PackItem("Beach Towel"),
                PackItem("Shorts", quantity: 3),
                PackItem("Tank Tops", quantity: 2),
            ]
        case .mild:
            return [
                PackItem("Light Jacket"),
                PackItem("Umbrella"),
                PackItem("Layers"),
                PackItem("Comfortable Shoes"),
                PackItem("Sunglasses"),
            ]
        case .cold:
            return [
                PackItem("Winter Jacket"),
                PackItem("Gloves"),
                PackItem("Scarf"),
                PackItem("Beanie"),
                PackItem("Thermal Underwear"),
                PackItem("Warm Socks", quantity: 3),
                PackItem("Boots"),
                PackItem("Lip Balm"),
            ]
        case .arctic:
            return [
                PackItem("Heavy Winter Jacket"),
                PackItem("Insulated Gloves"),
                PackItem("Scarf"),
                PackItem("Beanie"),
                PackItem("Thermal Underwear", quantity: 2),
                PackItem("Warm Socks", quantity: 5),
                PackItem("Insulated Boots"),
                PackItem("Lip Balm"),
                PackItem("Hand Warmers"),
                PackItem("Neck Gaiter"),
            ]
        }
    }

    // MARK: - Trip Type Items

    private static func tripTypeItems(for tripType: TripType) -> [PackItem] {
        switch tripType {
        case .beach:
            return [
                PackItem("Snorkel Gear"),
                PackItem("Beach Bag"),
                PackItem("Waterproof Phone Case"),
                PackItem("Cover-Up"),
                PackItem("Sand-Free Towel"),
            ]
        case .business:
            return [
                PackItem("Laptop"),
                PackItem("Business Cards"),
                PackItem("Blazer"),
                PackItem("Dress Shoes"),
                PackItem("Portfolio"),
                PackItem("Iron"),
            ]
        case .adventure:
            return [
                PackItem("Hiking Boots"),
                PackItem("Backpack"),
                PackItem("Water Bottle"),
                PackItem("First Aid Kit"),
                PackItem("Flashlight"),
                PackItem("Quick-Dry Clothes", quantity: 2),
            ]
        case .ski:
            return [
                PackItem("Ski Pass"),
                PackItem("Goggles"),
                PackItem("Thermal Base Layer"),
                PackItem("Hand Warmers"),
                PackItem("Toe Warmers"),
                PackItem("Neck Gaiter"),
            ]
        case .camping:
            return [
                PackItem("Tent"),
                PackItem("Sleeping Bag"),
                PackItem("Lantern"),
                PackItem("Bug Spray"),
                PackItem("Fire Starter"),
                PackItem("Camp Stove"),
            ]
        case .cruise:
            return [
                PackItem("Formal Outfit"),
                PackItem("Seasickness Medicine"),
                PackItem("Lanyard for Card"),
                PackItem("Power Strip"),
                PackItem("Swimsuit"),
            ]
        case .roadTrip:
            return [
                PackItem("Snacks"),
                PackItem("Car Phone Mount"),
                PackItem("Cooler"),
                PackItem("Blanket"),
                PackItem("Portable Charger"),
            ]
        case .family:
            return [
                PackItem("Snacks"),
                PackItem("Entertainment for Kids"),
                PackItem("First Aid Kit"),
                PackItem("Extra Charger"),
                PackItem("Wet Wipes"),
            ]
        case .city, .general:
            return [
                PackItem("Comfortable Walking Shoes"),
                PackItem("Day Bag"),
                PackItem("Portable Charger"),
                PackItem("Reusable Water Bottle"),
            ]
        }
    }

    // MARK: - Long Trip Extras

    private static let longTripExtras: [PackItem] = [
        PackItem("Laundry Bag"),
        PackItem("Stain Remover"),
        PackItem("Travel Detergent"),
    ]
}
