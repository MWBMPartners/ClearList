//
//  UtilitiesPlanParser.swift
//  Clearlist
//
//  The trip add bar's parser (holiday plan M5, docs/plans/designs/M5-trips.md §6.6): "10:30 British Museum @ Great
//  Russell St" becomes a time, a name and a place to look up. Pure and on the device: a hand-written scanner over
//  Unicode scalars (no regular expressions), so Android's `PlanTextParser.kt` can follow it line for line.
//  The AI hook is defined and off (`PlanParsing.aiEnabled`).
//

import Foundation

/// What the add bar understood: the plan's name, its start as minutes after local midnight, its length in minutes
/// and the text to look up as its place.
nonisolated struct PlanDraft: Equatable {
    var name: String
    var startMinute: Int?
    var durationMinutes: Int?
    var placeQuery: String?
}

/// What an interpreter may use: the day the plan is going on (nil for Ideas), the stop's zone and place name.
nonisolated struct PlanContext: Equatable {
    var day: String?
    var timeZoneID: String
    var nearPlaceName: String?
}

nonisolated protocol PlanTextInterpreting {
    func interpret(_ text: String, context: PlanContext) async -> PlanDraft?
}

/// The only interpreter: the on-device parser.
nonisolated struct OnDevicePlanInterpreter: PlanTextInterpreting {
    var locale: Locale = .current

    func interpret(_ text: String, context: PlanContext) async -> PlanDraft? {
        PlanTextParser.parse(text, locale: locale)
    }
}

nonisolated enum PlanParsing {
    /// An AI interpreter (`parse-natural-language` with a scan reservation) isn't built: the owner hasn't enabled
    /// it. A constant, not a setting.
    static let aiEnabled = false
}

nonisolated enum PlanTextParser {
    private enum Meridiem { case am, pm }

    private struct Clock {
        var hour: Int
        var minute: Int
        var meridiem: Meridiem?
        /// A bare number: only a time next to a range's other side that has am/pm.
        var bare = false
        /// "10h30", "10 Uhr": always 24-hour.
        var fixed24 = false
        var end: Int
    }

    static func parse(_ text: String, locale: Locale) -> PlanDraft? {
        let s = Array(trimmed(Array(text.unicodeScalars)).map(asciiDigit))
        guard !s.isEmpty else { return nil }
        let symbols = meridiemSymbols(locale)

        var time: (start: Int, duration: Int?, end: Int)?
        if s.count > 2, lower(s[0]) == "a", lower(s[1]) == "t", isSpace(s[2]) {
            time = clockTime(s, from: skipSpaces(s, 3), symbols)
        }
        if time == nil { time = clockTime(s, from: 0, symbols) }

        var rest = s[...]
        var hasTime = false
        if let found = time, found.end < s.count, isSpace(s[found.end]) {
            let restStart = skipSpaces(s, found.end)
            if restStart < s.count {
                rest = s[restStart...]
                hasTime = true
            }
        }
        let body = Array(rest)
        var name = body
        var place: [Unicode.Scalar]?
        var index = body.count - 1
        while index >= 0 {
            defer { index -= 1 }
            guard body[index] == "@" else { continue }
            guard (index == 0 && hasTime) || (index > 0 && isSpace(body[index - 1])) else { continue }
            let query = trimmed(Array(body[(index + 1)...]))
            guard !query.isEmpty else { continue }
            name = trimmed(Array(body[..<index]))
            place = query
            if name.isEmpty { name = query }
            break
        }
        guard !name.isEmpty else { return nil }
        return PlanDraft(name: string(name), startMinute: hasTime ? time?.start : nil,
                         durationMinutes: hasTime ? time?.duration : nil, placeQuery: place.map(string))
    }

    // MARK: Times

    /// A time or a range at `from`: its start minute, its length (nil for a single time or an empty range) and the
    /// index after it.
    private static func clockTime(_ s: [Unicode.Scalar], from: Int, _ symbols: [(String, Meridiem)]) -> (start: Int, duration: Int?, end: Int)? {
        guard let a = clock(s, at: from, symbols) else { return nil }
        let q = skipSpaces(s, a.end)
        var operatorEnd: Int?
        if q < s.count, isDash(s[q]) {
            operatorEnd = q + 1
        } else if q + 2 < s.count, lower(s[q]) == "t", lower(s[q + 1]) == "o", isSpace(s[q + 2]) || isDigit(s[q + 2]) {
            operatorEnd = q + 2
        }
        if let operatorEnd, let b = clock(s, at: skipSpaces(s, operatorEnd), symbols),
           let from = minute(a, other: b), let to = minute(b, other: a) {
            let length = ((to - from) % 1_440 + 1_440) % 1_440
            return (from, length == 0 ? nil : length, b.end)
        }
        guard let single = minute(a, other: nil) else { return nil }
        return (single, nil, a.end)
    }

    /// The minute of day of `clock`, taking am/pm from `other` when it has none; nil for a bare number without one.
    private static func minute(_ clock: Clock, other: Clock?) -> Int? {
        var meridiem = clock.meridiem
        if meridiem == nil, !clock.fixed24, (1...12).contains(clock.hour) { meridiem = other?.meridiem }
        if let meridiem {
            guard (1...12).contains(clock.hour) else { return nil }
            return ((clock.hour % 12) + (meridiem == .pm ? 12 : 0)) * 60 + clock.minute
        }
        guard !clock.bare, clock.hour <= 23 else { return nil }
        return clock.hour * 60 + clock.minute
    }

    private static func clock(_ s: [Unicode.Scalar], at p: Int, _ symbols: [(String, Meridiem)]) -> Clock? {
        var i = p
        var hour = 0
        var digits = 0
        while i < s.count, isDigit(s[i]), digits < 2 {
            hour = hour * 10 + Int(s[i].value - 48)
            i += 1
            digits += 1
        }
        guard digits > 0, !(i < s.count && isDigit(s[i])) else { return nil }

        if i < s.count, s[i] == ":" || s[i] == ".", let m = twoDigits(s, at: i + 1) {
            guard m.value <= 59 else { return nil }
            if let (meridiem, end) = meridiem(s, at: m.end, symbols) {
                return (1...12).contains(hour) ? Clock(hour: hour, minute: m.value, meridiem: meridiem, end: end) : nil
            }
            guard hour <= 23 else { return nil }
            let end = uhr(s, at: m.end)
            return Clock(hour: hour, minute: m.value, fixed24: end != nil, end: end ?? m.end)
        }
        if i < s.count, lower(s[i]) == "h" {
            if let m = twoDigits(s, at: i + 1) {
                return hour <= 23 && m.value <= 59 ? Clock(hour: hour, minute: m.value, fixed24: true, end: m.end) : nil
            }
            if i + 1 == s.count || isBoundary(s[i + 1]) {
                return hour <= 23 ? Clock(hour: hour, minute: 0, fixed24: true, end: i + 1) : nil
            }
        }
        if let end = uhr(s, at: i) {
            return hour <= 23 ? Clock(hour: hour, minute: 0, fixed24: true, end: end) : nil
        }
        if let (meridiem, end) = meridiem(s, at: i, symbols) {
            return (1...12).contains(hour) ? Clock(hour: hour, minute: 0, meridiem: meridiem, end: end) : nil
        }
        return Clock(hour: hour, minute: 0, bare: true, end: i)
    }

    /// Exactly two digits at `i`, not followed by a third.
    private static func twoDigits(_ s: [Unicode.Scalar], at i: Int) -> (value: Int, end: Int)? {
        guard i + 1 < s.count, isDigit(s[i]), isDigit(s[i + 1]), !(i + 2 < s.count && isDigit(s[i + 2])) else { return nil }
        return (Int(s[i].value - 48) * 10 + Int(s[i + 1].value - 48), i + 2)
    }

    /// An optional single space, then "Uhr" ending at a word boundary; the index after it.
    private static func uhr(_ s: [Unicode.Scalar], at i: Int) -> Int? {
        let k = i < s.count && isSpace(s[i]) ? i + 1 : i
        guard word(s, at: k, "uhr") else { return nil }
        return k + 3
    }

    /// An optional single space, then am/pm (`am`, `pm`, `a.m.`, `p.m.`, the locale's symbols) ending at a boundary.
    private static func meridiem(_ s: [Unicode.Scalar], at i: Int, _ symbols: [(String, Meridiem)]) -> (Meridiem, Int)? {
        let k = i < s.count && isSpace(s[i]) ? i + 1 : i
        for (token, meridiem) in symbols where word(s, at: k, token) {
            return (meridiem, k + token.unicodeScalars.count)
        }
        return nil
    }

    /// Whether `token` (lowercase) is at `i` in any case and followed by the end, a space or a range's dash.
    private static func word(_ s: [Unicode.Scalar], at i: Int, _ token: String) -> Bool {
        let length = token.unicodeScalars.count
        guard length > 0, i + length <= s.count, i + length == s.count || isBoundary(s[i + length]) else { return false }
        var slice = String.UnicodeScalarView()
        slice.append(contentsOf: s[i..<(i + length)])
        return String(slice).lowercased() == token
    }

    /// `a.m.` and `p.m.` first (they start like nothing else), then `am`, `pm`, then the locale's own.
    private static func meridiemSymbols(_ locale: Locale) -> [(String, Meridiem)] {
        var calendar = Calendar(identifier: .gregorian)
        calendar.locale = locale
        var symbols: [(String, Meridiem)] = [("a.m.", .am), ("p.m.", .pm), ("am", .am), ("pm", .pm)]
        for (symbol, meridiem) in [(calendar.amSymbol, Meridiem.am), (calendar.pmSymbol, .pm)] {
            let token = symbol.lowercased()
            if !token.isEmpty, !symbols.contains(where: { $0.0 == token }) { symbols.append((token, meridiem)) }
        }
        return symbols
    }

    // MARK: Characters

    /// Unicode White_Space.
    private static func isSpace(_ u: Unicode.Scalar) -> Bool {
        switch u.value {
        case 0x09...0x0D, 0x20, 0x85, 0xA0, 0x1680, 0x2000...0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000: true
        default: false
        }
    }

    private static func isDash(_ u: Unicode.Scalar) -> Bool { u == "-" || u == "\u{2013}" || u == "\u{2014}" }

    private static func isBoundary(_ u: Unicode.Scalar) -> Bool { isSpace(u) || isDash(u) }

    private static func isDigit(_ u: Unicode.Scalar) -> Bool { (48...57).contains(u.value) }

    private static func lower(_ u: Unicode.Scalar) -> Unicode.Scalar {
        (65...90).contains(u.value) ? Unicode.Scalar(u.value + 32)! : u
    }

    /// Every Unicode decimal digit (Nd) as its ASCII digit.
    private static func asciiDigit(_ u: Unicode.Scalar) -> Unicode.Scalar {
        guard u.properties.generalCategory == .decimalNumber, let value = u.properties.numericValue,
              (0...9).contains(value) else { return u }
        return Unicode.Scalar(48 + UInt32(value))!
    }

    private static func skipSpaces(_ s: [Unicode.Scalar], _ from: Int) -> Int {
        var i = from
        while i < s.count, isSpace(s[i]) { i += 1 }
        return i
    }

    private static func trimmed(_ s: [Unicode.Scalar]) -> [Unicode.Scalar] {
        var start = 0
        var end = s.count
        while start < end, isSpace(s[start]) { start += 1 }
        while end > start, isSpace(s[end - 1]) { end -= 1 }
        return Array(s[start..<end])
    }

    private static func string(_ s: [Unicode.Scalar]) -> String {
        var view = String.UnicodeScalarView()
        view.append(contentsOf: s)
        return String(view)
    }
}
