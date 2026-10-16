//
//  ProductNamingTests.swift
//  ClearlistTests
//
//  ProductName.canonical: UK receipt lines reduce to the generic product, so the same
//  item compares across stores and different products keep different keys; both the
//  on-device and AI receipt paths, and the list/analytics lookups, key through it.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@Suite struct ProductNamingTests {

    @Test(arguments: [
        ("mango", [
            "TESCO PERFECTLY RIPE MANGO", "Tesco Finest Mango", "Sainsbury's Mango Each", "ASDA Mango",
            "Sainsbury's Taste the Difference Mango", "M&S Ripe & Ready Mango", "Aldi Specially Selected Mango",
            "Lidl Deluxe Mango", "Morrisons The Best Mango", "Essential Waitrose Mango", "Mangoes Loose",
            "Tesco Mango 2 Pack", "Mango 2 for £3", "Sweet & Juicy Mango", "Mango Clubcard Price",
        ]),
        ("semi skimmed milk", [
            "S/S MILK 2PT", "Semi Skimmed Milk 4 Pints", "Tesco British Semi-Skimmed Milk 2.272L",
            "Sainsbury's Semi Skimmed Milk 1 Pint", "JS S/SKIMMED MILK 4PT",
        ]),
        ("whole milk", ["Whole Milk 2L", "W/S MILK 4PT", "Asda Whole Milk 1 Pint"]),
        ("chicken breast", [
            "Tesco British Chicken Breast 640G", "Sainsbury's British Fresh Chicken Breast Fillets 1kg", "CHKN BRST 300G",
        ]),
        ("chicken thighs", ["Chicken Thighs", "Asda Chicken Thigh 1kg"]),
        ("free range eggs", ["Free Range Eggs 12pk", "Large Free Range Eggs 6 Pack", "F/R EGGS"]),
        ("red pepper", ["Red Pepper Each", "Red Peppers 3 Pack"]),
        ("bananas", [
            "Bananas Loose", "Fairtrade Bananas 5pk", "JS BANANAS", "Banana", "BANANAS LOOSE 0.856 kg @ £0.74/kg",
            "Co-op Bananas", "Nature's Pick Bananas",
        ]),
        ("strawberry yogurt", ["Tesco Strawberry Yoghurts 4x125g", "Strawberry Yogurt"]),
        ("weetabix", ["WEETABIX 24", "Weetabix 48 Pack"]),
        ("coca cola", ["Coca Cola 2L", "Coca-Cola 1.5L"]),
    ])
    func sameProductSharesAKeyAcrossStores(key: String, lines: [String]) {
        for line in lines {
            #expect(ProductName.canonical(line) == key, "\(line)")
        }
    }

    @Test(arguments: [
        ("Mango Chutney 340G", "Tesco Mango"),
        ("Semi Skimmed Milk 4 Pints", "Whole Milk 2L"),
        ("Skimmed Milk", "Semi Skimmed Milk"),
        ("Tesco British Chicken Breast 640G", "Chicken Thighs"),
        ("Red Pepper Each", "Green Pepper"),
        ("Smoked Back Bacon 300g", "Unsmoked Back Bacon 300g"),
        ("Free Range Eggs 12pk", "Eggs"),
        ("Organic Bananas", "Bananas Loose"),
        ("Sweet Potatoes 1kg", "Potatoes 2.5kg"),
        ("Hovis Soft White Bread 800G", "Kingsmill 50/50"),
        ("Coca Cola 2L", "Coca-Cola Zero 1.75L"),
        ("Walkers Ready Salted 6x25g", "Walkers Salt & Vinegar 6x25g"),
        ("Strawberry Yogurt", "Greek Yogurt"),
        ("Fillet Steak", "Steak"),
        ("Sweet Chilli Sauce", "Chilli Sauce"),
    ])
    func differentProductsKeepDifferentKeys(first: String, second: String) {
        #expect(ProductName.canonical(first) != ProductName.canonical(second))
    }

    @Test(arguments: [
        ("Mango Chutney 340G", "mango chutney"),
        ("Hovis Soft White Bread 800G", "hovis soft white bread"),
        ("Kingsmill 50/50", "kingsmill 50/50"),
        ("Walkers Ready Salted 6x25g", "walkers ready salted"),
        ("Tesco 2% Fat Greek Style Yogurt 500g", "2% fat greek yogurt"),
        ("Beef Mince 5% Fat 500g", "beef mince 5% fat"),
        ("Crème Fraîche 300ml", "creme fraiche"),
        ("Sweet Potato", "sweet potatoes"),
        ("Org Carrots 1kg", "organic carrots"),
        ("Vitamin C 1000mg", "vitamin c"),
        ("3XL TEE", "3xl tee"),
        ("Diet Coke 330ml x 8", "diet coke"),
        ("Cookie", "cookies"),
    ])
    func linesReduceToTheGenericProduct(raw: String, key: String) {
        #expect(ProductName.canonical(raw) == key)
    }

    @Test func promotionLinesKeepAStableKey() {
        #expect(ProductName.canonical("CLUBCARD PRICE") == "clubcard price")
        #expect(ProductName.canonical("Clubcard Price -£0.75") == "clubcard price")
        #expect(ProductName.canonical("MULTIBUY SAVING") == "multibuy saving")
        #expect(ProductName.canonical("Was £2.00 Now £1.50 Mango") == "mango")
    }

    @Test func neverEmptyForARealName() {
        #expect(ProductName.canonical("Tesco Finest") == "tesco finest")
        #expect(ProductName.canonical("500g") == "500g")
        #expect(ProductName.canonical("£1.50") == "£1.50")
        #expect(ProductName.canonical("") == "")
        #expect(ProductName.canonical(" \n ") == "")
    }

    @Test(arguments: [
        "TESCO PERFECTLY RIPE MANGO", "S/S MILK 2PT", "Sweet Potato", "Tesco Finest", "500g", "Banana",
        "Essential Oils", "Clubcard Price -£0.75", "Kingsmill 50/50", "M&S", "Cook In Sauce",
    ])
    func storedKeysPassThroughUnchanged(raw: String) {
        let key = ProductName.canonical(raw)
        #expect(ProductName.canonical(key) == key)
    }
}

// MARK: - Receipt paths and lookups

@MainActor
@Suite struct ProductNamingReceiptTests {

    @Test func onDeviceScanKeepsThePrintedNameAndKeysTheProduct() throws {
        let receipt = ReceiptScannerService.parse(lines: [(text: "TESCO PERFECTLY RIPE MANGO 1.25", confidence: 0.95)])
        let item = try #require(receipt.items.first)
        #expect(item.name == "TESCO PERFECTLY RIPE MANGO")
        #expect(item.normalizedName == "mango")
        #expect(item.emoji == "🥭")
        #expect(item.category == .produce)
    }

    @Test func aiGenericNamesAreReKeyedOnDevice() throws {
        let json = """
        {"storeName": "Tesco", "items": [
          {"name": "Tesco Perfectly Ripe Mango", "normalizedName": "Perfectly Ripe Mango", "totalPrice": 1.25},
          {"name": "Sainsbury's Mango Each", "normalizedName": "  ", "totalPrice": 1.10},
          {"name": "ASDA Mango", "totalPrice": 0.99},
          {"name": "Mango Chutney 340G", "normalizedName": "mango chutney", "totalPrice": 1.80}
        ]}
        """
        let receipt = try ClaudeReceiptService.parseReceiptJSON(json)
        #expect(receipt.items.map(\.name) == [
            "Tesco Perfectly Ripe Mango", "Sainsbury's Mango Each", "ASDA Mango", "Mango Chutney 340G",
        ])
        #expect(receipt.items.map(\.normalizedName) == ["mango", "mango", "mango", "mango chutney"])
    }

    @Test func listAndAnalyticsLookupsFindTheSameMangoInEveryStore() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let context = ModelContext(try ModelContainer(for: Receipt.self, ReceiptItem.self, configurations: config))
        let lines = [("Tesco", "TESCO PERFECTLY RIPE MANGO", 1.25), ("Sainsbury's", "Sainsbury's Mango Each", 1.10),
                     ("Asda", "ASDA Mango", 0.99), ("Asda", "Mango Chutney 340G", 1.80)]
        for (store, name, price) in lines {
            let receipt = Receipt(storeName: store, receiptDate: .now, total: price)
            context.insert(receipt)
            let item = ReceiptItem(name: name, normalizedName: ProductName.canonical(name), unitPrice: price)
            context.insert(item)
            receipt.items.append(item)
        }
        try context.save()

        let stats = try #require(AnalyticsService.itemStats(normalizedName: ProductName.canonical("Mango"), in: context))
        #expect(stats.purchaseCount == 3)
        #expect(stats.cheapestStore == "Asda")

        let items = try context.fetch(FetchDescriptor<ReceiptItem>())
        let offered = BuyAgainSheet.newItems(from: items, excludingListNames: ["Mangoes"]).map(\.name)
        #expect(offered == ["Mango Chutney 340G"])
    }
}
