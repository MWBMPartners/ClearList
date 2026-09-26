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

        var order = 0

        // Core essentials
        for item in coreEssentials {
            addItem(item, to: list, sortOrder: &order, modelContext: modelContext)
        }

        // Clothing (scaled by duration)
        for item in clothingItems(for: trip) {
            addItem(item, to: list, sortOrder: &order, modelContext: modelContext)
        }

        // Weather-based items
        for item in weatherItems(for: trip.weatherCategory) {
            addItem(item, to: list, sortOrder: &order, modelContext: modelContext)
        }

        // Trip-type-specific items
        for item in tripTypeItems(for: trip.tripType) {
            addItem(item, to: list, sortOrder: &order, modelContext: modelContext)
        }

        // Duration extras
        if trip.durationDays > 5 {
            for item in longTripExtras {
                addItem(item, to: list, sortOrder: &order, modelContext: modelContext)
            }
        }

        list.markAsUpdated()
        return list
    }

    // MARK: - Item Creation

    private static func addItem(
        _ packItem: PackItem,
        to list: ClearList,
        sortOrder: inout Int,
        modelContext: ModelContext
    ) {
        let emoji = EmojiMatchingService.bestEmoji(for: packItem.name)
        let item = ListItem(
            name: packItem.name,
            emoji: emoji,
            quantity: packItem.quantity,
            unit: "each",
            category: .other,
            sortOrder: sortOrder
        )
        modelContext.insert(item)
        list.items.append(item)
        sortOrder += 1
    }

    // MARK: - Pack Item Type

    private struct PackItem {
        let name: String
        let quantity: Double

        init(_ name: String, quantity: Double = 1) {
            self.name = name
            self.quantity = quantity
        }
    }

    // MARK: - Core Essentials

    private static let coreEssentials: [PackItem] = [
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
        PackItem("Underwear", quantity: 5),
        PackItem("Socks", quantity: 5),
        PackItem("Pajamas"),
        PackItem("Travel Pillow"),
    ]

    // MARK: - Clothing (Duration Scaled)

    private static func clothingItems(for trip: DetectedTrip) -> [PackItem] {
        let days = trip.durationDays
        var items: [PackItem] = []

        let tShirtCount = max(2, Double((days + 1) / 2))
        let pantsCount = max(1, Double((days + 2) / 3))

        items.append(PackItem("T-Shirts", quantity: tShirtCount))
        items.append(PackItem("Pants", quantity: pantsCount))

        if trip.tripType == .business {
            let outfitCount = Double(min(days, 5))
            items.append(PackItem("Dress Shirts", quantity: outfitCount))
        }

        return items
    }

    // MARK: - Weather Items

    private static func weatherItems(for weather: WeatherCategory) -> [PackItem] {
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
