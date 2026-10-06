import AVFoundation
import Foundation
import SwiftData
import Testing
@testable import Clearlist

/// Round 2: list detail, add bar, item sheet and scanner crash-safety and fixes.
@MainActor
@Suite struct Round2ListDetailTests {

    private func makeContext() throws -> (ModelContainer, ModelContext) {
        let container = try ModelContainer(
            for: ClearList.self, UserCustomItem.self, PurchaseHistory.self, CustomEmojiMapping.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        return (container, container.mainContext)
    }

    private func makeList(_ type: ListType = .grocery, items names: [String] = [],
                          in context: ModelContext) -> ClearList {
        let list = ClearList(name: "Test", listType: type)
        context.insert(list)
        for (index, name) in names.enumerated() {
            let item = ListItem(name: name, sortOrder: index)
            item.list = list
            context.insert(item)
        }
        return list
    }

    // MARK: R2-J1-03 bulk-paste detection

    @Test func typingACommaListKeyByKeyNeverCountsAsAPaste() {
        let typed = "Bread, milk, cheese"
        var previous = ""
        for character in typed {
            let next = previous + String(character)
            #expect(AddBarPaste.items(from: previous, to: next) == nil, "fired at \"\(next)\"")
            previous = next
        }
    }

    @Test func predictiveTextWordIsNotAPaste() {
        // Accepting a QuickType word adds several characters at once but no separators.
        #expect(AddBarPaste.items(from: "Bread, milk, c", to: "Bread, milk, cheese ") == nil)
    }

    @Test func pastedCommaListOpensBulkAdd() {
        #expect(AddBarPaste.items(from: "", to: "Bread, milk , eggs") == ["Bread", "milk", "eggs"])
        #expect(AddBarPaste.items(from: "Bread", to: "Bread, eggs, ham,") == ["Bread", "eggs", "ham"])
        // Two parts is still a single entry.
        #expect(AddBarPaste.items(from: "", to: "Salt, pepper") == nil)
    }

    @Test func pastedLinesOpenBulkAdd() {
        #expect(AddBarPaste.items(from: "", to: "Milk\n\n Eggs \r\nBread, wholemeal") == ["Milk", "Eggs", "Bread, wholemeal"])
        #expect(AddBarPaste.items(from: "", to: "Milk\n") == nil)
    }

    // MARK: Duplicate / deleted rows (crash: duplicate List ids)

    @Test func duplicateIDsRenderOnceAndDeletedItemsNotAtAll() throws {
        let (container, context) = try makeContext()
        let list = makeList(items: ["Milk", "Eggs", "Bread"], in: context)
        let milk = try #require(list.items.first { $0.name == "Milk" })
        // A CloudKit-mirrored copy of the same shared row.
        let copy = ListItem(id: milk.id, name: "Milk", sortOrder: 9)
        copy.list = list
        context.insert(copy)
        try context.save()

        let unique = ListViewSafety.uniqueByID(list.items)
        #expect(unique.count == 3)
        #expect(Set(unique.map(\.id)).count == 3)

        let sections = ListDetailView.sections(of: list.items, aisleOrder: AisleCategory.defaultOrder,
                                               sortOrder: .category)
        let rendered = sections.flatMap(\.items).map(\.id)
        #expect(rendered.count == Set(rendered).count)

        let eggs = try #require(list.items.first { $0.name == "Eggs" })
        context.delete(eggs)
        #expect(!ListViewSafety.uniqueByID(list.items).contains { $0 === eggs })
        _ = container
    }

    // MARK: R2-J1-16 undo toast + pending delete

    @Test func undoToastStopsReadingAnItemDeletedUnderneathIt() throws {
        let (container, context) = try makeContext()
        let list = makeList(items: ["Milk"], in: context)
        let milk = try #require(list.items.first)
        try context.save()
        #expect(ListViewSafety.available(milk, in: context) === milk)
        #expect(ListViewSafety.available(nil as ListItem?, in: context) == nil)

        list.removeItem(milk)          // the undo window's orphan
        context.delete(milk)           // a remote delete lands first
        try context.save()
        #expect(ListViewSafety.available(milk, in: context) == nil)
        _ = container
    }

    @Test func committingAPendingDeleteSyncsOnlyWhileTheListExists() throws {
        let (container, context) = try makeContext()
        let list = makeList(items: ["Milk", "Eggs"], in: context)
        try context.save()

        let milk = try #require(list.items.first { $0.name == "Milk" })
        list.removeItem(milk)
        var hooked: [String] = []
        ListViewSafety.commitPendingDelete(milk, from: list, in: context) { item, _ in hooked.append(item.name) }
        try context.save()
        #expect(hooked == ["Milk"])
        #expect(try context.fetch(FetchDescriptor<ListItem>()).map(\.name) == ["Eggs"])

        // The list goes away during the undo window: the orphan is still removed.
        let eggs = try #require(list.items.first)
        list.removeItem(eggs)
        context.delete(list)
        try context.save()
        ListViewSafety.commitPendingDelete(eggs, from: list, in: context) { item, _ in hooked.append(item.name) }
        try context.save()
        #expect(hooked == ["Milk"])
        #expect(try context.fetch(FetchDescriptor<ListItem>()).isEmpty)

        // Already gone: nothing to do, and nothing read.
        ListViewSafety.commitPendingDelete(eggs, from: list, in: context) { _, _ in Issue.record("hook ran") }
        _ = container
    }

    // MARK: R2-J1-09 chips bump only items still to get

    @Test func chipBumpsTheUncheckedItemNotTheCollectedOne() throws {
        let (container, context) = try makeContext()
        let list = makeList(items: ["Milk"], in: context)
        let collected = try #require(list.items.first)
        collected.toggleChecked()
        #expect(ListDetailView.incrementTarget(named: "milk", in: list, context: context) == nil)

        let toGet = ListItem(name: " Milk ")
        toGet.list = list
        context.insert(toGet)
        #expect(ListDetailView.incrementTarget(named: "MILK", in: list, context: context) === toGet)
        _ = container
    }

    // MARK: R2-J1-06 templates don't record purchases

    @Test func onlyEverydayGroceryListsRecordPurchases() throws {
        let (container, context) = try makeContext()
        let grocery = makeList(.grocery, in: context)
        #expect(ListDetailView.recordsPurchases(on: grocery))
        let template = makeList(.grocery, in: context)
        template.isTemplate = true
        #expect(!ListDetailView.recordsPurchases(on: template))
        #expect(!ListDetailView.recordsPurchases(on: makeList(.packing, in: context)))
        _ = container
    }

    // MARK: R2-J1-05 Smart Quantity Suggestions off

    @Test func rememberedQuantityAppliesOnlyWhileSmartSuggestionsIsOn() throws {
        let (container, context) = try makeContext()
        for _ in 0..<3 {
            context.insert(PurchaseHistory(itemName: "Milk", quantity: 2, unit: "pints", listName: "Weekly"))
        }
        try context.save()

        let on = ListDetailView.defaultAmount(for: "Milk", smartSuggestions: true, in: context)
        #expect(on.quantity == 2 && on.unit == "pints")
        let off = ListDetailView.defaultAmount(for: "Milk", smartSuggestions: false, in: context)
        #expect(off.quantity == 1 && off.unit == "each")
        let unknown = ListDetailView.defaultAmount(for: "Saffron", smartSuggestions: true, in: context)
        #expect(unknown.quantity == 1 && unknown.unit == "each")
        _ = container
    }

    // MARK: R2-J1-15 learning "Your Items"

    @Test func learningSkipsBankItemsAndCountsRepeats() throws {
        let (container, context) = try makeContext()
        UserCustomItem.learn(name: "Milk", emoji: "🥛", category: .dairy, listType: .grocery, in: context)
        #expect(try context.fetch(FetchDescriptor<UserCustomItem>()).isEmpty)

        UserCustomItem.learn(name: " Oat Biscuits ", emoji: "🍪", category: .snacks, listType: .grocery, in: context)
        UserCustomItem.learn(name: "oat biscuits", emoji: "🍪", category: .snacks, listType: .grocery, in: context)
        let learned = try context.fetch(FetchDescriptor<UserCustomItem>())
        #expect(learned.count == 1)
        #expect(learned.first?.name == "Oat Biscuits" && learned.first?.useCount == 2)

        // A synced count at the limit must not trap.
        learned.first?.useCount = .max
        UserCustomItem.learn(name: "Oat Biscuits", emoji: "🍪", category: .snacks, listType: .grocery, in: context)
        #expect(learned.first?.useCount == .max)
        _ = container
    }

    // MARK: Item sheet (crash: Picker tag, Int conversion)

    @Test func unitPickerAlwaysHasATagForTheItemsUnit() {
        let known = ItemDetailSheet.unitOptions(current: "kg")
        #expect(known.count == ItemUnit.allCases.count)
        let synced = ItemDetailSheet.unitOptions(current: "pints")
        #expect(synced.first?.tag == "pints" && synced.count == ItemUnit.allCases.count + 1)
        #expect(Set(synced.map(\.tag)).count == synced.count)
        #expect(ItemDetailSheet.unitOptions(current: "").first?.label == "None")
    }

    @Test func purchaseIntervalNeverTrapsOnStoredNumbers() {
        for bad in [Double.nan, .infinity, -.infinity, 1e300, -3, 0, 0.3] {
            #expect(ItemDetailSheet.purchaseIntervalText(bad) == nil)
        }
        #expect(ItemDetailSheet.purchaseIntervalText(nil) == nil)
        #expect(ItemDetailSheet.purchaseIntervalText(1.2) == "1 day")
        #expect(ItemDetailSheet.purchaseIntervalText(6.6) == "7 days")
    }

    // MARK: Shake sheet (crash: index-based chips)

    @Test func shakeChipForAClearedListAddsNothing() throws {
        var items = ShakeSuggestion.commonlyForgotten
        let first = try #require(items.first)
        #expect(ShakeSuggestion.markAdded(first.id, in: &items)?.name == first.name)
        #expect(ShakeSuggestion.markAdded(first.id, in: &items) == nil)   // already added
        items = []                                                       // the sheet closed
        #expect(ShakeSuggestion.markAdded(first.id, in: &items) == nil)
    }

    // MARK: Barcode scanner

    @Test func barcodeResponseFallsBackFromAnEmptyEnglishName() throws {
        let json = #"{"status":1,"product":{"product_name_en":"  ","product_name":"Semi Skimmed Milk\n","categories_tags":["en:milks",7,null]}}"#
        let result = try BarcodeScannerService.product(fromResponse: Data(json.utf8))
        #expect(result.name == "Semi Skimmed Milk")
        #expect(result.category == .dairy)
    }

    @Test func malformedBarcodeResponsesThrowInsteadOfCrashing() {
        let bodies = [
            #"{"status":"1","product":{"product_name":"Milk"}}"#,
            #"{"status":0}"#,
            #"{"status":1,"product":[]}"#,
            #"{"status":1,"product":{"product_name":42}}"#,
            #"[1,2,3]"#,
            "not json",
        ]
        for body in bodies {
            #expect(throws: BarcodeScanError.self) {
                try BarcodeScannerService.product(fromResponse: Data(body.utf8))
            }
        }
    }

    @Test func scannerOnlyAsksForCodeTypesTheOutputSupports() {
        #expect(BarcodeScannerSheet.scanTypes(available: []).isEmpty)
        #expect(BarcodeScannerSheet.scanTypes(available: [.qr, .ean13, .upce]) == [.ean13, .upce])
        #expect(BarcodeScannerSheet.scanTypes(available: BarcodeScannerSheet.wantedCodeTypes)
                == BarcodeScannerSheet.wantedCodeTypes)
    }

    // MARK: Suggestion bank (crash: duplicate List ids)

    @Test func yourItemsListEachLearnedNameAndIDOnce() throws {
        let (container, context) = try makeContext()
        let a = UserCustomItem(name: "Oat Biscuits", listTypeRaw: "grocery")
        let b = UserCustomItem(name: "oat biscuits", listTypeRaw: "grocery")   // learned on another device
        let c = UserCustomItem(name: "Kombucha", listTypeRaw: "grocery")
        c.id = a.id                                                           // a mirrored duplicate record
        let packing = UserCustomItem(name: "Tent Pegs", listTypeRaw: "packing")
        [a, b, c, packing].forEach(context.insert)

        let sections = SuggestionBankService.allItems(for: .grocery, customItems: [a, b, c, packing])
        let yours = try #require(sections.first { $0.subcategory == "Your Items" })
        #expect(yours.items.map(\.name) == ["Oat Biscuits"])
        _ = container
    }

    @Test func bankSectionsAndItemIDsAreUniqueEveryMonth() {
        for type in ListType.allCases {
            let sections = SuggestionBankService.allItems(for: type)
            #expect(Set(sections.map(\.subcategory)).count == sections.count, "\(type)")
            for section in sections {
                #expect(Set(section.items.map(\.id)).count == section.items.count, "\(type) \(section.subcategory)")
            }
            for month in 1...12 {
                let seasonal = SuggestionBankService.seasonalItems(for: type, month: month)
                #expect(Set(seasonal.map(\.id)).count == seasonal.count, "\(type) month \(month)")
            }
        }
    }

    @Test func emojiPickerCategoriesHaveNoRepeatedEmoji() {
        for category in EmojiPickerSheet.categories {
            #expect(Set(category.emojis).count == category.emojis.count, "\(category.name)")
        }
    }

    @Test func negativeSuggestionLimitIsEmptyNotATrap() {
        #expect(EmojiMatchingService.suggestions(for: "mil", limit: -1).isEmpty)
        #expect(EmojiMatchingService.suggestions(for: "mil", limit: 2).count <= 2)
    }
}
