//
//  ServicesClearlistAPI.swift
//  Clearlist
//
//  ClearlistAPI protocol defining all read/write operations.
//  ClearlistLocalAPI implements via App Group.
//  Future MCP server would provide an alternative implementation.
//

import Foundation

// MARK: - API Response Types (Codable, Foundation only)

struct APIListSummary: Codable {
    let id: String
    let name: String
    let emoji: String
    let accentColorHex: String
    let totalItems: Int
    let checkedItems: Int
    let progress: Double
}

struct APIItemSummary: Codable {
    let id: String
    let name: String
    let emoji: String
    let quantity: Double
    let unit: String
    let isChecked: Bool
    let category: String
}

struct APISpendingData: Codable {
    let thisMonthTotal: Double
    let lastMonthTotal: Double
    let thisWeekTotal: Double
    let thisMonthTripCount: Int
    let currency: String
    let categoryBreakdown: [APICategorySpend]?
    let storeBreakdown: [APIStoreSpend]?
    let syncedAt: Date
}

struct APICategorySpend: Codable {
    let category: String
    let amount: Double
    let percentage: Double
}

struct APIStoreSpend: Codable {
    let store: String
    let totalSpend: Double
    let tripCount: Int
    let averageSpend: Double
}

struct APINutritionProfile: Codable {
    let avgCaloriesPerShop: Double
    let totalProtein: Double
    let totalCarbs: Double
    let totalFat: Double
    let nutriScoreDistribution: [String: Int]
    let receiptCount: Int
}

struct APIItemPricePoint: Codable {
    let date: Date
    let price: Double
}

struct APIPackingRequest: Codable {
    let destination: String
    let startDate: Date
    let endDate: Date
    let tripType: String
    let weatherCategory: String
}

// MARK: - ClearlistAPI Protocol

protocol ClearlistAPI {
    // Read operations
    func listAll() -> [APIListSummary]
    func listItems(listID: String) -> [APIItemSummary]
    func spendingData() -> APISpendingData?
    func itemPriceHistory(itemName: String) -> [APIItemPricePoint]
    func nutritionProfile() -> APINutritionProfile?
    func fullExport() -> Data?

    // Write operations
    func addItems(to listID: String, items: [ImportItem], recipeSource: String?) throws
    func createList(name: String, type: String, emoji: String?, items: [String]) throws
    func checkOff(itemName: String, in listID: String) throws -> Bool
    func generatePackingList(request: APIPackingRequest) throws
}

// MARK: - ClearlistLocalAPI (App Group implementation)

struct ClearlistLocalAPI: ClearlistAPI {
    private let capturedScope = try? AppGroupService.activeAccountScope()

    private func mutationScope() throws -> String {
        guard let capturedScope, capturedScope == (try AppGroupService.activeAccountScope()) else { throw AppGroupInboxError.accountChanged }
        return capturedScope
    }

    func listAll() -> [APIListSummary] {
        AppGroupService.readWidgetData().map { snap in
            APIListSummary(
                id: snap.id,
                name: snap.name,
                emoji: snap.emoji,
                accentColorHex: snap.accentColorHex,
                totalItems: snap.totalCount,
                checkedItems: snap.checkedCount,
                progress: snap.progress
            )
        }
    }

    func listItems(listID: String) -> [APIItemSummary] {
        guard let list = AppGroupService.readWidgetData().first(where: { $0.id == listID }) else {
            return []
        }
        return list.items.map { item in
            APIItemSummary(
                id: item.id,
                name: item.name,
                emoji: item.emoji,
                quantity: item.quantity,
                unit: item.unit,
                isChecked: item.isChecked,
                category: item.category ?? ""
            )
        }
    }

    func spendingData() -> APISpendingData? {
        guard let summary = AppGroupService.readSpendingSummary() else { return nil }

        // Try to enrich with category/store breakdown from AI export
        if let exportData = AppGroupService.readAIExport(),
           let export = try? JSONDecoder().decode(AIExportBlob.self, from: exportData),
           let spending = export.spending {
            return APISpendingData(
                thisMonthTotal: summary.thisMonthTotal,
                lastMonthTotal: summary.lastMonthTotal,
                thisWeekTotal: summary.thisWeekTotal,
                thisMonthTripCount: summary.thisMonthTripCount,
                currency: summary.currency,
                categoryBreakdown: spending.categoryBreakdown?.map {
                    APICategorySpend(category: $0.category, amount: $0.amount, percentage: $0.percentage)
                },
                storeBreakdown: spending.storeBreakdown?.map {
                    APIStoreSpend(store: $0.store, totalSpend: $0.totalSpend,
                                  tripCount: $0.tripCount, averageSpend: $0.averageSpend)
                },
                syncedAt: summary.syncedAt
            )
        }

        return APISpendingData(
            thisMonthTotal: summary.thisMonthTotal,
            lastMonthTotal: summary.lastMonthTotal,
            thisWeekTotal: summary.thisWeekTotal,
            thisMonthTripCount: summary.thisMonthTripCount,
            currency: summary.currency,
            categoryBreakdown: nil,
            storeBreakdown: nil,
            syncedAt: summary.syncedAt
        )
    }

    func itemPriceHistory(itemName: String) -> [APIItemPricePoint] {
        guard let exportData = AppGroupService.readAIExport(),
              let export = try? JSONDecoder().decode(AIExportBlob.self, from: exportData),
              let histories = export.itemPriceHistories
        else { return [] }
        let points = histories[itemName.lowercased()] ?? []
        return points.map { APIItemPricePoint(date: $0.date, price: $0.price) }
    }

    func nutritionProfile() -> APINutritionProfile? {
        guard let exportData = AppGroupService.readAIExport(),
              let export = try? JSONDecoder().decode(AIExportBlob.self, from: exportData),
              let n = export.nutrition
        else { return nil }
        return APINutritionProfile(
            avgCaloriesPerShop: n.avgCaloriesPerShop,
            totalProtein: n.totalProtein,
            totalCarbs: n.totalCarbs,
            totalFat: n.totalFat,
            nutriScoreDistribution: n.nutriScoreDistribution,
            receiptCount: n.receiptCount
        )
    }

    func fullExport() -> Data? {
        AppGroupService.readAIExport()
    }

    func addItems(to listID: String, items: [ImportItem], recipeSource: String?) throws {
        let scope = try mutationScope()
        guard AppGroupService.readLists().contains(where: { $0.id == listID && $0.accountScope == scope }) else { throw AppGroupInboxError.accountChanged }
        try AppGroupService.enqueue(ImportQueueItem(
            listID: listID,
            items: items,
            recipeSource: recipeSource,
            addedAt: .now
        ), accountScope: scope)
    }

    func createList(name: String, type: String, emoji: String?, items: [String]) throws {
        let scope = try mutationScope()
        try AppGroupService.enqueueCreateList(CreateListQueueItem(
            name: name,
            listTypeRaw: type,
            emoji: emoji,
            itemNames: items,
            requestedAt: .now
        ), accountScope: scope)
    }

    func checkOff(itemName: String, in listID: String) throws -> Bool {
        let snapshots = AppGroupService.readWidgetData()
        guard let list = snapshots.first(where: { $0.id == listID }) else { return false }

        guard list.allowsChanges else { throw AppGroupInboxError.readOnly }
        let target = itemName.lowercased()
        let match = list.items.first(where: { !$0.isChecked && $0.name.lowercased() == target })
            ?? list.items.first(where: { !$0.isChecked && $0.name.lowercased().hasPrefix(target) })
            ?? list.items.first(where: { !$0.isChecked && $0.name.localizedCaseInsensitiveContains(target) })

        guard let item = match else { return false }

        let scope = try mutationScope()
        guard list.accountScope == scope else { throw AppGroupInboxError.accountChanged }
        try AppGroupService.enqueueToggle(ToggleQueueItem(
            listID: listID, itemID: item.id, targetChecked: true, requestedAt: .now
        ), accountScope: scope)
        var allSnapshots = snapshots
        if let li = allSnapshots.firstIndex(where: { $0.id == listID }),
           let ii = allSnapshots[li].items.firstIndex(where: { $0.id == item.id }) {
            allSnapshots[li].items[ii].isChecked = true
            AppGroupService.writeWidgetData(allSnapshots, accountScope: scope)
        }
        return true
    }

    func generatePackingList(request: APIPackingRequest) throws {
        let scope = try mutationScope()
        try AppGroupService.enqueueTravelImport(TravelImportItem(
            destination: request.destination,
            startDate: request.startDate,
            endDate: request.endDate,
            tripTypeRaw: request.tripType,
            weatherCategoryRaw: request.weatherCategory,
            rawText: "AI-generated packing list for \(request.destination)"
        ), accountScope: scope)
    }
}
