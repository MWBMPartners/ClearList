//
//  ServicesTravelDetectionService.swift
//  Clearlist
//
//  Detects upcoming trips from calendar events.
//  Infers destination, weather, and trip type for smart packing list generation.
//

import Foundation
import SwiftData

#if canImport(UIKit)
import EventKit
#endif

// MARK: - TravelDetectionService

@MainActor
final class TravelDetectionService {

    #if canImport(UIKit)
    /// One store per process: HomeView and Settings re-create this service with
    /// every view init, and an EKEventStore is costly to set up.
    private static let eventStore = EKEventStore()
    #endif

    // MARK: - Calendar Access

    func hasCalendarAccess() -> Bool {
        #if canImport(UIKit)
        return EKEventStore.authorizationStatus(for: .event) == .fullAccess
        #else
        return false
        #endif
    }

    func requestCalendarAccess() async -> Bool {
        #if canImport(UIKit)
        do {
            return try await Self.eventStore.requestFullAccessToEvents()
        } catch {
            return false
        }
        #else
        return false
        #endif
    }

    // MARK: - Calendar Scanning

    func scanCalendar() async -> [DetectedTrip] {
        #if canImport(UIKit)
        guard hasCalendarAccess() else { return [] }

        let now = Date()
        guard let endDate = Calendar.current.date(byAdding: .day, value: 60, to: now) else {
            return []
        }

        // Birthdays and subscribed calendars (public holidays, fixtures) aren't the user's trips.
        let calendars = Self.eventStore.calendars(for: .event).filter {
            $0.type != .birthday && $0.type != .subscription
        }
        guard !calendars.isEmpty else { return [] }
        let predicate = Self.eventStore.predicateForEvents(
            withStart: now, end: endDate, calendars: calendars
        )
        let events = Self.eventStore.events(matching: predicate)

        var trips: [DetectedTrip] = []
        for event in events {
            if let trip = parseCalendarEvent(event) {
                trips.append(trip)
            }
        }
        return trips
        #else
        return []
        #endif
    }

    #if canImport(UIKit)
    private func parseCalendarEvent(_ event: EKEvent) -> DetectedTrip? {
        let title = event.title ?? ""
        let location = event.location ?? ""
        let notes = event.notes ?? ""
        let startDate = event.startDate ?? Date()
        // Calendar arithmetic can fail (e.g. near the end of representable dates): never trap on it.
        let endDate = max(event.endDate ?? Calendar.current.date(byAdding: .day, value: 3, to: startDate)
                          ?? startDate.addingTimeInterval(3 * 86_400), startDate)
        guard !Self.isDayMarker(isAllDay: event.isAllDay, location: location, start: startDate, end: endDate) else {
            return nil
        }

        let combined = "\(title) \(location) \(notes)"
        guard TravelParsing.isTravelText(combined) else { return nil }

        let destination = Self.extractDestination(from: combined)
        let month = Calendar.current.component(.month, from: startDate)

        let tripType = Self.inferTripType(from: combined)
        let weather = Self.inferWeather(destination: destination, month: month)

        return DetectedTrip(
            destination: destination,
            startDate: startDate,
            endDate: endDate,
            tripTypeRaw: tripType.rawValue,
            weatherCategoryRaw: weather.rawValue,
            source: "calendar",
            calendarEventID: event.eventIdentifier,
            rawText: combined
        )
    }
    #endif

    // MARK: - Text Parsing

    /// The rules are shared with the Share extension; these map them to the app's types.
    static func extractDestination(from text: String) -> String {
        TravelParsing.destination(in: text) ?? "Unknown Destination"
    }

    static func inferTripType(from text: String) -> TripType {
        TripType(rawValue: TravelParsing.tripTypeRaw(from: text)) ?? .city
    }

    static func inferWeather(destination: String, month: Int) -> WeatherCategory {
        WeatherCategory(rawValue: TravelParsing.weatherRaw(destination: destination, month: month)) ?? .mild
    }

    /// All-day entries with no location that fit in one day ("Bank Holiday",
    /// "Book flights") are observances or reminders, not trips.
    static func isDayMarker(isAllDay: Bool, location: String, start: Date, end: Date) -> Bool {
        guard isAllDay, location.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return false }
        return (Calendar.current.dateComponents([.day], from: start, to: end).day ?? 0) < 1
    }

    /// Calendar trips never suggested before, in any state, so dismissed or converted
    /// suggestions stay gone; one per event (recurring occurrences share an ID).
    static func unseenTrips(_ trips: [DetectedTrip], in context: ModelContext) -> [DetectedTrip] {
        let known = FetchDescriptor<DetectedTrip>(predicate: #Predicate { $0.calendarEventID != nil })
        guard let knownTrips = try? context.fetch(known) else { return [] }
        var seen = Set(knownTrips.compactMap(\.calendarEventID))
        return trips.filter { trip in
            guard let eventID = trip.calendarEventID else { return false }
            return seen.insert(eventID).inserted
        }
    }
}
