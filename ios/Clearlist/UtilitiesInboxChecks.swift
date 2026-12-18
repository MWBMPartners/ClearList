//
//  UtilitiesInboxChecks.swift
//  Clearlist
//
//  The Smart Inbox's proactive checks (S2-05; BRIEF section 4, CONTRACT section 18): plain, deterministic rules over
//  what a person already has, giving a few "Heads Up" suggestions in the inbox sheet. Pure and Foundation-only
//  (`InboxChecks`), so it is tested on the shared vectors (`ProactiveCheckVectors.json`, the same file the server's
//  `_shared/inbox/checks.ts` runs). The builder at the bottom reads this device's trips, receipts, recipes and
//  shopping lists into the check input.
//
//  • overlap: two timed plans (never a stay) overlap by 15 minutes or more.
//  • arrival_gap: a flight or train lands at 22:00 or later on the day a stay begins, or a night has no stay.
//  • missing_segment: no way home after the last flight, or a stay in a city nothing travels to.
//  • duplicate_receipt: same shop, day, currency and a total of 3.00 or more, in the last 45 days.
//  • receipt_total: items, subtotal, tax and total that don't agree.
//  • recipe_suggestion: which ingredients of a new recipe look to be on a shopping list. It never says what is in a
//    cupboard: a list proves nothing about possession, and ClearList has no pantry.
//
//  A finding is a suggestion: it never books, pays, messages or invites. Past trips are skipped. Urgent means the
//  thing is today, tomorrow or the day after; everything else is for the digest. Times are timestamps with an
//  offset, read as their own wall clock (no time-zone database), so this and the TypeScript side cannot drift.
//  Android: not ported yet.
//

import Foundation
import SwiftData

// MARK: - Shapes

nonisolated struct InboxCheckPlan: Codable, Equatable, Sendable {
    var id: String
    var kind: String?
    var title: String
    var startsAt: String?
    var endsAt: String?
    var startDate: String?
    var endDate: String?
    var place: String?
}

nonisolated struct InboxCheckTrip: Codable, Equatable, Sendable {
    var id: String
    var title: String
    var startDate: String?
    var endDate: String?
    var plans: [InboxCheckPlan]
}

nonisolated struct InboxCheckReceipt: Codable, Equatable, Sendable {
    struct Line: Codable, Equatable, Sendable { var totalMinor: Int }
    var id: String
    var merchant: String
    var date: String
    var currency: String
    var totalMinor: Int
    var subtotalMinor: Int?
    var taxMinor: Int?
    var extraMinor: Int?
    var items: [Line]?
}

nonisolated struct InboxCheckRecipe: Codable, Equatable, Sendable {
    var id: String
    var title: String
    var ingredients: [String]
    var addedOn: String?
}

nonisolated struct InboxCheckListItem: Codable, Equatable, Sendable {
    var name: String
    var listId: String?
    var listName: String?
    var collected: Bool?
}

nonisolated struct InboxCheckInput: Codable, Equatable, Sendable {
    var today: String
    var trips: [InboxCheckTrip]?
    var receipts: [InboxCheckReceipt]?
    var recipes: [InboxCheckRecipe]?
    var listItems: [InboxCheckListItem]?
}

nonisolated struct InboxFinding: Codable, Equatable, Identifiable, Sendable {
    struct Link: Codable, Equatable, Sendable {
        /// `trip`, `receipt` or `recipe`.
        var kind: String
        var id: String
    }
    var id: String
    /// `overlap`, `arrival_gap`, `missing_segment`, `duplicate_receipt`, `receipt_total` or `recipe_suggestion`.
    var check: String
    /// `urgent` or `digest`.
    var severity: String
    var message: String
    var link: Link
    var refs: [String]

    var isUrgent: Bool { severity == "urgent" }
}

// MARK: - The checks

nonisolated enum InboxChecks {
    static let checkNames = ["overlap", "arrival_gap", "missing_segment", "duplicate_receipt", "receipt_total", "recipe_suggestion"]

    // Thresholds, as `CHECK_LIMITS` in checks.ts.
    static let overlapMinutes = 15
    static let lateArrivalMinuteOfDay = 22 * 60
    static let urgentDays = 2
    static let missingReturnHorizonDays = 120
    static let missingReturnGapDays = 2
    static let receiptWindowDays = 45
    static let duplicateMinMinor = 300
    static let totalToleranceFloorMinor = 50
    static let recipeWindowDays = 7
    static let recipeMinIngredients = 3
    static let titleChars = 40
    /// S2-18 (P1-M1): the nights check walks a trip night by night only when it spans at most this many days. A longer
    /// one has a mistyped or far-off date, not a missing hotel, and a plan dated 9999 made the walk take minutes.
    static let nightsSpanDays = 366

    // MARK: Dates and times

    /// Days since 1970-01-01 for a "YYYY-MM-DD" with a month 1...12 and a day 1...31, else nil.
    static func dayNumber(_ day: String?) -> Int? {
        guard let day else { return nil }
        let u = Array(day.utf8)
        guard u.count == 10, u[4] == 45, u[7] == 45 else { return nil }
        func number(_ range: Range<Int>) -> Int? {
            var n = 0
            for i in range {
                guard (48...57).contains(u[i]) else { return nil }
                n = n * 10 + Int(u[i] - 48)
            }
            return n
        }
        guard let y = number(0..<4), let m = number(5..<7), let d = number(8..<10), (1...12).contains(m), (1...31).contains(d) else { return nil }
        return TripTime.daysFromCivil(y, m, d)
    }

    /// "14 Mar".
    static func dayLabel(_ n: Int) -> String {
        let months = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]
        let (_, m, d) = TripTime.civil(fromDays: n)
        return "\(d) \(months[m - 1])"
    }

    struct Stamp: Equatable {
        var day: Int
        var minuteOfDay: Int
        /// Minutes since the epoch.
        var instant: Int
    }

    /// "2026-03-14T22:15:00+01:00" (seconds and fraction optional, "Z" or an offset required), else nil.
    static func parseStamp(_ text: String?) -> Stamp? {
        guard let text else { return nil }
        let u = Array(text.utf8)
        guard u.count >= 17, u[10] == 84, u[13] == 58 else { return nil }
        func number(_ from: Int, _ count: Int) -> Int? {
            guard from + count <= u.count else { return nil }
            var n = 0
            for i in from..<(from + count) {
                guard (48...57).contains(u[i]) else { return nil }
                n = n * 10 + Int(u[i] - 48)
            }
            return n
        }
        guard let day = dayNumber(String(decoding: u[0..<10], as: UTF8.self)), let hour = number(11, 2), let minute = number(14, 2),
              hour <= 23, minute <= 59 else { return nil }
        var i = 16
        if i < u.count, u[i] == 58 {
            guard number(i + 1, 2) != nil else { return nil }
            i += 3
        }
        if i < u.count, u[i] == 46 {
            i += 1
            let start = i
            while i < u.count, (48...57).contains(u[i]) { i += 1 }
            guard i > start else { return nil }
        }
        guard i < u.count else { return nil }
        var offset = 0
        if u[i] == 90 {
            guard i + 1 == u.count else { return nil }
        } else {
            guard u[i] == 43 || u[i] == 45 else { return nil }
            let sign = u[i] == 45 ? -1 : 1
            i += 1
            guard let oh = number(i, 2) else { return nil }
            i += 2
            if i < u.count, u[i] == 58 { i += 1 }
            guard let om = number(i, 2), i + 2 == u.count else { return nil }
            offset = sign * (oh * 60 + om)
        }
        let minuteOfDay = hour * 60 + minute
        return Stamp(day: day, minuteOfDay: minuteOfDay, instant: day * 1440 + minuteOfDay - offset)
    }

    static func clockLabel(_ minuteOfDay: Int) -> String { String(format: "%02d:%02d", minuteOfDay / 60, minuteOfDay % 60) }

    // MARK: Words

    static func durationLabel(_ minutes: Int) -> String {
        func plural(_ n: Int, _ w: String) -> String { "\(n) \(w)\(n == 1 ? "" : "s")" }
        if minutes < 60 { return plural(minutes, "minute") }
        let h = minutes / 60, r = minutes % 60
        return r == 0 ? plural(h, "hour") : "\(plural(h, "hour")) \(plural(r, "minute"))"
    }

    /// A name cut to 40 characters (Unicode scalars) with "…".
    static func shortTitle(_ text: String) -> String {
        let clean = text.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
        let scalars = Array(clean.unicodeScalars)
        guard scalars.count > titleChars else { return clean }
        var cut = String(String.UnicodeScalarView(scalars[0..<(titleChars - 1)]))
        while let last = cut.last, last.isWhitespace { cut.removeLast() }
        return cut + "…"
    }

    private static let zeroDigit: Set<String> = ["JPY", "KRW", "VND", "CLP", "ISK", "UGX"]
    private static let symbols = ["GBP": "£", "USD": "$", "EUR": "€"]

    /// Minor units in one whole unit of `currency` (1 for yen, 100 for pounds).
    static func minorFactor(_ currency: String) -> Int { zeroDigit.contains(currency) ? 1 : 100 }

    /// "£1,234.50", "CHF 12.00", "JPY 5,000".
    static func moneyLabel(_ minor: Int, _ currency: String) -> String {
        let scale = minorFactor(currency)
        let abs = Swift.abs(minor)
        let whole = String(abs / scale)
        var grouped = ""
        for (i, c) in whole.reversed().enumerated() {
            if i > 0, i % 3 == 0 { grouped.append(",") }
            grouped.append(c)
        }
        grouped = String(grouped.reversed())
        let fraction = scale == 1 ? "" : "." + String(format: "%02d", abs % scale)
        return "\(minor < 0 ? "-" : "")\(symbols[currency] ?? "\(currency) ")\(grouped)\(fraction)"
    }

    private static func isLetterOrNumber(_ s: Unicode.Scalar) -> Bool {
        switch s.properties.generalCategory {
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter,
             .decimalNumber, .letterNumber, .otherNumber: return true
        default: return false
        }
    }

    private static func isNumber(_ s: Unicode.Scalar) -> Bool {
        switch s.properties.generalCategory {
        case .decimalNumber, .letterNumber, .otherNumber: return true
        default: return false
        }
    }

    /// Lower-cased runs of letters and digits.
    static func words(_ text: String) -> [String] {
        var out: [String] = []
        var current = String.UnicodeScalarView()
        for s in text.lowercased().unicodeScalars {
            if isLetterOrNumber(s) { current.append(s) } else if !current.isEmpty { out.append(String(current)); current = String.UnicodeScalarView() }
        }
        if !current.isEmpty { out.append(String(current)) }
        return out
    }

    private static let hotelWords: Set<String> = ["hotel", "hostel", "airbnb", "resort", "lodge", "motel", "stay", "accommodation", "apartment"]
    private static let flightWords: Set<String> = ["flight", "flights", "fly", "airline", "plane"]
    private static let trainWords: Set<String> = ["train", "rail", "eurostar", "tgv", "amtrak"]

    /// The plan's kind: the one it carries, else read from its title (a device plan stores none).
    static func planKind(kind: String?, title: String) -> String {
        if let kind, ["flight", "hotel", "train", "event", "other"].contains(kind) { return kind }
        let w = words(title)
        if w.contains(where: { hotelWords.contains($0) }) { return "hotel" }
        if w.contains(where: { flightWords.contains($0) }) { return "flight" }
        if w.contains(where: { trainWords.contains($0) }) { return "train" }
        return "other"
    }

    /// A shop name reduced to lower-case letters and digits.
    static func merchantKey(_ name: String) -> String {
        var out = String.UnicodeScalarView()
        for s in name.lowercased().unicodeScalars where isLetterOrNumber(s) { out.append(s) }
        return String(out)
    }

    /// The place's last comma-separated part, lower case; nil for blank.
    static func cityKey(_ place: String?) -> String? {
        guard let place else { return nil }
        let parts = place.split(separator: ",", omittingEmptySubsequences: false)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }.filter { !$0.isEmpty }
        return parts.last
    }

    private static func sameCity(_ a: String, _ b: String) -> Bool { a == b || a.contains(b) || b.contains(a) }

    // MARK: Trips

    private struct Resolved {
        var plan: InboxCheckPlan
        var kind: String
        var id: String { plan.id }
        var start: Stamp?
        var end: Stamp?
        var startDay: Int?
        var endDay: Int?
    }

    private static func resolve(_ plan: InboxCheckPlan) -> Resolved {
        let start = parseStamp(plan.startsAt)
        var end = parseStamp(plan.endsAt)
        if let s = start, let e = end, e.instant <= s.instant { end = nil }
        let startDay = start?.day ?? dayNumber(plan.startDate)
        let endDay = end?.day ?? dayNumber(plan.endDate) ?? startDay
        return Resolved(plan: plan, kind: planKind(kind: plan.kind, title: plan.title), start: start, end: end, startDay: startDay, endDay: endDay)
    }

    private struct TripView {
        var trip: InboxCheckTrip
        var plans: [Resolved]
        var first: Int
        var last: Int
    }

    private static func view(_ trip: InboxCheckTrip, today: Int) -> TripView? {
        let plans = trip.plans.map(resolve).sorted { a, b in
            let ai = a.start?.instant ?? (a.startDay ?? 0) * 1440, bi = b.start?.instant ?? (b.startDay ?? 0) * 1440
            return ai != bi ? ai < bi : a.id < b.id
        }
        let days = plans.flatMap { [$0.startDay, $0.endDay] }.compactMap { $0 }
        guard let first = dayNumber(trip.startDate) ?? days.min(), let last = dayNumber(trip.endDate) ?? days.max(), last >= today else { return nil }
        return TripView(trip: trip, plans: plans, first: first, last: last)
    }

    private static func severity(_ day: Int?, _ today: Int) -> String {
        guard let day, day - today >= 0, day - today <= urgentDays else { return "digest" }
        return "urgent"
    }

    private static func link(_ kind: String, _ id: String) -> InboxFinding.Link { InboxFinding.Link(kind: kind, id: id) }

    private static func overlap(_ v: TripView, today: Int) -> InboxFinding? {
        let timed = v.plans.filter { $0.kind != "hotel" && $0.start != nil && $0.end != nil }
        var best: (a: Resolved, b: Resolved, minutes: Int)?
        var count = 0
        var earliest: Int?
        var refs = Set<String>()
        for i in timed.indices {
            for j in timed.indices where j > i {
                let a = timed[i], b = timed[j]
                let minutes = min(a.end!.instant, b.end!.instant) - max(a.start!.instant, b.start!.instant)
                if minutes < overlapMinutes { continue }
                count += 1
                refs.insert(a.id); refs.insert(b.id)
                let day = max(a.start!.day, b.start!.day)
                if earliest == nil || day < earliest! { earliest = day }
                if best == nil || minutes > best!.minutes { best = (a, b, minutes) }
            }
        }
        guard let best else { return nil }
        let title = shortTitle(v.trip.title)
        let pair = "\(shortTitle(best.a.plan.title)) and \(shortTitle(best.b.plan.title))"
        let message = count == 1
            ? "\(pair) overlap by \(durationLabel(best.minutes)) on \(title). Check the times."
            : "\(count) pairs of plans overlap on \(title). The biggest clash is \(pair), by \(durationLabel(best.minutes)). Check the times."
        return InboxFinding(id: "overlap:\(v.trip.id)", check: "overlap", severity: severity(earliest, today), message: message,
                            link: link("trip", v.trip.id), refs: [v.trip.id] + refs.sorted())
    }

    private static func isJourney(_ p: Resolved) -> Bool { p.kind == "flight" || p.kind == "train" }

    private static func arrivalGap(_ v: TripView, today: Int) -> InboxFinding? {
        var parts: [String] = []
        var refs = Set<String>()
        var soonest: Int?
        func note(_ day: Int) { if soonest == nil || day < soonest! { soonest = day } }
        let stays = v.plans.filter { $0.kind == "hotel" }

        for arrival in v.plans {
            guard isJourney(arrival), let end = arrival.end, end.minuteOfDay >= lateArrivalMinuteOfDay else { continue }
            guard let stay = stays.first(where: { $0.startDay == end.day }) else { continue }
            parts.append("\(shortTitle(arrival.plan.title)) gets in at \(clockLabel(end.minuteOfDay)), late for check-in at \(shortTitle(stay.plan.title)). Ask the stay if you can check in late.")
            refs.insert(arrival.id); refs.insert(stay.id); note(end.day)
            break
        }

        let known = !stays.isEmpty && stays.allSatisfy { s in
            if let a = s.startDay, let b = s.endDay { return b > a }
            return false
        }
        if known && v.last - v.first <= nightsSpanDays {
            var nights: [Int] = []
            var d = v.first
            while d < v.last {
                let covered = stays.contains { $0.startDay! <= d && d < $0.endDay! }
                let travelling = v.plans.contains { p in
                    guard isJourney(p), let s = p.start, let e = p.end else { return false }
                    return s.day <= d && e.day > d
                }
                if !covered && !travelling { nights.append(d) }
                d += 1
            }
            if let runStart = nights.first {
                // The first run of consecutive nights: `nights` is ascending, so walk it (a search per night was quadratic).
                var k = 0
                while k + 1 < nights.count && nights[k + 1] == nights[k] + 1 { k += 1 }
                let runEnd = nights[k]
                let whereText = runStart == runEnd ? "the night of \(dayLabel(runStart))" : "the nights of \(dayLabel(runStart)) to \(dayLabel(runEnd))"
                let more = nights.count - (runEnd - runStart + 1)
                let tail = more > 0 ? ", and \(more) more night\(more == 1 ? "" : "s")" : ""
                parts.append("\(shortTitle(v.trip.title)) has no stay for \(whereText)\(tail). Add one if you need it.")
                refs.insert(v.trip.id); note(runStart)
            }
        }
        guard !parts.isEmpty else { return nil }
        return InboxFinding(id: "arrival_gap:\(v.trip.id)", check: "arrival_gap", severity: severity(soonest, today), message: parts.joined(separator: " "),
                            link: link("trip", v.trip.id), refs: [v.trip.id] + refs.filter { $0 != v.trip.id }.sorted())
    }

    private static func missingSegment(_ v: TripView, today: Int) -> InboxFinding? {
        var parts: [String] = []
        var refs = Set<String>()
        var soonest: Int?
        let travel = v.plans.filter(isJourney)
        let flights = travel.filter { $0.kind == "flight" }
        let stays = v.plans.filter { $0.kind == "hotel" }

        if !flights.isEmpty, v.first - today <= missingReturnHorizonDays {
            let lastTravel = travel.map { $0.endDay ?? $0.startDay ?? v.first }.max()!
            let tripEnd = max(v.last, stays.compactMap(\.endDay).max() ?? v.last)
            if tripEnd - lastTravel >= missingReturnGapDays {
                let lastFlight = flights.dropFirst().reduce(flights[0]) { a, b in (b.endDay ?? 0) >= (a.endDay ?? 0) ? b : a }
                parts.append("There's no flight or train home after \(shortTitle(lastFlight.plan.title)). The trip runs to \(dayLabel(tripEnd)). Add it if you've booked it.")
                refs.insert(lastFlight.id); refs.insert(v.trip.id)
                soonest = lastTravel
            }
        }

        let cities = travel.map { cityKey($0.plan.place) }
        if !travel.isEmpty, cities.allSatisfy({ $0 != nil }) {
            for stay in stays {
                let place = stay.plan.place ?? ""
                guard place.contains(","), let city = cityKey(place) else { continue }
                if cities.contains(where: { sameCity($0!, city) }) { continue }
                let label = place.split(separator: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }.last ?? city
                parts.append("\(shortTitle(stay.plan.title)) is in \(shortTitle(label)), but no flight or train goes there. Add it if you've booked it.")
                refs.insert(stay.id); refs.insert(v.trip.id)
                if let day = stay.startDay, soonest == nil || day < soonest! { soonest = day }
                break
            }
        }
        guard !parts.isEmpty else { return nil }
        return InboxFinding(id: "missing_segment:\(v.trip.id)", check: "missing_segment", severity: severity(soonest, today), message: parts.joined(separator: " "),
                            link: link("trip", v.trip.id), refs: [v.trip.id] + refs.filter { $0 != v.trip.id }.sorted())
    }

    // MARK: Receipts

    private static func recent(_ receipts: [InboxCheckReceipt], today: Int) -> [(r: InboxCheckReceipt, day: Int)] {
        receipts.compactMap { r in
            guard let day = dayNumber(r.date), day <= today, today - day <= receiptWindowDays else { return nil }
            return (r, day)
        }
    }

    private static func duplicates(_ receipts: [InboxCheckReceipt], today: Int) -> [InboxFinding] {
        var groups: [String: [(r: InboxCheckReceipt, day: Int)]] = [:]
        for e in recent(receipts, today: today) {
            let key = merchantKey(e.r.merchant)
            if key.isEmpty || e.r.totalMinor < duplicateMinMinor { continue }
            groups["\(key)|\(e.r.date)|\(e.r.currency)|\(e.r.totalMinor)", default: []].append(e)
        }
        var out: [InboxFinding] = []
        for entries in groups.values where entries.count >= 2 {
            let ids = entries.map(\.r.id).sorted()
            let first = entries.min { $0.r.id < $1.r.id }!
            let times = entries.count == 2 ? "twice" : "\(entries.count) times"
            let message = "\(shortTitle(first.r.merchant)) on \(dayLabel(first.day)) looks recorded \(times) for \(moneyLabel(first.r.totalMinor, first.r.currency)). Delete the extra if it's a repeat."
            out.append(InboxFinding(id: "duplicate_receipt:\(ids.joined(separator: "+"))", check: "duplicate_receipt", severity: "digest", message: message,
                                    link: link("receipt", ids[0]), refs: ids))
        }
        return out
    }

    private static func totalProblem(_ r: InboxCheckReceipt) -> String? {
        let total = r.totalMinor
        guard total > 0 else { return nil }
        let tolerance = max(totalToleranceFloorMinor, total / 50)
        func money(_ n: Int) -> String { moneyLabel(n, r.currency) }
        let lines = r.items ?? []
        let sum = lines.reduce(0) { $0 + $1.totalMinor }
        if !lines.isEmpty, let subtotal = r.subtotalMinor, abs(sum - subtotal) > tolerance {
            return "the items add up to \(money(sum)), but the subtotal says \(money(subtotal))."
        }
        if let subtotal = r.subtotalMinor, let tax = r.taxMinor {
            let parts = subtotal + tax + (r.extraMinor ?? 0)
            if abs(parts - total) > tolerance { return "the subtotal and tax come to \(money(parts)), but the total says \(money(total))." }
        }
        if !lines.isEmpty, r.subtotalMinor == nil {
            if sum > total + tolerance { return "the items add up to \(money(sum)), more than the total of \(money(total)). A discount would explain it." }
            if TripTime.floorDiv(sum * 3, 2) + tolerance < total { return "the items add up to \(money(sum)), well under the total of \(money(total)). An item may be missing." }
        }
        return nil
    }

    private static func totals(_ receipts: [InboxCheckReceipt], today: Int) -> [InboxFinding] {
        let bad = recent(receipts, today: today).compactMap { e -> (e: (r: InboxCheckReceipt, day: Int), problem: String)? in
            totalProblem(e.r).map { (e, $0) }
        }.sorted { $0.e.r.id < $1.e.r.id }
        guard let first = bad.first else { return [] }
        let ids = bad.map(\.e.r.id)
        let shop = "\(shortTitle(first.e.r.merchant)) on \(dayLabel(first.e.day)): \(first.problem)"
        let message = bad.count == 1 ? "\(shop) Check the receipt." : "\(bad.count) receipts have totals that don't add up. The first is \(shop) Check them."
        return [InboxFinding(id: "receipt_total:\(ids.joined(separator: "+"))", check: "receipt_total", severity: "digest", message: message,
                             link: link("receipt", ids[0]), refs: ids)]
    }

    // MARK: Recipes

    private static let unitWords: Set<String> = ["g", "kg", "mg", "ml", "l", "cl", "dl", "tsp", "tbsp", "cup", "cups", "oz", "lb", "lbs", "pinch", "dash", "clove", "cloves", "can", "cans", "tin", "tins", "tbs", "teaspoon", "teaspoons", "tablespoon", "tablespoons", "gram", "grams", "litre", "litres", "slice", "slices", "bunch", "handful", "pack", "packet"]
    private static let fillerWords: Set<String> = ["a", "an", "of", "the", "and", "or", "to", "for", "fresh", "chopped", "sliced", "diced", "large", "small", "medium", "ripe", "finely", "optional", "extra", "some", "about", "plus", "more"]

    /// The words that name an ingredient or an item: no numbers, units or filler, a trailing "s" removed.
    static func foodWords(_ text: String) -> [String] {
        let stripped = removingClosedParentheses(text)
        var out: [String] = []
        for w in words(stripped) {
            if let f = w.unicodeScalars.first, isNumber(f) { continue }
            if unitWords.contains(w) || fillerWords.contains(w) { continue }
            out.append(w.unicodeScalars.count > 3 && w.hasSuffix("s") && !w.hasSuffix("ss") ? String(w.dropLast()) : w)
        }
        return out
    }

    /// `text` with each "(…)" pair that closes replaced by a space, and an unclosed "(" left as it is (the TypeScript `\([^)]*\)`).
    private static func removingClosedParentheses(_ text: String) -> String {
        var out = ""
        var rest = Substring(text)
        while let open = rest.firstIndex(of: "(") {
            let afterOpen = rest.index(after: open)
            guard let close = rest[afterOpen...].firstIndex(of: ")") else { break }
            out += rest[rest.startIndex..<open] + " "
            rest = rest[rest.index(after: close)...]
        }
        return out + rest
    }

    private static func onList(_ ingredient: String, _ listWords: [[String]]) -> Bool {
        let ing = Set(foodWords(ingredient))
        guard !ing.isEmpty else { return false }
        return listWords.contains { item in
            !item.isEmpty && (item.allSatisfy { ing.contains($0) } || ing.allSatisfy { item.contains($0) })
        }
    }

    private static func recipeSuggestion(_ recipes: [InboxCheckRecipe], _ items: [InboxCheckListItem], today: Int) -> InboxFinding? {
        let listWords = items.filter { $0.collected != true }.map { foodWords($0.name) }
        var hits: [(recipe: InboxCheckRecipe, total: Int, listed: Int)] = []
        for recipe in recipes {
            guard let added = dayNumber(recipe.addedOn), added <= today, today - added <= recipeWindowDays else { continue }
            let named = recipe.ingredients.filter { !foodWords($0).isEmpty }
            guard named.count >= recipeMinIngredients else { continue }
            let listed = named.filter { onList($0, listWords) }.count
            if listed == named.count { continue }
            hits.append((recipe, named.count, listed))
        }
        hits.sort { $0.recipe.id < $1.recipe.id }
        guard let first = hits.first else { return nil }
        let cupboard = "ClearList doesn't know what's in your cupboard, so check what you have first."
        let message: String
        if hits.count > 1 {
            message = "\(hits.count) recipes you saved lately have ingredients that aren't on a shopping list. \(cupboard)"
        } else if first.listed == 0 {
            message = "\(shortTitle(first.recipe.title)): none of its \(first.total) ingredients are on a shopping list yet. \(cupboard)"
        } else {
            message = "\(shortTitle(first.recipe.title)): \(first.listed) of \(first.total) ingredients \(first.listed == 1 ? "seems" : "seem") to be on a shopping list already. \(cupboard)"
        }
        let ids = hits.map(\.recipe.id)
        return InboxFinding(id: "recipe_suggestion:\(ids.joined(separator: "+"))", check: "recipe_suggestion", severity: "digest", message: message,
                            link: link("recipe", ids[0]), refs: ids)
    }

    // MARK: Run

    /// Every finding for this input: urgent first, then by check, then by id. Empty when `today` isn't a valid day.
    static func run(_ input: InboxCheckInput) -> [InboxFinding] {
        guard let today = dayNumber(input.today) else { return [] }
        var out: [InboxFinding] = []
        for trip in input.trips ?? [] {
            guard let v = view(trip, today: today) else { continue }
            out.append(contentsOf: [overlap(v, today: today), arrivalGap(v, today: today), missingSegment(v, today: today)].compactMap { $0 })
        }
        out.append(contentsOf: duplicates(input.receipts ?? [], today: today))
        out.append(contentsOf: totals(input.receipts ?? [], today: today))
        if let recipe = recipeSuggestion(input.recipes ?? [], input.listItems ?? [], today: today) { out.append(recipe) }
        return out.sorted { a, b in
            if a.severity != b.severity { return a.severity == "urgent" }
            let ca = checkNames.firstIndex(of: a.check) ?? 0, cb = checkNames.firstIndex(of: b.check) ?? 0
            if ca != cb { return ca < cb }
            return a.id < b.id
        }
    }
}

// MARK: - This device's data

/// Reads the person's own trips, receipts, recipes and shopping lists into check input. Nothing leaves the device.
nonisolated enum InboxCheckInputBuilder {
    /// A timestamp with the zone's offset at that instant ("2026-03-14T22:15:00+01:00").
    static func stamp(_ date: Date, zone: TimeZone) -> String {
        let epoch = TripTime.epoch(date)
        let offset = TripTime.offset(zone, at: epoch) / 60
        let sign = offset < 0 ? "-" : "+"
        let minutes = TripTime.minuteOfDay(epoch: epoch, zone: zone)
        return "\(TripTime.localDate(epoch: epoch, zone: zone))T\(String(format: "%02d:%02d", minutes / 60, minutes % 60)):00\(sign)\(String(format: "%02d:%02d", Swift.abs(offset) / 60, Swift.abs(offset) % 60))"
    }

    private static func minor(_ amount: Double, currency: String) -> Int { Int((amount * Double(InboxChecks.minorFactor(currency))).rounded()) }

    @MainActor
    static func input(lists: [ClearList], receipts: [Receipt], recipes: [Recipe], now: Date = Date(), zone: TimeZone = .autoupdatingCurrent) -> InboxCheckInput {
        let live = lists.filter { !$0.isDeleted }
        var trips: [InboxCheckTrip] = []
        for root in live where root.isItinerary && root.parentListID == nil && !root.isArchived {
            let tripZone = TripTree.zone(of: root, in: live)
            var plans: [InboxCheckPlan] = []
            var seen = Set<UUID>()
            for node in TripTree.tree(rootID: root.id, in: live) {
                for item in TripPlanEdits.plans(of: node) where !item.isDeleted && !item.isCrossedOut && seen.insert(item.id).inserted {
                    let nodeZone = TripTree.zone(of: node, in: live)
                    let name = item.name.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !name.isEmpty else { continue }
                    var plan = InboxCheckPlan(id: item.id.uuidString.lowercased(), kind: nil, title: name, place: item.placeName)
                    if let start = item.startAt {
                        plan.startsAt = stamp(start, zone: nodeZone)
                        if let end = item.planEnd, end > start { plan.endsAt = stamp(end, zone: nodeZone) }
                    } else {
                        plan.startDate = item.dayDate
                    }
                    plans.append(plan)
                }
            }
            trips.append(InboxCheckTrip(
                id: root.id.uuidString.lowercased(), title: root.name,
                startDate: root.eventDate.map { TripTime.localDate($0, zone: tripZone) },
                endDate: root.eventEndDate.map { TripTime.localDate($0, zone: tripZone) }, plans: plans))
        }

        var seenReceipts = Set<UUID>()
        let receiptInputs: [InboxCheckReceipt] = receipts.compactMap { r in
            guard !r.isDeleted, seenReceipts.insert(r.id).inserted else { return nil }
            let currency = r.currency.uppercased()
            return InboxCheckReceipt(
                id: r.id.uuidString.lowercased(), merchant: r.storeName, date: TripTime.localDate(r.receiptDate, zone: zone), currency: currency,
                totalMinor: minor(r.total, currency: currency), subtotalMinor: r.subtotal.map { minor($0, currency: currency) },
                taxMinor: r.tax.map { minor($0, currency: currency) },
                items: r.uniqueItems.map { InboxCheckReceipt.Line(totalMinor: minor($0.totalPrice, currency: currency)) })
        }

        let recipeInputs: [InboxCheckRecipe] = recipes.filter { !$0.isDeleted }.map { recipe in
            let ingredients = (try? JSONDecoder().decode([String].self, from: Data(recipe.ingredientsJSON.utf8))) ?? []
            return InboxCheckRecipe(id: recipe.id.uuidString.lowercased(), title: recipe.name, ingredients: ingredients,
                                    addedOn: TripTime.localDate(recipe.createdAt, zone: zone))
        }

        // Shopping lists only: a trip, a stop or an archived list says nothing about what to buy.
        var listItems: [InboxCheckListItem] = []
        for list in live where list.listType == .grocery && !list.isTripNode && !list.isArchived {
            for item in list.items where !item.isDeleted && !item.isCrossedOut {
                listItems.append(InboxCheckListItem(name: item.name, listId: list.id.uuidString.lowercased(), listName: list.name, collected: item.isChecked))
            }
        }
        return InboxCheckInput(today: TripTime.localDate(now, zone: zone), trips: trips, receipts: receiptInputs, recipes: recipeInputs, listItems: listItems)
    }
}
