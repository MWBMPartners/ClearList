//
//  ServicesFeatureManager.swift
//  Clearlist
//
//  Lightweight feature management system that:
//    1. Tracks which features the user actually uses
//    2. Defers initialization of unused services until first access
//    3. Provides a settings UI for users to toggle feature groups on/off
//    4. Reduces memory footprint by not loading services the user never touches
//
//  iOS does not support dynamic code loading (all code is compiled in), but we CAN:
//    - Skip allocating service singletons until needed (lazy init)
//    - Skip running periodic background work for disabled features
//    - Skip loading views/data for unused analytics sections
//    - Reduce the SwiftData fetch surface for disabled features
//
//  This is NOT code splitting — the binary size is the same — but it meaningfully
//  reduces runtime memory and CPU usage for users who only use basic list features.
//

import Foundation
import SwiftUI

// MARK: - Feature Groups

/// Groups of functionality that can be toggled on/off.
/// Core list functionality is always on and not in this enum.
enum FeatureGroup: String, CaseIterable, Codable, Identifiable {
    case receiptScanning    = "receiptScanning"
    case analytics          = "analytics"
    case smartSuggestions   = "smartSuggestions"
    case sharedLists        = "sharedLists"
    case notifications      = "notifications"
    case naturalLanguage    = "naturalLanguage"
    case inflationTracking  = "inflationTracking"
    case nutritionTracking  = "nutritionTracking"
    case travelPacking      = "travelPacking"
    case loyaltyCards       = "loyaltyCards"

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .receiptScanning:   return "Receipt Scanning"
        case .analytics:         return "Spending Analytics"
        case .smartSuggestions:  return "Smart Suggestions"
        case .sharedLists:       return "Shared Lists"
        case .notifications:     return "Notifications & Reminders"
        case .naturalLanguage:   return "Natural Language Input"
        case .inflationTracking: return "Price Tracking"
        case .nutritionTracking: return "Nutrition Tracking"
        case .travelPacking:     return "Travel & Packing"
        case .loyaltyCards:      return "Loyalty Cards"
        }
    }

    var description: String {
        switch self {
        case .receiptScanning:   return "Scan receipts to track purchases and prices"
        case .analytics:         return "Spending charts, store comparison, trip history"
        case .smartSuggestions:  return "Day/time suggestions, reorder reminders, duplicates"
        case .sharedLists:       return "Share lists with others via Supabase"
        case .notifications:     return "Budget alerts, restock reminders, store arrival"
        case .naturalLanguage:   return "Add items using natural language via AI"
        case .inflationTracking: return "Track price changes and inflation over time"
        case .nutritionTracking: return "Nutrition scores and dietary insights"
        case .travelPacking:     return "Auto-generate packing lists from trips"
        case .loyaltyCards:      return "Track loyalty points and rewards"
        }
    }

    var icon: String {
        switch self {
        case .receiptScanning:   return "doc.text.viewfinder"
        case .analytics:         return "chart.bar.fill"
        case .smartSuggestions:  return "lightbulb.fill"
        case .sharedLists:       return "person.2.fill"
        case .notifications:     return "bell.fill"
        case .naturalLanguage:   return "sparkles"
        case .inflationTracking: return "chart.line.uptrend.xyaxis"
        case .nutritionTracking: return "leaf.fill"
        case .travelPacking:     return "suitcase.fill"
        case .loyaltyCards:      return "creditcard.fill"
        }
    }

    /// Estimated memory savings when disabled (rough, for user info)
    var estimatedMemoryMB: Double {
        switch self {
        case .receiptScanning:   return 8    // Vision framework, image buffers
        case .analytics:         return 5    // Charts, computed aggregations
        case .smartSuggestions:  return 2    // Purchase history queries
        case .sharedLists:       return 3    // Supabase connection, sync
        case .notifications:     return 1    // UNNotificationCenter
        case .naturalLanguage:   return 2    // Claude API client
        case .inflationTracking: return 3    // Price history queries
        case .nutritionTracking: return 4    // Nutrition cache, OpenFoodFacts
        case .travelPacking:     return 2    // Calendar access, trip detection
        case .loyaltyCards:      return 1    // Loyalty card data
        }
    }
}

// MARK: - Feature Manager

final class FeatureManager: ObservableObject {

    static let shared = FeatureManager()

    private let storageKey = "clearlist.features.disabled"
    private let usageKey = "clearlist.features.usage"

    /// Set of disabled feature groups
    @Published private(set) var disabledFeatures: Set<String>

    /// Usage counts per feature (for the "Features" settings section)
    private var usageCounts: [String: Int]

    private init() {
        let stored = UserDefaults.standard.stringArray(forKey: storageKey) ?? []
        disabledFeatures = Set(stored)

        if let data = UserDefaults.standard.data(forKey: usageKey),
           let decoded = try? JSONDecoder().decode([String: Int].self, from: data) {
            usageCounts = decoded
        } else {
            usageCounts = [:]
        }
    }

    // MARK: - Query

    /// Whether a feature group is currently enabled.
    func isEnabled(_ feature: FeatureGroup) -> Bool {
        !disabledFeatures.contains(feature.rawValue)
    }

    /// Record that a feature was used (for usage stats in settings).
    func recordUsage(_ feature: FeatureGroup) {
        usageCounts[feature.rawValue, default: 0] += 1
        persistUsage()
    }

    /// Number of times a feature has been used.
    func usageCount(_ feature: FeatureGroup) -> Int {
        usageCounts[feature.rawValue] ?? 0
    }

    // MARK: - Toggle

    /// Enable a feature group.
    func enable(_ feature: FeatureGroup) {
        disabledFeatures.remove(feature.rawValue)
        persistDisabled()
    }

    /// Disable a feature group.
    func disable(_ feature: FeatureGroup) {
        disabledFeatures.insert(feature.rawValue)
        persistDisabled()
    }

    /// Toggle a feature group on/off.
    func toggle(_ feature: FeatureGroup) {
        if isEnabled(feature) {
            disable(feature)
        } else {
            enable(feature)
        }
    }

    // MARK: - Computed Info

    /// Total estimated memory savings from disabled features.
    var estimatedMemorySavingsMB: Double {
        FeatureGroup.allCases
            .filter { !isEnabled($0) }
            .reduce(0) { $0 + $1.estimatedMemoryMB }
    }

    /// Number of active features.
    var activeFeatureCount: Int {
        FeatureGroup.allCases.filter { isEnabled($0) }.count
    }

    /// Features sorted by usage (least used first) — for suggesting what to disable.
    var featuresByUsage: [FeatureGroup] {
        FeatureGroup.allCases.sorted { usageCount($0) < usageCount($1) }
    }

    // MARK: - Persistence

    private func persistDisabled() {
        UserDefaults.standard.set(Array(disabledFeatures), forKey: storageKey)
    }

    private func persistUsage() {
        if let data = try? JSONEncoder().encode(usageCounts) {
            UserDefaults.standard.set(data, forKey: usageKey)
        }
    }
}
