import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct Cycle1ListDetailTests {

    // MARK: Emoji ranking

    @Test func exactNameBeatsAnEarlierKeywordMatch() {
        // "Bell Peppers" lists "pepper" as a keyword and comes first in the database.
        #expect(EmojiMatchingService.bestCategory(for: "Pepper") == .spicesCondiments)
        #expect(EmojiMatchingService.bestEmoji(for: "pepper") == "🌶️")
        #expect(EmojiMatchingService.suggestions(for: "Pepper").first?.name == "Pepper")
    }

    @Test func shortFragmentsDoNotCompleteToUnrelatedItems() {
        #expect(EmojiMatchingService.bestEmoji(for: "Pan") == "📦")      // not 🩲 via "pants"
        #expect(EmojiMatchingService.bestCategory(for: "Pen") == .other) // not Pasta via "penne"
        #expect(EmojiMatchingService.bestCategory(for: "Tin") == .other) // not Canned Tomatoes
        #expect(EmojiMatchingService.bestEmoji(for: "Car") == "📦")      // not 🥕 Carrots
    }

    @Test func shortExactWordsStillMatch() {
        #expect(EmojiMatchingService.bestEmoji(for: "Tea") == "🍵")
        #expect(EmojiMatchingService.bestCategory(for: "egg") == .dairy)
        #expect(EmojiMatchingService.bestCategory(for: "Ham") == .meatSeafood)
    }

    @Test func prefixesCompleteOnceLongEnough() {
        #expect(EmojiMatchingService.bestEmoji(for: "carr") == "🥕")
        #expect(EmojiMatchingService.bestCategory(for: "Banan") == .produce)
        #expect(EmojiMatchingService.bestCategory(for: "  milk \n") == .dairy)
        #expect(EmojiMatchingService.bestEmoji(for: "") == "📦")
        #expect(EmojiMatchingService.bestCategory(for: "zzzz") == .other)
    }

    @Test func autocompleteStillOffersPrefixesForShortInput() {
        let names = EmojiMatchingService.suggestions(for: "car").map(\.name)
        #expect(names.contains("Carrots"))
        // Exact name, then exact keyword, then name prefix, then keyword prefix.
        #expect(EmojiMatchingService.suggestions(for: "pepper").map(\.name) == ["Pepper", "Bell Peppers"])
        #expect(EmojiMatchingService.suggestions(for: "pa").first?.name == "Pasta")   // not Cheese via "parmesan"
    }

    // MARK: Custom emoji precedence

    private func emojiContext() throws -> ModelContext {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: CustomEmojiMapping.self, configurations: config)
        return ModelContext(container)
    }

    @Test func savedEmojiBeatsSuggestionAndDictionary() throws {
        let context = try emojiContext()
        #expect(CustomEmojiService.bestEmoji(for: "Milk", in: context) == "🥛")
        #expect(CustomEmojiService.bestEmoji(for: "Milk", suggested: "🧃", in: context) == "🧃")

        CustomEmojiService.saveMapping(itemName: "  Milk ", emoji: "🐄", in: context)
        #expect(CustomEmojiService.bestEmoji(for: "milk", in: context) == "🐄")
        #expect(CustomEmojiService.bestEmoji(for: "MILK", suggested: "🧃", in: context) == "🐄")
    }

    @Test func savingAgainUpdatesTheOneMapping() throws {
        let context = try emojiContext()
        CustomEmojiService.saveMapping(itemName: "Oat Milk", emoji: "🌾", in: context)
        CustomEmojiService.saveMapping(itemName: "oat milk", emoji: "🥣", in: context)
        CustomEmojiService.saveMapping(itemName: "   ", emoji: "❌", in: context)
        let mappings = try context.fetch(FetchDescriptor<CustomEmojiMapping>())
        #expect(mappings.count == 1)
        #expect(CustomEmojiService.customEmoji(for: "Oat Milk", in: context) == "🥣")
    }

    // MARK: Persisted enum raw values

    /// Raw values already written to SwiftData/CloudKit (and the App Group
    /// snapshots). Renaming or removing a case strands every stored copy, so
    /// append new cases instead and add them here.
    private func missing<E: CaseIterable & RawRepresentable>(_: E.Type, _ stored: [String]) -> [String]
    where E.RawValue == String {
        let current = Set(E.allCases.map(\.rawValue))
        return stored.filter { !current.contains($0) }
    }

    @Test func storedEnumRawValuesStillDecode() {
        #expect(missing(AisleCategory.self, [
            "produce", "meatSeafood", "dairy", "bakery", "cannedPantry", "frozen", "beverages",
            "snacks", "spicesCondiments", "household", "cleaning", "healthPharmacy", "other",
        ]).isEmpty)
        #expect(missing(ListType.self, ["grocery", "todo", "packing", "gift", "general"]).isEmpty)
        #expect(missing(RecurringInterval.self, ["weekly", "biweekly", "monthly"]).isEmpty)
        #expect(missing(ItemUnit.self, ["each", "kg", "lb", "g", "oz", "L", "ml", "pack", "bunch", "dozen"]).isEmpty)
        #expect(missing(TripType.self, [
            "beach", "city", "business", "adventure", "ski", "camping", "roadTrip", "cruise", "family", "general",
        ]).isEmpty)
        #expect(missing(WeatherCategory.self, ["tropical", "warm", "mild", "cold", "arctic"]).isEmpty)
        #expect(missing(NutriScore.self, ["a", "b", "c", "d", "e", "unknown"]).isEmpty)
    }

    @Test func missingReportsARenamedCase() {
        #expect(missing(ListType.self, ["grocery", "shopping"]) == ["shopping"])
    }
}
