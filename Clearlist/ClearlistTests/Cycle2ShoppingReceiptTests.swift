//
//  Cycle2ShoppingReceiptTests.swift
//  ClearlistTests
//
//  The shared shopping-mode row model, the single OCR path, stored receipt
//  photo size and thumbnails, the basket latest-price index and receipt text.
//

import Testing
import Foundation
import SwiftData
import UIKit
@testable import Clearlist

private func makeContext() throws -> ModelContext {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    return ModelContext(try ModelContainer(for: ClearList.self, configurations: config))
}

@MainActor
@Suite struct Cycle2ShoppingRowTests {
    @Test func soloRowsExposeNotesPriceAndLiveActivityTarget() throws {
        let context = try makeContext()
        let list = ClearList(name: "Weekly", listType: .grocery)
        context.insert(list)
        let milk = ListItem(name: "Milk", notes: "Semi-skimmed", estimatedPrice: 1.45)
        milk.list = list
        let bread = ListItem(name: "Bread")
        bread.list = list
        context.insert(milk)
        context.insert(bread)

        #expect(milk.shoppingSubtitle == "Semi-skimmed")
        #expect(milk.basketPrices == [1.45])
        #expect(bread.basketPrices.isEmpty)
        #expect(milk.liveActivityIDs.item == milk.id.uuidString)
        #expect(milk.liveActivityIDs.list == list.id.uuidString)
    }

    @Test func mergedRowsSumEveryPriceAndNameTheirSourceLists() throws {
        let context = try makeContext()
        let weekly = ClearList(name: "Weekly", listType: .grocery)
        let party = ClearList(name: "Party", listType: .grocery)
        context.insert(weekly)
        context.insert(party)
        for (list, price) in [(weekly, 1.00), (party, 1.20)] {
            let milk = ListItem(name: "Milk", estimatedPrice: price)
            milk.list = list
            context.insert(milk)
        }
        let crisps = ListItem(name: "Crisps")
        crisps.list = party
        context.insert(crisps)

        let rows = CombinedShoppingSession(lists: [weekly, party]).allItems
        let milk = try #require(rows.first { $0.name == "Milk" })
        let crispsRow = try #require(rows.first { $0.name == "Crisps" })

        #expect(milk.shoppingSubtitle == "Party, Weekly")
        #expect(milk.basketPrices.sorted() == [1.00, 1.20])
        #expect(crispsRow.shoppingSubtitle == nil)
        #expect(crispsRow.basketPrices.isEmpty)
        #expect(crispsRow.liveActivityIDs.list == party.id.uuidString)
    }
}

@MainActor
@Suite struct Cycle2ReceiptImageTests {
    /// A 12 MP (4032 × 3024) image with photo-like high-frequency detail.
    private func twelveMegapixelPhoto() -> UIImage {
        let format = UIGraphicsImageRendererFormat.default()
        format.scale = 1
        var generator = SystemRandomNumberGenerator()
        return UIGraphicsImageRenderer(size: CGSize(width: 4032, height: 3024), format: format).image { context in
            for x in stride(from: 0, to: 4032, by: 24) {
                for y in stride(from: 0, to: 3024, by: 24) {
                    let shade = CGFloat(Int.random(in: 0...255, using: &generator)) / 255
                    context.cgContext.setFillColor(gray: shade, alpha: 1)
                    context.cgContext.fill(CGRect(x: x, y: y, width: Int.random(in: 6...24, using: &generator), height: 24))
                }
            }
        }
    }

    @Test func storedReceiptPhotoIsDownscaledAndCapped() async throws {
        let photo = twelveMegapixelPhoto()
        let before = try #require(photo.jpegData(compressionQuality: 0.7))
        let after = try #require(await photo.receiptUploadJPEG(maxDimension: ReceiptImage.maxDimension,
                                                             maxBytes: ReceiptImage.maxBytes))
        let stored = try #require(UIImage(data: after))
        print("Receipt photo bytes stored (12 MP): before \(before.count) → after \(after.count)")

        #expect(after.count <= ReceiptImage.maxBytes)
        #expect(after.count < before.count)
        #expect(max(stored.size.width, stored.size.height) <= ReceiptImage.maxDimension)
    }

    @Test func receiptThumbnailIsDecodedOnceAndSmall() async throws {
        let format = UIGraphicsImageRendererFormat.default()
        format.scale = 1
        let photo = UIGraphicsImageRenderer(size: CGSize(width: 1200, height: 1600), format: format).image { context in
            UIColor.orange.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 1200, height: 1600))
        }
        let receipt = Receipt(storeName: "Tesco", total: 10, receiptImageData: photo.jpegData(compressionQuality: 0.8))

        #expect(ReceiptImage.cachedThumbnail(for: receipt.id) == nil)
        let first = try #require(await ReceiptImage.thumbnail(for: receipt, side: 162))
        let second = try #require(await ReceiptImage.thumbnail(for: receipt, side: 162))

        #expect(first === second)
        #expect(ReceiptImage.cachedThumbnail(for: receipt.id) === first)
        #expect(min(first.size.width, first.size.height) * first.scale <= 162)
    }

    @Test func receiptWithoutPhotoHasNoThumbnail() async {
        let receipt = Receipt(storeName: "Aldi", total: 5)
        #expect(await ReceiptImage.thumbnail(for: receipt, side: 162) == nil)
    }

    @Test func ocrOfAnImageWithoutPixelsFindsNothing() async {
        let ciBacked = UIImage(ciImage: CIImage(color: .white).cropped(to: CGRect(x: 0, y: 0, width: 10, height: 10)))
        #expect(await ReceiptScannerService.recogniseText(in: ciBacked).isEmpty)
    }
}

@MainActor
@Suite struct Cycle2BasketAndReceiptTextTests {
    @Test func latestPricesTakeTheNewestReceiptAndItsStore() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let context = ModelContext(try ModelContainer(for: Receipt.self, configurations: config))
        func receipt(_ store: String, at time: TimeInterval, _ lines: [(String, Double)]) -> Receipt {
            let receipt = Receipt(storeName: store, receiptDate: Date(timeIntervalSince1970: time), total: 3)
            context.insert(receipt)
            for (name, price) in lines {
                let item = ReceiptItem(name: name, unitPrice: price)
                item.receipt = receipt
                context.insert(item)
            }
            return receipt
        }
        let newer = receipt("Aldi", at: 200, [("Milk", 1.10)])
        let older = receipt("Tesco", at: 100, [("Milk", 1.00), ("Bread", 1.50)])

        let latest = BasketCost.latestPrices(in: [newer, older])
        #expect(latest["milk"]?.price == 1.10)
        #expect(latest["milk"]?.store == "Aldi")
        #expect(latest["bread"]?.price == 1.50)
        #expect(latest["eggs"] == nil)
    }

    @Test func receiptTextUsesTheSharedCurrencyFormat() {
        let receipt = Receipt(storeName: "Tesco", total: 12.5, subtotal: 10.42, tax: 2.08)
        #expect(receipt.exportText.contains("Subtotal: \(10.42.asCurrency)"))
        #expect(receipt.exportText.contains("Tax: \(2.08.asCurrency)"))
        #expect(receipt.exportText.hasSuffix("Total: \(12.5.asCurrency)"))
    }
}
