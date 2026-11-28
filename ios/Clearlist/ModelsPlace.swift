//
//  ModelsPlace.swift
//  Clearlist
//
//  Places and date ranges on a list's event (holiday plan M4,
//  docs/plans/designs/M4-places-weather.md §1.1-§1.2): the Place value, the
//  list's structured place (flat optional SwiftData fields, so CloudKit gets
//  an additive change) and the event's end, with the rules every reader uses:
//  a place counts only while `eventPlace` is its name, and an end only when it
//  isn't before the start (nor more than 366 days after it).
//

import Foundation

/// A place on a list (and, from M5, an item): Apple Maps' name, address, coordinates, place ID and IANA zone.
/// Android: `core/model` `Place`, the same fields (`appleMapsId`, `timeZoneId`).
nonisolated struct Place: Codable, Equatable, Hashable, Sendable {
    var name: String
    var address: String?
    var latitude: Double
    var longitude: Double
    var appleMapsID: String?
    var timeZoneID: String?

    init(name: String, address: String? = nil, latitude: Double, longitude: Double,
         appleMapsID: String? = nil, timeZoneID: String? = nil) {
        self.name = name
        self.address = address
        self.latitude = latitude
        self.longitude = longitude
        self.appleMapsID = appleMapsID
        self.timeZoneID = timeZoneID
    }

    /// The zone to read local dates in: the place's, when the system knows it, else the device's.
    var timeZone: TimeZone { timeZoneID.flatMap(TimeZone.init(identifier:)) ?? .current }
}

extension Place {
    /// A `grocery_lists` row's place (`place_*`, 20261107140000), unbounded: nil
    /// unless its name and both coordinates are present (the table's
    /// `grocery_lists_place_complete` CHECK holds them together).
    init?(_ remote: RemoteList) {
        guard let name = remote.placeName, let latitude = remote.placeLat, let longitude = remote.placeLng else { return nil }
        self.init(name: name, address: remote.placeAddress, latitude: latitude, longitude: longitude,
                  appleMapsID: remote.placeMapsID, timeZoneID: remote.placeTz)
    }

    /// A place from six flat optionals (a `list_items` row's `place_*`, M5), unbounded: nil unless the
    /// name and both coordinates are present (`list_items_place_complete`).
    static func complete(name: String?, address: String?, latitude: Double?, longitude: Double?,
                         appleMapsID: String?, timeZoneID: String?) -> Place? {
        guard let name, let latitude, let longitude else { return nil }
        return Place(name: name, address: address, latitude: latitude, longitude: longitude,
                     appleMapsID: appleMapsID, timeZoneID: timeZoneID)
    }

    /// The six `place_*` columns, with an explicit null for each missing optional
    /// (they always travel together: SYNC_SPEC §5.2).
    nonisolated var columns: [String: Any] {
        ["place_name": name,
         "place_lat": latitude,
         "place_lng": longitude,
         "place_address": address.map { $0 as Any } ?? NSNull(),
         "place_maps_id": appleMapsID.map { $0 as Any } ?? NSNull(),
         "place_tz": timeZoneID.map { $0 as Any } ?? NSNull()]
    }

    /// The six `place_*` columns all null: a cleared place.
    nonisolated static var clearedColumns: [String: Any] {
        ["place_name": NSNull(), "place_lat": NSNull(), "place_lng": NSNull(),
         "place_address": NSNull(), "place_maps_id": NSNull(), "place_tz": NSNull()]
    }
}

/// The six flat `place_*` fields a list and a plan item both store.
protocol PlaceFields: AnyObject {
    var placeName: String? { get set }
    var placeAddress: String? { get set }
    var placeLatitude: Double? { get set }
    var placeLongitude: Double? { get set }
    var placeMapsID: String? { get set }
    var placeTimeZoneID: String? { get set }
}

extension PlaceFields {
    /// The stored place (raw), nil unless name and both coordinates are set. The setter writes only what changes;
    /// nil clears all six fields.
    var place: Place? {
        get {
            Place.complete(name: placeName, address: placeAddress, latitude: placeLatitude, longitude: placeLongitude,
                           appleMapsID: placeMapsID, timeZoneID: placeTimeZoneID)
        }
        set {
            if placeName != newValue?.name { placeName = newValue?.name }
            if placeAddress != newValue?.address { placeAddress = newValue?.address }
            if placeLatitude != newValue?.latitude { placeLatitude = newValue?.latitude }
            if placeLongitude != newValue?.longitude { placeLongitude = newValue?.longitude }
            if placeMapsID != newValue?.appleMapsID { placeMapsID = newValue?.appleMapsID }
            if placeTimeZoneID != newValue?.timeZoneID { placeTimeZoneID = newValue?.timeZoneID }
        }
    }
}

extension ClearList: PlaceFields {
    /// The place the app uses: bounded, and only while `eventPlace` still names it (an older build may have
    /// edited or cleared the text, which leaves stale place fields behind). The comparison is by Unicode
    /// scalar, as the server's trigger compares text (`IS DISTINCT FROM`): no trimming, case folding or
    /// normalisation.
    var effectivePlace: Place? {
        guard let place = ServerBounds.place(place), Self.sameText(eventPlace, place.name) else { return nil }
        return place
    }

    /// Equal Unicode scalar by scalar (Postgres text equality), unlike `==`, which treats
    /// canonically equivalent strings as equal. Two nils are the same.
    nonisolated static func sameText(_ a: String?, _ b: String?) -> Bool {
        guard let a, let b else { return a == nil && b == nil }
        return a.unicodeScalars.elementsEqual(b.unicodeScalars)
    }

    /// The event's end when it counts: not before the start, nor more than 366 days after it (`ServerBounds.eventEnd`).
    var effectiveEventEnd: Date? { ServerBounds.eventEnd(eventEndDate, start: eventDate) }
}

/// A list event's date range: which lists are trips, the end's default and the local days it covers.
/// Android: `core/features-logic` `EventDetails.kt` (`EventRange`).
nonisolated enum EventRange {
    /// Packing lists and the Holiday, Travel and Camping kinds (ViewsComponentsListKinds.swift:64-71); M5 adds trips.
    @MainActor static func isTripLike(_ list: ClearList) -> Bool {
        list.listType == .packing || ["holiday", "travel", "camping"].contains(ListKind.matching(emoji: list.emoji)?.id)
    }

    /// A trip's end defaults to 7 days after its start (the same time of day, in `calendar`), anything else to 3 hours.
    static func defaultEnd(start: Date, tripLike: Bool, calendar: Calendar = .current) -> Date {
        guard tripLike else { return start.addingTimeInterval(3 * 3600) }
        return calendar.date(byAdding: .day, value: 7, to: start) ?? start.addingTimeInterval(7 * 86_400)
    }

    /// Local dates "yyyy-MM-dd" from start to end (inclusive) in `timeZone`, at most `limit`. Without an end, or
    /// with one before the start, it's the start's day alone.
    static func days(start: Date, end: Date?, in timeZone: TimeZone, limit: Int = 31) -> [String] {
        let calendar = gregorian(timeZone)
        let first = calendar.dateComponents([.year, .month, .day], from: start)
        let last = calendar.dateComponents([.year, .month, .day], from: max(end ?? start, start))
        return localDays(from: first, through: last, calendar: calendar, limit: limit)
    }

    /// `date`'s local day in `timeZone`, "yyyy-MM-dd".
    static func localDate(_ date: Date, in timeZone: TimeZone) -> String {
        dayString(gregorian(timeZone).dateComponents([.year, .month, .day], from: date))
    }

    /// The days from `first` through `last` (calendar dates), at most `limit`.
    static func localDays(from first: DateComponents, through last: DateComponents, calendar: Calendar, limit: Int) -> [String] {
        guard limit > 0, let lastKey = dayKey(last),
              var day = calendar.date(from: DateComponents(year: first.year, month: first.month, day: first.day, hour: 12))
        else { return [] }
        var result: [String] = []
        while result.count < limit {
            let components = calendar.dateComponents([.year, .month, .day], from: day)
            guard let key = dayKey(components), key <= lastKey else { break }
            result.append(dayString(components))
            guard let next = calendar.date(byAdding: .day, value: 1, to: day) else { break }
            day = next
        }
        return result
    }

    /// A Gregorian calendar in `timeZone`.
    static func gregorian(_ timeZone: TimeZone) -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        return calendar
    }

    /// "yyyy-MM-dd" for a day's components (ASCII digits, whatever the locale).
    static func dayString(_ components: DateComponents) -> String {
        String(format: "%04d-%02d-%02d", components.year ?? 0, components.month ?? 0, components.day ?? 0)
    }

    private static func dayKey(_ components: DateComponents) -> Int? {
        guard let year = components.year, let month = components.month, let day = components.day else { return nil }
        return year * 10_000 + month * 100 + day
    }
}
