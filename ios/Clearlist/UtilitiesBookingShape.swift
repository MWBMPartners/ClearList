//
//  UtilitiesBookingShape.swift
//  Clearlist
//
//  What kind of thing a captured booking is (V2 brief §2.8, journey B): part of a trip the person has, a new trip, an
//  event, or a question. The owner's rule: something spanning several days makes a trip; an hour or two is an event,
//  and an event can live within a trip. Every answer is a suggestion with its reason; nothing is filed here.
//  Android: `core/features-logic` `BookingShape.kt`; the server: `supabase/functions/_shared/inbox/shape.ts`. All three
//  give the same answers on ClearlistTests/BookingShapeVectors.json.
//
//  Foundation only: no models, no clock, no network. Time zones come from the system's zone database.
//

import Foundation

// MARK: - Dates

/// A calendar date as the number of days since 1970-01-01, so the engines do date arithmetic with no `Calendar`.
nonisolated enum CivilDate {
    /// "YYYY-MM-DD", a real date in 1900...2100; else nil.
    static func day(_ text: String) -> Int? {
        let bytes = Array(text.utf8)
        guard bytes.count == 10, bytes[4] == 45, bytes[7] == 45,
              let year = number(bytes[0..<4]), let month = number(bytes[5..<7]), let date = number(bytes[8..<10]),
              (1900...2100).contains(year) else { return nil }
        return day(year, month, date)
    }

    /// A real date in the years 1 to 9999; else nil.
    static func day(_ year: Int, _ month: Int, _ date: Int) -> Int? {
        guard (1...9999).contains(year), (1...12).contains(month), date >= 1, date <= length(month, of: year)
        else { return nil }
        let y = month <= 2 ? year - 1 : year
        let era = y / 400, yoe = y - era * 400
        let doy = (153 * (month > 2 ? month - 3 : month + 9) + 2) / 5 + date - 1
        return era * 146_097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719_468
    }

    /// "HH:MM" from 00:00 to 23:59, as minutes after midnight; else nil.
    static func minutes(_ text: String) -> Int? {
        let bytes = Array(text.utf8)
        guard bytes.count == 5, bytes[2] == 58, let hour = number(bytes[0..<2]), let minute = number(bytes[3..<5]),
              hour < 24, minute < 60 else { return nil }
        return hour * 60 + minute
    }

    static func text(_ day: Int) -> String {
        let z = day + 719_468
        let era = z / 146_097, doe = z - era * 146_097
        let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        let doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        let mp = (5 * doy + 2) / 153
        let date = doy - (153 * mp + 2) / 5 + 1
        let month = mp < 10 ? mp + 3 : mp - 9
        let year = yoe + era * 400 + (month <= 2 ? 1 : 0)
        return "\(year)-\(month < 10 ? "0" : "")\(month)-\(date < 10 ? "0" : "")\(date)"
    }

    private static func number(_ digits: ArraySlice<UInt8>) -> Int? {
        var value = 0
        for digit in digits {
            guard digit >= 48, digit <= 57 else { return nil }
            value = value * 10 + Int(digit - 48)
        }
        return value
    }

    static func length(_ month: Int, of year: Int) -> Int {
        if month == 2 { return year % 4 == 0 && (year % 100 != 0 || year % 400 == 0) ? 29 : 28 }
        return [4, 6, 9, 11].contains(month) ? 30 : 31
    }
}

// MARK: - Input and output

/// One end of a booking as it was printed: every part may be missing.
nonisolated struct ShapeMoment: Codable, Equatable, Sendable {
    var date: String?
    var time: String?
    var zone: String?
}

nonisolated struct ShapePlace: Codable, Equatable, Sendable {
    var name: String?
    var city: String?
}

nonisolated struct ShapeTrip: Codable, Equatable, Sendable {
    var id: String
    var start: String
    var end: String
    var places: [String]?
}

nonisolated struct ShapeInput: Codable, Equatable, Sendable {
    /// A `ShapeType` word; anything else is read as `other`.
    var type: String
    var title: String?
    var start: ShapeMoment?
    var end: ShapeMoment?
    var place: ShapePlace?
    /// Where transport arrives.
    var endPlace: ShapePlace?
    var trips: [ShapeTrip]?
}

nonisolated enum ShapeType: String, CaseIterable, Sendable {
    case flight, train, coach, ferry, hotel, carHire, concert, theatre, sport, cinema, restaurant, appointment, delivery, other

    var isTransport: Bool { self == .flight || self == .train || self == .coach || self == .ferry }
    var isStay: Bool { self == .hotel || self == .carHire }
}

nonisolated struct ShapeChoice: Codable, Equatable, Sendable {
    /// joinTrip, newTrip or event.
    var kind: String
    var tripId: String?
}

/// The calendar entry the item would make. Nothing missing is filled in: `endKnown` says whether an end was printed.
nonisolated struct ShapeCalendar: Codable, Equatable, Sendable {
    var title: String?
    var startDate: String
    var startTime: String?
    var startZone: String?
    var endDate: String?
    var endTime: String?
    var endZone: String?
    var place: String?
    var allDay: Bool
    var endKnown: Bool
}

nonisolated struct ShapeResult: Codable, Equatable, Sendable {
    /// joinTrip, newTrip, event or ask.
    var decision: String
    var tripId: String?
    var reason: String
    /// Ranked, best first; only for `ask`.
    var choices: [ShapeChoice]?
    var calendar: ShapeCalendar?
    /// What was wrong with the input and therefore left out, in the order it was read.
    var problems: [String]
}

// MARK: - The rules

nonisolated enum BookingShape {
    /// Multi-day means different local days and more than this many minutes.
    static let multiDayMinutes = 720
    /// An end further than this from the start is a misreading.
    static let maxSpanDays = 366
    static let maxTitle = 200
    /// At most this many trips are offered in one question.
    static let maxTripChoices = 3
    static let maxTrips = 500

    static func classify(_ input: ShapeInput) -> ShapeResult {
        let type = ShapeType(rawValue: input.type) ?? .other
        var problems: [String] = []
        let item = read(input, problems: &problems)
        let itemPlaces = placeWords([input.place, input.endPlace])
        let trips = readTrips(input.trips ?? [], itemPlaces: itemPlaces, problems: &problems)

        guard let item else {
            var choices = joins(trips.filter(\.matches))
            let tripFirst = type.isTransport || type.isStay
            choices += (tripFirst ? ["newTrip", "event"] : ["event", "newTrip"]).map { ShapeChoice(kind: $0) }
            return ShapeResult(decision: "ask", reason: "noDate", choices: choices, problems: problems)
        }
        let calendar = calendarEntry(input, item)
        func answer(_ decision: String, _ reason: String, tripId: String? = nil) -> ShapeResult {
            ShapeResult(decision: decision, tripId: tripId, reason: reason, calendar: calendar, problems: problems)
        }
        func ask(_ reason: String, _ choices: [ShapeChoice]) -> ShapeResult {
            ShapeResult(decision: "ask", reason: reason, choices: choices, calendar: calendar, problems: problems)
        }

        let multiDay = isMultiDay(item, type)
        let fallback = ShapeChoice(kind: multiDay || type.isTransport ? "newTrip" : "event")
        let first = min(item.startDay, item.endDay ?? item.startDay)
        let last = max(item.startDay, item.endDay ?? item.startDay)
        // A delivery goes to an address, so it belongs to a trip only when the place says so.
        let possible = type == .delivery ? trips.filter(\.matches) : trips

        var covering = possible.filter { $0.start <= first && $0.end >= last }
        if covering.contains(where: \.matches) { covering = covering.filter(\.matches) }
        if covering.count > 1 { return ask("severalTripsFit", joins(covering) + [fallback]) }
        if let trip = covering.first {
            if !trip.matches && trip.hasPlaces && !itemPlaces.isEmpty {
                return ask("placeDiffers", [ShapeChoice(kind: "joinTrip", tripId: trip.id), fallback])
            }
            return answer("joinTrip", trip.matches ? "daysAndPlace" : "daysCover", tripId: trip.id)
        }

        // Partly inside a trip's days, or the day before or after a trip to the same place.
        let near = possible.filter { trip in
            let overlaps = first <= trip.end && last >= trip.start
            let adjacent = first == trip.end + 1 || last == trip.start - 1
            return overlaps || (adjacent && trip.matches)
        }
        if !near.isEmpty { return ask("nearTrip", joins(near) + [fallback]) }

        let tripOrEvent = [ShapeChoice(kind: "newTrip"), ShapeChoice(kind: "event")]
        if type.isStay && item.endDay == nil { return ask("noEndDate", tripOrEvent) }
        if type.isTransport { return ask("oneWayTravel", tripOrEvent) }
        if multiDay { return answer("newTrip", "multiDay") }
        return answer("event", type == .delivery ? "delivery" : "shortItem")
    }

    // MARK: Reading

    private struct Item {
        var startDay: Int
        var startMinute: Int?
        var startZone: String?
        var endDay: Int?
        var endMinute: Int?
        var endZone: String?
    }

    /// The dates and times that can be believed; nil with no usable start date.
    private static func read(_ input: ShapeInput, problems: inout [String]) -> Item? {
        func part(_ text: String?, _ problem: String, _ parse: (String) -> Int?) -> Int? {
            guard let text else { return nil }
            let value = parse(text)
            if value == nil { problems.append(problem) }
            return value
        }
        func zone(_ text: String?, _ problem: String) -> String? {
            guard let text else { return nil }
            if isZone(text) { return text }
            problems.append(problem)
            return nil
        }
        let startDay = part(input.start?.date, "badStartDate", CivilDate.day)
        let startMinute = part(input.start?.time, "badStartTime", CivilDate.minutes)
        let startZone = zone(input.start?.zone, "badStartZone")
        var endDay = part(input.end?.date, "badEndDate", CivilDate.day)
        var endMinute = part(input.end?.time, "badEndTime", CivilDate.minutes)
        let endZone = zone(input.end?.zone, "badEndZone")
        guard let startDay else { return nil }
        // A printed end time with no end date is that day, or the next morning when it is earlier than the start.
        if input.end?.date == nil, let end = endMinute {
            if let start = startMinute {
                endDay = end < start ? startDay + 1 : startDay
            } else {
                endMinute = nil
            }
        }
        if endDay == nil { endMinute = nil }
        var item = Item(startDay: startDay, startMinute: startMinute, startZone: startZone, endDay: endDay,
                        endMinute: endMinute, endZone: endZone)
        if let day = endDay {
            if abs(day - startDay) > maxSpanDays {
                problems.append("spanTooLong")
                item.endDay = nil
                item.endMinute = nil
            } else if endsBeforeStart(item) {
                problems.append("endBeforeStart")
                item.endDay = nil
                item.endMinute = nil
            }
        }
        return item
    }

    /// With both zones the instants decide (a flight across the date line lands on an earlier date); else the clock does.
    private static func endsBeforeStart(_ item: Item) -> Bool {
        guard let endDay = item.endDay else { return false }
        if let start = item.startMinute, let end = item.endMinute { return minutesBetween(item, start, endDay, end) < 0 }
        return endDay < item.startDay
    }

    /// The time from start to end: between instants when both ends name a zone, else on the printed clock.
    private static func minutesBetween(_ item: Item, _ start: Int, _ endDay: Int, _ end: Int) -> Int {
        let from = item.startDay * 1440 + start, to = endDay * 1440 + end
        guard let startZone = item.startZone.flatMap(TimeZone.init(identifier:)),
              let endZone = item.endZone.flatMap(TimeZone.init(identifier:)) else { return to - from }
        return (instant(to * 60, endZone) - instant(from * 60, startZone)) / 60
    }

    /// The instant of a local time (both in seconds): the earlier one when the clocks repeat it, and one hour later on
    /// the clock when they skip it.
    static func instant(_ local: Int, _ zone: TimeZone) -> Int {
        func offset(_ at: Int) -> Int { zone.secondsFromGMT(for: Date(timeIntervalSince1970: TimeInterval(at))) }
        let before = offset(local - 86_400), after = offset(local + 86_400)
        let valid = [local - before, local - after].filter { offset($0) == local - $0 }
        return valid.min() ?? local - before
    }

    /// An IANA name the system knows ("Area/Place", or "UTC"): no offsets or abbreviations.
    static func isZone(_ text: String) -> Bool {
        if text == "UTC" { return true }
        let parts = text.split(separator: "/", omittingEmptySubsequences: false)
        let shaped = parts.count > 1 && text.utf8.count <= 64 && parts.allSatisfy { part in
            guard let head = part.utf8.first, head >= 65, head <= 90 else { return false }
            return part.utf8.allSatisfy { isAsciiWord($0) }
        }
        return shaped && TimeZone(identifier: text) != nil
    }

    private static func isAsciiWord(_ byte: UInt8) -> Bool {
        (65...90).contains(byte) || (97...122).contains(byte) || (48...57).contains(byte)
            || byte == 95 || byte == 43 || byte == 45
    }

    private static func isMultiDay(_ item: Item, _ type: ShapeType) -> Bool {
        guard let endDay = item.endDay, endDay != item.startDay else { return false }
        if let start = item.startMinute, let end = item.endMinute {
            return minutesBetween(item, start, endDay, end) > multiDayMinutes
        }
        // Without both times the length isn't known. Two midnights apart is surely long enough; one is for a hotel or a
        // hire car, and for whole days that aren't travel (an overnight journey alone is not a trip).
        if abs(endDay - item.startDay) > 1 || type.isStay { return true }
        return item.startMinute == nil && item.endMinute == nil && !type.isTransport
    }

    // MARK: Trips and places

    private struct Trip {
        var id: String
        var start: Int
        var end: Int
        var matches: Bool
        var hasPlaces: Bool
    }

    /// The usable trips, best first: the right place, then the shortest, the earliest, the id.
    private static func readTrips(_ trips: [ShapeTrip], itemPlaces: [String], problems: inout [String]) -> [Trip] {
        var read: [Trip] = []
        var seen: Set<String> = []
        var bad = false
        for trip in trips.prefix(maxTrips) {
            guard let start = CivilDate.day(trip.start), let end = CivilDate.day(trip.end), end >= start,
                  !trip.id.isEmpty else {
                bad = true
                continue
            }
            // Each trip once, the first as given.
            if !seen.insert(trip.id).inserted { continue }
            let places = (trip.places ?? []).map { words($0) }.filter { !$0.isEmpty }
            let matches = places.contains { place in itemPlaces.contains { samePlace($0, place) } }
            read.append(Trip(id: trip.id, start: start, end: end, matches: matches, hasPlaces: !places.isEmpty))
        }
        if bad { problems.append("badTrip") }
        return read.sorted { a, b in
            if a.matches != b.matches { return a.matches }
            if a.end - a.start != b.end - b.start { return a.end - a.start < b.end - b.start }
            if a.start != b.start { return a.start < b.start }
            return a.id.utf8.lexicographicallyPrecedes(b.id.utf8)
        }
    }

    private static func joins(_ trips: [Trip]) -> [ShapeChoice] {
        trips.prefix(maxTripChoices).map { ShapeChoice(kind: "joinTrip", tripId: $0.id) }
    }

    private static func placeWords(_ places: [ShapePlace?]) -> [String] {
        places.flatMap { [$0?.name, $0?.city] }.compactMap { $0 }.map { words($0) }.filter { !$0.isEmpty }
    }

    /// Lower case with no accents, runs of anything but letters and digits as one space.
    static func words(_ text: String, limit: Int = maxTitle) -> String {
        var out = ""
        var gap = false
        let head = String(String.UnicodeScalarView(text.unicodeScalars.prefix(limit)))
        for scalar in head.decomposedStringWithCanonicalMapping.lowercased().unicodeScalars {
            switch scalar.properties.generalCategory {
            case .nonspacingMark, .spacingMark, .enclosingMark:
                continue
            case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter,
                 .decimalNumber, .letterNumber, .otherNumber:
                if gap && !out.isEmpty { out.append(" ") }
                gap = false
                // Only some languages' lower-casing writes a final sigma: one form, so the three agree.
                out.unicodeScalars.append(scalar == "ς" ? "σ" : scalar)
            default:
                gap = true
            }
        }
        return out
    }

    /// The same words, or one name holding the other as whole words ("Paris" and "Paris Gare du Nord").
    private static func samePlace(_ a: String, _ b: String) -> Bool {
        if a == b { return true }
        let (short, long) = a.unicodeScalars.count <= b.unicodeScalars.count ? (a, b) : (b, a)
        // Literal, so a name is found by its characters as written, as Kotlin and TypeScript find it.
        return short.unicodeScalars.count >= 3 && " \(long) ".range(of: " \(short) ", options: .literal) != nil
    }

    // MARK: Calendar entry

    private static func calendarEntry(_ input: ShapeInput, _ item: Item) -> ShapeCalendar {
        let name = clean(input.place?.name), city = clean(input.place?.city)
        let place: String?
        if let name, let city, !samePlace(words(name), words(city)) {
            place = "\(name), \(city)"
        } else {
            place = name ?? city
        }
        func clock(_ minute: Int?) -> String? {
            minute.map { "\($0 / 600)\($0 / 60 % 10):\($0 % 60 / 10)\($0 % 10)" }
        }
        let allDay = item.startMinute == nil
        return ShapeCalendar(
            title: clean(input.title), startDate: CivilDate.text(item.startDay), startTime: clock(item.startMinute),
            startZone: item.startZone, endDate: item.endDay.map(CivilDate.text),
            endTime: allDay ? nil : clock(item.endMinute), endZone: item.endZone, place: place, allDay: allDay,
            endKnown: item.endDay != nil && (allDay || item.endMinute != nil)
        )
    }

    /// Text for a calendar field: no control or direction-override characters, single spaces, at most `limit`.
    static func clean(_ text: String?, limit: Int = maxTitle) -> String? {
        guard let text else { return nil }
        var out = String.UnicodeScalarView()
        var gap = false
        var count = 0
        for scalar in text.unicodeScalars {
            let v = scalar.value
            if v <= 0x20 || (0x7F...0xA0).contains(v) || (0x2028...0x202E).contains(v) || (0x2066...0x2069).contains(v) {
                gap = true
                continue
            }
            if gap && !out.isEmpty {
                if count + 1 >= limit { break }
                out.append(" ")
                count += 1
            }
            gap = false
            out.append(scalar)
            count += 1
            if count >= limit { break }
        }
        return out.isEmpty ? nil : String(out)
    }
}
