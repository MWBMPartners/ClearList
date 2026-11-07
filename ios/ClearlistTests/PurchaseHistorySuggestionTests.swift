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
        // Three purchases, but only two in the dominant unit: no quantity is learned yet.
        let twoLitres = try self.context([(2, "L", 1), (2, "L", 2), (1000, "mL", 3)])
        #expect(PurchaseHistoryService.resolvedDefaults(for: "Milk", in: twoLitres)?.quantity == 1)
    }

    @Test func averagesOnlyTheDominantUnitOnceItHasThreePurchases() throws {
        let context = try context([(1, "L", 1), (2, "L", 2), (3, "L", 3), (1000, "mL", 4)])
        let defaults = PurchaseHistoryService.resolvedDefaults(for: "Milk", in: context)
        #expect(defaults?.quantity == 2)
        #expect(defaults?.unit == "L")
    }

    @Test func tiedUnitCountsPreferMostRecentUseConsistently() throws {
        let context = try context([(1, "L", 1), (1000, "mL", 2)])
        #expect(PurchaseHistoryService.resolvedDefaults(for: "Milk", in: context)?.unit == "mL")
        // Same count and same time: the unit name decides, never dictionary order.
        let sameTime = try self.context([(1, "mL", 5), (1, "L", 5)])
        #expect(PurchaseHistoryService.resolvedDefaults(for: "Milk", in: sameTime)?.unit == "L")
    }
}
