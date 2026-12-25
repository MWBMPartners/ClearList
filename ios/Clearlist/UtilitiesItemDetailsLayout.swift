//
//  UtilitiesItemDetailsLayout.swift
//  Clearlist
//
//  How the page of any item makes room for what it has (ClearList V2 A12): which details to show, in what order and how wide;
//  names to offer for a new one; what a typed value is; where a detail belongs; what a new photo adds; and the details a list's
//  rows share. Nothing here says which details a kind of thing should have. Pure. Android: `core/features-logic`
//  `ItemDetailsLayout.kt`, the same answers on ClearlistTests/ItemDetailsVectors.json.
//
//  How to call it:
//    layout(facts, builtIn, today:, largeText:)   the Details section. No sections: show nothing. The facts' own `type` and
//                                                 `summary` are not rows; the page may show them as the section's heading
//    suggestedLabels(for:in:missing:)             names for Add Detail; the person can always type their own
//    guessKind(text, writing)                     what they typed, as a value to keep; the person can change the kind
//    place(field, builtIn)                        whether it goes to something the app already has, or to `setField`
//    offer(new, existing, builtIn)                Add from Photo or File, line by line. Write the lines with a `slot` to the item
//                                                 itself, then `existing.merge(new, choosing:)` with the other parts chosen
//    rowDetails(items, chosen), order(items, by:descending:), choices(items, by:)    a list's rows, sorted or filtered by one
//

import Foundation

nonisolated enum ItemDetailsLayout {
    /// Shown before "Show all".
    static let maxShown = 8
    static let maxLabels = 12
    static let maxRowDetails = 2
    /// The longest value, in letters, that shares a line with another.
    static let maxHalf = 18

    /// A place the app has of its own for a detail.
    nonisolated enum Slot: String, Codable, CaseIterable, Sendable { case price, link, date, place, notes }

    /// One the item can have. Leave out those it can't.
    nonisolated struct BuiltIn: Equatable, Sendable {
        var slot: Slot
        /// The app's own name for it, in the person's language.
        var label: String
        /// price: money. link: link. date: a date. place: place. notes: text. nil when the item has none.
        var value: ItemFacts.Value?
    }

    // MARK: - The item's page

    nonisolated struct Row: Codable, Equatable, Sendable {
        /// The part's name in `ItemFacts`, or "source": the original, for a view that still has it.
        var part: String
        /// Two of these stand side by side; one is never left alone.
        var isHalf: Bool
        /// Under "Show all".
        var isFolded: Bool
        /// Days from today to a date: 0 during it, less than 0 since its end. nil for anything else, or a date with no day.
        var days: Int?
    }

    nonisolated struct Section: Codable, Equatable, Sendable {
        /// next, details or links.
        var name: String
        var rows: [Row]
    }

    /// What matters next first (coming dates, a status, a place), then the details in their own order, then links and the
    /// original. What the page already shows in a built-in place isn't shown twice. `today` is a `CivilDate` day.
    static func layout(_ facts: ItemFacts, _ builtIn: [BuiltIn], today: Int, largeText: Bool) -> [Section] {
        var next: [Row] = [], details: [Row] = [], links: [Row] = []
        func row(_ part: String, half: Bool, _ when: ItemFacts.When? = nil) -> Row {
            Row(part: part, isHalf: half && !largeText, isFolded: false, days: when.flatMap { days($0, today) })
        }
        func isShown(_ detail: Detail?) -> Bool { detail.map { home($0, builtIn).has != "same" } ?? true }

        let dates = facts.dates.filter { isShown(Detail($0)) }
        // A date may lead only when it is known well enough to act on, and is still to come.
        let coming = dates.enumerated().compactMap { index, date -> (first: Int, index: Int, date: ItemFacts.DateFact)? in
            guard let role = date.role, role.isAhead, date.basis?.isFirm == true, let days = date.when.days, days.upperBound >= today
            else { return nil }
            return (days.lowerBound, index, date)
        }.sorted { ($0.first, $0.index) < ($1.first, $1.index) }.map(\.date)
        next += coming.map { row("dates:\($0.id)", half: isShort($0.when), $0.when) }
        // Every item is saved: that says nothing.
        if let status = facts.status, status.value != .saved {
            next.insert(row("status", half: true), at: status.value == .cancelled ? 0 : next.count)
        }
        let places = facts.places.filter { $0.role != .taken && isShown(Detail($0)) }
        if let place = places.first { next.append(row("places:\(place.id)", half: false)) }

        for field in facts.fields where ItemFacts.shown(field) != nil && isShown(Detail(field)) {
            var when: ItemFacts.When?
            if case .date(let date) = field.value { when = date }
            details.append(row("fields:\(field.id)", half: isShort(field), when))
        }
        for date in dates where !coming.contains(where: { $0.id == date.id }) {
            details.append(row("dates:\(date.id)", half: isShort(date.when), date.when))
        }
        details += places.dropFirst().map { row("places:\($0.id)", half: false) }

        links += facts.links.filter { isShown(Detail($0)) }.map { row("links:\($0.id)", half: false) }
        links += facts.places.filter { $0.role == .taken }.map { row("places:\($0.id)", half: false) }
        if facts.source != nil { links.append(row("source", half: false)) }

        var room = maxShown
        return [("next", next), ("details", details), ("links", links)].compactMap { name, rows -> Section? in
            guard !rows.isEmpty else { return nil }
            let shown = Array(rows.prefix(room))
            room -= shown.count
            let folded = rows.dropFirst(shown.count).map { row in
                var row = row
                row.isFolded = true
                return row
            }
            return Section(name: name, rows: paired(shown) + paired(folded))
        }
    }

    /// A half with no other half after it takes the full width.
    private static func paired(_ rows: [Row]) -> [Row] {
        var out = rows
        var index = 0
        while index < out.count {
            if out[index].isHalf, index + 1 < out.count, out[index + 1].isHalf {
                index += 2
            } else {
                out[index].isHalf = false
                index += 1
            }
        }
        return out
    }

    private static func days(_ when: ItemFacts.When, _ today: Int) -> Int? {
        guard let span = when.days, let exact = when.first?.exact, exact == .day || exact == .minute else { return nil }
        return span.contains(today) ? 0 : today < span.lowerBound ? span.lowerBound - today : span.upperBound - today
    }

    private static func isShort(_ when: ItemFacts.When) -> Bool { (when.end == nil || when.end == when.start) && when.endTime == nil && when.repeats == nil }

    private static func isShort(_ field: ItemFacts.Field) -> Bool {
        guard width(field.label) <= maxHalf else { return false }
        switch field.value {
        case .flag: return true
        case .date(let when): return isShort(when)
        case .money(_, _, let per): return width(per ?? "") <= maxHalf / 2
        case .number(let number, let unit): return width(number) + width(unit ?? "") <= maxHalf
        case .text(let text), .choice(let text): return width(text) <= maxHalf
        case nil: return width(field.said ?? "") <= maxHalf
        // A map or an address to open needs the room.
        case .place, .link: return false
        }
    }

    /// About how many letters wide: marks take no room, and Chinese, Japanese, Korean and emoji take two.
    private static func width(_ text: String) -> Int {
        text.unicodeScalars.reduce(0) { sum, scalar in
            switch scalar.properties.generalCategory {
            case .nonspacingMark, .enclosingMark, .format: return sum
            default: break
            }
            switch scalar.value {
            case 0x1100...0x115F, 0x2E80...0xA4CF, 0xAC00...0xD7A3, 0xF900...0xFAFF, 0xFF00...0xFF60, 0x1F300...0x1FAFF, 0x20000...0x3FFFF:
                return sum + 2
            default: return sum + 1
            }
        }
    }

    // MARK: - Where a detail belongs

    nonisolated struct Placement: Codable, Equatable, Sendable {
        /// The app's own place for it; nil: it stays in the item's details.
        var slot: Slot?
        /// What is in that place now: nothing, same (keep no second copy) or differs (show both, and let the person choose).
        var has: String
    }

    /// By the kind of value and the app's own name for the place, never by a guess: a deposit isn't the price. An address, a
    /// place or a note that is already there is the same under any name.
    static func place(_ field: ItemFacts.Field, _ builtIn: [BuiltIn]) -> Placement {
        Detail(field).map { home($0, builtIn) } ?? Placement(has: "nothing")
    }

    /// Any part, seen as a value that may have a place of its own.
    private struct Detail {
        var value: ItemFacts.Value
        /// nil when its role says what it is: the start, where it happens, its address.
        var label: String?

        // A guessed date never goes to the item's own date, which reminds: the person says which day it is first.
        init?(_ field: ItemFacts.Field) {
            guard let value = field.value else { return nil }
            if case .date = value, field.basis == .guessed { return nil }
            (self.value, label) = (value, ItemFacts.plain(field.label))
        }

        init?(_ date: ItemFacts.DateFact) {
            guard date.role == .starts, date.basis != .guessed else { return nil }
            value = .date(date.when)
        }

        init?(_ place: ItemFacts.Place) {
            guard place.role == .event || place.role == .shows, let name = place.name ?? place.address else { return nil }
            value = .place(name)
        }

        init(_ link: ItemFacts.Link) { value = .link(link.url) }
    }

    private static func home(_ detail: Detail, _ builtIn: [BuiltIn], taken: Set<Slot> = []) -> Placement {
        for place in builtIn where fits(detail.value, place.slot) {
            let same = place.value.map { isSame(detail.value, $0) } ?? false
            let isNamed = detail.label == nil || detail.label == ItemFacts.plain(place.label)
            // "Doors" on the item's own date says more than the date.
            let anyName = place.slot == .notes || place.slot != .date && detail.value.kind == place.slot.rawValue
            if same && (isNamed || anyName) { return Placement(slot: place.slot, has: "same") }
            guard isNamed, !taken.contains(place.slot) else { continue }
            if place.value == nil { return Placement(slot: place.slot, has: "nothing") }
            // An item may have many addresses: another one is one more, not a change.
            if place.slot == .link && detail.label == nil { continue }
            return Placement(slot: place.slot, has: "differs")
        }
        return Placement(has: "nothing")
    }

    private static func fits(_ value: ItemFacts.Value, _ slot: Slot) -> Bool {
        switch (slot, value) {
        case (.price, .money(_, _, let per)): per == nil
        case (.link, .link), (.place, .place), (.place, .text), (.notes, .text): true
        case (.date, .date(let when)): isShort(when) && (when.first?.exact == .day || when.first?.exact == .minute)
        default: false
        }
    }

    private static func isSame(_ a: ItemFacts.Value, _ b: ItemFacts.Value) -> Bool {
        switch (a, b) {
        case (.money(let x, let c, _), .money(let y, let d, _)): x == y && c == d
        case (.date(let x), .date(let y)): x.start == y.start && (x.zone == nil || y.zone == nil || x.zone == y.zone)
        case (.link(let x), .link(let y)): x.utf8.elementsEqual(y.utf8)
        case (.text(let x), .text(let y)), (.text(let x), .place(let y)), (.place(let x), .text(let y)), (.place(let x), .place(let y)):
            ItemFacts.plain(x) == ItemFacts.plain(y)
        default: false
        }
    }

    // MARK: - Names for Add Detail

    nonisolated struct Label: Codable, Equatable, Sendable {
        var label: String
        /// The kind of value it most often has; nil when only the capture asked for it.
        var kind: String?
        /// How many of the list's other items have it.
        var items: Int
    }

    /// From the other items of the list, the most common first, then what the capture said was missing. Never one the item has.
    static func suggestedLabels(for item: ItemFacts, in others: [ItemFacts], missing: [String], _ builtIn: [BuiltIn] = []) -> [Label] {
        let has = Set(item.fields.map { ItemFacts.plain($0.label) } + builtIn.filter { $0.value != nil }.map { ItemFacts.plain($0.label) })
        struct Use { var order: Int; var items = 0; var spellings: [String: Int] = [:]; var kinds: [String: Int] = [:] }
        var uses: [String: Use] = [:]
        for other in others {
            var seen: Set<String> = []
            for field in other.fields {
                let key = ItemFacts.plain(field.label)
                guard let value = field.value, !has.contains(key), seen.insert(key).inserted else { continue }
                var use = uses[key] ?? Use(order: uses.count)
                use.items += 1
                use.spellings[field.label, default: 0] += 1
                use.kinds[value.kind, default: 0] += 1
                uses[key] = use
            }
        }
        /// The most common; of two as common, the first in byte order.
        func top(_ counts: [String: Int]) -> String {
            counts.min { a, b in a.value != b.value ? a.value > b.value : a.key.utf8.lexicographicallyPrecedes(b.key.utf8) }!.key
        }
        var out = uses.values.sorted { ($1.items, $0.order) < ($0.items, $1.order) }
            .map { Label(label: top($0.spellings), kind: top($0.kinds), items: $0.items) }
        var seen = has.union(uses.keys)
        for name in missing {
            guard let label = ItemFacts.line(name, 40), seen.insert(ItemFacts.plain(label)).inserted else { continue }
            out.append(Label(label: label, kind: nil, items: 0))
        }
        return Array(out.prefix(maxLabels))
    }

    // MARK: - What a typed value is

    /// How the person writes. Each platform fills it from its own settings and the app's words.
    nonisolated struct Writing: Codable, Equatable, Sendable {
        nonisolated struct Currency: Codable, Equatable, Sendable {
            var code: String
            var symbols: [String]
            /// Decimals: 2 for GBP, 0 for JPY.
            var digits: Int
        }

        /// The characters between whole and part, and between thousands ("" for none).
        var decimal: String
        var group: String
        /// The person's own currency: whose "$" it is.
        var currency: String?
        var currencies: [Currency]
        /// dmy, mdy or ymd.
        var dateOrder: String
        /// January to December, each with every form it is written in.
        var months: [[String]]
        /// Words inside a date that say nothing: "de", "of".
        var joins: [String]
        var yes: [String]
        var no: [String]
        /// What follows a number and is no unit: "th", "pm".
        var notUnits: [String]
    }

    /// Only what can't be read another way: anything else is text, just as typed. nil when nothing was typed.
    static func guessKind(_ text: String, _ writing: Writing) -> ItemFacts.Value? {
        guard let typed = ItemFacts.line(text, 500) else { return nil }
        let plain = ItemFacts.plain(typed)
        if writing.yes.contains(where: { ItemFacts.plain($0) == plain }) { return .flag(true) }
        if writing.no.contains(where: { ItemFacts.plain($0) == plain }) { return .flag(false) }
        if ItemFacts.host(typed) != nil { return .link(typed) }
        if typed.lowercased().hasPrefix("www."), typed.utf8.filter({ $0 == 46 }).count >= 2, ItemFacts.host("https://\(typed)") != nil {
            return .link("https://\(typed)")
        }
        // Digits of any script as 0 to 9, and every kind of space as one.
        var view = String.UnicodeScalarView()
        for scalar in typed.unicodeScalars {
            if scalar.properties.generalCategory == .decimalNumber, let digit = scalar.properties.numericValue {
                view.append(Unicode.Scalar(UInt8(48 + Int(digit))))
            } else {
                view.append(scalar.value == 0x2212 ? "-" : isSpace(scalar) ? " " : scalar)
            }
        }
        let line = String(view)
        return date(line, writing).map(ItemFacts.Value.date) ?? amount(Array(view), writing) ?? .text(typed)
    }

    private static func isSpace(_ scalar: Unicode.Scalar) -> Bool { [0x20, 0xA0, 0x2007, 0x2009, 0x202F].contains(scalar.value) }

    /// A whole date with its year, a month and its year, or a day and its month. "3/4" and "03/04/27" could be several.
    private static func date(_ line: String, _ writing: Writing) -> ItemFacts.When? {
        func when(_ text: String) -> ItemFacts.When? {
            let when = ItemFacts.When(start: text)
            return when.isValid ? when : nil
        }
        if line.utf8.count >= 7, line.utf8.first != 45, let iso = when(line) { return iso }
        var tokens = line.split(whereSeparator: { $0 == " " || $0 == "," }).map(String.init)
        var time = ""
        if tokens.count > 1, let last = tokens.last, last.utf8.contains(58) {
            let padded = last.utf8.count == 4 ? "0\(last)" : last
            guard CivilDate.minutes(padded) != nil else { return nil }
            time = "T\(padded)"
            tokens.removeLast()
        }
        func two(_ text: String) -> String { text.utf8.count == 1 ? "0\(text)" : text }
        func isNumber(_ text: String, _ length: ClosedRange<Int>) -> Bool {
            length.contains(text.utf8.count) && text.utf8.allSatisfy { (48...57).contains($0) }
        }
        func whole(_ year: String, _ month: String, _ day: String) -> ItemFacts.When? {
            guard isNumber(year, 4...4), isNumber(month, 1...2), isNumber(day, 1...2) else { return nil }
            return when("\(year)-\(two(month))-\(two(day))\(time)")
        }

        // 4/5/2027, 4. 5. 2027, 2027年5月4日
        let joined = tokens.joined()
        let marks = joined.unicodeScalars.filter { !(48...57).contains($0.value) }.map { String($0) }
        let numbers = joined.unicodeScalars.split { !(48...57).contains($0.value) }.map { String($0) }
        if numbers.count == 3, tokens.allSatisfy({ $0.utf8.contains { (48...57).contains($0) } }) {
            let isPlain = marks.count == 2 && marks[0] == marks[1] && ["/", ".", "-"].contains(marks[0])
            let isNamed = [["年", "月", "日"], ["년", "월", "일"]].contains(marks)
            // "4 5 2027" and "2027. 5. 4." are read as nothing.
            guard isPlain || isNamed, tokens.count == 1 || marks[0] != "-" && marks[0] != "/" else { return nil }
            if numbers[0].utf8.count == 4 { return whole(numbers[0], numbers[1], numbers[2]) }
            switch writing.dateOrder {
            case "dmy": return whole(numbers[2], numbers[1], numbers[0])
            case "mdy": return whole(numbers[2], numbers[0], numbers[1])
            default: return nil
            }
        }

        // 4 May 2027, May 4, May 2027
        let joins = Set(writing.joins.map(ItemFacts.plain))
        let words = BookingShape.words(tokens.joined(separator: " ")).unicodeScalars.split(separator: " ").map { String($0) }.filter { !joins.contains($0) }
        guard (2...3).contains(words.count) else { return nil }
        let named = words.enumerated().compactMap { index, word in
            writing.months.firstIndex { $0.contains { ItemFacts.plain($0) == word } }.map { (index, String($0 + 1)) }
        }
        guard named.count == 1, let (index, month) = named.first else { return nil }
        let rest = words.enumerated().filter { $0.offset != index }.map(\.element)
        let years = rest.filter { isNumber($0, 4...4) }, dayNumbers = rest.filter { isNumber($0, 1...2) }
        if rest.count == 2 {
            guard let year = years.first, let day = dayNumbers.first else { return nil }
            return whole(year, month, day)
        }
        if let day = dayNumbers.first {
            let when = ItemFacts.When(start: "--\(two(month))-\(two(day))", time: time.isEmpty ? nil : String(time.dropFirst()))
            return when.isValid ? when : nil
        }
        return time.isEmpty ? years.first.flatMap { when("\($0)-\(two(month))") } : nil
    }

    /// An amount of money, or a number with or without its unit.
    private static func amount(_ line: [Unicode.Scalar], _ writing: Writing) -> ItemFacts.Value? {
        func isDigit(_ scalar: Unicode.Scalar) -> Bool { (48...57).contains(scalar.value) }
        func text(_ scalars: some Sequence<Unicode.Scalar>) -> String {
            var view = String.UnicodeScalarView()
            view.append(contentsOf: scalars)
            return String(view).trimmingCharacters(in: CharacterSet(charactersIn: " "))
        }
        guard let first = line.firstIndex(where: isDigit) else { return nil }
        let decimal = writing.decimal.unicodeScalars.first
        let group = writing.group.unicodeScalars.first.map { isSpace($0) ? " " : $0 }
        var end = first
        while end < line.count {
            let isMark = line[end] == decimal || line[end] == group
            guard isDigit(line[end]) || isMark && end + 1 < line.count && isDigit(line[end + 1]) else { break }
            end += 1
        }
        guard let (whole, part, isGrouped) = number(line[first..<end], decimal, group) else { return nil }
        var before = text(line[..<first]), after = text(line[end...])
        let isNegative = before.hasPrefix("-") || before.hasSuffix("-")
        if isNegative { before = before.hasPrefix("-") ? text(before.unicodeScalars.dropFirst()) : text(before.unicodeScalars.dropLast()) }
        let sign = isNegative ? "-" : ""

        // Money, with its currency on one side only.
        var per: String?
        if !before.isEmpty, let slash = after.unicodeScalars.first, slash == "/" {
            per = text(after.unicodeScalars.dropFirst())
            after = ""
            guard isUnit(per!, writing) else { return nil }
        }
        if !before.isEmpty || isCurrency(after, writing) {
            guard before.isEmpty || after.isEmpty, let currency = currency(before.isEmpty ? after : before, writing),
                  part.count <= currency.digits, currency.digits <= 9 else { return nil }
            let digits = whole + part + String(repeating: "0", count: currency.digits - part.count)
            guard digits.count <= 15, let minor = Int64("\(sign)\(digits)") else { return nil }
            return .money(minor: minor, currency: currency.code, per: per)
        }
        // "12A" is a seat, and "12 A" isn't how it was typed.
        let isJoined = after.utf8.count == 1 && end < line.count && line[end].properties.isUppercase
        guard after.isEmpty || isUnit(after, writing) && !isJoined else { return nil }
        // "1924" is as likely a year.
        if after.isEmpty, part.isEmpty, !isNegative, !isGrouped, whole.count == 4, whole >= "1000", whole <= "2999" { return nil }
        return .number("\(sign)\(whole)\(part.isEmpty ? "" : ".\(part)")", unit: after.isEmpty ? nil : after)
    }

    /// The whole and the decimal digits. nil when it is written as no number is: "007", "1,23", "1.2.3".
    private static func number(_ scalars: ArraySlice<Unicode.Scalar>, _ decimal: Unicode.Scalar?,
                               _ group: Unicode.Scalar?) -> (whole: String, part: String, isGrouped: Bool)? {
        let sides = scalars.split(separator: decimal ?? "\0", omittingEmptySubsequences: false)
        guard sides.count <= 2, decimal != group || group == nil else { return nil }
        let groups = group.map { sides[0].split(separator: $0, omittingEmptySubsequences: false) } ?? [sides[0]]
        let part = sides.count > 1 ? sides[1] : []
        // Thousands, or as in India: the last three, then by twos.
        if groups.count > 1 {
            let middle = groups.dropFirst().dropLast()
            guard groups.last!.count == 3, (1...3).contains(groups[0].count),
                  middle.allSatisfy({ $0.count == 3 }) || groups[0].count <= 2 && middle.allSatisfy({ $0.count == 2 }) else { return nil }
        }
        let whole = groups.joined()
        guard (1...15).contains(whole.count), whole.count == 1 || whole.first != "0", part.count <= 9,
              part.allSatisfy({ (48...57).contains($0.value) }) else { return nil }
        return (String(String.UnicodeScalarView(whole)), String(String.UnicodeScalarView(part)), groups.count > 1)
    }

    private static func isCurrency(_ text: String, _ writing: Writing) -> Bool {
        writing.currencies.contains { $0.code == text || $0.symbols.contains(text) }
    }

    /// The one it can only be: by its code, or by a symbol that is the person's own currency's or no other's.
    private static func currency(_ text: String, _ writing: Writing) -> Writing.Currency? {
        if let code = writing.currencies.first(where: { $0.code == text }) { return code }
        let found = writing.currencies.filter { $0.symbols.contains(text) }
        return found.first { $0.code == writing.currency } ?? (found.count == 1 ? found[0] : nil)
    }

    /// One short word or sign: "kg", "m²", "km/h", "%", "°C". A digit only as a power: "m2", not "x4" or "e5".
    private static func isUnit(_ text: String, _ writing: Writing) -> Bool {
        let signs = "%‰°′″'\"".unicodeScalars, joins = "/²³·".unicodeScalars
        var scalars = Array(text.unicodeScalars)
        guard scalars.count <= 12, !writing.notUnits.contains(where: { ItemFacts.plain($0) == ItemFacts.plain(text) }) else { return false }
        if scalars.count > 1, let last = scalars.last, last == "2" || last == "3", scalars[0] != "x" { scalars.removeLast() }
        guard let first = scalars.first, first.properties.isAlphabetic || signs.contains(first) else { return false }
        return scalars.allSatisfy { scalar in
            switch scalar.properties.generalCategory {
            case .nonspacingMark, .spacingMark: true
            default: scalar.properties.isAlphabetic || signs.contains(scalar) || joins.contains(scalar)
            }
        }
    }

    // MARK: - Add from Photo or File

    /// One detail a new reading has.
    nonisolated struct Offer: Codable, Equatable, Sendable {
        /// Its name in the new reading.
        var part: String
        /// add, same (nothing to do), differs (show both, with the item's own chosen) or full (no room).
        var what: String
        /// differs: the item's own part.
        var with: String?
        /// It goes to, or is already in, this place of the app's own.
        var slot: Slot?
        /// differs: the person set the item's value, or it is in the app's own place.
        var isYours: Bool
    }

    /// What `new` has that the item may take, line by line. Nothing is changed, and what differs is never chosen beforehand.
    /// Where the new photo was taken isn't offered: it says nothing of the item.
    static func offer(_ new: ItemFacts, _ existing: ItemFacts, _ builtIn: [BuiltIn]) -> [Offer] {
        var reading = new
        reading.places.removeAll { $0.role == .taken }
        var slots: [String: Placement] = [:]
        var taken: Set<Slot> = []
        func settle(_ part: String, _ detail: Detail?) -> Bool {
            guard let detail else { return false }
            let home = home(detail, builtIn, taken: taken)
            guard let slot = home.slot else { return false }
            if home.has != "same" { taken.insert(slot) }
            slots[part] = home
            return true
        }
        // What the item is and its summary are only filled in.
        let parts = (new.type == nil || existing.type != nil ? [] : ["type"])
            + (new.summary == nil || existing.summary != nil ? [] : ["summary"]) + (new.status == nil ? [] : ["status"])
            + reading.dates.map { "dates:\($0.id)" } + reading.places.map { "places:\($0.id)" }
            + reading.fields.map { "fields:\($0.id)" } + reading.links.map { "links:\($0.id)" }
            + (new.concepts.isEmpty || !existing.concepts.isEmpty ? [] : ["concepts"])
        reading.dates.removeAll { settle("dates:\($0.id)", Detail($0)) }
        reading.places.removeAll { settle("places:\($0.id)", Detail($0)) }
        reading.fields.removeAll { settle("fields:\($0.id)", Detail($0)) }
        reading.links.removeAll { settle("links:\($0.id)", Detail($0)) }

        let merge = existing.merge(reading)
        let isFull = merge.changes.first?.part == "all"
        let changes = Dictionary(merge.changes.map { ($0.from, $0) }, uniquingKeysWith: { first, _ in first })
        return parts.map { part in
            if let home = slots[part] {
                return Offer(part: part, what: home.has == "nothing" ? "add" : home.has, slot: home.slot, isYours: home.has == "differs")
            }
            guard let change = changes[part] else { return Offer(part: part, what: isFull ? "full" : "same", isYours: false) }
            switch change.what {
            case "added": return Offer(part: part, what: "add", isYours: false)
            case "leftOut": return Offer(part: part, what: "full", isYours: false)
            default: return Offer(part: part, what: "differs", with: change.part, isYours: existing.basis(of: change.part) == .you)
            }
        }
    }

    // MARK: - A list's rows

    /// For each item, the details chosen for the list (`maxRowDetails` at most, by name), each in its own column: nil where the
    /// item has none.
    static func rowDetails(_ items: [ItemFacts], _ chosen: [String]) -> [[ItemFacts.Shown?]] {
        var seen: Set<String> = []
        let labels = chosen.map(ItemFacts.plain).filter { seen.insert($0).inserted }.prefix(maxRowDetails)
        return items.map { item in labels.map { label in field(item, label).flatMap(ItemFacts.shown) } }
    }

    /// Items whose values can be compared with each other.
    nonisolated struct Run: Codable, Equatable, Sendable {
        /// The kind of value; nil for the last run: the items that lack it, or have one with no place in an order.
        var kind: String?
        /// The unit or currency they share, for a heading when there is more than one run, and what the amount is for.
        var unit: String?
        var per: String?
        /// Places in the list given, in order.
        var items: [Int]
    }

    /// The items by one detail. Different units or currencies are never put in one order: each has its own run, the largest first.
    /// Equal values keep the order given.
    static func order(_ items: [ItemFacts], by label: String, descending: Bool) -> [Run] {
        let (runs, without) = runs(items, by: label)
        let ordered = runs.map { run in
            let rows = run.rows.sorted { a, b in
                if a.key == b.key { return a.item < b.item }
                return a.key.utf8.lexicographicallyPrecedes(b.key.utf8) != descending
            }
            return Run(kind: run.kind, unit: run.unit, per: run.per, items: rows.map(\.item))
        }
        return ordered + (without.isEmpty ? [] : [Run(items: without)])
    }

    /// The values of one detail with the items that have each, to filter by: in the same order, without the items that lack it.
    static func choices(_ items: [ItemFacts], by label: String) -> [[Int]] {
        runs(items, by: label).runs.flatMap { run in
            Dictionary(grouping: run.rows, by: \.key).sorted { $0.key.utf8.lexicographicallyPrecedes($1.key.utf8) }.map { $0.value.map(\.item) }
        }
    }

    private static func field(_ item: ItemFacts, _ label: String) -> ItemFacts.Field? { item.fields.first { ItemFacts.plain($0.label) == label } }

    private struct Rows { var kind: String; var unit: String?; var per: String?; var rows: [(key: String, item: Int)] }

    private static func runs(_ items: [ItemFacts], by label: String) -> (runs: [Rows], without: [Int]) {
        let label = ItemFacts.plain(label)
        var runs: [Rows] = []
        var places: [String: Int] = [:]
        var without: [Int] = []
        for (index, item) in items.enumerated() {
            guard let field = field(item, label), let key = ItemFacts.sortKey(field) else {
                without.append(index)
                continue
            }
            var run = Rows(kind: field.value?.kind ?? "said", unit: nil, per: nil, rows: [])
            switch field.value {
            case .number(_, let unit): run.unit = unit
            case .money(_, let currency, let per): (run.unit, run.per) = (currency, per)
            default: break
            }
            // Words are compared with words, whatever they are called.
            let kind = ["text", "place", "choice", "link", "said"].contains(run.kind) ? "text" : run.kind
            let id = [kind, run.unit.map(ItemFacts.plain) ?? "", run.per.map(ItemFacts.plain) ?? ""].joined(separator: "\n")
            if places[id] == nil {
                places[id] = runs.count
                run.kind = kind
                runs.append(run)
            }
            runs[places[id]!].rows.append((key, index))
        }
        return (runs.enumerated().sorted { ($1.element.rows.count, $0.offset) < ($0.element.rows.count, $1.offset) }.map(\.element), without)
    }
}

nonisolated private extension ItemFacts.DateRole {
    /// It is about something that is still going to happen.
    var isAhead: Bool { ![.issued, .made, .past, .unknown].contains(self) }
}

nonisolated private extension ItemFacts {
    func basis(of part: String) -> Basis? {
        if part == "status" { return status?.basis }
        return fields.first { "fields:\($0.id)" == part }?.basis ?? dates.first { "dates:\($0.id)" == part }?.basis
            ?? places.first { "places:\($0.id)" == part }?.basis
    }
}
