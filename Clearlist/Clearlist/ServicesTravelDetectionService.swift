//
//  ServicesTravelDetectionService.swift
//  Clearlist
//
//  Detects upcoming trips from calendar events and shared text.
//  Infers destination, weather, and trip type for smart packing list generation.
//

import Foundation
import SwiftData
import Combine

#if canImport(UIKit)
import EventKit
#endif

// MARK: - TravelDetectionService

@MainActor
final class TravelDetectionService: ObservableObject {

    @Published var isScanning = false

    #if canImport(UIKit)
    private let eventStore = EKEventStore()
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
            return try await eventStore.requestFullAccessToEvents()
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

        isScanning = true
        defer { isScanning = false }

        let now = Date()
        guard let endDate = Calendar.current.date(byAdding: .day, value: 60, to: now) else {
            return []
        }

        let predicate = eventStore.predicateForEvents(
            withStart: now, end: endDate, calendars: nil
        )
        let events = eventStore.events(matching: predicate)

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
        let combined = "\(title) \(location) \(notes)"

        guard isTravelEvent(combined) else { return nil }

        let destination = extractDestination(from: combined)
        let startDate = event.startDate ?? Date()
        let endDate = event.endDate ?? Calendar.current.date(byAdding: .day, value: 3, to: startDate)!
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

    // MARK: - Text-Based Parsing (for Share Extension)

    static func parseTrip(from text: String) -> DetectedTrip? {
        let lower = text.lowercased()

        guard isTravelText(lower) else { return nil }

        let destination = extractDestinationFromText(text)
        let dates = extractDates(from: text)
        let startDate = dates.start ?? Date()
        let endDate = dates.end ?? Calendar.current.date(byAdding: .day, value: 5, to: startDate)!
        let month = Calendar.current.component(.month, from: startDate)

        let tripType = inferTripType(from: text)
        let weather = inferWeather(destination: destination, month: month)

        return DetectedTrip(
            destination: destination,
            startDate: startDate,
            endDate: endDate,
            tripTypeRaw: tripType.rawValue,
            weatherCategoryRaw: weather.rawValue,
            source: "shareSheet",
            rawText: text
        )
    }

    // MARK: - Travel Detection Keywords

    private static let airlineKeywords: Set<String> = [
        "american airlines", "delta", "united", "southwest", "jetblue",
        "british airways", "lufthansa", "emirates", "ryanair", "easyjet",
        "air france", "klm", "qantas", "singapore airlines", "cathay pacific",
        "alaska airlines", "spirit", "frontier", "air canada", "turkish airlines",
        "iberia", "virgin atlantic", "hawaiian airlines", "air new zealand",
        "swiss", "austrian", "tap portugal", "icelandair", "norwegian",
        "wizz air", "vueling", "aer lingus", "finnair", "sas",
    ]

    private static let airportCodes: Set<String> = [
        "LAX", "JFK", "LHR", "CDG", "NRT", "SFO", "ORD", "DXB", "SIN", "HKG",
        "ATL", "DFW", "DEN", "MIA", "SEA", "BOS", "PHX", "IAH", "MSP", "DTW",
        "EWR", "FLL", "MCO", "LAS", "SAN", "AMS", "FRA", "MUC", "BCN", "MAD",
        "FCO", "MXP", "LIS", "IST", "BKK", "ICN", "HND", "PEK", "PVG", "SYD",
        "MEL", "AKL", "GRU", "MEX", "BOG", "SCL", "LIM", "CUN", "YYZ", "YVR",
    ]

    private static let hotelKeywords: Set<String> = [
        "hotel", "airbnb", "booking.com", "marriott", "hilton", "hyatt",
        "resort", "check-in", "check-out", "accommodation", "hostel",
        "motel", "inn", "lodge", "b&b", "bed and breakfast", "vrbo",
        "intercontinental", "sheraton", "westin", "radisson", "best western",
        "holiday inn", "four seasons", "ritz-carlton", "w hotel",
    ]

    private static let travelKeywords: Set<String> = [
        "flight", "fly", "flying", "departure", "arrival", "boarding",
        "terminal", "gate", "layover", "cruise", "road trip", "vacation",
        "holiday", "trip to", "travel to", "traveling to", "travelling to",
        "itinerary", "booking confirmation", "reservation",
        "boarding pass", "e-ticket", "passenger", "round trip",
    ]

    private func isTravelEvent(_ text: String) -> Bool {
        let lower = text.lowercased()
        return Self.isTravelText(lower)
    }

    private static func isTravelText(_ lower: String) -> Bool {
        // Check airline names
        for airline in airlineKeywords {
            if lower.contains(airline) { return true }
        }

        // Check airport codes (3-letter uppercase)
        let words = lower.components(separatedBy: .whitespacesAndNewlines)
        let original = lower // need original for case check
        let originalWords = original.components(separatedBy: .whitespacesAndNewlines)
        for word in originalWords {
            let cleaned = word.trimmingCharacters(in: .punctuationCharacters)
            if cleaned.count == 3, cleaned == cleaned.uppercased(),
               cleaned.allSatisfy({ $0.isLetter }),
               airportCodes.contains(cleaned) {
                return true
            }
        }

        // Check hotel keywords
        for keyword in hotelKeywords {
            if lower.contains(keyword) { return true }
        }

        // Check travel keywords
        for keyword in travelKeywords {
            if lower.contains(keyword) { return true }
        }

        return false
    }

    // MARK: - Destination Extraction

    private func extractDestination(from text: String) -> String {
        Self.extractDestinationFromText(text)
    }

    private static func extractDestinationFromText(_ text: String) -> String {
        let lower = text.lowercased()

        // Try "trip to {destination}" pattern
        let tripPatterns = ["trip to ", "travel to ", "traveling to ", "travelling to ",
                            "flying to ", "flight to ", "headed to "]
        for pattern in tripPatterns {
            if let range = lower.range(of: pattern) {
                let after = String(text[range.upperBound...])
                let destination = after.components(separatedBy: CharacterSet.newlines).first ?? after
                let cleaned = destination.trimmingCharacters(in: .whitespacesAndNewlines)
                    .components(separatedBy: .punctuationCharacters).first ?? destination
                let trimmed = cleaned.trimmingCharacters(in: .whitespaces)
                // Take first 3 words max
                let words = trimmed.split(separator: " ").prefix(3).joined(separator: " ")
                if !words.isEmpty { return words }
            }
        }

        // Check for known destinations in the text
        for (destination, _) in destinationWeatherMap {
            if lower.contains(destination.lowercased()) {
                return destination
            }
        }

        // Check for airport codes → city names
        let words = text.components(separatedBy: .whitespacesAndNewlines)
        for word in words {
            let cleaned = word.trimmingCharacters(in: .punctuationCharacters)
            if cleaned.count == 3, cleaned == cleaned.uppercased(),
               cleaned.allSatisfy({ $0.isLetter }),
               let city = airportCodeToCity[cleaned] {
                return city
            }
        }

        return "Unknown Destination"
    }

    private static let airportCodeToCity: [String: String] = [
        "LAX": "Los Angeles", "JFK": "New York", "LHR": "London", "CDG": "Paris",
        "NRT": "Tokyo", "SFO": "San Francisco", "ORD": "Chicago", "DXB": "Dubai",
        "SIN": "Singapore", "HKG": "Hong Kong", "ATL": "Atlanta", "DFW": "Dallas",
        "DEN": "Denver", "MIA": "Miami", "SEA": "Seattle", "BOS": "Boston",
        "PHX": "Phoenix", "IAH": "Houston", "MSP": "Minneapolis", "DTW": "Detroit",
        "EWR": "New York", "FLL": "Fort Lauderdale", "MCO": "Orlando",
        "LAS": "Las Vegas", "SAN": "San Diego", "AMS": "Amsterdam",
        "FRA": "Frankfurt", "MUC": "Munich", "BCN": "Barcelona", "MAD": "Madrid",
        "FCO": "Rome", "MXP": "Milan", "LIS": "Lisbon", "IST": "Istanbul",
        "BKK": "Bangkok", "ICN": "Seoul", "HND": "Tokyo", "PEK": "Beijing",
        "PVG": "Shanghai", "SYD": "Sydney", "MEL": "Melbourne", "AKL": "Auckland",
        "GRU": "Sao Paulo", "MEX": "Mexico City", "BOG": "Bogota",
        "SCL": "Santiago", "LIM": "Lima", "CUN": "Cancun", "YYZ": "Toronto",
        "YVR": "Vancouver", "HNL": "Honolulu",
    ]

    // MARK: - Date Extraction

    private static func extractDates(from text: String) -> (start: Date?, end: Date?) {
        let detector = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.date.rawValue)
        let range = NSRange(text.startIndex..., in: text)
        let matches = detector?.matches(in: text, range: range) ?? []

        var dates: [Date] = []
        for match in matches {
            if let date = match.date {
                dates.append(date)
            }
        }

        dates.sort()

        switch dates.count {
        case 0:
            return (nil, nil)
        case 1:
            return (dates[0], nil)
        default:
            return (dates[0], dates[1])
        }
    }

    // MARK: - Trip Type Inference

    static func inferTripType(from text: String) -> TripType {
        let lower = text.lowercased()

        let mapping: [(keywords: [String], type: TripType)] = [
            (["beach", "resort", "surf", "snorkel", "island", "coastal"], .beach),
            (["conference", "meeting", "office", "business", "seminar", "workshop", "corporate"], .business),
            (["hike", "hiking", "trek", "trekking", "climb", "climbing", "adventure", "expedition"], .adventure),
            (["ski", "skiing", "snowboard", "snowboarding", "slopes", "snow", "winter sport"], .ski),
            (["camp", "camping", "tent", "trail", "backpack", "wilderness"], .camping),
            (["cruise", "ship", "sail", "sailing", "ocean liner"], .cruise),
            (["road trip", "road-trip", "drive", "driving", "cross country"], .roadTrip),
            (["family", "kids", "children", "disney", "theme park", "amusement"], .family),
        ]

        for entry in mapping {
            for keyword in entry.keywords {
                if lower.contains(keyword) { return entry.type }
            }
        }

        return .city
    }

    // MARK: - Weather Inference

    static let destinationWeatherMap: [String: WeatherCategory] = [
        // Tropical
        "Hawaii": .tropical, "Honolulu": .tropical, "Maui": .tropical,
        "Bali": .tropical, "Cancun": .tropical, "Maldives": .tropical,
        "Thailand": .tropical, "Bangkok": .tropical, "Phuket": .tropical,
        "Caribbean": .tropical, "Jamaica": .tropical, "Bahamas": .tropical,
        "Miami": .tropical, "Puerto Rico": .tropical, "Fiji": .tropical,
        "Costa Rica": .tropical, "Barbados": .tropical,
        // Warm
        "Los Angeles": .warm, "Barcelona": .warm, "Greece": .warm,
        "Athens": .warm, "Dubai": .warm, "Sydney": .warm, "Austin": .warm,
        "San Diego": .warm, "Phoenix": .warm, "Las Vegas": .warm,
        "Lisbon": .warm, "Rome": .warm, "Naples": .warm, "Tel Aviv": .warm,
        "Marrakech": .warm, "Cairo": .warm, "Orlando": .warm,
        // Mild
        "London": .mild, "Paris": .mild, "San Francisco": .mild,
        "Seattle": .mild, "Tokyo": .mild, "Amsterdam": .mild,
        "Berlin": .mild, "Melbourne": .mild, "Vancouver": .mild,
        "Portland": .mild, "Milan": .mild, "Madrid": .mild,
        "Toronto": .mild, "Seoul": .mild, "Dublin": .mild, "Brussels": .mild,
        // Cold
        "New York": .cold, "Chicago": .cold, "Iceland": .cold,
        "Reykjavik": .cold, "Stockholm": .cold, "Copenhagen": .cold,
        "Oslo": .cold, "Helsinki": .cold, "Munich": .cold, "Vienna": .cold,
        "Zurich": .cold, "Edinburgh": .cold, "Moscow": .cold,
        "Montreal": .cold, "Denver": .cold, "Minneapolis": .cold,
        // Arctic
        "Alaska": .arctic, "Anchorage": .arctic, "Fairbanks": .arctic,
        "Tromsø": .arctic, "Svalbard": .arctic, "Rovaniemi": .arctic,
    ]

    static func inferWeather(destination: String, month: Int) -> WeatherCategory {
        // Check known destinations
        for (place, weather) in destinationWeatherMap {
            if destination.lowercased().contains(place.lowercased()) {
                return weather
            }
        }

        // Fall back to month-based default
        switch month {
        case 6, 7, 8:  return .warm
        case 12, 1, 2: return .cold
        default:        return .mild
        }
    }
}
