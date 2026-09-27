import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct Cycle1HomeTests {

    // MARK: Travel keyword matching

    @Test func travelKeywordsMatchWholeWordsOnly() {
        #expect(!TravelDetectionService.isTravelText("Dinner with Sam"))            // "inn"
        #expect(!TravelDetectionService.isTravelText("Colgate order"))              // "gate"
        #expect(!TravelDetectionService.isTravelText("Butterfly house visit"))      // "fly"
        #expect(!TravelDetectionService.isTravelText("Sassy book club"))            // "sas"
        #expect(!TravelDetectionService.isTravelText("Manchester United v Arsenal"))
        #expect(TravelDetectionService.isTravelText("Check in at Holiday Inn Express"))
        #expect(TravelDetectionService.isTravelText("B&B in the Lakes"))
        #expect(TravelDetectionService.isTravelText("United Airlines UA 901"))
        #expect(TravelDetectionService.isTravelText("Flight BA117"))
    }

    @Test func airportCodesCountOnlyInCapitalsAsWholeWords() {
        #expect(TravelDetectionService.isTravelText("LHR→JFK"))
        #expect(!TravelDetectionService.isTravelText("lhr jfk"))
        #expect(!TravelDetectionService.isTravelText("MADNESS tour"))
    }

    @Test func tripTypeIgnoresKeywordsInsideOtherWords() {
        #expect(TravelDetectionService.inferTripType(from: "Content review") == .city)
        #expect(TravelDetectionService.inferTripType(from: "Relationship retreat") == .city)
        #expect(TravelDetectionService.inferTripType(from: "Skin clinic") == .city)
        #expect(TravelDetectionService.inferTripType(from: "Ski week in Val Thorens") == .ski)
        #expect(TravelDetectionService.inferTripType(from: "Tent pitch at Lakeside") == .camping)
        #expect(TravelDetectionService.inferTripType(from: "Road-trip to Cornwall") == .roadTrip)
    }

    @Test func weatherMatchesWholePlaceNames() {
        #expect(TravelDetectionService.inferWeather(destination: "Romeo Street", month: 4) == .mild)
        #expect(TravelDetectionService.inferWeather(destination: "Rome, Italy", month: 1) == .warm)
        #expect(TravelDetectionService.inferWeather(destination: "Tromsø", month: 7) == .arctic)
    }

    @Test func destinationFollowsTripPhraseEvenWhenLowercasingChangesLength() {
        #expect(TravelDetectionService.parseTrip(from: "Flight to Lisbon, 3 nights")?.destination == "Lisbon")
        // "İ" lowercases to two scalars; a range found in a lowercased copy would
        // point past the end of the original text.
        #expect(TravelDetectionService.parseTrip(from: "İİİİİİ FLIGHT TO X")?.destination == "X")
    }

    @Test func singleDayAllDayEventsWithoutLocationAreNotTrips() throws {
        let calendar = Calendar.current
        let start = try #require(calendar.date(from: DateComponents(year: 2026, month: 7, day: 15)))
        let endOfDay = try #require(calendar.date(bySettingHour: 23, minute: 59, second: 59, of: start))
        let threeDays = try #require(calendar.date(byAdding: .day, value: 3, to: endOfDay))

        #expect(TravelDetectionService.isDayMarker(isAllDay: true, location: "", start: start, end: endOfDay))
        #expect(TravelDetectionService.isDayMarker(isAllDay: true, location: "  ", start: start, end: endOfDay))
        #expect(!TravelDetectionService.isDayMarker(isAllDay: true, location: "Paris", start: start, end: endOfDay))
        #expect(!TravelDetectionService.isDayMarker(isAllDay: true, location: "", start: start, end: threeDays))
        #expect(!TravelDetectionService.isDayMarker(isAllDay: false, location: "", start: start, end: endOfDay))
    }

    // MARK: Trip dedupe

    @Test func dismissedAndConvertedTripsAreNotSuggestedAgain() throws {
        let container = try ModelContainer(for: DetectedTrip.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = container.mainContext
        context.insert(trip("dismissed", isDismissed: true))
        context.insert(trip("converted", isConverted: true))
        context.insert(trip("pending"))
        try context.save()

        let recurring = trip("new")
        let scanned = [trip("dismissed"), trip("converted"), trip("pending"), recurring, trip("new"), trip(nil)]
        let unseen = TravelDetectionService.unseenTrips(scanned, in: context)

        #expect(unseen.count == 1)
        #expect(unseen.first === recurring)
    }

    private func trip(_ eventID: String?, isDismissed: Bool = false, isConverted: Bool = false) -> DetectedTrip {
        DetectedTrip(destination: "Paris", startDate: .now, endDate: .now, calendarEventID: eventID,
                     isDismissed: isDismissed, isConvertedToList: isConverted)
    }

    // MARK: Free-text enum lookups (Siri / Shortcuts parameters)

    @Test func freeTextTypesResolveIgnoringCaseAndSpacing() {
        #expect(ListType(lenientRawValue: "Grocery") == .grocery)
        #expect(ListType(lenientRawValue: "TO-DO") == .todo)
        #expect(TripType(lenientRawValue: "road trip") == .roadTrip)
        #expect(TripType(lenientRawValue: "RoadTrip") == .roadTrip)
        #expect(WeatherCategory(lenientRawValue: " Warm ") == .warm)
        #expect(ListType(lenientRawValue: "shopping") == nil)
        #expect(TripType(lenientRawValue: "") == nil)
    }

    @Test func detectedTripReadsFreeTextTripType() {
        let trip = DetectedTrip(destination: "Cornwall", startDate: .now, endDate: .now,
                                tripTypeRaw: "Road Trip", weatherCategoryRaw: "COLD")
        #expect(trip.tripType == .roadTrip)
        #expect(trip.weatherCategory == .cold)
        trip.tripTypeRaw = "spaceflight"
        #expect(trip.tripType == .general)
    }

    // MARK: Delete confirmation copy

    @Test func deletionSummaryExplainsSharedOutcomes() {
        let list = ClearList(name: "Weekly shop", emoji: "🛒", listType: .grocery, accentColorHex: "#34C759")
        #expect(list.deletionSummary == "0 items will be removed from all your devices.")

        list.isSharedRemotely = true
        list.shareRole = "owner"
        #expect(list.deletionSummary.contains("Members keep a read-only copy"))

        list.shareRole = "editor"
        #expect(list.deletionSummary.contains("leave this shared list"))

        list.shareRole = "revoked"
        #expect(list.deletionSummary.hasSuffix("removed from all your devices."))
    }
}
