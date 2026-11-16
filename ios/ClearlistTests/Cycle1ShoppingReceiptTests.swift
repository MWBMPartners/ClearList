//
//  Cycle1ShoppingReceiptTests.swift
//  ClearlistTests
//
//  Receipt parsing and matching, basket cost, purchase-history undo and the
//  shared shopping-trip ordering/finish rules.
//

import Testing
import Foundation
import SwiftData
@testable import Clearlist

private func lines(_ texts: [String]) -> [(text: String, confidence: Float)] {
    texts.map { (text: $0, confidence: 0.95) }
}

@MainActor
@Suite struct ReceiptParsingTests {
    @Test func packSizeIsNotReadAsAQuantity() throws {
        let receipt = ReceiptScannerService.parse(lines: lines(["WEETABIX 24 2.50"]))
        let item = try #require(receipt.items.first)
        #expect(item.name == "WEETABIX 24")
        #expect(item.quantity == 1)
        #expect(item.totalPrice == 2.50)
    }

    @Test func separatedQuantityMarkersAreParsed() throws {
        let receipt = ReceiptScannerService.parse(lines: lines(["MILK x 2 3.00", "2 x BREAD 2.40", "3XL TEE 5.00"]))
        #expect(receipt.items.map(\.name) == ["MILK", "BREAD", "3XL TEE"])
        #expect(receipt.items.map(\.quantity) == [2, 2, 1])
        #expect(receipt.items[0].unitPrice == 1.50)
        #expect(receipt.items[1].unitPrice == 1.20)
    }

    @Test func discountLinesKeepTheirSign() throws {
        let receipt = ReceiptScannerService.parse(lines: lines(["BANANAS 1.20", "MULTIBUY SAVING -0.50", "OFFER £-0.30"]))
        #expect(receipt.items.map(\.totalPrice) == [1.20, -0.50, -0.30])
        #expect(receipt.items[1].name == "MULTIBUY SAVING")
        // Totals fall back to the item sum, discounts included.
        #expect(receipt.total == 0.40)
    }

    @Test func savingsLineDoesNotReplaceTheTotal() {
        let receipt = ReceiptScannerService.parse(lines: lines(["TESCO", "APPLES 2.00", "TOTAL 12.34", "TOTAL SAVINGS -1.50"]))
        #expect(receipt.storeName == "TESCO")
        #expect(receipt.total == 12.34)
    }

    @Test func linesWithoutPricesYieldNoItems() {
        let receipt = ReceiptScannerService.parse(lines: lines(["WELCOME", "THANK YOU FOR SHOPPING"]))
        #expect(receipt.items.isEmpty)
        #expect(receipt.total == nil)
    }

    @Test func matchKeysCoverTheParsedAndPrintedNames() {
        let keys = ReceiptScannerService.matchKeys(name: "Hovis Soft White Bread 800G", normalizedName: "White Bread")
        #expect(keys == ["white bread", "hovis soft white bread"])
        #expect(ReceiptScannerService.matchKeys(name: "Tesco Greek Yogurt 500g", normalizedName: "greek yogurt") == ["greek yogurt"])
        #expect(ReceiptScannerService.matchKeys(name: "", normalizedName: "").isEmpty)
    }

    @Test func receiptHeuristicNeedsKeywordsAndCurrency() {
        #expect(ReceiptPhotoDetector.looksLikeReceipt(["TOTAL £12.00", "VAT 2.00", "CARD PAYMENT"]))
        #expect(!ReceiptPhotoDetector.looksLikeReceipt(["TOTAL 12.00", "VAT 2.00", "CARD PAYMENT"]))
        #expect(!ReceiptPhotoDetector.looksLikeReceipt(["Holiday photo £"]))
    }
}

@MainActor
@Suite struct ReceiptCheckOffTests {
    private func context() throws -> ModelContext {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        return ModelContext(try ModelContainer(for: ClearList.self, configurations: config))
    }

    private func list(_ name: String, in context: ModelContext, createdAt: TimeInterval,
                      archived: Bool = false, template: Bool = false, type: ListType = .grocery) -> ClearList {
        let list = ClearList(name: name, listType: type)
        list.isPermanent = true
        list.isArchived = archived
        list.isTemplate = template
        list.createdAt = Date(timeIntervalSince1970: createdAt)
        context.insert(list)
        return list
    }

    @Test func fallbackSkipsArchivedTemplateAndNonGroceryLists() throws {
        let context = try context()
        let archived = list("Old", in: context, createdAt: 1, archived: true)
        let template = list("Template", in: context, createdAt: 2, template: true)
        let packing = list("Packing", in: context, createdAt: 3, type: .packing)
        let weekly = list("Weekly", in: context, createdAt: 4)
        let later = list("Later", in: context, createdAt: 5)

        let chosen = ReceiptCheckOff.targetList(nil, candidates: [archived, template, packing, weekly, later], in: context)
        #expect(chosen?.id == weekly.id)
    }

    @Test func scanTargetWinsAndDeletedTargetIsIgnored() throws {
        let context = try context()
        let weekly = list("Weekly", in: context, createdAt: 1)
        let party = list("Party", in: context, createdAt: 2, type: .general)
        #expect(ReceiptCheckOff.targetList(party, candidates: [weekly], in: context)?.id == party.id)

        context.delete(party)
        try context.save()
        #expect(ReceiptCheckOff.targetList(party, candidates: [weekly], in: context) == nil)
    }

    @Test func matchesUseNormalisedNamesAndSkipCheckedItems() throws {
        let context = try context()
        let weekly = list("Weekly", in: context, createdAt: 1)
        for (name, checked) in [("Semi Skimmed Milk ", false), ("Bread", true), ("Greek Yogurt", false), ("Eggs", false)] {
            let item = ListItem(name: name, isChecked: checked)
            item.list = weekly
            context.insert(item)
        }
        let keys = ReceiptScannerService.matchKeys(name: "S/S MILK 2PT", normalizedName: "semi skimmed milk")
            .union(ReceiptScannerService.matchKeys(name: "BREAD", normalizedName: "bread"))
            .union(ReceiptScannerService.matchKeys(name: "Tesco Greek Yogurt 500g", normalizedName: "greek yogurt"))

        let matched = ReceiptCheckOff.matches(in: weekly, receiptKeys: keys).map(\.name).sorted()
        #expect(matched == ["Greek Yogurt", "Semi Skimmed Milk "])
    }
}

@MainActor
@Suite struct BuyAgainMatchingTests {
    @Test func itemsAlreadyOnListAreMatchedByNormalisedName() {
        let milk = ReceiptItem(name: "Tesco Whole Milk 2pt", normalizedName: "whole milk", unitPrice: 1.45)
        let bread = ReceiptItem(name: "Bread", unitPrice: 1.10)
        let available = BuyAgainSheet.newItems(from: [milk, bread], excludingListNames: ["Whole Milk "])
        #expect(available.map(\.name) == ["Bread"])
    }

    @Test func previouslyAddedRawNameCountsAsOnList() {
        let yogurt = ReceiptItem(name: "Tesco Greek Yogurt 500g", normalizedName: "greek yogurt", unitPrice: 1.00)
        let available = BuyAgainSheet.newItems(from: [yogurt], excludingListNames: ["Tesco Greek Yogurt 500g"])
        #expect(available.isEmpty)
    }

    @Test func duplicateReceiptLinesAreOfferedOnce() {
        let items = [
            ReceiptItem(name: "EGGS", normalizedName: "eggs", unitPrice: 2.00),
            ReceiptItem(name: "Eggs", normalizedName: "eggs", unitPrice: 2.00),
            ReceiptItem(name: "Butter", unitPrice: 1.80),
        ]
        #expect(BuyAgainSheet.newItems(from: items, excludingListNames: []).map(\.name) == ["EGGS", "Butter"])
    }
}

@MainActor
@Suite struct BasketCostTests {
    private let day: TimeInterval = 86_400

    @Test func itemsFirstSeenLaterDoNotInflateTheSeries() {
        let tracked: Set<String> = ["milk", "bread", "eggs", "butter"]
        let series = BasketCost.series([
            (Date(timeIntervalSince1970: 0), [("milk", 1.00), ("bread", 1.00)]),
            (Date(timeIntervalSince1970: day), [("eggs", 3.00)]),
            (Date(timeIntervalSince1970: 2 * day), [("milk", 1.10), ("eggs", 3.20)]),
        ], trackedNames: tracked)

        #expect(series.map(\.cost) == [2.00, 2.10])
        #expect(series.map(\.date) == [Date(timeIntervalSince1970: 0), Date(timeIntervalSince1970: 2 * day)])
    }

    @Test func noPointUntilHalfTheBasketIsPriced() {
        let tracked: Set<String> = ["milk", "bread", "eggs", "butter"]
        let series = BasketCost.series([
            (Date(timeIntervalSince1970: 0), [("milk", 1.00), ("crisps", 0.80)]),
            (Date(timeIntervalSince1970: day), [("bread", 1.20)]),
        ], trackedNames: tracked)
        #expect(series.map(\.cost) == [2.20])
    }

    @Test func untrackedReceiptsProduceNoPoints() {
        let series = BasketCost.series([(Date(), [("crisps", 0.80)])], trackedNames: ["milk"])
        #expect(series.isEmpty)
    }
}

@MainActor
@Suite struct ShoppingTripTests {
    @Test func checkUncheckCheckRecordsOnePurchase() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let context = ModelContext(try ModelContainer(for: PurchaseHistory.self, configurations: config))
        let milk = ListItem(name: "Milk")

        PurchaseHistoryService.record(milk, listName: "Weekly", in: context)
        PurchaseHistoryService.unrecord(milk, in: context)
        PurchaseHistoryService.record(milk, listName: "Weekly", in: context)
        try context.save()

        #expect(try context.fetchCount(FetchDescriptor<PurchaseHistory>()) == 1)
    }

    @Test func receiptDerivedHistoryFeedsNoSuggestionsAndIsNeverUndone() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let context = ModelContext(try ModelContainer(for: PurchaseHistory.self, configurations: config))
        // Older builds wrote one row per receipt line: no list name, unit "each".
        for day in 0..<6 {
            context.insert(PurchaseHistory(itemName: "Milk", quantity: 4, unit: "each",
                                           purchasedAt: .now.addingTimeInterval(-Double(day) * 86_400)))
        }
        context.insert(PurchaseHistory(itemName: "Milk", quantity: 2, unit: "L",
                                       purchasedAt: .now.addingTimeInterval(-3_600), listName: "Weekly"))
        try context.save()

        let defaults = try #require(PurchaseHistoryService.resolvedDefaults(for: "Milk", in: context))
        #expect(defaults.quantity == 1)
        #expect(defaults.unit == "L")
        #expect(PurchaseHistoryService.suggestedItems(excluding: [], in: context).isEmpty)
        #expect(PurchaseHistoryService.frequentItems(in: context).isEmpty)

        // Unchecking removes the list check-off, not the newer receipt row.
        PurchaseHistoryService.unrecord(ListItem(name: "Milk"), in: context)
        try context.save()
        let remaining = try context.fetch(FetchDescriptor<PurchaseHistory>())
        #expect(remaining.count == 6)
        #expect(remaining.allSatisfy { $0.listName == nil })
    }

    @Test func routePrefersStoreLayoutThenConfidentLearnedOrder() {
        let layout = StoreLayout(storeName: "Tesco", aisleOrder: [.frozen, .dairy])
        let confident = LearnedStoreLayout(storeName: "Tesco", learnedOrder: ["bakery", "produce"], confidence: 0.9, tripCount: 5)
        let unsure = LearnedStoreLayout(storeName: "Tesco", learnedOrder: ["bakery"], confidence: 0.2, tripCount: 3)

        #expect(ShoppingItemOrdering.preferredOrder(storeLayout: layout, learned: confident) == [.frozen, .dairy])
        #expect(ShoppingItemOrdering.preferredOrder(storeLayout: nil, learned: confident) == [.bakery, .produce])
        #expect(ShoppingItemOrdering.preferredOrder(storeLayout: nil, learned: unsure) == AisleCategory.defaultOrder)
    }

    @Test func finishArchivesEveryPermanentListAndRecordsThePrimaryRoute() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: ClearList.self, ShoppingPathRecord.self, LearnedStoreLayout.self,
                                           configurations: config)
        let context = ModelContext(container)
        let weekly = ClearList(name: "Weekly", listType: .grocery)
        weekly.isPermanent = true
        let party = ClearList(name: "Party", listType: .grocery)
        context.insert(weekly)
        context.insert(party)
        for (name, list) in [("Milk", weekly), ("Eggs", weekly), ("Crisps", party)] {
            let item = ListItem(name: name, isChecked: name != "Eggs")
            item.list = list
            context.insert(item)
        }

        ShoppingTrip.finish([weekly, party], checkOffSequence: [.dairy, .snacks], itemCount: 3, in: context)
        try context.save()

        #expect(weekly.items.map(\.name) == ["Eggs"])
        #expect(party.items.map(\.name) == ["Crisps"])
        let archived = try context.fetch(FetchDescriptor<ClearList>()).filter(\.isArchived)
        #expect(archived.count == 1)
        #expect(archived.first?.items.map(\.name) == ["Milk"])
        let paths = try context.fetch(FetchDescriptor<ShoppingPathRecord>())
        #expect(paths.map(\.storeName) == ["weekly"])
        #expect(paths.first?.categorySequence == [AisleCategory.dairy.rawValue, AisleCategory.snacks.rawValue])
    }
}

@MainActor
@Suite struct SplitDuplicateIDTests {
    @Test func duplicateItemIDsDoNotTrap() {
        let id = UUID()
        let items = [ListItem(id: id, name: "Milk"), ListItem(id: id, name: "Milk copy")]
        let alex = AssignablePerson(name: "Alex", userID: nil, colorHex: "#FF6B6B", isMe: false)
        for strategy in ShareOutStrategy.allCases {
            #expect(ListAssignments.shareOut(items, among: [alex], strategy: strategy, aisleOrder: []) == [id: alex])
        }
    }
}

#if canImport(UIKit)
import ImageIO
import UIKit

@Suite struct OCROrientationTests {
    /// Vision reads raw pixels, so a photo's orientation is passed with it: each of the eight maps to the
    /// EXIF orientation of the same name (the raw values differ between the two enums, so this is by name).
    @Test func everyUIImageOrientationMapsToCG() {
        let expected: [(UIImage.Orientation, CGImagePropertyOrientation)] = [
            (.up, .up), (.upMirrored, .upMirrored), (.down, .down), (.downMirrored, .downMirrored),
            (.left, .left), (.leftMirrored, .leftMirrored), (.right, .right), (.rightMirrored, .rightMirrored),
        ]
        #expect(Set(expected.map(\.0.rawValue)).count == 8)
        for (ui, cg) in expected {
            #expect(CGImagePropertyOrientation(ui) == cg, "\(ui)")
        }
        #expect(Set(expected.map { CGImagePropertyOrientation($0.0).rawValue }).count == 8)
    }

    @Test func aPortraitPhotoKeepsItsRightWayUp() {
        // A phone held upright records .right (a quarter turn); mapping it to .up would read the receipt sideways.
        #expect(CGImagePropertyOrientation(.right) == .right && CGImagePropertyOrientation(.right) != .up)
        #expect(CGImagePropertyOrientation(.right).rawValue == 6 && CGImagePropertyOrientation(.left).rawValue == 8)
    }
}
#endif
