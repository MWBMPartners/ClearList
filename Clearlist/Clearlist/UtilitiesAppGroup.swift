//
//  UtilitiesAppGroup.swift
//  Clearlist
//
//  Shared between the main app target and the ClearlistShare extension target.
//  Contains only Foundation types — no SwiftData or UIKit imports.
//

import Foundation

// MARK: - App Group

/// Shared App Group identifier.
/// Must match the "App Groups" capability in BOTH the main app AND the Share Extension targets.
/// To set up: Xcode → target → Signing & Capabilities → + Capability → App Groups → add "group.com.mwbm.Clearlist"
enum AppGroup {
    static let identifier = "group.com.mwbm.Clearlist"
}

// MARK: - Shared Types

/// Lightweight list descriptor written by the main app and read by the Share Extension.
struct ListSummary: Codable, Identifiable {
    let id: String          // ClearList.id.uuidString
    let name: String
    let emoji: String
    let accentColorHex: String
}

/// One pending import written by the Share Extension / AppIntent, consumed by the main app.
struct ImportQueueItem: Codable {
    let listID: String      // ListSummary.id (UUID string)
    let items: [ImportItem]
    let recipeSource: String?
    let addedAt: Date
}

/// A single item to be imported.
struct ImportItem: Codable {
    let name: String
    let quantity: Double
    let unit: String

    init(name: String, quantity: Double = 1, unit: String = "each") {
        self.name = name
        self.quantity = quantity
        self.unit = unit
    }
}

// MARK: - Travel Import Types

/// A detected travel booking shared from the Share Extension.
struct TravelImportItem: Codable {
    var destination: String
    var startDate: Date?
    var endDate: Date?
    var tripTypeRaw: String
    var weatherCategoryRaw: String
    var rawText: String
}

// MARK: - Widget Snapshot Types

/// Full list snapshot written by the main app and read by the widget extension.
struct WidgetListSnapshot: Codable {
    let id:             String
    let name:           String
    let emoji:          String
    let accentColorHex: String
    let isPinned:       Bool
    var budget:         Double? = nil
    var estimatedSpend: Double? = nil
    var items:          [WidgetItemSnapshot]   // var — ToggleItemIntent mutates this

    var checkedCount: Int  { items.filter { $0.isChecked }.count }
    var totalCount:   Int  { items.count }
    var progress:     Double {
        guard totalCount > 0 else { return 0 }
        return Double(checkedCount) / Double(totalCount)
    }

    /// Estimated spend divided by the list budget. Nil when either is missing.
    var budgetUsageRatio: Double? {
        guard let budget, budget > 0, let estimatedSpend else { return nil }
        return estimatedSpend / budget
    }
}

struct WidgetItemSnapshot: Codable, Identifiable {
    let id:       String
    let name:     String
    let emoji:    String
    let quantity: Double
    let unit:     String
    var isChecked: Bool     // var — optimistic update in ToggleItemIntent
    var category: String?   // optional — backward-compatible addition for AI export

    var quantityText: String {
        if quantity == 1 && unit == "each" { return "" }
        let fmt = NumberFormatter()
        fmt.minimumFractionDigits = 0
        fmt.maximumFractionDigits = 2
        return "\(fmt.string(from: NSNumber(value: quantity)) ?? "\(quantity)") \(unit)"
    }
}

extension WidgetListSnapshot {
    /// Realistic sample data used by widget previews and the placeholder timeline entry.
    static var sampleData: WidgetListSnapshot {
        WidgetListSnapshot(
            id: "preview", name: "Groceries", emoji: "🛒",
            accentColorHex: "#34C759", isPinned: true,
            items: [
                WidgetItemSnapshot(id: "1", name: "Milk",         emoji: "🥛", quantity: 2,   unit: "L",    isChecked: false, category: "dairy"),
                WidgetItemSnapshot(id: "2", name: "Eggs",         emoji: "🥚", quantity: 12,  unit: "each", isChecked: true,  category: "dairy"),
                WidgetItemSnapshot(id: "3", name: "Broccoli",     emoji: "🥦", quantity: 1,   unit: "each", isChecked: false, category: "produce"),
                WidgetItemSnapshot(id: "4", name: "Cheddar",      emoji: "🧀", quantity: 200, unit: "g",    isChecked: false, category: "dairy"),
                WidgetItemSnapshot(id: "5", name: "Sourdough",    emoji: "🍞", quantity: 1,   unit: "each", isChecked: true,  category: "bakery"),
                WidgetItemSnapshot(id: "6", name: "Orange Juice", emoji: "🧃", quantity: 1,   unit: "L",    isChecked: false, category: "beverages"),
                WidgetItemSnapshot(id: "7", name: "Pasta",        emoji: "🍝", quantity: 500, unit: "g",    isChecked: false, category: "cannedPantry"),
                WidgetItemSnapshot(id: "8", name: "Tomatoes",     emoji: "🍅", quantity: 4,   unit: "each", isChecked: false, category: "produce"),
            ]
        )
    }
}

// MARK: - Toggle Queue Type

/// A widget-initiated toggle request consumed by the main app on next foreground.
struct ToggleQueueItem: Codable {
    let listID:        String
    let itemID:        String
    let targetChecked: Bool
    let requestedAt:   Date
}

// MARK: - Spending Summary

/// Pre-computed spending data synced by the main app so Siri intents can respond without SwiftData.
struct SpendingSummary: Codable {
    let thisMonthTotal:    Double
    let lastMonthTotal:    Double
    let thisWeekTotal:     Double
    let thisMonthTripCount: Int
    let currency:          String   // e.g. "GBP"
    let syncedAt:          Date
}

// MARK: - Create List Queue

/// A Siri intent / Shortcuts request to create a new list, consumed by the main app.
struct CreateListQueueItem: Codable {
    let name: String
    let listTypeRaw: String
    let emoji: String?
    let itemNames: [String]
    let requestedAt: Date
}

// MARK: - AI Export Types

/// Full structured data blob synced by the main app for AI intents to read.
struct AIExportBlob: Codable {
    let lists: [AIExportList]?
    let spending: AIExportSpending?
    let nutrition: AIExportNutrition?
    let recentPurchases: [AIExportPurchase]?
    let itemPriceHistories: [String: [AIExportPricePoint]]?
    let exportedAt: Date
}

struct AIExportList: Codable {
    let id: String
    let name: String
    let emoji: String
    let type: String
    let totalItems: Int
    let checkedItems: Int
    let items: [AIExportItem]
}

struct AIExportItem: Codable {
    let name: String
    let emoji: String
    let quantity: Double
    let unit: String
    let isChecked: Bool
    let category: String
}

struct AIExportCategorySpend: Codable {
    let category: String
    let amount: Double
    let percentage: Double
}

struct AIExportStoreSpend: Codable {
    let store: String
    let totalSpend: Double
    let tripCount: Int
    let averageSpend: Double
}

struct AIExportSpending: Codable {
    let thisMonthTotal: Double
    let lastMonthTotal: Double
    let thisWeekTotal: Double
    let tripCount: Int
    let currency: String
    let categoryBreakdown: [AIExportCategorySpend]?
    let storeBreakdown: [AIExportStoreSpend]?
}

struct AIExportNutrition: Codable {
    let avgCaloriesPerShop: Double
    let totalProtein: Double
    let totalCarbs: Double
    let totalFat: Double
    let nutriScoreDistribution: [String: Int]
    let receiptCount: Int
}

struct AIExportPricePoint: Codable {
    let date: Date
    let price: Double
}

struct AIExportPurchase: Codable {
    let date: Date
    let store: String
    let total: Double
    let itemCount: Int
}

// MARK: - App Group Service

/// Reads and writes the shared UserDefaults suite.
/// Both the main app and the Share Extension use this to exchange data.
enum AppGroupService {

    private static let listsKey          = "clearlist.sharedLists"
    private static let queueKey          = "clearlist.importQueue"
    private static let widgetDataKey     = "clearlist.widgetData"
    private static let toggleQueueKey    = "clearlist.toggleQueue"
    private static let travelQueueKey    = "clearlist.travelImportQueue"
    private static let spendingKey       = "clearlist.spendingSummary"
    private static let groceryListIDKey  = "clearlist.groceryListID"
    private static let createListQueueKey = "clearlist.createListQueue"
    private static let aiExportKey       = "clearlist.aiExport"

    // MARK: List sync (main app → shared store)

    /// Called by the main app whenever its list of ClearLists changes.
    static func syncLists(_ summaries: [ListSummary]) {
        guard let data = try? JSONEncoder().encode(summaries) else { return }
        sharedDefaults?.set(data, forKey: listsKey)
    }

    // MARK: List read (Share Extension / AppIntent)

    /// Returns the last list of summaries written by the main app.
    static func readLists() -> [ListSummary] {
        guard
            let data = sharedDefaults?.data(forKey: listsKey),
            let summaries = try? JSONDecoder().decode([ListSummary].self, from: data)
        else { return [] }
        return summaries
    }

    // MARK: Import queue (Share Extension / AppIntent → main app)

    /// Appends one pending import batch to the queue.
    static func enqueue(_ item: ImportQueueItem) {
        var queue = readQueue()
        queue.append(item)
        guard let data = try? JSONEncoder().encode(queue) else { return }
        sharedDefaults?.set(data, forKey: queueKey)
    }

    /// Returns all pending import batches.
    static func readQueue() -> [ImportQueueItem] {
        guard
            let data = sharedDefaults?.data(forKey: queueKey),
            let queue = try? JSONDecoder().decode([ImportQueueItem].self, from: data)
        else { return [] }
        return queue
    }

    // MARK: Widget data (main app → widget extension)

    /// Writes full list+item snapshots so the widget can render without SwiftData.
    static func writeWidgetData(_ snapshots: [WidgetListSnapshot]) {
        guard let data = try? JSONEncoder().encode(snapshots) else { return }
        sharedDefaults?.set(data, forKey: widgetDataKey)
    }

    /// Returns the last widget snapshots written by the main app.
    static func readWidgetData() -> [WidgetListSnapshot] {
        guard
            let data = sharedDefaults?.data(forKey: widgetDataKey),
            let snapshots = try? JSONDecoder().decode([WidgetListSnapshot].self, from: data)
        else { return [] }
        return snapshots
    }

    // MARK: Toggle queue (widget extension → main app)

    /// Called by ToggleItemIntent in the widget to queue a checkbox tap.
    static func enqueueToggle(_ item: ToggleQueueItem) {
        var queue = readToggleQueue()
        queue.append(item)
        guard let data = try? JSONEncoder().encode(queue) else { return }
        sharedDefaults?.set(data, forKey: toggleQueueKey)
    }

    static func readToggleQueue() -> [ToggleQueueItem] {
        guard
            let data = sharedDefaults?.data(forKey: toggleQueueKey),
            let queue = try? JSONDecoder().decode([ToggleQueueItem].self, from: data)
        else { return [] }
        return queue
    }

    // MARK: Travel import queue (Share Extension → main app)

    static func enqueueTravelImport(_ item: TravelImportItem) {
        var queue = readTravelQueue()
        queue.append(item)
        guard let data = try? JSONEncoder().encode(queue) else { return }
        sharedDefaults?.set(data, forKey: travelQueueKey)
    }

    static func readTravelQueue() -> [TravelImportItem] {
        guard
            let data = sharedDefaults?.data(forKey: travelQueueKey),
            let queue = try? JSONDecoder().decode([TravelImportItem].self, from: data)
        else { return [] }
        return queue
    }

    // MARK: Spending summary (main app → Siri intents)

    static func writeSpendingSummary(_ summary: SpendingSummary) {
        guard let data = try? JSONEncoder().encode(summary) else { return }
        sharedDefaults?.set(data, forKey: spendingKey)
    }

    static func readSpendingSummary() -> SpendingSummary? {
        guard let data = sharedDefaults?.data(forKey: spendingKey),
              let summary = try? JSONDecoder().decode(SpendingSummary.self, from: data)
        else { return nil }
        return summary
    }

    // MARK: Grocery list ID (main app → Siri intents / Watch)

    static func writeGroceryListID(_ id: String) {
        sharedDefaults?.set(id, forKey: groceryListIDKey)
    }

    static func readGroceryListID() -> String? {
        sharedDefaults?.string(forKey: groceryListIDKey)
    }

    // MARK: Create list queue (AppIntent → main app)

    static func enqueueCreateList(_ item: CreateListQueueItem) {
        var queue = readCreateListQueue()
        queue.append(item)
        guard let data = try? JSONEncoder().encode(queue) else { return }
        sharedDefaults?.set(data, forKey: createListQueueKey)
    }

    static func readCreateListQueue() -> [CreateListQueueItem] {
        guard let data = sharedDefaults?.data(forKey: createListQueueKey),
              let queue = try? JSONDecoder().decode([CreateListQueueItem].self, from: data)
        else { return [] }
        return queue
    }

    // MARK: AI export (main app → Siri intents)

    static func writeAIExport(_ data: Data) {
        sharedDefaults?.set(data, forKey: aiExportKey)
    }

    static func readAIExport() -> Data? {
        sharedDefaults?.data(forKey: aiExportKey)
    }

    // MARK: Queue draining (main app)

    /// Removes only the entries the app has already applied, so anything an
    /// extension enqueued while the app was processing survives.
    static func clearQueue(processed count: Int) {
        dropFirst(count, key: queueKey, as: ImportQueueItem.self)
    }

    static func clearToggleQueue(processed count: Int) {
        dropFirst(count, key: toggleQueueKey, as: ToggleQueueItem.self)
    }

    static func clearTravelQueue(processed count: Int) {
        dropFirst(count, key: travelQueueKey, as: TravelImportItem.self)
    }

    static func clearCreateListQueue(processed count: Int) {
        dropFirst(count, key: createListQueueKey, as: CreateListQueueItem.self)
    }

    private static func dropFirst<T: Codable>(_ count: Int, key: String, as type: T.Type) {
        guard let data = sharedDefaults?.data(forKey: key),
              let queue = try? JSONDecoder().decode([T].self, from: data) else {
            sharedDefaults?.removeObject(forKey: key)
            return
        }
        let remaining = Array(queue.dropFirst(count))
        if remaining.isEmpty {
            sharedDefaults?.removeObject(forKey: key)
        } else if let encoded = try? JSONEncoder().encode(remaining) {
            sharedDefaults?.set(encoded, forKey: key)
        }
    }

    // MARK: Private

    private static var sharedDefaults: UserDefaults? {
        UserDefaults(suiteName: AppGroup.identifier)
    }
}
