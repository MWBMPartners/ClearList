//
//  ServicesReceiptMaintenance.swift
//  Clearlist
//
//  One-time upkeep of stored receipts, run at launch.
//

import Foundation
import SwiftData
#if DEBUG && canImport(UIKit)
import UIKit
#endif

enum ReceiptMaintenance {
    static let photosClearedKey = "clearlist.receiptPhotosCleared"
    /// Bump when `ProductName.canonical` improves: stored keys are rebuilt once more.
    static let productKeysVersion = 1
    static let productKeysVersionKey = "clearlist.receiptProductKeysVersion"

    static func runAtLaunch(in context: ModelContext, defaults: UserDefaults = .standard) {
        #if DEBUG
        UITestReceiptSeed.seedIfRequested(in: context, defaults: defaults)
        #endif
        clearStoredPhotosIfNeeded(in: context, defaults: defaults)
        rebuildProductKeysIfNeeded(in: context, defaults: defaults)
    }

    /// Receipts keep only what was read from them: drops the photos older builds stored,
    /// here and (through iCloud) everywhere. Batched so the blobs never all load at once;
    /// flagged only once every photo is gone.
    @discardableResult
    static func clearStoredPhotosIfNeeded(in context: ModelContext, defaults: UserDefaults = .standard,
                                          batchSize: Int = 20) -> Bool {
        guard !defaults.bool(forKey: photosClearedKey) else { return true }
        var descriptor = FetchDescriptor<Receipt>(predicate: #Predicate { $0.receiptImageData != nil })
        do {
            let batches = try context.fetchCount(descriptor) / max(batchSize, 1) + 1
            descriptor.fetchLimit = max(batchSize, 1)
            for _ in 0..<batches {
                let batch = try context.fetch(descriptor)
                guard !batch.isEmpty else { break }
                for receipt in batch { receipt.receiptImageData = nil }
                try context.save()
            }
            guard try context.fetchCount(descriptor) == 0 else { return false }
        } catch {
            return false
        }
        defaults.set(true, forKey: photosClearedKey)
        return true
    }

    /// Rebuilds every receipt line's product key with `ProductName.canonical` (from the
    /// parser's generic name when it gave one), and the basket and nutrition keys matched
    /// against them, once per `productKeysVersion`. Only changed keys are written.
    @discardableResult
    static func rebuildProductKeysIfNeeded(in context: ModelContext, defaults: UserDefaults = .standard) -> Bool {
        guard defaults.integer(forKey: productKeysVersionKey) < productKeysVersion else { return true }
        do {
            for item in try context.fetch(FetchDescriptor<ReceiptItem>()) {
                if let key = rebuiltKey(item.normalizedName, name: item.name) { item.normalizedName = key }
            }
            for item in try context.fetch(FetchDescriptor<TrackedBasketItem>()) {
                if let key = rebuiltKey(item.normalizedItemName, name: item.displayName) { item.normalizedItemName = key }
            }
            for row in try context.fetch(FetchDescriptor<NutritionCache>()) {
                if let key = rebuiltKey(row.normalizedItemName, name: row.normalizedItemName) { row.normalizedItemName = key }
            }
            try context.save()
        } catch {
            return false
        }
        defaults.set(productKeysVersion, forKey: productKeysVersionKey)
        return true
    }

    /// The canonical key for a stored `key` (or `name` when it has none), if it differs.
    static func rebuiltKey(_ key: String, name: String) -> String? {
        let rebuilt = ProductName.canonical(key.isEmpty ? name : key)
        return rebuilt.isEmpty || rebuilt == key ? nil : rebuilt
    }
}

// MARK: - UI Test Seed

#if DEBUG
/// `-clearlist.uiTestSeedReceipts YES` seeds receipts shaped like real scans (and like
/// rows older builds stored, photo included) so UI tests can browse receipts without a camera.
enum UITestReceiptSeed {
    static let launchKey = "clearlist.uiTestSeedReceipts"
    static let superstore = "UI Test Superstore"
    static let cornerShop = "UI Test Corner Shop 🛒"
    static let emptyReceipt = "UI Test Empty Receipt"

    static func seedIfRequested(in context: ModelContext, defaults: UserDefaults = .standard) {
        guard defaults.bool(forKey: launchKey) else { return }
        let existing = Set(((try? context.fetch(FetchDescriptor<Receipt>())) ?? []).map(\.storeName))
        NutritionService.purgeStaleCacheIfNeeded(in: context, defaults: defaults)
        let now = Date.now
        if !existing.contains(superstore) { seedSuperstore(in: context, date: now.addingTimeInterval(-86_400)) }
        if !existing.contains(cornerShop) {
            insert(Receipt(storeName: cornerShop, receiptDate: now.addingTimeInterval(-40 * 86_400), total: 3.20),
                   lines: [("Whole Milk 1 Pint", .dairy, 2, 0.85), ("Daily Newspaper", .other, 1, 1.50)], in: context)
        }
        if !existing.contains(emptyReceipt) {
            context.insert(Receipt(storeName: emptyReceipt, receiptDate: now.addingTimeInterval(-3 * 86_400), total: 0))
        }
        try? context.save()
    }

    private static func seedSuperstore(in context: ModelContext, date: Date) {
        let receipt = Receipt(storeName: superstore, receiptDate: date, total: 42.17,
                              storeAddress: "1 High Street, London", subtotal: 35.14, tax: 7.03,
                              paymentMethod: "Apple Pay", notes: "Seeded for UI tests")
        receipt.receiptImageData = photo()
        let lines: [(String, AisleCategory, Int, Double)] = [
            ("Semi Skimmed Milk 4 Pints", .dairy, 3, 1.45),
            ("Clubcard Price Saving", .other, 1, -1.50),
            ("Carrier Bag", .household, 1, 0),
            ("Tesco Finest Extra Mature West Country Farmhouse Cheddar Cheese Selection Pack With Crackers 400g", .dairy, 1, 4.25),
            ("🍌 Bananas Loose", .produce, 6, 0.18),
            ("Free Range Eggs 12 Pack", .dairy, 1, 3.10),
            ("Wholemeal Bread 800g", .bakery, 2, 1.35),
            ("Chicken Breast Fillets 650g", .meatSeafood, 1, 4.75),
            ("Basmati Rice 1kg", .cannedPantry, 1, 2.10),
            ("Penne Pasta 500g", .cannedPantry, 2, 0.75),
            ("Salted Butter 250g", .dairy, 1, 2.29),
            ("Red Onions 3 Pack", .produce, 1, 0.89),
            ("Baking Potatoes 4 Pack", .produce, 1, 1.20),
            ("Orange Juice Smooth 1L", .beverages, 1, 1.85),
            ("Washing Up Liquid Lemon 433ml", .cleaning, 1, 1.15),
            ("Paracetamol Caplets 16", .healthPharmacy, 1, 0.39),
        ]
        insert(receipt, lines: lines, in: context)
        // CloudKit can mirror a row twice before the copies collapse: same id, same line.
        if let eggs = receipt.items.first(where: { $0.name.hasPrefix("Free Range Eggs") }) {
            let copy = ReceiptItem(name: eggs.name, normalizedName: eggs.normalizedName, emoji: eggs.emoji,
                                   category: eggs.category, unitPrice: eggs.unitPrice)
            copy.id = eggs.id
            context.insert(copy)
            copy.receipt = receipt
        }
        for (name, protein, carbs, fat, score, nova) in [
            ("semi skimmed milk 4 pints", 3.6, 4.8, 1.7, NutriScore.b, 1),
            ("wholemeal bread 800g", 9.0, 41.0, 2.5, NutriScore.a, 3),
            ("salted butter 250g", 0.6, 0.6, 82.0, NutriScore.e, 2),
        ] {
            context.insert(NutritionCache(normalizedItemName: name, caloriesPer100g: 250, proteinPer100g: protein,
                                          fatPer100g: fat, carbsPer100g: carbs, nutriScore: score, novaGroup: nova))
        }
        receipt.estimatedTotalCalories = 4_820
        receipt.nutritionDataAvailable = true
    }

    private static func insert(_ receipt: Receipt, lines: [(String, AisleCategory, Int, Double)], in context: ModelContext) {
        context.insert(receipt)
        for (name, category, quantity, unitPrice) in lines {
            let item = ReceiptItem(name: name, normalizedName: name.lowercased(), emoji: category.emoji,
                                   category: category, quantity: quantity, unitPrice: unitPrice)
            context.insert(item)
            item.receipt = receipt
        }
    }

    /// A receipt-sized JPEG, like the photo older builds stored with each scan.
    private static func photo() -> Data? {
        #if canImport(UIKit)
        let format = UIGraphicsImageRendererFormat.default()
        format.scale = 1
        let size = CGSize(width: 1200, height: 1600)
        return UIGraphicsImageRenderer(size: size, format: format).image { context in
            UIColor.white.setFill()
            context.fill(CGRect(origin: .zero, size: size))
            UIColor.darkGray.setFill()
            for row in stride(from: 80, to: 1520, by: 48) {
                context.fill(CGRect(x: 80, y: row, width: 200 + (row * 7) % 700, height: 18))
            }
        }.jpegData(compressionQuality: 0.8)
        #else
        nil
        #endif
    }
}
#endif
