import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct PurchaseHistorySuggestionTests {
    private func context(_ entries: [(Double, String, TimeInterval)]) throws -> ModelContext {
        let configuration = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: PurchaseHistory.self, configurations: configuration)
        let context = ModelContext(container)
        for (quantity, unit, time) in entries {
            context.insert(PurchaseHistory(itemName: "Milk", quantity: quantity, unit: unit,
                                           purchasedAt: Date(timeIntervalSince1970: time), listName: "Weekly"))
        }
        try context.save()
        return context
    }

    @Test func incompatibleUnitsDoNotCreateAnEnormousQuantity() throws {
        let context = try context([(1, "L", 1), (1, "L", 2), (1000, "mL", 3)])
        let defaults = PurchaseHistoryService.resolvedDefaults(for: "Milk", in: context)
        #expect(defaults?.quantity == 1)
        #expect(defaults?.unit == "L")
        #expect(PurchaseHistoryService.suggestedQuantity(for: "Milk", in: context) == nil)
    }

    @Test func averagesOnlyTheDominantUnitOnceItHasThreePurchases() throws {
        let context = try context([(1, "L", 1), (2, "L", 2), (3, "L", 3), (1000, "mL", 4)])
        let quantity = PurchaseHistoryService.suggestedQuantity(for: "Milk", in: context)
        #expect(quantity?.quantity == 2)
        #expect(quantity?.unit == "L")
    }

    @Test func tiedUnitCountsPreferMostRecentUseConsistently() throws {
        let context = try context([(1, "L", 1), (1000, "mL", 2)])
        #expect(PurchaseHistoryService.suggestedUnit(for: "Milk", in: context) == "mL")
        #expect(PurchaseHistoryService.resolvedDefaults(for: "Milk", in: context)?.unit == "mL")
    }
}
