//
//  UtilitiesBookingImport.swift
//  Clearlist
//
//  Import bookings with AI (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.8-1.10): the pure
//  logic that turns the server's booking entries into plan drafts for a trip. No models, no UI, no network: it
//  takes value snapshots of the trip (nodes, plans), the resolved places and the person's access, and answers with
//  drafts, proposals (trip dates, new stops) and each draft's target stop and day. The screens (T6) and the writes
//  (`TripPlanEdits.addImported`) use it; imported plans never re-flow the person's other plans (D10).
//  Android: `core/features-logic` `BookingImport.kt` and `BookingText.kt`, which must give the same answers on the
//  shared vectors (ClearlistTests/BookingVectors.json).
//

import Foundation

// MARK: - Reply types

nonisolated enum BookingKind: String, Codable, CaseIterable, Sendable {
    case flight, train, bus, ferry, hotel, car, event, restaurant, other

    var isTransport: Bool { self == .flight || self == .train || self == .bus || self == .ferry }
}

/// A place as the model read it (all text, none of it resolved yet).
nonisolated struct BookingPlace: Codable, Equatable, Sendable {
    var name: String?
    var address: String?
    var city: String?
    var country: String?
    var code: String?
    var timeZone: String?

    init(name: String? = nil, address: String? = nil, city: String? = nil, country: String? = nil, code: String? = nil,
         timeZone: String? = nil) {
        self.name = name
        self.address = address
        self.city = city
        self.country = country
        self.code = code
        self.timeZone = timeZone
    }

    private enum CodingKeys: String, CodingKey { case name, address, city, country, code, timeZone }

    /// Field by field, as `BookingEntry` reads its own: a missing or wrong-typed field is nil and the others stay
    /// (Android's `BookingEntry.fromJson` reads the same way). Only a place that isn't an object fails.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        name = try? c.decodeIfPresent(String.self, forKey: .name)
        address = try? c.decodeIfPresent(String.self, forKey: .address)
        city = try? c.decodeIfPresent(String.self, forKey: .city)
        country = try? c.decodeIfPresent(String.self, forKey: .country)
        code = try? c.decodeIfPresent(String.self, forKey: .code)
        timeZone = try? c.decodeIfPresent(String.self, forKey: .timeZone)
    }
}

/// Where and when a booking starts or ends: local `yyyy-MM-dd` and `HH:mm`, exactly as printed.
nonisolated struct BookingEndpoint: Codable, Equatable, Sendable {
    var date: String?
    var time: String?
    var place: BookingPlace?

    init(date: String? = nil, time: String? = nil, place: BookingPlace? = nil) {
        self.date = date
        self.time = time
        self.place = place
    }

    private enum CodingKeys: String, CodingKey { case date, time, place }

    /// Field by field: a wrong-typed `date`, `time` or `place` is nil and the others stay, so one bad field in the
    /// place no longer drops the endpoint's date and time. Only an endpoint that isn't an object fails.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        date = try? c.decodeIfPresent(String.self, forKey: .date)
        time = try? c.decodeIfPresent(String.self, forKey: .time)
        place = try? c.decodeIfPresent(BookingPlace.self, forKey: .place)
    }
}

/// One thing the traveller will be at (the reply's `booking.entries[i]`). Decodes leniently: an unknown `kind` is
/// `other`, any missing optional is nil; a missing `title` fails (the reply type skips that entry).
nonisolated struct BookingEntry: Codable, Equatable, Sendable {
    var kind: BookingKind
    var title: String
    var number: String?
    var reference: String?
    var start: BookingEndpoint?
    var end: BookingEndpoint?
    var costMinor: Int?
    var currency: String?
    var details: String?

    init(kind: BookingKind, title: String, number: String? = nil, reference: String? = nil, start: BookingEndpoint? = nil,
         end: BookingEndpoint? = nil, costMinor: Int? = nil, currency: String? = nil, details: String? = nil) {
        self.kind = kind
        self.title = title
        self.number = number
        self.reference = reference
        self.start = start
        self.end = end
        self.costMinor = costMinor
        self.currency = currency
        self.details = details
    }

    private enum Keys: String, CodingKey { case kind, title, number, reference, start, end, costMinor, currency, details }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: Keys.self)
        kind = (try? c.decodeIfPresent(String.self, forKey: .kind)).flatMap { BookingKind(rawValue: $0.lowercased()) } ?? .other
        title = try c.decode(String.self, forKey: .title)
        number = try? c.decodeIfPresent(String.self, forKey: .number)
        reference = try? c.decodeIfPresent(String.self, forKey: .reference)
        start = try? c.decodeIfPresent(BookingEndpoint.self, forKey: .start)
        end = try? c.decodeIfPresent(BookingEndpoint.self, forKey: .end)
        costMinor = try? c.decodeIfPresent(Int.self, forKey: .costMinor)
        currency = try? c.decodeIfPresent(String.self, forKey: .currency)
        details = try? c.decodeIfPresent(String.self, forKey: .details)
    }

    /// The entry with the server's bounds applied again (§1.6, through `ServerBounds.text`): trimmed text cut to its
    /// limit (empty is nil), codes `[A-Z0-9]{2,5}`, zones kept only when valid, real dates and `HH:MM` times (a time
    /// without a date is dropped), a cost only with both parts. Nil when no title, number or place name is left.
    /// Idempotent.
    func bounded() -> BookingEntry? {
        func clean(_ value: String?, _ limit: Int) -> String? {
            guard let value else { return nil }
            let cut = ServerBounds.text(value.trimmingCharacters(in: .whitespacesAndNewlines), limit: limit)
                .trimmingCharacters(in: .whitespacesAndNewlines)
            return cut.isEmpty ? nil : cut
        }
        func place(_ p: BookingPlace?) -> BookingPlace? {
            guard let p else { return nil }
            var name = clean(p.name, 200)
            let city = clean(p.city, 100)
            if name == nil, city == nil { return nil }
            if name == nil { name = city }
            return BookingPlace(name: name, address: clean(p.address, 500), city: city, country: clean(p.country, 100),
                                code: BookingText.code(p.code),
                                timeZone: ServerBounds.timeZoneID(p.timeZone).flatMap { TimeZone(identifier: $0) != nil ? $0 : nil })
        }
        func endpoint(_ e: BookingEndpoint?) -> BookingEndpoint? {
            guard let e else { return nil }
            let date = e.date.flatMap { TripTime.parseDay($0) != nil ? $0 : nil }
            let time = date == nil ? nil : e.time.flatMap { BookingText.minute($0) != nil ? $0 : nil }
            let p = place(e.place)
            return date == nil && time == nil && p == nil ? nil : BookingEndpoint(date: date, time: time, place: p)
        }
        let start = endpoint(start)
        let end = endpoint(end)
        let number = clean(number, 20)
        guard let title = clean(title, 200) ?? number ?? start?.place?.name ?? end?.place?.name else { return nil }
        let cost = ServerBounds.cost(costMinor, currency)
        return BookingEntry(kind: kind, title: title, number: number, reference: ServerBounds.bookingRef(reference),
                            start: start, end: end, costMinor: cost?.minor, currency: cost?.currency,
                            details: clean(details, 300))
    }
}

// MARK: - The trip, as values

/// A trip node (the root, a stop or a sub-stop) reduced to what placement reads. The first node with no `parent`
/// is the root; `order` is its position in `TripTree.tree` (the root first). `zoneID` is the node's own zone
/// (`TripTree.ownZone`): nil inherits the parent's, up to the device's.
nonisolated struct BookingNode: Equatable, Sendable {
    var id: String
    var parent: String?
    var name: String
    var zoneID: String?
    var firstDay: String?
    var lastDay: String?
    var latitude: Double?
    var longitude: Double?
    var order: Int

    init(id: String, parent: String? = nil, name: String, zoneID: String? = nil, firstDay: String? = nil,
         lastDay: String? = nil, latitude: Double? = nil, longitude: Double? = nil, order: Int = 0) {
        self.id = id
        self.parent = parent
        self.name = name
        self.zoneID = zoneID
        self.firstDay = firstDay
        self.lastDay = lastDay
        self.latitude = latitude
        self.longitude = longitude
        self.order = order
    }
}

/// A live plan of the trip, for the duplicate check.
nonisolated struct BookingExistingPlan: Equatable, Sendable {
    var name: String
    var bookingRef: String?
    /// Whole seconds since 1970; nil for an untimed plan.
    var startAt: Int?
    var dayDate: String?

    init(name: String, bookingRef: String? = nil, startAt: Int? = nil, dayDate: String? = nil) {
        self.name = name
        self.bookingRef = bookingRef
        self.startAt = startAt
        self.dayDate = dayDate
    }
}

/// Everything `BookingPlans.build` reads besides the entries.
nonisolated struct BookingContext: Sendable {
    /// The device's local date, `yyyy-MM-dd`.
    var today: String
    var deviceZone: TimeZone
    var locale: Locale
    /// `access.canEdit`: may change the trip's details (the trip-dates proposal).
    var canEdit: Bool
    /// `access.canShape`: the owner, who may add stops.
    var canShape: Bool
    var nodes: [BookingNode]
    var plans: [BookingExistingPlan]
    /// Resolved places by query (`BookingText.placeQuery`); a query that is missing didn't resolve.
    var resolved: [String: Place]

    init(today: String, deviceZone: TimeZone, locale: Locale = Locale(identifier: "en_GB"), canEdit: Bool, canShape: Bool,
         nodes: [BookingNode], plans: [BookingExistingPlan] = [], resolved: [String: Place] = [:]) {
        self.today = today
        self.deviceZone = deviceZone
        self.locale = locale
        self.canEdit = canEdit
        self.canShape = canShape
        self.nodes = nodes
        self.plans = plans
        self.resolved = resolved
    }

    /// A new trip ("Add to ▸ New Trip"): a root without dates, which the person can edit and shape.
    static func newTrip(today: String, deviceZone: TimeZone, locale: Locale = Locale(identifier: "en_GB"),
                        resolved: [String: Place] = [:]) -> BookingContext {
        BookingContext(today: today, deviceZone: deviceZone, locale: locale, canEdit: true, canShape: true,
                       nodes: [BookingNode(id: "new-trip", name: "Trip")], resolved: resolved)
    }
}

/// Which proposals are switched on (the review's toggles; all on by default).
nonisolated struct BookingAccept: Equatable, Sendable {
    var tripDates = true
    /// Indexes into `BookingBuild.stops`; nil means all of them.
    var stops: Set<Int>?

    static let all = BookingAccept()

    func accepts(stop index: Int) -> Bool { stops?.contains(index) ?? true }
}

// MARK: - Output

/// Where a draft goes.
nonisolated enum BookingTarget: Equatable, Hashable, Sendable {
    /// A stop (or the root of a trip without stops) by id.
    case node(String)
    /// The accepted new stop at this index of `BookingBuild.stops`.
    case newStop(Int)
    /// The trip itself: "Trip · not in a stop".
    case notInStop

    /// The vectors' spelling: the node id, `new:<i>`, or `not-in-stop`.
    var text: String {
        switch self {
        case .node(let id): return id
        case .newStop(let index): return "new:\(index)"
        case .notInStop: return "not-in-stop"
        }
    }
}

nonisolated enum BookingRole: String, CaseIterable, Sendable {
    case depart, arrive, checkIn, checkOut, pickUp, dropOff, single

    /// Sort order of drafts that start at the same moment of the same entry.
    var order: Int {
        switch self {
        case .depart: return 0
        case .arrive: return 1
        case .checkIn: return 2
        case .pickUp: return 3
        case .single: return 4
        case .checkOut: return 5
        case .dropOff: return 6
        }
    }

    /// Arrivals and starts go to the stop that starts latest among equals; departures and ends to the earliest.
    var prefersLatestStop: Bool { self == .arrive || self == .checkIn || self == .pickUp || self == .single }
}

nonisolated struct BookingFlags: Equatable, Sendable {
    /// A plan of the trip already matches (§1.10): the draft starts excluded.
    var duplicate = false
    /// The endpoint's zone wasn't known, so its clock time was read in the stop's zone (or the device's).
    var zoneGuessed = false
    /// F8 §2 (docs/plans/designs/F8-suggestions-you-can-trust.md): a hotel whose place is near another stop than the
    /// one its dates put it in (or near a stop while in none): that stop, for the row to point out and move to.
    var nearStop: BookingTarget?
}

/// A plan to add. Names and notes are data literals (English, synced); times are whole seconds since 1970.
nonisolated struct BookingDraft: Equatable, Identifiable, Sendable {
    /// `"<entry index>-<role>"`: stable across rebuilds, so the review's overrides survive a toggle.
    var key: String
    var entryIndex: Int
    var kind: BookingKind
    var role: BookingRole
    var name: String
    var start: Int?
    var end: Int?
    var dayDate: String?
    /// The endpoint's printed date and minute of day, kept to recompute the day when the target changes.
    var date: String?
    var minute: Int?
    /// The zone `start` was read in was known (resolved or the server's), not guessed.
    var zoneKnown: Bool
    /// The target's zone: what the review shows times in.
    var zoneID: String
    var place: Place?
    /// The extracted place's name for display when it didn't resolve (no coordinates, so no `place`).
    var placeLabel: String?
    /// The query that didn't resolve (also the notes' first line, `📍 <query>`).
    var placeQuery: String?
    var bookingRef: String?
    var costMinor: Int?
    var currency: String?
    var notes: String?
    var travelModeToNext: String?
    var target: BookingTarget
    var included: Bool
    var flags: BookingFlags

    var id: String { key }
}

nonisolated struct BookingTripDates: Equatable, Sendable {
    var firstDay: String
    var lastDay: String
    var placeQuery: String?
    var place: Place?
    /// The city the dates are in, for the toggle's text and a new trip's name.
    var city: String?
}

nonisolated struct BookingStopProposal: Equatable, Sendable {
    var name: String
    var placeQuery: String?
    var place: Place?
    var firstDay: String
    var lastDay: String
}

/// A stop the review's "Stop" picker offers.
nonisolated struct BookingChoice: Equatable, Sendable {
    var target: BookingTarget
    var name: String
    var zoneID: String
    var firstDay: String?
    var lastDay: String?
}

nonisolated struct BookingBuild: Equatable, Sendable {
    var tripDates: BookingTripDates?
    var stops: [BookingStopProposal]
    /// In sort order; the screens' row index is the index here.
    var drafts: [BookingDraft]
    var choices: [BookingChoice]
}

// MARK: - Text helpers

nonisolated enum BookingText {
    static let transportWords: [BookingKind: String] = [.flight: "Flight", .train: "Train", .bus: "Bus", .ferry: "Ferry"]

    /// An uppercased `[A-Z0-9]{2,5}` code, else nil.
    static func code(_ value: String?) -> String? {
        guard let value else { return nil }
        let upper = value.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        let scalars = Array(upper.unicodeScalars)
        guard (2...5).contains(scalars.count),
              scalars.allSatisfy({ ("A"..."Z").contains($0) || ("0"..."9").contains($0) }) else { return nil }
        return upper
    }

    /// Minutes since midnight of `HH:MM` (24 hour, ASCII), else nil.
    static func minute(_ time: String?) -> Int? {
        guard let time else { return nil }
        let s = Array(time.unicodeScalars)
        guard s.count == 5, s[2] == ":" else { return nil }
        func digit(_ i: Int) -> Int? { ("0"..."9").contains(s[i]) ? Int(s[i].value) - 48 : nil }
        guard let h1 = digit(0), let h2 = digit(1), let m1 = digit(3), let m2 = digit(4) else { return nil }
        let hour = h1 * 10 + h2, minute = m1 * 10 + m2
        return hour < 24 && minute < 60 ? hour * 60 + minute : nil
    }

    /// What the place lookup is asked (§1.8): a flight with a `code` asks `"<code> airport"`; otherwise the parts
    /// `[name, address ?? city, address == nil ? country : nil]`, dropping empty parts and any part the name already
    /// contains (case-insensitive), joined with ", ", cut to 100 scalars at a character boundary. Nil without a place.
    static func placeQuery(_ place: BookingPlace?, kind: BookingKind) -> String? {
        guard let place else { return nil }
        if kind == .flight, let code = place.code, !code.isEmpty { return "\(code) airport" }
        let name = place.name ?? ""
        let second = place.address ?? place.city
        let third = place.address == nil ? place.country : nil
        var parts: [String] = []
        if !name.isEmpty { parts.append(name) }
        for part in [second, third] {
            guard let part, !part.isEmpty else { continue }
            if !name.isEmpty, name.lowercased().contains(part.lowercased()) { continue }
            parts.append(part)
        }
        let query = ServerBounds.text(parts.joined(separator: ", "), limit: 100)
        return query.isEmpty ? nil : query
    }

    /// `"<city>, <country>"` (just the city without a country); nil without a city.
    static func cityQuery(_ place: BookingPlace?) -> String? {
        guard let city = place?.city, !city.isEmpty else { return nil }
        let country = place?.country ?? ""
        return ServerBounds.text(country.isEmpty ? city : "\(city), \(country)", limit: 100)
    }

    /// The city a zone ID names (M9b §3.4): nil for IDs without "/" and for `Etc/`; else the last path component with
    /// "_" turned into spaces.
    static func zoneCity(_ zoneID: String) -> String? {
        guard zoneID.contains("/"), !zoneID.hasPrefix("Etc/") else { return nil }
        return zoneID.split(separator: "/").last.map { $0.replacingOccurrences(of: "_", with: " ") }
    }

    /// "Flight BA117 to New York", "Train to Paris", "Bus 12", "Ferry".
    static func departName(_ entry: BookingEntry) -> String {
        var parts = [transportWords[entry.kind] ?? "Trip"]
        if let number = entry.number, !number.isEmpty { parts.append(number) }
        let end = entry.end?.place
        if let to = [end?.city, end?.code, end?.name].compactMap({ $0 }).first(where: { !$0.isEmpty }) {
            parts.append("to \(to)")
        }
        return parts.joined(separator: " ")
    }

    /// "Arrive at New York JFK" (a flight with a city and a code), else the place's name, city or code.
    static func arriveName(_ entry: BookingEntry) -> String {
        let place = entry.end?.place
        var label: String?
        if entry.kind == .flight, let city = place?.city, !city.isEmpty, let code = place?.code, !code.isEmpty {
            label = "\(city) \(code)"
        } else {
            label = [place?.name, place?.city, place?.code].compactMap { $0 }.first { !$0.isEmpty }
        }
        return label.map { "Arrive at \($0)" } ?? "Arrive"
    }

    /// The row's symbol: `airplane`, `tram.fill`, `bus.fill`, `ferry.fill`, `bed.double.fill`, `car.fill`,
    /// `ticket.fill`, `fork.knife` or `calendar`.
    static func symbol(_ kind: BookingKind) -> String {
        switch kind {
        case .flight: return "airplane"
        case .train: return "tram.fill"
        case .bus: return "bus.fill"
        case .ferry: return "ferry.fill"
        case .hotel: return "bed.double.fill"
        case .car: return "car.fill"
        case .event: return "ticket.fill"
        case .restaurant: return "fork.knife"
        case .other: return "calendar"
        }
    }

    /// The "Add" button's text: "Add 3 Plans", "Add 1 Plan", "Add" (an accepted proposal alone), "Add Plans".
    static func addLabel(plans: Int, proposals: Int) -> String {
        if plans > 0 { return "Add " + String(AttributedString(localized: "^[\(plans) Plan](inflect: true)").characters) }
        return proposals > 0 ? "Add" : "Add Plans"
    }
}

// MARK: - Places

nonisolated enum BookingPlaces {
    /// At most this many lookups per import.
    static let maxQueries = 8

    /// The distinct queries to resolve, in entry order (start, then end), then the trip-dates and new-stop cities,
    /// cut to `maxQueries`. The rest stay unresolved. `context.resolved` is ignored; zones come from the server.
    static func queries(for entries: [BookingEntry], context: BookingContext) -> [String] {
        let bounded = entries.compactMap { $0.bounded() }
        var result: [String] = []
        func add(_ query: String?) {
            if let query, !result.contains(query) { result.append(query) }
        }
        for entry in bounded {
            add(BookingText.placeQuery(entry.start?.place, kind: entry.kind))
            add(BookingText.placeQuery(entry.end?.place, kind: entry.kind))
        }
        var bare = context
        bare.resolved = [:]
        let build = BookingPlans.build(entries: bounded, context: bare)
        add(build.tripDates?.placeQuery)
        for stop in build.stops { add(stop.placeQuery) }
        return Array(result.prefix(maxQueries))
    }
}

// MARK: - Mapping, placement, proposals, duplicates

nonisolated enum BookingPlans {
    /// `list_items.travel_mode_to_next` for "the trip continues somewhere else" (D6; T4a's `TravelMode.noGap`).
    static let noGap = TravelMode.noGap
    /// `TripLayout.maxDepth` and `maxLists` (M5), repeated so this file stays nonisolated.
    static let maxDepth = 3
    static let maxLists = 50
    /// A transport leg's arrival counts as a connection when the next leg leaves this soon after.
    static let connectionWindow = 24 * 3_600
    static let connectionMeters = 1_000.0
    static let eventSpanSeconds = 24 * 3_600

    // MARK: Tree

    private struct Tree {
        var nodes: [BookingNode]
        var deviceZone: TimeZone

        var root: BookingNode { nodes.first { $0.parent == nil } ?? nodes[0] }
        var leaves: [BookingNode] { nodes.filter { node in !nodes.contains { $0.parent == node.id } } }

        func node(_ id: String?) -> BookingNode? { id.flatMap { id in nodes.first { $0.id == id } } }

        func zone(of node: BookingNode) -> TimeZone {
            var current: BookingNode? = node
            for _ in 0..<BookingPlans.maxDepth {
                guard let n = current else { break }
                if let zone = n.zoneID.flatMap({ TimeZone(identifier: $0) }) { return zone }
                current = self.node(n.parent)
            }
            return deviceZone
        }

        func coordinate(of node: BookingNode) -> TravelPoint? {
            var current: BookingNode? = node
            for _ in 0..<BookingPlans.maxDepth {
                guard let n = current else { break }
                if let lat = n.latitude, let lng = n.longitude { return TravelPoint(lat: lat, lng: lng) }
                current = self.node(n.parent)
            }
            return nil
        }

        func target(of node: BookingNode) -> BookingTarget {
            if node.id.hasPrefix("new:"), let index = Int(node.id.dropFirst(4)) { return .newStop(index) }
            return .node(node.id)
        }

        /// Whether `day` is one of the node's days (its range, at most `TripTime.dayLimit`).
        func contains(_ day: String, in node: BookingNode) -> Bool {
            guard let first = node.firstDay, let a = TripTime.parseDay(first), let b = TripTime.parseDay(day) else { return false }
            let offset = TripTime.daysFromCivil(b.0, b.1, b.2) - TripTime.daysFromCivil(a.0, a.1, a.2)
            guard offset >= 0, offset < TripTime.dayLimit else { return false }
            guard let last = node.lastDay else { return offset == 0 }
            return day <= last
        }
    }

    // MARK: Endpoints

    private struct Ep {
        var date: String?
        var minute: Int?
        var place: BookingPlace?
        var query: String?
        var resolved: Place?
        /// The resolved place's zone, else the server's.
        var zone: TimeZone?
        var point: TravelPoint? { resolved.map { TravelPoint(lat: $0.latitude, lng: $0.longitude) } }
        var code: String? { place?.code }
    }

    private static func endpoint(_ e: BookingEndpoint?, fallback: BookingPlace? = nil, kind: BookingKind,
                                 context: BookingContext) -> Ep {
        let place = e?.place ?? fallback
        let query = BookingText.placeQuery(place, kind: kind)
        let resolved = query.flatMap { context.resolved[$0] }
        let zone = (resolved?.timeZoneID ?? place?.timeZone).flatMap { TimeZone(identifier: $0) }
        return Ep(date: e?.date, minute: BookingText.minute(e?.time), place: place, query: query, resolved: resolved, zone: zone)
    }

    // MARK: Placement (§1.10)

    private struct Placement {
        var target: BookingTarget
        var zone: TimeZone
        var guessed: Bool
        var dayDate: String?
        var instant: Date?
        var hadCandidate: Bool
    }

    /// Chooses where a dated endpoint goes: the stop whose zone matches, then the nearest, then by role.
    private static func place(_ ep: Ep, role: BookingRole, tree: Tree) -> Placement? {
        guard let date = ep.date else { return nil }
        let known = ep.zone
        var instant: Date? = known.flatMap { zone in ep.minute.flatMap { TripTime.instant(day: date, minute: $0, zone: zone) } }
        func day(in leaf: BookingNode) -> String {
            instant.map { TripTime.localDate($0, zone: tree.zone(of: leaf)) } ?? date
        }
        var candidates = tree.leaves.filter { tree.contains(day(in: $0), in: $0) }
        if candidates.count > 1, let known {
            let at = TripTime.epoch(instant ?? TripTime.noon(day: date, zone: known) ?? Date(timeIntervalSince1970: 0))
            let wanted = TripTime.offset(known, at: at)
            let same = candidates.filter { TripTime.offset(tree.zone(of: $0), at: at) == wanted }
            if !same.isEmpty { candidates = same }
        }
        if candidates.count > 1, let point = ep.point {
            let ranked = candidates.compactMap { leaf in tree.coordinate(of: leaf).map { (leaf, meters($0, point)) } }
            if let best = ranked.map(\.1).min() { candidates = ranked.filter { $0.1 == best }.map(\.0) }
        }
        if candidates.count > 1 {
            let firsts = candidates.compactMap(\.firstDay)
            if let pick = role.prefersLatestStop ? firsts.max() : firsts.min() {
                candidates = candidates.filter { $0.firstDay == pick }
            }
        }
        candidates.sort { ($0.order, $0.id) < ($1.order, $1.id) }
        if let leaf = candidates.first {
            let zone = tree.zone(of: leaf)
            if known == nil { instant = ep.minute.flatMap { TripTime.instant(day: date, minute: $0, zone: zone) } }
            return Placement(target: tree.target(of: leaf), zone: zone, guessed: known == nil && ep.minute != nil,
                             dayDate: instant.map { TripTime.localDate($0, zone: zone) } ?? date, instant: instant,
                             hadCandidate: true)
        }
        // Not in a stop: the trip's own days, read in the root's zone (where such plans show).
        let root = tree.root
        let zone = tree.zone(of: root)
        if known == nil { instant = ep.minute.flatMap { TripTime.instant(day: date, minute: $0, zone: zone) } }
        let local = instant.map { TripTime.localDate($0, zone: zone) } ?? date
        return Placement(target: .notInStop, zone: zone, guessed: known == nil && ep.minute != nil,
                         dayDate: tree.contains(local, in: root) ? local : nil, instant: instant, hadCandidate: false)
    }

    /// F8 §2: the stop a hotel's place is near when its dates put it elsewhere: the nearest stop within
    /// `TripStay.nearMeters` (stops within `TripStay.sameTownMeters` of it as near), unless the draft's own is among
    /// them. Nil for other kinds, a hotel without a place, or one near none.
    private static func nearStop(of draft: BookingDraft, tree: Tree) -> BookingTarget? {
        guard draft.kind == .hotel, let place = draft.place else { return nil }
        let hotel = TravelPoint(lat: place.latitude, lng: place.longitude)
        let near = tree.leaves.sorted { ($0.order, $0.id) < ($1.order, $1.id) }
            .compactMap { leaf in tree.coordinate(of: leaf).map { (target: tree.target(of: leaf), meters: meters($0, hotel)) } }
            .filter { $0.meters <= TripStay.nearMeters }
        guard let best = near.map(\.meters).min() else { return nil }
        let tied = near.filter { $0.meters <= best + TripStay.sameTownMeters }
        if tied.contains(where: { $0.target == draft.target }) { return nil }
        return tied.first?.target
    }

    // MARK: Build

    /// Maps the entries to drafts and proposals for the trip in `context` (§1.9-1.10). Entries are bounded again
    /// (`BookingEntry.bounded`); the survivors keep their order and number the drafts' `entryIndex`.
    static func build(entries rawEntries: [BookingEntry], context: BookingContext, accept: BookingAccept = .all) -> BookingBuild {
        let entries = rawEntries.compactMap { $0.bounded() }
        let baseNodes = context.nodes.isEmpty ? [BookingNode(id: "root", name: "Trip")] : context.nodes
        let base = Tree(nodes: baseNodes, deviceZone: context.deviceZone)
        let root = base.root

        // Proposals, against the trip as it is.
        var tripDates: BookingTripDates?
        if base.nodes.count == 1, root.firstDay == nil, context.canEdit {
            tripDates = proposeTripDates(entries, context: context)
        }
        var stops: [BookingStopProposal] = []
        if context.canShape, base.nodes.count > 1 || root.firstDay != nil {
            stops = proposeStops(entries, context: context, tree: base)
            stops = Array(stops.prefix(max(0, BookingPlans.maxLists - base.nodes.count)))
        }

        // The trip with the accepted proposals, which placement runs against.
        var nodes = baseNodes
        if let dates = tripDates, accept.tripDates, let index = nodes.firstIndex(where: { $0.id == root.id }) {
            nodes[index].firstDay = dates.firstDay
            nodes[index].lastDay = dates.lastDay
            if let place = dates.place {
                nodes[index].zoneID = place.timeZoneID ?? nodes[index].zoneID
                nodes[index].latitude = place.latitude
                nodes[index].longitude = place.longitude
            }
        }
        let maxOrder = nodes.map(\.order).max() ?? 0
        for (index, stop) in stops.enumerated() where accept.accepts(stop: index) {
            nodes.append(BookingNode(id: "new:\(index)", parent: root.id, name: stop.name, zoneID: stop.place?.timeZoneID,
                                     firstDay: stop.firstDay, lastDay: stop.lastDay, latitude: stop.place?.latitude,
                                     longitude: stop.place?.longitude, order: maxOrder + 1 + index))
        }
        let tree = Tree(nodes: nodes, deviceZone: context.deviceZone)

        var drafts: [BookingDraft] = []
        for (index, entry) in entries.enumerated() {
            drafts += makeDrafts(entry, index: index, tree: tree, context: context)
        }
        drafts = removingConnections(drafts, entries: entries, context: context)
        drafts = drafts.map { draft in
            var draft = draft
            draft.flags.duplicate = isDuplicate(draft, among: context.plans)
            draft.included = !draft.flags.duplicate
            draft.flags.nearStop = nearStop(of: draft, tree: tree)
            return draft
        }
        let rootZone = tree.zone(of: tree.root)
        drafts.sort { a, b in
            func key(_ d: BookingDraft) -> Int {
                if let start = d.start { return start }
                if let day = d.dayDate, let noon = TripTime.noon(day: day, zone: TimeZone(identifier: d.zoneID) ?? rootZone) {
                    return TripTime.epoch(noon)
                }
                return Int.max
            }
            return (key(a), a.entryIndex, a.role.order) < (key(b), b.entryIndex, b.role.order)
        }

        var choices = tree.leaves.sorted { ($0.order, $0.id) < ($1.order, $1.id) }.map { leaf in
            BookingChoice(target: tree.target(of: leaf), name: leaf.name, zoneID: tree.zone(of: leaf).identifier,
                          firstDay: leaf.firstDay, lastDay: leaf.lastDay)
        }
        let rootNode = tree.root
        if tree.nodes.count > 1 {
            choices.append(BookingChoice(target: .notInStop, name: rootNode.name, zoneID: rootZone.identifier,
                                         firstDay: rootNode.firstDay, lastDay: rootNode.lastDay))
        }
        return BookingBuild(tripDates: tripDates, stops: stops, drafts: drafts, choices: choices)
    }

    // MARK: Drafts per entry (§1.9)

    private static func makeDrafts(_ entry: BookingEntry, index: Int, tree: Tree, context: BookingContext) -> [BookingDraft] {
        var drafts: [BookingDraft] = []
        let kind = entry.kind
        let ref = entry.reference
        let details = entry.details.map { [$0] } ?? []

        /// One draft from an endpoint, its placement and the plan's fields.
        func draft(_ role: BookingRole, name: String, ep: Ep, other: Ep?, end: Int? = nil, cost: Bool = false,
                   lines: [String] = [], mode: String? = nil, placed: Placement? = nil) -> BookingDraft? {
            var placement = placed ?? place(ep, role: role, tree: tree)
            if placement == nil, let other { placement = place(other, role: role, tree: tree) }
            var start: Int?
            var dayDate: String?
            var target: BookingTarget = .notInStop
            var zone = tree.zone(of: tree.root)
            var guessed = false
            if ep.date != nil, let placement {
                start = ep.minute == nil ? nil : placement.instant.map(TripTime.epoch)
                dayDate = placement.dayDate
                target = placement.target
                zone = placement.zone
                guessed = placement.guessed
            } else if let placement {
                // No date: an Idea in the stop of the entry's other endpoint.
                target = placement.target
                zone = placement.zone
            }
            let unresolved = ep.place != nil && ep.resolved == nil ? ep.query : nil
            var all = lines
            if let unresolved { all.insert("📍 \(unresolved)", at: 0) }
            let notes = all.isEmpty ? nil : ServerBounds.text(all.joined(separator: "\n"), limit: ServerBounds.notesLength)
            var endTime = end
            if let s = start, let e = endTime, e <= s || ServerBounds.planTimes(start: s, end: e, duration: nil).end == nil {
                endTime = nil
            }
            let costParts = cost ? (entry.costMinor, entry.currency) : (nil, nil)
            return BookingDraft(
                key: "\(index)-\(role.rawValue)", entryIndex: index, kind: kind, role: role,
                name: ServerBounds.text(name, limit: ServerBounds.nameLength), start: start, end: start == nil ? nil : endTime,
                dayDate: dayDate, date: ep.date, minute: ep.minute, zoneKnown: ep.zone != nil, zoneID: zone.identifier,
                place: ep.resolved, placeLabel: ep.resolved?.name ?? ep.place?.name ?? ep.place?.city,
                placeQuery: unresolved, bookingRef: ref, costMinor: costParts.0, currency: costParts.1, notes: notes,
                travelModeToNext: mode, target: target, included: true,
                flags: BookingFlags(duplicate: false, zoneGuessed: guessed))
        }

        let startEp = endpoint(entry.start, kind: kind, context: context)
        let endEp = endpoint(entry.end, kind: kind, context: context)

        switch kind {
        case .flight, .train, .bus, .ferry:
            // The arrival, placed first: it gives the departure's end and the arrival note.
            let arrival = place(endEp, role: .arrive, tree: tree)
            let departPlacement = place(startEp, role: .depart, tree: tree)
            let arrivalInstant = endEp.minute == nil ? nil : arrival?.instant
            var lines = details
            if let arrivalInstant, let arrival, let depart = departPlacement {
                // The arrival's own zone (its place's), not the stop it lands in: "not in a stop" reads in the root's.
                let arrivalZone = endEp.zone ?? arrival.zone
                let at = TripTime.epoch(arrivalInstant)
                if TripTime.offset(arrivalZone, at: at) != TripTime.offset(depart.zone, at: at) {
                    let city = BookingText.zoneCity(arrivalZone.identifier) ?? endEp.place?.city ?? "local"
                    lines.append("Arrives \(TripText.time(arrivalInstant, zone: arrivalZone, locale: context.locale)) \(city) time")
                }
            }
            let makesArrive = endEp.date != nil && endEp.minute != nil && endEp.place != nil
            if let depart = draft(.depart, name: BookingText.departName(entry), ep: startEp, other: endEp,
                                  end: arrivalInstant.map(TripTime.epoch), cost: true, lines: lines,
                                  mode: makesArrive ? noGap : nil, placed: departPlacement) {
                drafts.append(depart)
            }
            if makesArrive,
               let arrive = draft(.arrive, name: BookingText.arriveName(entry), ep: endEp, other: nil, placed: arrival) {
                drafts.append(arrive)
            }
        case .hotel:
            if let d = draft(.checkIn, name: TripStay.checkInName(entry.title), ep: startEp, other: endEp, cost: true, lines: details) {
                drafts.append(d)
            }
            let out = endpoint(entry.end, fallback: entry.start?.place, kind: kind, context: context)
            if out.date != nil, let d = draft(.checkOut, name: TripStay.checkOutName(entry.title), ep: out, other: nil) {
                drafts.append(d)
            }
        case .car:
            if let d = draft(.pickUp, name: "Pick up: \(entry.title)", ep: startEp, other: endEp, cost: true, lines: details) {
                drafts.append(d)
            }
            let out = endpoint(entry.end, fallback: entry.start?.place, kind: kind, context: context)
            if out.date != nil, let d = draft(.dropOff, name: "Drop off: \(entry.title)", ep: out, other: nil) {
                drafts.append(d)
            }
        case .event, .restaurant, .other:
            let placement = place(startEp, role: .single, tree: tree)
            var end: Int?
            if startEp.date != nil, startEp.minute != nil, endEp.date != nil, endEp.minute != nil,
               let startInstant = placement?.instant {
                let zone = endEp.zone ?? placement?.zone
                if let zone, let endInstant = TripTime.instant(day: endEp.date!, minute: endEp.minute!, zone: zone) {
                    let s = TripTime.epoch(startInstant), e = TripTime.epoch(endInstant)
                    if e > s, e - s <= eventSpanSeconds { end = e }
                }
            }
            if let d = draft(.single, name: entry.title, ep: startEp, other: endEp, end: end, cost: true, lines: details,
                             placed: placement) {
                drafts.append(d)
            }
        }
        return drafts
    }

    // MARK: Connections

    /// Drops an Arrive draft when another leg of the same import leaves within 24 hours after it from the same
    /// airport or station code, or from a resolved place within 1 km. The first leg keeps `none`.
    private static func removingConnections(_ drafts: [BookingDraft], entries: [BookingEntry], context: BookingContext) -> [BookingDraft] {
        func point(_ place: BookingPlace?, kind: BookingKind) -> TravelPoint? {
            BookingText.placeQuery(place, kind: kind).flatMap { context.resolved[$0] }
                .map { TravelPoint(lat: $0.latitude, lng: $0.longitude) }
        }
        return drafts.filter { arrive in
            guard arrive.role == .arrive, let arrivalAt = arrive.start else { return true }
            let entry = entries[arrive.entryIndex]
            let arrivalCode = entry.end?.place?.code
            let arrivalPoint = point(entry.end?.place, kind: entry.kind)
            let connects = drafts.contains { next in
                guard next.role == .depart, next.entryIndex != arrive.entryIndex, let leaves = next.start,
                      (0...connectionWindow).contains(leaves - arrivalAt) else { return false }
                let nextEntry = entries[next.entryIndex]
                if let a = arrivalCode, let b = nextEntry.start?.place?.code, a == b { return true }
                if let a = arrivalPoint, let b = point(nextEntry.start?.place, kind: nextEntry.kind) {
                    return meters(a, b) <= connectionMeters
                }
                return false
            }
            return !connects
        }
    }

    // MARK: Proposals (§1.10)

    private static func proposeTripDates(_ entries: [BookingEntry], context: BookingContext) -> BookingTripDates? {
        let dates = entries.flatMap { [$0.start?.date, $0.end?.date] }.compactMap { $0 }
        guard let first = dates.min(), let last = dates.max(), spanDays(first, last) <= TripTime.dayLimit else { return nil }
        let source = entries.first { $0.kind == .hotel && BookingText.cityQuery($0.start?.place) != nil }?.start?.place
            ?? entries.first { $0.kind.isTransport && BookingText.cityQuery($0.end?.place) != nil }?.end?.place
        let query = BookingText.cityQuery(source)
        return BookingTripDates(firstDay: first, lastDay: last, placeQuery: query, place: query.flatMap { context.resolved[$0] },
                                city: source?.city)
    }

    private static func proposeStops(_ entries: [BookingEntry], context: BookingContext, tree: Tree) -> [BookingStopProposal] {
        var found: [BookingStopProposal] = []
        for entry in entries where entry.kind == .hotel {
            guard let first = entry.start?.date, let last = entry.end?.date, last >= first,
                  spanDays(first, last) <= TripTime.dayLimit else { continue }
            let ep = endpoint(entry.start, kind: .hotel, context: context)
            guard let placement = place(ep, role: .checkIn, tree: tree), !placement.hadCandidate else { continue }
            let query = BookingText.cityQuery(entry.start?.place)
            let city = entry.start?.place?.city
            found.append(BookingStopProposal(name: city ?? entry.title, placeQuery: query, place: query.flatMap { context.resolved[$0] },
                                             firstDay: first, lastDay: last))
        }
        found.sort { ($0.firstDay, $0.lastDay) < ($1.firstDay, $1.lastDay) }
        var merged: [BookingStopProposal] = []
        for stop in found {
            if let index = merged.firstIndex(where: { sameCity($0, stop) && touches($0, stop) }) {
                merged[index].firstDay = min(merged[index].firstDay, stop.firstDay)
                merged[index].lastDay = max(merged[index].lastDay, stop.lastDay)
                if merged[index].place == nil, stop.place != nil {
                    merged[index].place = stop.place
                    merged[index].placeQuery = stop.placeQuery
                }
            } else {
                merged.append(stop)
            }
        }
        return merged.sorted { ($0.firstDay, $0.lastDay) < ($1.firstDay, $1.lastDay) }
    }

    private static func sameCity(_ a: BookingStopProposal, _ b: BookingStopProposal) -> Bool {
        a.name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            == b.name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }

    /// Overlapping or adjacent (the next starts no later than the day after the other's last).
    private static func touches(_ a: BookingStopProposal, _ b: BookingStopProposal) -> Bool {
        let aNext = TripTime.addingDays(1, to: a.lastDay) ?? a.lastDay
        let bNext = TripTime.addingDays(1, to: b.lastDay) ?? b.lastDay
        return b.firstDay <= aNext && a.firstDay <= bNext
    }

    /// Days from `first` to `last` inclusive; `Int.max` when either isn't a date.
    private static func spanDays(_ first: String, _ last: String) -> Int {
        guard let a = TripTime.parseDay(first), let b = TripTime.parseDay(last) else { return Int.max }
        return TripTime.daysFromCivil(b.0, b.1, b.2) - TripTime.daysFromCivil(a.0, a.1, a.2) + 1
    }

    // MARK: Duplicates (§1.10)

    /// A live plan of the trip has the same booking reference (case-insensitive) and start, or, with no reference on
    /// one side, the same trimmed, case-insensitive name and start. An untimed draft matches on day and name.
    static func isDuplicate(_ draft: BookingDraft, among plans: [BookingExistingPlan]) -> Bool {
        func fold(_ s: String) -> String { s.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
        return plans.contains { plan in
            let sameStart = draft.start != nil && draft.start == plan.startAt
            let sameUntimed = draft.start == nil && plan.startAt == nil && draft.dayDate == plan.dayDate
            let sameName = fold(draft.name) == fold(plan.name)
            if let a = draft.bookingRef, let b = plan.bookingRef {
                return fold(a) == fold(b) && (sameStart || (sameUntimed && sameName))
            }
            return sameName && (sameStart || sameUntimed)
        }
    }

    // MARK: Re-targeting (the row editor's "Stop" picker)

    /// The draft moved to `target`: its day is recomputed in that stop's zone, and it goes to the stop's Ideas when
    /// the day isn't one of the stop's. A booked instant stays; a guessed one is read again in the new zone.
    static func retarget(_ draft: BookingDraft, to target: BookingTarget, in build: BookingBuild) -> BookingDraft {
        guard let choice = build.choices.first(where: { $0.target == target }),
              let zone = TimeZone(identifier: choice.zoneID) else { return draft }
        var moved = draft
        moved.target = target
        moved.zoneID = choice.zoneID
        var day = draft.date
        if let date = draft.date, let minute = draft.minute, !draft.zoneKnown,
           let instant = TripTime.instant(day: date, minute: minute, zone: zone) {
            let shift = draft.start.map { TripTime.epoch(instant) - $0 }
            moved.start = TripTime.epoch(instant)
            if let shift, let end = draft.end { moved.end = end + shift }
        }
        if let start = moved.start { day = TripTime.localDate(epoch: start, zone: zone) }
        let node = BookingNode(id: "choice", name: choice.name, firstDay: choice.firstDay, lastDay: choice.lastDay)
        let tree = Tree(nodes: [node], deviceZone: zone)
        moved.dayDate = day.flatMap { tree.contains($0, in: node) ? $0 : nil }
        return moved
    }

    // MARK: Distance

    /// Great-circle distance in metres on a sphere of radius 6,371,000 m.
    static func meters(_ a: TravelPoint, _ b: TravelPoint) -> Double {
        let r = 6_371_000.0
        let p1 = a.lat * .pi / 180, p2 = b.lat * .pi / 180
        let dp = (b.lat - a.lat) * .pi / 180, dl = (b.lng - a.lng) * .pi / 180
        let h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * asin(min(1, sqrt(h)))
    }

    /// A new trip's name: the trip-dates proposal's city, else "Trip".
    static func newTripName(_ build: BookingBuild) -> String { build.tripDates?.city ?? "Trip" }
}

// MARK: - The review screen's state

/// What the Review Booking screen shows and edits, as values: the build, the toggles and the per-row edits. A
/// change to the proposals or the target trip rebuilds (`rebuild`), keeping the row edits that still apply.
nonisolated struct BookingReview: Sendable {
    struct Edit: Equatable, Sendable {
        var included: Bool?
        var name: String?
        var target: BookingTarget?
    }

    private(set) var entries: [BookingEntry]
    private(set) var context: BookingContext
    private(set) var accept: BookingAccept
    private(set) var edits: [String: Edit] = [:]
    private(set) var base: BookingBuild

    init(entries: [BookingEntry], context: BookingContext) {
        self.entries = entries
        self.context = context
        accept = .all
        base = BookingPlans.build(entries: entries, context: context)
    }

    /// The drafts with the person's edits applied, in sort order.
    var drafts: [BookingDraft] {
        base.drafts.map { draft in
            guard let edit = edits[draft.key] else { return draft }
            var result = draft
            if let target = edit.target, base.choices.contains(where: { $0.target == target }) {
                result = BookingPlans.retarget(result, to: target, in: base)
            }
            if let name = edit.name {
                result.name = ServerBounds.text(name.trimmingCharacters(in: .whitespacesAndNewlines), limit: ServerBounds.nameLength)
            }
            if let included = edit.included { result.included = included }
            return result
        }
    }

    var tripDates: BookingTripDates? { base.tripDates }
    /// The name "New Trip" creates: the trip-dates city, else "Trip".
    var newTripName: String { BookingPlans.newTripName(base) }
    var stops: [BookingStopProposal] { base.stops }
    var acceptsTripDates: Bool { base.tripDates != nil && accept.tripDates }
    func acceptsStop(_ index: Int) -> Bool { accept.accepts(stop: index) }
    var choices: [BookingChoice] { base.choices }

    var includedCount: Int { drafts.filter(\.included).count }
    var proposalCount: Int { (acceptsTripDates ? 1 : 0) + base.stops.indices.filter { accept.accepts(stop: $0) }.count }
    var canAdd: Bool { includedCount > 0 || proposalCount > 0 }
    var addLabel: String { BookingText.addLabel(plans: includedCount, proposals: proposalCount) }

    mutating func setIncluded(_ key: String, _ included: Bool) { edits[key, default: Edit()].included = included }

    /// A blank name is ignored: the draft keeps its current one.
    mutating func rename(_ key: String, to name: String) {
        guard !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        edits[key, default: Edit()].name = name
    }

    mutating func retarget(_ key: String, to target: BookingTarget) { edits[key, default: Edit()].target = target }

    /// F8 §2: the stop a row's hotel is near, when its dates put it elsewhere and the person hasn't moved the row:
    /// pointed out on the row, one tap from moving there. Nil otherwise.
    func nearStop(_ draft: BookingDraft) -> BookingChoice? {
        guard let near = draft.flags.nearStop, edits[draft.key]?.target == nil, draft.target != near else { return nil }
        return base.choices.first { $0.target == near }
    }

    /// F8 §2: moves the row's hotel to the stop it is near: its check-in and check-out together (every row of the same
    /// booking pointed there), as the person's own edit.
    mutating func moveToNearStop(_ key: String) {
        guard let draft = drafts.first(where: { $0.key == key }), let near = nearStop(draft)?.target else { return }
        for other in drafts where other.entryIndex == draft.entryIndex && other.flags.nearStop == near
            && edits[other.key]?.target == nil {
            edits[other.key, default: Edit()].target = near
        }
    }

    mutating func setTripDates(_ on: Bool) {
        accept.tripDates = on
        rebuild()
    }

    mutating func setStop(_ index: Int, _ on: Bool) {
        var set = accept.stops ?? Set(base.stops.indices)
        if on { set.insert(index) } else { set.remove(index) }
        accept.stops = set
        rebuild()
    }

    /// Switches to another trip (the "Add to" picker) or the same trip with newly resolved places. The toggles go
    /// back to on; row edits are kept where their target still exists.
    mutating func setContext(_ context: BookingContext) {
        self.context = context
        accept = .all
        rebuild()
    }

    private mutating func rebuild() {
        base = BookingPlans.build(entries: entries, context: context, accept: accept)
        let targets = Set(base.choices.map(\.target))
        for (key, edit) in edits {
            if let target = edit.target, !targets.contains(target) { edits[key]?.target = nil }
        }
    }
}

// MARK: - Stays

/// A hotel stay added by hand (F5 §3, docs/plans/designs/F5-trip-setup.md): the same two plans booking import makes for a
/// hotel, so a stay reads the same however it was added. Android: `TripStay` in `BookingImport.kt`.
nonisolated enum TripStay {
    /// 15:00 and 11:00: the usual check-in and check-out, shown on the plans and two taps to change.
    static let checkInMinute = 15 * 60
    static let checkOutMinute = 11 * 60
    private static let checkInPrefix = StayPlanNames.checkIn
    private static let checkOutPrefix = StayPlanNames.checkOut

    static func checkInName(_ hotel: String) -> String { checkInPrefix + hotel }
    static func checkOutName(_ hotel: String) -> String { checkOutPrefix + hotel }

    /// The nights proposed for a new stay in a stop with `stopDays` (sorted): from the latest day a stay checks out
    /// there (a plan named "Check out: …"), else the stop's first day, to its last day, as a proposal (one tap on a later
    /// day moves the check-out). Nil for a stop without days.
    static func proposal(stopDays: [String], plans: [(name: String, day: String?)]) -> DateRangePick? {
        guard let firstDay = stopDays.first, let lastDay = stopDays.last else { return nil }
        let checkOuts = plans.filter { $0.name.hasPrefix(checkOutPrefix) }.compactMap(\.day)
            .filter { firstDay <= $0 && $0 <= lastDay }
        let first = checkOuts.max() ?? firstDay
        return DateRangePick(first: first, last: lastDay > first ? lastDay : nil, proposed: true)
    }

    /// Whether the picked days are inside the stop's days: the sheet says so when they aren't.
    static func isInside(_ pick: DateRangePick, stopDays: [String]) -> Bool {
        guard let (first, last) = pick.saved, let firstDay = stopDays.first, let lastDay = stopDays.last else { return false }
        return firstDay <= first && last <= lastDay
    }

    /// Whether Add can write the stay: at least one night, inside the stop's days.
    static func canAdd(_ pick: DateRangePick, stopDays: [String]) -> Bool {
        guard let (first, last) = pick.saved, last > first else { return false }
        return isInside(pick, stopDays: stopDays)
    }

    /// The check-in at 15:00 on `first` and the check-out at 11:00 on `last`, in `zone`, at `place`, for
    /// `TripPlanEdits.addImported`. Empty for a blank name.
    static func drafts(name: String, place: Place?, first: String, last: String, zone: TimeZone,
                       stopID: String) -> [BookingDraft] {
        let hotel = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !hotel.isEmpty else { return [] }
        func draft(_ role: BookingRole, _ planName: String, day: String, minute: Int) -> BookingDraft? {
            guard let start = TripTime.instant(day: day, minute: minute, zone: zone) else { return nil }
            return BookingDraft(key: "stay-\(role.rawValue)", entryIndex: 0, kind: .hotel, role: role, name: planName,
                                start: TripTime.epoch(start), end: nil, dayDate: day, date: day, minute: minute,
                                zoneKnown: true, zoneID: zone.identifier, place: place, placeLabel: nil, placeQuery: nil,
                                bookingRef: nil, costMinor: nil, currency: nil, notes: nil, travelModeToNext: nil,
                                target: .node(stopID), included: true, flags: BookingFlags())
        }
        return [draft(.checkIn, checkInName(hotel), day: first, minute: checkInMinute),
                draft(.checkOut, checkOutName(hotel), day: last, minute: checkOutMinute)].compactMap { $0 }
    }

    // MARK: The leg a stay goes in (F6 §1, docs/plans/designs/F6-stay-finds-its-leg.md)

    /// A hotel this near a leg's place, or nearer, is in that leg: a city and its day trips.
    static let nearMeters = 100_000.0
    /// Legs within this of the nearest one's distance count as the same place (a city visited twice).
    static let sameTownMeters = 5_000.0

    /// A node a stay can go in (no stops of its own, two days or more): its place's point (else its parent's), its days,
    /// and its plans' names and days, for its proposal.
    nonisolated struct Leg: Sendable {
        var id: String
        var name: String
        var point: TravelPoint?
        var days: [String]
        var plans: [(name: String, day: String?)]
        /// F8 §1 (docs/plans/designs/F8-suggestions-you-can-trust.md): the hotels the user has put in it. While it has
        /// nights left they say where it is too, so a hotel near one is suggested here.
        var stays: [Stay] = []
    }

    /// F8 §1: a hotel of a stay in a leg: its check-in plan's hotel and place.
    nonisolated struct Stay: Equatable, Sendable {
        var hotel: String
        var point: TravelPoint
    }

    /// F8 §1: how far a hotel is from a leg, and from what: the leg's own place (`stay` nil), or a stay's hotel.
    nonisolated struct Near: Equatable, Sendable {
        var meters: Double
        var stay: String?
    }

    /// F8 §1: the stays among a leg's plans: each "Check in: …" plan with a place.
    static func stays(plans: [(name: String, place: Place?)]) -> [Stay] {
        plans.compactMap { plan in
            guard plan.name.hasPrefix(checkInPrefix), let place = plan.place else { return nil }
            let hotel = String(plan.name.dropFirst(checkInPrefix.count)).trimmingCharacters(in: .whitespacesAndNewlines)
            return hotel.isEmpty ? nil : Stay(hotel: hotel, point: TravelPoint(lat: place.latitude, lng: place.longitude))
        }
    }

    /// Whether a leg has a night without a stay.
    static func hasNightsLeft(_ leg: Leg) -> Bool { proposal(stopDays: leg.days, plans: leg.plans)?.last != nil }

    /// F8 §1: the nearest of a leg's places to `point`: its own place, then, while it has nights left, its stays' hotels
    /// (a full leg's hotels don't pull: a city visited twice gets its second hotel). Nil when it has none.
    static func near(_ point: TravelPoint, to leg: Leg) -> Near? {
        var best = leg.point.map { Near(meters: BookingPlans.meters($0, point), stay: nil) }
        guard hasNightsLeft(leg) else { return best }
        for stay in leg.stays {
            let meters = BookingPlans.meters(stay.point, point)
            if meters < best?.meters ?? .infinity { best = Near(meters: meters, stay: stay.hotel) }
        }
        return best
    }

    /// The leg chosen; whether the hotel chose it (by distance, or a leg without a place by name); and whether the hotel
    /// is far from every leg (each has a place, and none is near).
    nonisolated struct Match: Equatable, Sendable {
        var leg: String
        var byPlace: Bool
        var far: Bool
    }

    /// F6 §2: the leg the sheet shows, and the leg the user chose: the one Add Stay was opened on, a suggestion they
    /// tapped, or one picked from the Stop menu. The app only suggests. A leg the user hasn't chosen shows greyed,
    /// and Add waits for a tap on it.
    nonisolated struct Pick: Equatable, Sendable {
        var leg: String?
        var chosen: String?
        /// The leg shown is where the picked hotel is.
        var byHotel = false

        /// A leg is shown that the user hasn't chosen.
        var isSuggestion: Bool { leg != nil && leg != chosen }

        /// Opening on a node, given its legs (itself when it is one). A node with one leg has chosen it. Otherwise
        /// the first leg with nights left is suggested.
        static func opening(from node: String, legs: [Leg]) -> Pick {
            if legs.count == 1, let only = legs.first { return Pick(leg: only.id, chosen: only.id) }
            return Pick(leg: TripStay.leg(for: nil, among: legs, current: node)?.leg, chosen: nil)
        }

        /// A hotel picked: the leg where it is becomes the suggestion. With no match by place (a far hotel, or none),
        /// the leg goes back to the user's choice, else stays: an earlier hotel's suggestion doesn't outlive it.
        func hotel(_ match: Match?) -> Pick {
            guard let match, match.byPlace else { return Pick(leg: chosen ?? leg, chosen: chosen, byHotel: false) }
            return Pick(leg: match.leg, chosen: chosen, byHotel: true)
        }

        /// The suggestion tapped.
        func confirmed() -> Pick { Pick(leg: leg, chosen: leg, byHotel: byHotel) }

        /// A leg picked from the Stop menu.
        func choosing(_ id: String) -> Pick { Pick(leg: id, chosen: id) }
    }

    /// The leg a stay at `place` goes in, among `legs` (in the trip's order). `current` is the leg the sheet is on: it
    /// stays, unless the hotel is nearer another. Nil without legs.
    static func leg(for place: Place?, among legs: [Leg], current: String?) -> Match? {
        guard let first = legs.first else { return nil }
        // Of legs as good as each other: the one the sheet is on, else the first with nights left, else the first.
        func prefer(_ tied: [Leg]) -> Leg {
            tied.first { $0.id == current } ?? tied.first(where: hasNightsLeft) ?? tied.first ?? first
        }
        guard let place else { return Match(leg: prefer(legs).id, byPlace: false, far: false) }
        let hotel = TravelPoint(lat: place.latitude, lng: place.longitude)
        // F8 §1: a leg's places are its own and, while it has nights left, its stays' hotels.
        let near = legs.compactMap { leg in TripStay.near(hotel, to: leg).map { (leg: leg, meters: $0.meters) } }
            .filter { $0.meters <= nearMeters }
        if let best = near.map(\.meters).min() {
            let tied = near.filter { $0.meters <= best + sameTownMeters }.map(\.leg)
            return Match(leg: prefer(tied).id, byPlace: true, far: false)
        }
        // A leg without a place: its name, as whole words, in the hotel's name or address.
        let text = IdeaSuggestions.fold([place.name, place.address ?? ""].joined(separator: ", "))
        let named = legs.filter { leg in
            let words = IdeaSuggestions.fold(leg.name.trimmingCharacters(in: .whitespacesAndNewlines))
            return leg.point == nil && words.unicodeScalars.count >= 3 && containsWords(text, words)
        }
        if !named.isEmpty { return Match(leg: prefer(named).id, byPlace: true, far: false) }
        // Far: every leg says where it is (its place, or a stay's hotel that counts), and none is near.
        let placed = legs.allSatisfy { $0.point != nil || (hasNightsLeft($0) && !$0.stays.isEmpty) }
        return Match(leg: prefer(legs).id, byPlace: false, far: placed)
    }

    /// F7 §4 (docs/plans/designs/F7-suggest-dont-decide.md): after a stay at `hotel` is added in the leg `leg`, checking
    /// out on `checkOut`, the leg Add Next Stay would suggest: the first, in the trip's order, with nights left, counting
    /// the new check-out. Nil when every night of the trip has a stay.
    static func nextLeg(afterStay hotel: String, in leg: String, checkOut: String, among legs: [Leg]) -> Leg? {
        legs.first { candidate in
            var plans = candidate.plans
            if candidate.id == leg { plans.append((name: checkOutName(hotel), day: checkOut)) }
            return proposal(stopDays: candidate.days, plans: plans)?.last != nil
        }
    }

    /// F7 §2 (docs/plans/designs/F7-suggest-dont-decide.md): how far the hotel is from a leg's place, said under the
    /// suggestion; nil for a leg without a place.
    static func meters(from place: Place, to leg: Leg) -> Double? {
        leg.point.map { BookingPlans.meters($0, TravelPoint(lat: place.latitude, lng: place.longitude)) }
    }

    /// A distance as the footer says it: whole kilometres, or whole miles where roads are signed in miles; never under 1.
    static func distanceText(meters: Double, miles: Bool) -> String {
        let count = max(1, Int((meters / (miles ? 1_609.344 : 1_000)).rounded()))
        return "\(count) \(miles ? "mi" : "km")"
    }

    /// Roads are signed in miles in the US, the UK, Liberia and Myanmar.
    static func usesMiles(region: String?) -> Bool { ["US", "GB", "LR", "MM"].contains(region?.uppercased() ?? "") }

    /// Whether `words` is in `text` with neither a letter nor a digit right before or right after it.
    static func containsWords(_ text: String, _ words: String) -> Bool {
        let hay = Array(text.unicodeScalars), needle = Array(words.unicodeScalars)
        guard !needle.isEmpty, hay.count >= needle.count else { return false }
        for at in 0...(hay.count - needle.count) where hay[at..<(at + needle.count)].elementsEqual(needle) {
            let end = at + needle.count
            if (at == 0 || !IdeaSuggestions.isWordScalar(hay[at - 1]))
                && (end == hay.count || !IdeaSuggestions.isWordScalar(hay[end])) {
                return true
            }
        }
        return false
    }
}
