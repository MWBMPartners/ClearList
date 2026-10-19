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
    /// every view init, and an EKEventStore is costly to set up. `nonisolated`
    /// so the scan can run off the main actor (EventKit queries are thread-safe).
    nonisolated(unsafe) private static let eventStore = EKEventStore()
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
        // `events(matching:)` is a synchronous Calendar-store query that can block
        // for tens-to-hundreds of ms; run it (and the per-event parsing) off the
        // main actor so the Lists screen never stutters at launch. The background
        // task returns Sendable value types; the @Model objects are built here on
        // the main actor (PersistentModels aren't Sendable and must stay on-actor).
        let scanned = await Task.detached(priority: .utility) { Self.scanCalendarSync() }.value
        return scanned.map {
            DetectedTrip(destination: $0.destination, startDate: $0.startDate, endDate: $0.endDate,
                         tripTypeRaw: $0.tripTypeRaw, weatherCategoryRaw: $0.weatherCategoryRaw,
                         source: "calendar", calendarEventID: $0.calendarEventID, rawText: $0.rawText)
        }
        #else
        return []
        #endif
    }

    #if canImport(UIKit)
    /// A plain, Sendable snapshot of a parsed calendar trip, safe to return from
    /// the off-main scan before it becomes a SwiftData `DetectedTrip`.
    private struct ScannedTrip: Sendable {
        let destination: String
        let startDate: Date
        let endDate: Date
        let tripTypeRaw: String
        let weatherCategoryRaw: String
        let calendarEventID: String?
        let rawText: String
    }

    private nonisolated static func scanCalendarSync() -> [ScannedTrip] {
        let now = Date()
        guard let endDate = Calendar.current.date(byAdding: .day, value: 60, to: now) else {
            return []
        }

        // Birthdays and subscribed calendars (public holidays, fixtures) aren't the user's trips.
        let calendars = eventStore.calendars(for: .event).filter {
            $0.type != .birthday && $0.type != .subscription
        }
        guard !calendars.isEmpty else { return [] }
        let predicate = eventStore.predicateForEvents(
            withStart: now, end: endDate, calendars: calendars
        )
        return eventStore.events(matching: predicate).compactMap { parseCalendarEvent($0) }
    }

    private nonisolated static func parseCalendarEvent(_ event: EKEvent) -> ScannedTrip? {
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

        return ScannedTrip(
            destination: destination,
            startDate: startDate,
            endDate: endDate,
            tripTypeRaw: Self.inferTripType(from: combined).rawValue,
            weatherCategoryRaw: Self.inferWeather(destination: destination, month: month).rawValue,
            calendarEventID: event.eventIdentifier,
            rawText: combined
        )
    }
    #endif

    // MARK: - Text Parsing

    /// The rules are shared with the Share extension; these map them to the app's types.
    nonisolated static func extractDestination(from text: String) -> String {
        TravelParsing.destination(in: text) ?? "Unknown Destination"
    }

    nonisolated static func inferTripType(from text: String) -> TripType {
        TripType(rawValue: TravelParsing.tripTypeRaw(from: text)) ?? .city
    }

    nonisolated static func inferWeather(destination: String, month: Int) -> WeatherCategory {
        WeatherCategory(rawValue: TravelParsing.weatherRaw(destination: destination, month: month)) ?? .mild
    }

    /// All-day entries with no location that fit in one day ("Bank Holiday",
    /// "Book flights") are observances or reminders, not trips.
    nonisolated static func isDayMarker(isAllDay: Bool, location: String, start: Date, end: Date) -> Bool {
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
