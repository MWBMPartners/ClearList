//
//  ServicesTravelParsing.swift
//  Clearlist
//
//  Text rules for spotting a trip in calendar events (TravelDetectionService)
//  and shared booking text (Share extension): whole-word keyword matching,
//  destination, trip type and weather. Compiled into both targets; the
//  extension has no `TripType` / `WeatherCategory`, so results are their raw values.
//

import Foundation

nonisolated enum TravelParsing {

    // MARK: - Whole-Word Matching

    /// Lowercased letter/digit runs joined by single spaces and padded, so a
    /// phrase normalised the same way only matches whole words.
    static func normalizedWords(_ text: String) -> String {
        " " + text.lowercased().split { !$0.isLetter && !$0.isNumber }.joined(separator: " ") + " "
    }

    /// Whole-word match against `normalizedWords` output: "inn" finds
    /// "Holiday Inn" but not "dinner"; "check-in" finds "Check in".
    static func containsPhrase(_ phrase: String, in normalizedText: String) -> Bool {
        normalizedText.contains(normalizedWords(phrase))
    }

    // MARK: - Travel Detection

    private static let airlineKeywords: Set<String> = [
        "american airlines", "delta air", "united airlines", "southwest", "jetblue",
        "british airways", "lufthansa", "emirates", "ryanair", "easyjet",
        "air france", "klm", "qantas", "singapore airlines", "cathay pacific",
        "alaska airlines", "spirit airlines", "frontier airlines", "air canada", "turkish airlines",
        "iberia", "virgin atlantic", "hawaiian airlines", "air new zealand",
        "swiss international", "austrian airlines", "tap portugal", "icelandair", "norwegian air",
        "wizz air", "vueling", "aer lingus", "finnair", "scandinavian airlines",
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

    /// Airport codes and their cities; codes also mark text as travel.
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

    /// Airport codes in `text`, in order. Codes only count when written in
    /// capitals, so "man" or "sin" in prose don't trigger a trip.
    private static func airportCities(in text: String) -> [String] {
        text.split { !$0.isLetter }.compactMap { airportCodeToCity[String($0)] }
    }

    /// `text` keeps its original case for the airport-code check.
    static func isTravelText(_ text: String) -> Bool {
        let words = normalizedWords(text)
        let mentionsTravel = [airlineKeywords, hotelKeywords, travelKeywords].joined()
            .contains { containsPhrase($0, in: words) }
        return mentionsTravel || !airportCities(in: text).isEmpty
    }

    // MARK: - Destination

    /// The place after "trip to" / "flight to"…, else a known destination, else
    /// the first airport code's city; nil when the text names none.
    static func destination(in text: String) -> String? {
        // Search `text` itself: lowercasing can change its length ("İ"), so a
        // range found in a lowercased copy may not fit it.
        let tripPatterns = ["trip to ", "travel to ", "traveling to ", "travelling to ",
                            "flying to ", "flight to ", "headed to "]
        for pattern in tripPatterns {
            if let range = text.range(of: pattern, options: .caseInsensitive) {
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

        let words = normalizedWords(text)
        if let destination = destinationWeather.keys.first(where: { containsPhrase($0, in: words) }) {
            return destination
        }
        return airportCities(in: text).first
    }

    // MARK: - Trip Type

    /// `TripType` raw values and the words that suggest them, checked in order.
    static let tripTypeKeywords: [(keywords: [String], tripTypeRaw: String)] = [
        (["beach", "resort", "surf", "snorkel", "island", "coastal"], "beach"),
        (["conference", "meeting", "office", "business", "seminar", "workshop", "corporate"], "business"),
        (["hike", "hiking", "trek", "trekking", "climb", "climbing", "adventure", "expedition"], "adventure"),
        (["ski", "skiing", "snowboard", "snowboarding", "slopes", "snow", "winter sport"], "ski"),
        (["camp", "camping", "tent", "trail", "backpack", "wilderness"], "camping"),
        (["cruise", "ship", "sail", "sailing", "ocean liner"], "cruise"),
        (["road trip", "drive", "driving", "cross country"], "roadTrip"),
        (["family", "kids", "children", "disney", "theme park", "amusement"], "family"),
    ]

    /// The `TripType` raw value `text` suggests; "city" when nothing matches.
    static func tripTypeRaw(from text: String) -> String {
        let words = normalizedWords(text)
        return tripTypeKeywords.first { entry in
            entry.keywords.contains { containsPhrase($0, in: words) }
        }?.tripTypeRaw ?? "city"
    }

    // MARK: - Weather

    /// Known destinations and their `WeatherCategory` raw values.
    static let destinationWeather: [String: String] = [
        // Tropical
        "Hawaii": "tropical", "Honolulu": "tropical", "Maui": "tropical",
        "Bali": "tropical", "Cancun": "tropical", "Maldives": "tropical",
        "Thailand": "tropical", "Bangkok": "tropical", "Phuket": "tropical",
        "Caribbean": "tropical", "Jamaica": "tropical", "Bahamas": "tropical",
        "Miami": "tropical", "Puerto Rico": "tropical", "Fiji": "tropical",
        "Costa Rica": "tropical", "Barbados": "tropical",
        // Warm
        "Los Angeles": "warm", "Barcelona": "warm", "Greece": "warm",
        "Athens": "warm", "Dubai": "warm", "Sydney": "warm", "Austin": "warm",
        "San Diego": "warm", "Phoenix": "warm", "Las Vegas": "warm",
        "Lisbon": "warm", "Rome": "warm", "Naples": "warm", "Tel Aviv": "warm",
        "Marrakech": "warm", "Cairo": "warm", "Orlando": "warm",
        // Mild
        "London": "mild", "Paris": "mild", "San Francisco": "mild",
        "Seattle": "mild", "Tokyo": "mild", "Amsterdam": "mild",
        "Berlin": "mild", "Melbourne": "mild", "Vancouver": "mild",
        "Portland": "mild", "Milan": "mild", "Madrid": "mild",
        "Toronto": "mild", "Seoul": "mild", "Dublin": "mild", "Brussels": "mild",
        // Cold
        "New York": "cold", "Chicago": "cold", "Iceland": "cold",
        "Reykjavik": "cold", "Stockholm": "cold", "Copenhagen": "cold",
        "Oslo": "cold", "Helsinki": "cold", "Munich": "cold", "Vienna": "cold",
        "Zurich": "cold", "Edinburgh": "cold", "Moscow": "cold",
        "Montreal": "cold", "Denver": "cold", "Minneapolis": "cold",
        // Arctic
        "Alaska": "arctic", "Anchorage": "arctic", "Fairbanks": "arctic",
        "Tromsø": "arctic", "Svalbard": "arctic", "Rovaniemi": "arctic",
    ]

    /// The `WeatherCategory` raw value for a known destination, else a
    /// northern-hemisphere guess from the month.
    static func weatherRaw(destination: String, month: Int) -> String {
        let words = normalizedWords(destination)
        if let weather = destinationWeather.first(where: { containsPhrase($0.key, in: words) })?.value {
            return weather
        }
        switch month {
        case 6, 7, 8:  return "warm"
        case 12, 1, 2: return "cold"
        default:        return "mild"
        }
    }
}
