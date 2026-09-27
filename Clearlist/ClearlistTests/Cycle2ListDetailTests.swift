import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct Cycle2ListDetailTests {

    private static let allMonths = 1...12

    private func bankItems(_ listType: ListType) -> [SuggestionBankItem] {
        SuggestionBankService.items(for: listType)
            + Self.allMonths.flatMap { SuggestionBankService.seasonalItems(for: listType, month: $0) }
    }

    // MARK: One item catalog

    @Test func everyBankItemComesFromTheCatalog() {
        for listType in ListType.allCases {
            for item in bankItems(listType) {
                let match = EmojiMatchingService.exactMatch(for: item.name)
                #expect(match != nil, "\(item.name) is missing from the catalog")
                #expect(item.emoji == match?.emoji && item.category == match?.category, "\(item.name)")
                // Typing the chip's name adds the same emoji and aisle the chip shows.
                #expect(EmojiMatchingService.bestMatch(for: item.name)?.category == item.category, "\(item.name)")
            }
        }
        for suggestion in ShakeSuggestion.commonlyForgotten {
            #expect(EmojiMatchingService.exactMatch(for: suggestion.name)?.category == suggestion.category)
        }
    }

    @Test func formerConflictsResolveToTheMoreSpecificAisle() {
        #expect(EmojiMatchingService.bestMatch(for: "Olive Oil")?.category == .spicesCondiments)
        #expect(ShakeSuggestion.commonlyForgotten.first { $0.name == "Olive Oil" }?.category == .spicesCondiments)
        #expect(EmojiMatchingService.bestMatch(for: "Champagne")?.category == .beverages)
        let packing = SuggestionBankService.items(for: .packing)
        #expect(packing.first { $0.name == "Toothpaste" }?.category == .healthPharmacy)
        #expect(SuggestionBankService.items(for: .gift).first { $0.name == "Wine" }?.category == .beverages)
        // The Valentine's grocery chip keeps its Snacks aisle (not the gift "Chocolates" entry's Other).
        let valentines = SuggestionBankService.seasonalItems(for: .grocery, month: 2)
        #expect(valentines.first { $0.name == "Chocolate Box" }?.category == .snacks)
        #expect(EmojiMatchingService.bestMatch(for: "chocolate box")?.category == .snacks)
        #expect(EmojiMatchingService.bestMatch(for: "Chocolates")?.category == .other)
        // Bank-only items are now known when typed.
        #expect(EmojiMatchingService.bestMatch(for: "soft drinks")?.category == .beverages)
        #expect(EmojiMatchingService.bestMatch(for: "Mince Pies")?.emoji == "🥧")
    }

    @Test func exactIndexAgreesWithTheRankedSearch() {
        let queries = ["pepper", "Pepper", "oil", "pants", "Milk", "eggs", "egg", "Chips", "crisps", "champagne",
                       "carrot", "bana", "chick", "toothp", "Vacuum", "wine", "tea", "Soft Drinks"]
        for query in queries {
            let ranked = EmojiMatchingService.suggestions(for: query, limit: 1).first
            let best = EmojiMatchingService.bestMatch(for: query)
            #expect(best?.emoji == ranked?.emoji && best?.category == ranked?.category, "\(query)")
        }
        // Below the prefix threshold only exact matches count.
        #expect(EmojiMatchingService.bestMatch(for: "Car") == nil)
        #expect(!EmojiMatchingService.suggestions(for: "Car").isEmpty)
    }

    // MARK: resolve

    private func context(for types: any PersistentModel.Type...) throws -> ModelContext {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        return ModelContext(try ModelContainer(for: Schema(types), configurations: config))
    }

    @Test func resolvePrefersSavedThenSuggestedThenCatalog() throws {
        let context = try context(for: CustomEmojiMapping.self)
        #expect(CustomEmojiService.resolve("Milk", in: context) == ("🥛", .dairy))
        #expect(CustomEmojiService.resolve("Milk", suggested: "🧃", in: context) == ("🧃", .dairy))
        #expect(CustomEmojiService.resolve("Milk", suggested: "🧃", category: .frozen, in: context) == ("🧃", .frozen))
        #expect(CustomEmojiService.resolve("zzzz", custom: nil) == ("📦", .other))

        CustomEmojiService.saveMapping(itemName: "Milk", emoji: "🐄", in: context)
        #expect(CustomEmojiService.resolve(" milk ", suggested: "🧃", in: context) == ("🐄", .dairy))
        #expect(CustomEmojiService.resolve("MILK", in: context).emoji == "🐄")
    }

    // MARK: Learned items

    @Test func learnedItemLookupIsExactIgnoringCaseAndScopedToListType() throws {
        let context = try context(for: UserCustomItem.self)
        context.insert(UserCustomItem(name: "Oat Milk", listTypeRaw: ListType.grocery.rawValue, useCount: 1))
        context.insert(UserCustomItem(name: "Kombucha", listTypeRaw: ListType.grocery.rawValue, useCount: 5))
        context.insert(UserCustomItem(name: "Kombucha", listTypeRaw: ListType.gift.rawValue, useCount: 9))
        try context.save()

        #expect(UserCustomItem.named("oat milk", listType: .grocery, in: context)?.name == "Oat Milk")
        #expect(UserCustomItem.named("Oat", listType: .grocery, in: context) == nil)
        #expect(UserCustomItem.named("Oat Milk", listType: .todo, in: context) == nil)
        let grocery = try context.fetch(UserCustomItem.descriptor(for: .grocery))
        #expect(grocery.map(\.name) == ["Kombucha", "Oat Milk"])
    }

    @Test func moreSheetSectionsKeepAisleOrderAndUniqueIDs() throws {
        let context = try context(for: UserCustomItem.self)
        let twins = [UserCustomItem(name: "milk", listTypeRaw: "grocery"), UserCustomItem(name: "Milk", listTypeRaw: "grocery")]
        twins.forEach(context.insert)

        let sections = SuggestionBankService.allItems(for: .grocery, customItems: twins)
        #expect(sections.first?.subcategory == "Your Items")
        for section in sections {
            #expect(Set(section.items.map(\.id)).count == section.items.count, "\(section.subcategory)")
        }
        let bankSections: [String] = sections.map(\.subcategory).filter { !["Your Items", "Seasonal"].contains($0) }
        let aisleOrder: [String] = [
            "Produce", "Dairy & Eggs", "Meat & Seafood", "Bakery", "Canned & Pantry",
            "Frozen", "Beverages", "Snacks", "Spices & Condiments", "Household", "Cleaning",
        ]
        #expect(bankSections == aisleOrder)
        #expect(SuggestionBankService.allItems(for: .general).map(\.subcategory) == ["General"])
        #expect(SuggestionBankService.contains(name: "MILK", for: .grocery))
        #expect(!SuggestionBankService.contains(name: "Vacuum", for: .grocery))
    }

    // MARK: List sections

    @Test func sectionsFollowPreferredAislesThenDefaultOrder() throws {
        let context = try context(for: ClearList.self)
        let list = ClearList(name: "Shop")
        context.insert(list)
        let rows: [(String, AisleCategory, Int)] = [
            ("Bread", .bakery, 2), ("Milk", .dairy, 1), ("Apples", .produce, 3), ("Soap", .cleaning, 0), ("Cake", .bakery, 1),
        ]
        for (name, category, order) in rows {
            let item = ListItem(name: name, category: category, sortOrder: order)
            item.list = list
            context.insert(item)
        }

        let learned: [AisleCategory] = [.dairy, .bakery]   // a partial learned route
        let sections = ListDetailView.sections(of: list.items, aisleOrder: learned, sortOrder: .category)
        #expect(sections.map(\.category) == [.dairy, .bakery, .produce, .cleaning])
        #expect(sections[1].items.map(\.name) == ["Cake", "Bread"])
        let byName = ListDetailView.sections(of: list.items, aisleOrder: learned, sortOrder: .name)
        #expect(byName[1].items.map(\.name) == ["Bread", "Cake"])
    }

    // MARK: Formatting

    @Test func cachedRelativeFormatterMatchesAFreshOne() {
        let fresh = RelativeDateTimeFormatter()
        fresh.unitsStyle = .abbreviated
        let reference = Date(timeIntervalSinceReferenceDate: 800_000_000)
        for offset: TimeInterval in [-30, -3_600, -259_200, 120] {
            let date = reference.addingTimeInterval(offset)
            #expect(Date.relativeFormatter.localizedString(for: date, relativeTo: reference)
                    == fresh.localizedString(for: date, relativeTo: reference))
        }
    }

    @Test func currencySymbolFollowsCodeAndLocaleThroughTheCache() {
        let uk = Locale(identifier: "en_GB")
        #expect(CurrencyFormat.symbol(for: "GBP", locale: uk) == "£")
        #expect(CurrencyFormat.symbol(for: "GBP", locale: uk) == "£")   // served from the cache
        #expect(CurrencyFormat.symbol(for: "EUR", locale: uk) == "€")   // a code change invalidates it
        #expect(CurrencyFormat.symbol(for: "USD", locale: Locale(identifier: "en_US")) == "$")
        #expect(CurrencyFormat.symbol(for: "GBP", locale: uk) == "£")
        #expect(CurrencyFormat.symbol == CurrencyFormat.symbol(for: CurrencyFormat.currencyCode, locale: .current))
    }

    // MARK: Perf evidence (same workloads as the pre-change baseline run)

    @Test func hotPathTimings() throws {
        let context = try context(for: CustomEmojiMapping.self)
        for i in 0..<20 { context.insert(CustomEmojiMapping(itemName: "custom \(i)", emoji: "⭐️")) }
        try context.save()
        let saved = try context.fetch(FetchDescriptor<CustomEmojiMapping>())   // what AddItemPanel's @Query holds
        let names = ["Milk", "Bananas", "Chicken Breast", "Olive Oil", "Pepper", "Semi skimmed milk",
                     "Toilet Paper", "Sourdough loaf", "Crisps", "Vacuum", "Passport", "Car",
                     "Greek yogurt", "Frozen peas", "Washing Up Liquid", "Dragon fruit", "Tea", "Eggs",
                     "Paracetamol", "Birthday card"]
        let clock = ContinuousClock()
        var sink = 0

        // Per keystroke: suggestion strip + live emoji, as AddItemPanel does it (no store fetch).
        var keystrokes = 0
        let typing = clock.measure {
            for name in names {
                for end in 1...name.count {
                    let text = String(name.prefix(end))
                    let key = EmojiMatchingService.key(for: text)
                    sink &+= EmojiMatchingService.suggestions(for: text).count
                    sink &+= CustomEmojiService.resolve(text, custom: saved.first { $0.itemName == key }?.emoji).emoji.count
                    keystrokes += 1
                }
            }
        }
        // Per insert: emoji + aisle in one resolve (one fetch, at most one catalog scan).
        let inserts = clock.measure {
            for _ in 0..<50 {
                for name in names { sink &+= CustomEmojiService.resolve(name, in: context).emoji.count }
            }
        }
        let date = Date(timeIntervalSinceNow: -3600)
        let relative = clock.measure {
            for _ in 0..<1000 { sink &+= date.relativeFormatted.count }
        }
        let chips = clock.measure {
            for _ in 0..<100 {
                sink &+= SuggestionBankService.chips(for: .grocery, excluding: [], customItems: [],
                                                     frequentNames: ["milk", "bread"], limit: 20).count
            }
        }
        print("W3-AFTER keystrokes=\(keystrokes) typing=\(typing) inserts(1000)=\(inserts) relative(1000)=\(relative) chips(100)=\(chips) sink=\(sink)")
        #expect(keystrokes == 189)
        #expect(typing < .seconds(1))
        #expect(inserts < .seconds(2))
        #expect(relative < .seconds(1))
        #expect(chips < .seconds(1))
    }
}
