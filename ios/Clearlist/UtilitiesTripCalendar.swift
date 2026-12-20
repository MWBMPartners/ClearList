//
//  UtilitiesTripCalendar.swift
//  Clearlist
//
//  Calendar export (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §2): a trip, or one day of it,
//  as an RFC 5545 `.ics` text. Pure Foundation on a value snapshot, no models and no clock; a time is epoch seconds
//  and a wall time is `epoch + offset(zone, epoch)` turned into civil fields by `TripTime.civil(fromDays:)`, never
//  a formatter, so nothing depends on the locale. Android: `core/features-logic` `TripCalendar.kt` gives the same
//  bytes on the shared vectors (ClearlistTests/IcsVectors.json).
//
//  Choices the spec leaves open, stated once:
//  - a zone id that is not IANA-shaped (`ServerBounds.timeZoneID` refuses it), or starts `GMT+`, `GMT-`, `UTC+` or
//    `UTC-` (iOS's `GMT+0900` passes the server's pattern but is a fixed offset), or that the system does not know,
//    is written as UTC. `Etc/GMT-3` is IANA-shaped and gets a one-observance VTIMEZONE.
//  - the description's link line is the stored link trimmed; the `URL:` property is the `LinkURL.normalized` form
//    and is written only when that is not nil.
//  - the file name is cut to 60 scalars at a grapheme boundary after trimming, and is not trimmed again.
//

import Foundation

enum TripCalendar {
    // MARK: Snapshot

    /// A stop (or the trip's root) as the export reads it.
    struct Node: Equatable, Sendable {
        var id: UUID
        var parent: UUID?
        var name: String
        /// The resolved zone id (`TripTree.zone(of:)`'s identifier: the device's for a trip with no place).
        var zoneID: String
        var firstDay: String?
        var lastDay: String?
        var place: Place?
        /// Tree order among siblings.
        var order: Int

        init(id: UUID, parent: UUID? = nil, name: String, zoneID: String, firstDay: String? = nil, lastDay: String? = nil,
             place: Place? = nil, order: Int = 0) {
            self.id = id; self.parent = parent; self.name = name; self.zoneID = zoneID
            self.firstDay = firstDay; self.lastDay = lastDay; self.place = place; self.order = order
        }
    }

    struct Plan: Equatable, Sendable {
        var id: UUID
        var node: UUID
        var name: String
        var dayDate: String?
        var startAt: Date?
        var endAt: Date?
        var durationMinutes: Int?
        var place: Place?
        var bookingRef: String?
        var costMinor: Int?
        var currency: String?
        var notes: String?
        var link: String?
        var crossedOut: Bool
        var sortOrder: Int

        init(id: UUID, node: UUID, name: String, dayDate: String? = nil, startAt: Date? = nil, endAt: Date? = nil,
             durationMinutes: Int? = nil, place: Place? = nil, bookingRef: String? = nil, costMinor: Int? = nil,
             currency: String? = nil, notes: String? = nil, link: String? = nil, crossedOut: Bool = false,
             sortOrder: Int = 0) {
            self.id = id; self.node = node; self.name = name; self.dayDate = dayDate; self.startAt = startAt
            self.endAt = endAt; self.durationMinutes = durationMinutes; self.place = place; self.bookingRef = bookingRef
            self.costMinor = costMinor; self.currency = currency; self.notes = notes; self.link = link
            self.crossedOut = crossedOut; self.sortOrder = sortOrder
        }
    }

    struct Snapshot: Equatable, Sendable {
        /// The root's name.
        var title: String
        var exportedAt: Date
        var nodes: [Node]
        var plans: [Plan]

        init(title: String, exportedAt: Date, nodes: [Node], plans: [Plan]) {
            self.title = title; self.exportedAt = exportedAt; self.nodes = nodes; self.plans = plans
        }
    }

    enum Scope: Equatable, Sendable {
        case trip
        case day(node: UUID, day: String)
    }

    /// 2026-01-01T00:00:00Z: `SEQUENCE` counts minutes from here.
    static let sequenceEpoch = 1_767_225_600

    // MARK: Entry points

    /// The `.ics` text, or nil when nothing would be exported.
    static func ics(_ snapshot: Snapshot, scope: Scope) -> String? {
        let exported = TripTime.epoch(snapshot.exportedAt)
        let sequence = max(0, TripTime.floorDiv(exported - sequenceEpoch, 60))
        var events: [[String]] = []
        var zoneSpans: [String: [(start: Int, end: Int)]] = [:]

        func header(_ uid: UUID) -> [String] {
            ["BEGIN:VEVENT", "UID:\(uid.uuidString.lowercased())", "DTSTAMP:\(stamp(exported, offset: 0))Z", "SEQUENCE:\(sequence)"]
        }

        if scope == .trip {
            let parents = Set(snapshot.nodes.compactMap(\.parent))
            let stops = snapshot.nodes.filter { !parents.contains($0.id) && $0.firstDay != nil }
                .sorted { ($0.firstDay!, $0.order, $0.id.uuidString.lowercased()) < ($1.firstDay!, $1.order, $1.id.uuidString.lowercased()) }
            for node in stops {
                let first = node.firstDay!
                guard let end = TripTime.addingDays(1, to: node.lastDay ?? first) else { continue }
                var lines = header(node.id)
                lines.append("DTSTART;VALUE=DATE:\(compact(first))")
                lines.append("DTEND;VALUE=DATE:\(compact(end))")
                lines.append("SUMMARY:\(text(node.name))")
                lines += placeLines(node.place)
                lines += ["TRANSP:TRANSPARENT", "END:VEVENT"]
                events.append(lines)
            }
        }

        var plans = snapshot.plans.filter { !$0.crossedOut && $0.dayDate != nil }
        if case .day(let node, let day) = scope { plans = plans.filter { $0.node == node && $0.dayDate == day } }
        plans.sort { a, b in
            let ka = (a.dayDate!, a.startAt == nil ? 0 : 1, a.startAt.map(TripTime.epoch) ?? 0, a.sortOrder, a.id.uuidString.lowercased())
            let kb = (b.dayDate!, b.startAt == nil ? 0 : 1, b.startAt.map(TripTime.epoch) ?? 0, b.sortOrder, b.id.uuidString.lowercased())
            return ka < kb
        }
        let nodesByID = Dictionary(snapshot.nodes.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        for plan in plans {
            var lines = header(plan.id)
            if let start = plan.startAt.map(TripTime.epoch) {
                let end = plan.endAt.map(TripTime.epoch) ?? plan.durationMinutes.map { start + $0 * 60 }
                let zoneID = nodesByID[plan.node]?.zoneID ?? "UTC"
                if let zone = realZone(zoneID) {
                    lines.append("DTSTART;TZID=\(zoneID):" + stamp(start, offset: TripTime.offset(zone, at: start)))
                    if let end, end > start {
                        lines.append("DTEND;TZID=\(zoneID):" + stamp(end, offset: TripTime.offset(zone, at: end)))
                    }
                    zoneSpans[zoneID, default: []].append((start, end.map { $0 > start ? $0 : start } ?? start))
                } else {
                    lines.append("DTSTART:\(stamp(start, offset: 0))Z")
                    if let end, end > start { lines.append("DTEND:\(stamp(end, offset: 0))Z") }
                }
            } else if let day = plan.dayDate, let next = TripTime.addingDays(1, to: day) {
                lines.append("DTSTART;VALUE=DATE:\(compact(day))")
                lines.append("DTEND;VALUE=DATE:\(compact(next))")
            } else {
                continue
            }
            lines.append("SUMMARY:\(text(plan.name))")
            lines += placeLines(plan.place)
            if let description = description(plan) { lines.append("DESCRIPTION:\(text(description))") }
            if let link = plan.link.flatMap({ LinkURL.normalized($0) }) { lines.append("URL:\(link)") }
            lines.append(plan.startAt == nil ? "TRANSP:TRANSPARENT" : "TRANSP:OPAQUE")
            lines.append("END:VEVENT")
            events.append(lines)
        }
        guard !events.isEmpty else { return nil }

        var title = snapshot.title
        if case .day(_, let day) = scope, let number = dayNumber(day, nodes: snapshot.nodes) {
            title = Self.title(rootName: title, dayNumber: number)
        }
        var lines = ["BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//ClearList//Trip Calendar 1//EN", "CALSCALE:GREGORIAN",
                     "METHOD:PUBLISH", "X-WR-CALNAME:\(text(title))"]
        for id in zoneSpans.keys.sorted(by: { Array($0.utf8).lexicographicallyPrecedes(Array($1.utf8)) }) {
            if let zone = realZone(id) { lines += vtimezone(id: id, zone: zone, spans: zoneSpans[id] ?? []) }
        }
        lines += events.flatMap { $0 }
        lines.append("END:VCALENDAR")
        return lines.flatMap { fold($0) }.map { $0 + "\r\n" }.joined()
    }

    /// The calendar name: the root's, or `"<root> · Day <n>"`.
    static func title(rootName: String, dayNumber: Int?) -> String {
        dayNumber.map { "\(rootName) · Day \($0)" } ?? rootName
    }

    /// `"<name>.ics"` or `"<name> - Day <n>.ics"`; `title` is the root's name.
    static func fileName(title: String, dayNumber: Int?) -> String {
        let name = sanitisedName(title)
        return dayNumber.map { "\(name) - Day \($0).ics" } ?? "\(name).ics"
    }

    /// 1-based position of `day` among the trip's days (the union of every node's range), nil when it isn't one.
    static func dayNumber(_ day: String, nodes: [Node]) -> Int? {
        let days = TripTime.tripDays(nodes.map { node in
            guard let first = node.firstDay else { return [] }
            return dayRange(first: first, last: node.lastDay ?? first)
        })
        return days.contains(day) ? TripTime.dayNumber(day, in: days) : nil
    }

    /// The days from `first` to `last` ("yyyy-MM-dd"), at most `TripTime.dayLimit`.
    private static func dayRange(first: String, last: String) -> [String] {
        var days: [String] = []
        var day = first
        while day <= last, days.count < TripTime.dayLimit {
            days.append(day)
            guard let next = TripTime.addingDays(1, to: day) else { break }
            day = next
        }
        return days
    }

    // MARK: Text and folding

    /// A TEXT value: CRLF and CR become LF, TAB a space, controls go, then `\`, `;`, `,` and LF are escaped.
    static func text(_ value: String) -> String {
        var out = String.UnicodeScalarView()
        var previousCR = false
        for scalar in value.unicodeScalars {
            switch scalar.value {
            case 0x0D:
                out.append("\n"); previousCR = true
                continue
            case 0x0A:
                if !previousCR { out.append("\n") }
            case 0x09:
                out.append(" ")
            case 0x00...0x08, 0x0B...0x1F, 0x7F, 0x80...0x9F:
                break
            case 0x5C: out.append(contentsOf: "\\\\".unicodeScalars)
            case 0x3B: out.append(contentsOf: "\\;".unicodeScalars)
            case 0x2C: out.append(contentsOf: "\\,".unicodeScalars)
            default: out.append(scalar)
            }
            previousCR = false
        }
        // LF were kept raw above so CRLF could collapse; escape them now.
        return String(out).replacingOccurrences(of: "\n", with: "\\n")
    }

    /// The physical lines of one content line: at most 75 octets of UTF-8 each (a continuation's leading space
    /// counts), broken only between Unicode scalars.
    static func fold(_ line: String) -> [String] {
        var result: [String] = []
        var current = String.UnicodeScalarView()
        var octets = 0
        for scalar in line.unicodeScalars {
            let size = utf8Length(scalar)
            if octets + size > 75 {
                result.append(String(current))
                current = String.UnicodeScalarView()
                current.append(" ")
                octets = 1
            }
            current.append(scalar)
            octets += size
        }
        result.append(String(current))
        return result
    }

    static func utf8Length(_ scalar: Unicode.Scalar) -> Int {
        switch scalar.value {
        case 0..<0x80: return 1
        case 0x80..<0x800: return 2
        case 0x800..<0x10000: return 3
        default: return 4
        }
    }

    // MARK: Fields

    /// `place.name`, plus `", " + address` when the address is not empty and doesn't start with the name
    /// (case-insensitively).
    static func location(_ place: Place) -> String {
        guard let address = place.address, !address.isEmpty, !address.lowercased().hasPrefix(place.name.lowercased()) else {
            return place.name
        }
        return place.name + ", " + address
    }

    private static func placeLines(_ place: Place?) -> [String] {
        guard let place else { return [] }
        return ["LOCATION:\(text(location(place)))", "GEO:" + String(format: "%.6f;%.6f", place.latitude, place.longitude)]
    }

    /// `Booking reference`, `Cost`, the trimmed notes and the link, one per line; nil when none.
    static func description(_ plan: Plan) -> String? {
        var lines: [String] = []
        if let ref = plan.bookingRef, !ref.isEmpty { lines.append("Booking reference: \(ref)") }
        if let minor = plan.costMinor, let code = plan.currency, !code.isEmpty { lines.append("Cost: \(costText(minor, code: code))") }
        if let notes = plan.notes?.trimmingCharacters(in: .whitespacesAndNewlines), !notes.isEmpty { lines.append(notes) }
        if let link = plan.link.map(LinkURL.trimmed), !link.isEmpty { lines.append(link) }
        return lines.isEmpty ? nil : lines.joined(separator: "\n")
    }

    /// Minor units at the ISO exponent, no grouping and no symbol: `24.00 GBP`, `3500 JPY`, `12.346 KWD`.
    static func costText(_ minor: Int, code: String) -> String {
        let exponent = MinorUnits.exponent(code)
        let sign = minor < 0 ? "-" : ""
        let magnitude = minor.magnitude
        guard exponent > 0 else { return "\(sign)\(magnitude) \(code)" }
        var scale: UInt = 1
        for _ in 0..<exponent { scale *= 10 }
        let fraction = String(magnitude % scale)
        return "\(sign)\(magnitude / scale)." + String(repeating: "0", count: exponent - fraction.count) + fraction + " \(code)"
    }

    /// `a/b:c*?` -> `a-b-c--`; see the type's notes.
    static func sanitisedName(_ name: String) -> String {
        var replaced = String.UnicodeScalarView()
        for scalar in name.unicodeScalars {
            switch scalar.value {
            case 0x2F, 0x5C, 0x3A, 0x2A, 0x3F, 0x22, 0x3C, 0x3E, 0x7C, 0x00...0x1F, 0x7F...0x9F: replaced.append("-")
            default: replaced.append(scalar)
            }
        }
        var collapsed = String.UnicodeScalarView()
        var inSpace = false
        for scalar in replaced {
            if isWhitespace(scalar) {
                if !inSpace { collapsed.append(" ") }
                inSpace = true
            } else {
                collapsed.append(scalar)
                inSpace = false
            }
        }
        var result = ""
        var count = 0
        for character in String(collapsed).trimmingCharacters(in: CharacterSet(charactersIn: " ")) {
            let size = character.unicodeScalars.count
            if count + size > 60 { break }
            result.append(character)
            count += size
        }
        return result.isEmpty ? "Trip" : result
    }

    /// Unicode White_Space outside the controls: the space, NBSP, U+1680, U+2000...200A, U+2028/9, U+202F, U+205F, U+3000.
    private static func isWhitespace(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x20, 0xA0, 0x1680, 0x2000...0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000: return true
        default: return false
        }
    }

    // MARK: Zones and times

    static func isUTCLike(_ id: String) -> Bool {
        if ["UTC", "GMT", "Etc/UTC", "Etc/GMT"].contains(id) { return true }
        if ServerBounds.timeZoneID(id) == nil { return true }
        return ["GMT+", "GMT-", "UTC+", "UTC-"].contains { id.hasPrefix($0) }
    }

    /// The zone a `TZID` can name, nil when the events are written in UTC.
    private static func realZone(_ id: String) -> TimeZone? {
        isUTCLike(id) ? nil : TimeZone(identifier: id)
    }

    /// `yyyyMMdd'T'HHmmss` of `epoch + offset`.
    static func stamp(_ epoch: Int, offset: Int) -> String {
        let local = epoch + offset
        let days = TripTime.floorDiv(local, 86_400)
        let (y, m, d) = TripTime.civil(fromDays: days)
        let seconds = local - days * 86_400
        return String(format: "%04d%02d%02dT%02d%02d%02d", y, m, d, seconds / 3_600, seconds % 3_600 / 60, seconds % 60)
    }

    private static func compact(_ day: String) -> String { day.replacingOccurrences(of: "-", with: "") }

    /// `±HHMM`, with `SS` appended only when non-zero.
    static func offsetText(_ seconds: Int) -> String {
        let magnitude = abs(seconds)
        var text = (seconds < 0 ? "-" : "+") + String(format: "%02d%02d", magnitude / 3_600, magnitude % 3_600 / 60)
        if magnitude % 60 != 0 { text += String(format: "%02d", magnitude % 60) }
        return text
    }

    /// The VTIMEZONE for the events that fall in `spans` (start and end epochs): only the real transitions inside
    /// the span, found from `TripTime.offset` alone (§2.3).
    static func vtimezone(id: String, zone: TimeZone, spans: [(start: Int, end: Int)]) -> [String] {
        guard let first = spans.map(\.start).min(), let last = spans.map(\.end).max() else { return [] }
        let start = first - 86_400, end = last + 86_400
        let year = TripTime.civil(fromDays: TripTime.floorDiv(start, 86_400)).0
        let from = TripTime.daysFromCivil(year, 1, 1) * 86_400 + 43_200
        let until = TripTime.daysFromCivil(year + 1, 1, 1) * 86_400 + 43_200
        let standard = stride(from: from, to: until, by: 86_400).map { TripTime.offset(zone, at: $0) }.min() ?? 0
        func kind(_ offset: Int) -> String { offset > standard ? "DAYLIGHT" : "STANDARD" }

        let initial = TripTime.offset(zone, at: start)
        var observances: [(kind: String, from: String, offsetFrom: Int, offsetTo: Int)] = [
            (kind(initial), "19700101T000000", initial, initial)
        ]
        var t = start
        while t < end {
            let old = TripTime.offset(zone, at: t)
            let new = TripTime.offset(zone, at: t + 3_600)
            if new != old {
                var lo = t, hi = t + 3_600
                while hi - lo > 1 {
                    let mid = lo + (hi - lo) / 2
                    if TripTime.offset(zone, at: mid) == new { hi = mid } else { lo = mid }
                }
                if start < hi && hi <= end { observances.append((kind(new), stamp(hi, offset: old), old, new)) }
            }
            t += 3_600
        }
        var lines = ["BEGIN:VTIMEZONE", "TZID:\(id)"]
        for o in observances {
            lines += ["BEGIN:\(o.kind)", "DTSTART:\(o.from)", "TZOFFSETFROM:\(offsetText(o.offsetFrom))",
                      "TZOFFSETTO:\(offsetText(o.offsetTo))", "END:\(o.kind)"]
        }
        lines.append("END:VTIMEZONE")
        return lines
    }
}
