//
//  ReceiptHistoryTests.swift
//  ClearlistTests
//
//  Stored receipts keep only their parsed results: photo clean-up, product-key
//  rebuilds, and the rows the history and detail screens render.
//

import Testing
import Foundation
import SwiftData
@testable import Clearlist

private func makeContext() throws -> (ModelContainer, ModelContext) {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    let container = try ModelContainer(
        for: Receipt.self, ReceiptItem.self, TrackedBasket.self, TrackedBasketItem.self, NutritionCache.self,
        configurations: config
    )
    return (container, ModelContext(container))
}

private func freshDefaults() throws -> UserDefaults {
    let name = "ReceiptHistoryTests.\(UUID().uuidString)"
    let defaults = try #require(UserDefaults(suiteName: name))
    defaults.removePersistentDomain(forName: name)
    return defaults
}

@discardableResult
private func addLine(_ name: String, normalizedName: String? = nil, price: Double = 1,
                     to receipt: Receipt, in context: ModelContext) -> ReceiptItem {
    let item = ReceiptItem(name: name, normalizedName: normalizedName, unitPrice: price)
    context.insert(item)
    item.receipt = receipt
    return item
}

@MainActor
@Suite struct ReceiptMaintenanceTests {
    @Test func storedPhotosAreClearedInBatchesKeepingTheResults() throws {
        let (container, context) = try makeContext()
        let defaults = try freshDefaults()
        for index in 0..<45 {
            let receipt = Receipt(storeName: "Store \(index)", total: Double(index))
            receipt.receiptImageData = Data(repeating: 7, count: 2_000)
            context.insert(receipt)
            addLine("Milk", price: 1.2, to: receipt, in: context)
        }
        try context.save()

        #expect(ReceiptMaintenance.clearStoredPhotosIfNeeded(in: context, defaults: defaults, batchSize: 10))
        #expect(defaults.bool(forKey: ReceiptMaintenance.photosClearedKey))

        let stored = try ModelContext(container).fetch(FetchDescriptor<Receipt>())
        #expect(stored.count == 45)
        #expect(stored.allSatisfy { $0.receiptImageData == nil })
        #expect(stored.allSatisfy { $0.items.map(\.name) == ["Milk"] && $0.storeName.hasPrefix("Store") })
        #expect(stored.map(\.total).reduce(0, +) == Double((0..<45).reduce(0, +)))
    }

    @Test func photoCleanUpRunsOnce() throws {
        let (_, context) = try makeContext()
        let defaults = try freshDefaults()
        #expect(ReceiptMaintenance.clearStoredPhotosIfNeeded(in: context, defaults: defaults))

        let synced = Receipt(storeName: "Aldi", total: 4)
        synced.receiptImageData = Data([1, 2, 3])
        context.insert(synced)
        #expect(ReceiptMaintenance.clearStoredPhotosIfNeeded(in: context, defaults: defaults))
        #expect(synced.receiptImageData != nil)
    }

    @Test func productKeysAreRebuiltAndBasketAndNutritionKeysFollow() throws {
        let (_, context) = try makeContext()
        let defaults = try freshDefaults()
        let receipt = Receipt(storeName: "Tesco", total: 4.45)
        context.insert(receipt)
        let mango = addLine("TESCO PERFECTLY RIPE MANGO", normalizedName: "tesco perfectly ripe mango", to: receipt, in: context)
        let yogurt = addLine("Tesco Greek Yogurt 500g", normalizedName: "greek yogurt", price: 2, to: receipt, in: context)
        let milk = addLine("Semi Skimmed Milk 4 Pints", normalizedName: "", price: 1.45, to: receipt, in: context)
        let basket = TrackedBasket(name: "Weekly")
        context.insert(basket)
        let tracked = TrackedBasketItem(normalizedItemName: "tesco perfectly ripe mango", displayName: "tesco perfectly ripe mango")
        context.insert(tracked)
        tracked.basket = basket
        let cache = NutritionCache(normalizedItemName: "tesco perfectly ripe mango", caloriesPer100g: 60)
        context.insert(cache)
        try context.save()

        #expect(ReceiptMaintenance.rebuildProductKeysIfNeeded(in: context, defaults: defaults))
        #expect(mango.normalizedName == ProductName.canonical("tesco perfectly ripe mango"))
        #expect(yogurt.normalizedName == ProductName.canonical("greek yogurt"))
        #expect(milk.normalizedName == ProductName.canonical("Semi Skimmed Milk 4 Pints"))
        #expect(tracked.normalizedItemName == mango.normalizedName)
        #expect(cache.normalizedItemName == mango.normalizedName)
        #expect(!context.hasChanges)
        #expect(defaults.integer(forKey: ReceiptMaintenance.productKeysVersionKey) == ReceiptMaintenance.productKeysVersion)
    }

    @Test func productKeysRebuildOncePerVersion() throws {
        let (_, context) = try makeContext()
        let defaults = try freshDefaults()
        let receipt = Receipt(storeName: "Lidl", total: 1)
        context.insert(receipt)
        let line = addLine("Bananas Loose", to: receipt, in: context)
        #expect(ReceiptMaintenance.rebuildProductKeysIfNeeded(in: context, defaults: defaults))

        line.normalizedName = "Kept As Is"
        #expect(ReceiptMaintenance.rebuildProductKeysIfNeeded(in: context, defaults: defaults))
        #expect(line.normalizedName == "Kept As Is")

        // A later `ProductName` improvement bumps the version and the keys are rebuilt again.
        defaults.set(ReceiptMaintenance.productKeysVersion - 1, forKey: ReceiptMaintenance.productKeysVersionKey)
        #expect(ReceiptMaintenance.rebuildProductKeysIfNeeded(in: context, defaults: defaults))
        #expect(line.normalizedName == ProductName.canonical("Kept As Is"))
    }

    @Test func rebuiltKeyOnlyReportsAChange() {
        let key = ProductName.canonical("Tesco Finest Strawberries 400g")
        #expect(ReceiptMaintenance.rebuiltKey(key, name: "anything") == nil)
        #expect(ReceiptMaintenance.rebuiltKey("", name: "   ") == nil)
        #expect(ReceiptMaintenance.rebuiltKey("", name: "Tesco Finest Strawberries 400g") == key)
    }

    @Test func launchMaintenanceLeavesOnlyParsedResults() throws {
        let (_, context) = try makeContext()
        let defaults = try freshDefaults()
        let receipt = Receipt(storeName: "Sainsbury's", total: 2.5)
        receipt.receiptImageData = Data(repeating: 9, count: 500)
        context.insert(receipt)
        let line = addLine("Sainsbury's Mango Each", normalizedName: "sainsbury's mango each", price: 2.5, to: receipt, in: context)
        try context.save()

        ReceiptMaintenance.runAtLaunch(in: context, defaults: defaults)
        #expect(receipt.receiptImageData == nil)
        #expect(line.normalizedName == ProductName.canonical("sainsbury's mango each"))
        #expect(line.totalPrice == 2.5)
    }
}

@MainActor
@Suite struct ReceiptHistoryDisplayTests {
    @Test func mirroredAndDeletedLinesAreShownOnce() throws {
        let (_, context) = try makeContext()
        let receipt = Receipt(storeName: "Tesco", total: 5)
        context.insert(receipt)
        let eggs = addLine("Eggs", price: 2, to: receipt, in: context)
        addLine("Eggs", price: 2, to: receipt, in: context).id = eggs.id
        addLine("Bread", to: receipt, in: context)
        let gone = addLine("Gone", to: receipt, in: context)
        try context.save()
        context.delete(gone)

        #expect(receipt.uniqueItems.map(\.name).sorted() == ["Bread", "Eggs"])
        #expect(receipt.itemCount == 2)
        #expect(receipt.exportText.components(separatedBy: "Eggs").count == 2)
        #expect(BuyAgainSheet.newItems(from: receipt.uniqueItems, excludingListNames: []).count == 2)
    }

    @Test func totalSortTreatsNonFiniteTotalsAsZero() {
        #expect(ReceiptsHistoryView.sortAmount(Receipt(storeName: "A", total: .nan)) == 0)
        #expect(ReceiptsHistoryView.sortAmount(Receipt(storeName: "B", total: .infinity)) == 0)
        #expect(ReceiptsHistoryView.sortAmount(Receipt(storeName: "C", total: 4.5)) == 4.5)
    }

    @Test func newLinesAreKeyedByTheirCanonicalName() {
        let typed = EditableReceiptItem(name: "TESCO PERFECTLY RIPE MANGO", unitPrice: 1, confidence: 1, needsReview: false)
        #expect(typed.normalizedName == ProductName.canonical("TESCO PERFECTLY RIPE MANGO"))

        var parsed = ParsedReceiptItem(name: "Tesco Greek Yogurt 500g", normalizedName: "", emoji: "🥛", category: .dairy,
                                       quantity: 1, unitPrice: 1, totalPrice: 1, confidence: 1, needsReview: false)
        #expect(EditableReceiptItem(from: parsed).normalizedName == ProductName.canonical("Tesco Greek Yogurt 500g"))
        parsed.normalizedName = "greek yogurt"
        #expect(EditableReceiptItem(from: parsed).normalizedName == "greek yogurt")

        #expect(ReceiptItem(name: "Tesco Greek Yogurt 500g", unitPrice: 1).normalizedName
                == ProductName.canonical("Tesco Greek Yogurt 500g"))
    }

    @Test func paymentPickerHasATagForAnyParsedMethod() {
        let standard = ReceiptReviewEditing.standardPaymentOptions
        #expect(ReceiptReviewEditing.paymentOptions(including: nil) == standard)
        #expect(ReceiptReviewEditing.paymentOptions(including: "") == standard)
        #expect(ReceiptReviewEditing.paymentOptions(including: "Cash") == standard)
        #expect(ReceiptReviewEditing.paymentOptions(including: "Visa Debit") == standard + ["Visa Debit"])
    }

    #if DEBUG
    @Test func uiTestSeedIsIdempotentAndShapedLikeRealScans() throws {
        let (_, context) = try makeContext()
        let defaults = try freshDefaults()
        UITestReceiptSeed.seedIfRequested(in: context, defaults: defaults)
        #expect(try context.fetchCount(FetchDescriptor<Receipt>()) == 0)

        defaults.set(true, forKey: UITestReceiptSeed.launchKey)
        UITestReceiptSeed.seedIfRequested(in: context, defaults: defaults)
        UITestReceiptSeed.seedIfRequested(in: context, defaults: defaults)
        let receipts = try context.fetch(FetchDescriptor<Receipt>())
        #expect(receipts.count == 3)
        let superstore = try #require(receipts.first { $0.storeName == UITestReceiptSeed.superstore })
        #expect(superstore.items.count == superstore.uniqueItems.count + 1)
        #expect(superstore.items.contains { $0.totalPrice < 0 } && superstore.items.contains { $0.totalPrice == 0 })
        #expect(superstore.receiptImageData != nil)
    }
    #endif
}
