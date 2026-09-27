import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct Cycle3CompanionUXTests {

    // MARK: Travel parsing shared with the Share extension

    @Test func sharedBookingTextMatchesWholeWordsOnly() {
        // The extension's old substring list flagged these via "united" / "delta".
        #expect(!TravelParsing.isTravelText("Manchester United v Arsenal"))
        #expect(!TravelParsing.isTravelText("Mississippi Delta blues night"))
        #expect(TravelParsing.isTravelText("Delta Air Lines booking confirmation"))
        #expect(TravelParsing.isTravelText("Your e-ticket: MAN to HNL"))
    }

    @Test func destinationIsNilWhenTheTextNamesNone() {
        #expect(TravelParsing.destination(in: "Flight to Lisbon, 3 nights") == "Lisbon")
        #expect(TravelParsing.destination(in: "Hilton reservation in Rome") == "Rome")
        #expect(TravelParsing.destination(in: "Boarding pass BA117 LHR") == "London")
        // The share form leaves the field empty for the user; calendar trips get a placeholder.
        #expect(TravelParsing.destination(in: "Hotel booking confirmed") == nil)
        #expect(TravelDetectionService.extractDestination(from: "Hotel booking confirmed") == "Unknown Destination")
    }

    @Test func tripTypesAreRawValuesOfTheAppEnum() {
        let raws = TravelParsing.tripTypeKeywords.map(\.tripTypeRaw) + [TravelParsing.tripTypeRaw(from: "")]
        for raw in raws { #expect(TripType(rawValue: raw) != nil, "\(raw)") }

        #expect(TravelParsing.tripTypeRaw(from: "Family flight to Orlando") == "family")
        #expect(TravelParsing.tripTypeRaw(from: "Road trip to Cornwall") == "roadTrip")
        #expect(TravelParsing.tripTypeRaw(from: "Flight to Paris") == "city")
        #expect(TravelDetectionService.inferTripType(from: "Skiing in Val Thorens") == .ski)
    }

    @Test func weatherIsARawValueOfTheAppEnum() {
        for (place, raw) in TravelParsing.destinationWeather {
            #expect(WeatherCategory(rawValue: raw) != nil, "\(place)")
        }
        #expect(TravelParsing.weatherRaw(destination: "Rovaniemi, Finland", month: 7) == "arctic")
        #expect(TravelParsing.weatherRaw(destination: "Somewhere", month: 7) == "warm")
        #expect(TravelParsing.weatherRaw(destination: "Somewhere", month: 1) == "cold")
        #expect(TravelParsing.weatherRaw(destination: "Somewhere", month: 4) == "mild")
        #expect(TravelDetectionService.inferWeather(destination: "Bali", month: 1) == .tropical)
    }

    // MARK: Barcode product aisle

    @Test func offTagsGiveAnAisleOnlyWhenRecognised() {
        #expect(BarcodeScannerService.categoryFromOFFTags(["en:dairy-products", "en:cheeses"]) == .dairy)
        #expect(BarcodeScannerService.categoryFromOFFTags(["en:frozen-foods"]) == .frozen)
        #expect(BarcodeScannerService.categoryFromOFFTags(["en:tools"]) == nil)
        #expect(BarcodeScannerService.categoryFromOFFTags([]) == nil)
    }

    // MARK: OCR preview emoji

    #if canImport(UIKit)
    @Test func ocrPreviewShowsTheEmojiTheItemWillBeAddedWith() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: CustomEmojiMapping.self, configurations: config)
        let context = ModelContext(container)
        CustomEmojiService.saveMapping(itemName: "milk", emoji: "🐄", in: context)

        let items = OCRScanSheet.parseItems(from: ["- milk", "Bread", "bread", "zzqx"], in: context)

        #expect(items.map(\.name) == ["Milk", "Bread", "Zzqx"])
        #expect(items.map(\.emoji) == ["🐄", CustomEmojiService.resolve("Bread", custom: nil).emoji, "📦"])
    }
    #endif

    // MARK: Packing list emoji

    @Test func packingListUsesTheSavedEmojiAndKeepsItemsInOther() throws {
        let container = try ModelContainer(for: ClearList.self, CustomEmojiMapping.self, DetectedTrip.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = container.mainContext
        CustomEmojiService.saveMapping(itemName: "passport", emoji: "🛂", in: context)

        let list = PackingListGenerator.generate(
            for: DetectedTrip(destination: "Paris", startDate: .now, endDate: .now), in: context)

        let passport = try #require(list.items.first { $0.name == "Passport" })
        let wallet = try #require(list.items.first { $0.name == "Wallet" })
        #expect(passport.emoji == "🛂")
        #expect(wallet.emoji == CustomEmojiService.resolve("Wallet", custom: nil).emoji)
        #expect(list.items.allSatisfy { $0.category == .other })
    }
}
