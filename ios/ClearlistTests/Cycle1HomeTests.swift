import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct Cycle1HomeTests {

    // MARK: Travel keyword matching

    @Test func travelKeywordsMatchWholeWordsOnly() {
        #expect(!TravelParsing.isTravelText("Dinner with Sam"))            // "inn"
        #expect(!TravelParsing.isTravelText("Colgate order"))              // "gate"
        #expect(!TravelParsing.isTravelText("Butterfly house visit"))      // "fly"
        #expect(!TravelParsing.isTravelText("Sassy book club"))            // "sas"
        #expect(!TravelParsing.isTravelText("Manchester United v Arsenal"))
        #expect(TravelParsing.isTravelText("Check in at Holiday Inn Express"))
        #expect(TravelParsing.isTravelText("B&B in the Lakes"))
        #expect(TravelParsing.isTravelText("United Airlines UA 901"))
        #expect(TravelParsing.isTravelText("Flight BA117"))
    }

    @Test func airportCodesCountOnlyInCapitalsAsWholeWords() {
        #expect(TravelParsing.isTravelText("LHR→JFK"))
        #expect(!TravelParsing.isTravelText("lhr jfk"))
        #expect(!TravelParsing.isTravelText("MADNESS tour"))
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
        #expect(TravelDetectionService.extractDestination(from: "Flight to Lisbon, 3 nights") == "Lisbon")
        // "İ" lowercases to two scalars; a range found in a lowercased copy would
        // point past the end of the original text.
        #expect(TravelDetectionService.extractDestination(from: "İİİİİİ FLIGHT TO X") == "X")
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

    // MARK: Delete with Undo

    private func makeContext() throws -> (ModelContainer, ModelContext) {
        let container = try ModelContainer(
            for: ClearList.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        return (container, ModelContext(container))
    }

    private func names(in context: ModelContext) throws -> [String] {
        try context.fetch(FetchDescriptor<ClearList>(sortBy: [SortDescriptor(\.name)])).map(\.name)
    }

    @Test func deletingHidesTheListUntilUndoOrTheWindowEnds() throws {
        let (container, context) = try makeContext()
        _ = container
        let weekly = ClearList(name: "Weekly shop", emoji: "🛒", listType: .grocery, accentColorHex: "#34C759")
        let party = ClearList(name: "Party", emoji: "🎉", listType: .grocery, accentColorHex: "#34C759")
        context.insert(weekly)
        context.insert(party)
        try context.save()
        let deleter = ListDeleter()

        deleter.delete(weekly, in: context)
        #expect(deleter.isHidden(weekly))
        #expect(deleter.pending?.message == "Deleted \u{201C}Weekly shop\u{201D}")
        deleter.undo()
        #expect(!deleter.isHidden(weekly))
        #expect(deleter.pending == nil)
        #expect(try names(in: context) == ["Party", "Weekly shop"])

        // One Undo at a time: a second deletion lets the first go ahead.
        deleter.delete(party, in: context)
        deleter.delete(weekly, in: context)
        try context.save()
        #expect(try names(in: context) == ["Weekly shop"])
        #expect(deleter.hiddenIDs == [weekly.id])

        deleter.commit()
        try context.save()
        #expect(try names(in: context).isEmpty)
        #expect(deleter.hiddenIDs.isEmpty)
        #expect(deleter.pending == nil)
    }

    @Test func permanentListsAreNeverDeleted() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Staples", emoji: "🥫", listType: .grocery, accentColorHex: "#34C759")
        list.isPermanent = true
        context.insert(list)
        try context.save()
        let deleter = ListDeleter()
        deleter.delete(list, in: context)
        #expect(deleter.pending == nil)
        #expect(!deleter.isHidden(list))
    }

    @Test func undoMessageSaysWhatHappensToASharedList() {
        let list = ClearList(name: "Weekly shop", emoji: "🛒", listType: .grocery, accentColorHex: "#34C759")
        #expect(ListDeleter.message(for: list) == "Deleted \u{201C}Weekly shop\u{201D}")
        list.isSharedRemotely = true
        list.shareRole = "owner"
        #expect(ListDeleter.message(for: list) == "Deleted \u{201C}Weekly shop\u{201D} and stopped sharing")
        list.shareRole = "editor"
        #expect(ListDeleter.message(for: list) == "Left \u{201C}Weekly shop\u{201D}")
        list.shareRole = "revoked"
        #expect(ListDeleter.message(for: list) == "Deleted \u{201C}Weekly shop\u{201D}")
    }
}
