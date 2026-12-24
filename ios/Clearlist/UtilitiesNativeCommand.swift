//
//  UtilitiesNativeCommand.swift
//  Clearlist
//
//  ClearList V2 P3-4 (docs/clearlist-v2/BRIEF.md §2.5, §4.1): what a typed or spoken sentence means with no model. It is
//  the first step of Ask ClearList; only `notUnderstood` may go on to a model. A wrong confident answer is worse than
//  handing over, so anything that reads two ways is a question (`choose`) or `notUnderstood`. Nothing is applied here:
//  every change is a proposal for the person to accept, except adding to the list on screen (`now`), as quick add does.
//  English (UK and US) only. Text inside quotes is data, never a command.
//  Android: `core/features-logic` `NativeCommand`; the shared vectors are ClearlistTests/NativeCommandVectors.json.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network, no clock (the caller passes `now`).
//

import Foundation

nonisolated enum NativeCommand {
    // MARK: - What comes in

    nonisolated enum Kind: String, Sendable { case list, group, project, trip, recipe }

    nonisolated struct Target: Sendable {
        let id: String
        let name: String
        let kind: Kind
        var listType: ListType = .general
        var canEdit = true
        /// A trip's or project's dates, "yyyy-MM-dd".
        var start: String? = nil
        var end: String? = nil
        /// A recipe's servings.
        var servings: Int? = nil
    }

    nonisolated struct Item: Sendable {
        let id: String
        let name: String
        let listID: String
        var done = false
    }

    nonisolated struct Input: Sendable {
        var text: String
        var targets: [Target] = []
        var items: [Item] = []
        /// The list on screen, if any.
        var currentListID: String? = nil
        /// Where an item goes when no list is named and none is on screen.
        var defaultListID: String? = nil
        var now: Date
        var timeZone: TimeZone
        var locale: Locale
        /// The person's `Calendar.firstWeekday`: 1 Sunday, 2 Monday.
        var firstWeekday = 2
        /// Dictated: "and" separates items, as dictation and Siri do today.
        var spoken = false
    }

    // MARK: - What comes out

    nonisolated struct NewItem: Equatable, Sendable {
        let name: String
        var quantity: Double = 1
        var unit = "each"
    }

    nonisolated enum DueScope: String, Sendable { case due, overdue, assigned }
    nonisolated enum DateKind: String, Sendable { case due, reminder }
    nonisolated enum ChoiceReason: String, Sendable { case list, target, item, date, split }
    nonisolated enum Refusal: String, Sendable { case delete, share, invite, pay, message, readOnly }
    /// Where the person does it by hand.
    nonisolated enum Place: String, Sendable { case list, shareSheet, members, balances, messagingApp, askOwner }

    nonisolated enum Reason: String, Sendable {
        case empty, tooLong, language, unknown, notFound, date, notPossible, alreadySo
    }

    nonisolated struct Conversion: Equatable, Sendable {
        /// "2 cup", the amount as an exact fraction.
        let from: String
        /// The exact result as a fraction, its kitchen rounding, and the unit.
        let exact: String
        let shown: String
        let unit: String
        let rounded: Bool
        /// Nobody said whose cups or pints, and it matters.
        let approximate: Bool
    }

    nonisolated struct Candidate: Equatable, Sendable {
        /// A list, item or target name, a "yyyy-MM-dd" date, or the item names.
        let label: String
        /// What happens if this one is picked.
        let outcome: Outcome
    }

    indirect nonisolated enum Outcome: Equatable, Sendable {
        /// `other` is the second reading of an "and" (one item, or several), offered beside `items`. `now`: the list is on
        /// screen, so add without asking.
        case add(listID: String, items: [NewItem], other: [NewItem]?, now: Bool)
        case open(id: String)
        /// What is on it.
        case show(id: String)
        /// `from` and `to` are nil for overdue and assigned-to-me.
        case due(DueScope, from: String?, to: String?)
        case setDate(itemID: String, kind: DateKind, day: String, time: String?)
        case tick(itemID: String, done: Bool)
        case scaleRecipe(id: String, from: Int, to: Int)
        case scaleLine(amount: String, unit: String?, name: String, rounded: Bool)
        case convert(Conversion)
        /// `days` is negative for a day gone by. `weeks`: asked in weeks.
        case daysUntil(targetID: String?, day: String, days: Int, weeks: Bool)
        /// `weekday`: 1 Sunday to 7 Saturday.
        case dayInfo(targetID: String?, day: String, weekday: Int)
        /// Answered by the app from the events it holds.
        case clashes(targetID: String?, from: String, to: String)
        case choose(ChoiceReason, [Candidate])
        case refused(Refusal, by: Place, targetID: String?)
        case notUnderstood(Reason)
    }

    static let maxLength = 500
    static let maxItems = 50
    static let maxItemLength = 80
    static let maxItemWords = 10
    static let maxCandidates = 8

    // MARK: - Reading

    static func read(_ input: Input) -> Outcome {
        guard input.text.unicodeScalars.count <= maxLength else { return .notUnderstood(.tooLong) }
        guard let region = englishRegion(input.locale.identifier) else { return .notUnderstood(.language) }
        guard let (text, quotes) = prepared(input.text) else { return .notUnderstood(.unknown) }
        let words = text.split(separator: " ").map(String.init)
        guard !words.isEmpty else { return .notUnderstood(.empty) }
        let reader = Reader(input: input, us: region == "US", quotes: quotes, words: words)
        return reader.read()
    }

    /// "GB" or "US" for British and American English; nil for everything else.
    private static func englishRegion(_ identifier: String) -> String? {
        let base = identifier.split(separator: "@").first.map(String.init) ?? ""
        let parts = base.split(whereSeparator: { $0 == "_" || $0 == "-" }).map(String.init)
        guard parts.first?.lowercased() == "en" else { return nil }
        guard let region = parts.dropFirst().first(where: { $0.count == 2 })?.uppercased() else { return nil }
        return region == "GB" || region == "US" ? region : nil
    }

    // Quoted text is swapped for one private-use scalar each, so no rule below can read it.
    private static let quoteBase: UInt32 = 0xE000
    private static let quoteLimit: UInt32 = 100

    private static func prepared(_ raw: String) -> (String, [String])? {
        var scalars: [Unicode.Scalar] = []
        for scalar in raw.precomposedStringWithCanonicalMapping.unicodeScalars {
            switch scalar.value {
            case 0x0A, 0x0D, 0x2028, 0x2029: scalars.append(";")
            case 0x09, 0xA0, 0x2000...0x200A, 0x202F, 0x3000: scalars.append(" ")
            // Controls, direction overrides, zero-width spaces and private use (the placeholders). Emoji joiners stay.
            case 0...0x1F, 0x7F...0x9F, 0x200B, 0x200E, 0x200F, 0x202A...0x202E, 0x2060...0x2069, 0xFEFF, 0xE000...0xF8FF:
                continue
            case 0x2018, 0x2019, 0x02BC: scalars.append("'")
            case 0x201C, 0x201D, 0x201E, 0x00AB, 0x00BB: scalars.append("\"")
            default: scalars.append(scalar)
            }
        }
        var out = String.UnicodeScalarView()
        var quotes: [String] = []
        var i = 0
        func isBoundary(_ index: Int) -> Bool {
            index < 0 || index >= scalars.count || " ,.;:!?".unicodeScalars.contains(scalars[index])
        }
        while i < scalars.count {
            let c = scalars[i]
            var close: Int?
            if c == "\"" {
                guard let end = scalars[(i + 1)...].firstIndex(of: "\"") else { return nil }
                close = end
            } else if c == "'", isBoundary(i - 1), !isBoundary(i + 1) {
                // A single quote opens only at the start of a word and closes only at the end of one.
                close = scalars.indices.dropFirst(i + 2).first { scalars[$0] == "'" && isBoundary($0 + 1) && scalars[$0 - 1] != " " }
            }
            if let end = close {
                guard quotes.count < Int(quoteLimit), let mark = Unicode.Scalar(quoteBase + UInt32(quotes.count)) else { return nil }
                var inner = String.UnicodeScalarView()
                inner.append(contentsOf: scalars[(i + 1)..<end])
                quotes.append(String(inner).trimmingCharacters(in: .whitespaces))
                out.append(mark)
                i = end + 1
            } else {
                out.append(c)
                i += 1
            }
        }
        var text = String(out).split(separator: " ").joined(separator: " ")
        while let last = text.unicodeScalars.last, " .?!;,".unicodeScalars.contains(last) { text.unicodeScalars.removeLast() }
        return (text, quotes)
    }

    // MARK: - Days

    /// A calendar day, counted from 1 January 1970 (Gregorian).
    nonisolated struct Day: Comparable, Sendable {
        let number: Int

        init(number: Int) { self.number = number }

        /// nil for a day that doesn't exist, or a year outside 1900...2200.
        init?(_ year: Int, _ month: Int, _ day: Int) {
            guard (1900...2200).contains(year), (1...12).contains(month), day >= 1, day <= Day.length(year, month) else { return nil }
            let y = month <= 2 ? year - 1 : year
            let era = y / 400, yoe = y - era * 400
            let doy = (153 * (month > 2 ? month - 3 : month + 9) + 2) / 5 + day - 1
            number = era * 146_097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719_468
        }

        init?(iso: String) {
            let parts = iso.split(separator: "-").compactMap { Int($0) }
            guard parts.count == 3 else { return nil }
            self.init(parts[0], parts[1], parts[2])
        }

        static func length(_ year: Int, _ month: Int) -> Int {
            if month == 2 { return year % 4 == 0 && (year % 100 != 0 || year % 400 == 0) ? 29 : 28 }
            return [4, 6, 9, 11].contains(month) ? 30 : 31
        }

        var parts: (year: Int, month: Int, day: Int) {
            let z = number + 719_468
            let era = z / 146_097, doe = z - era * 146_097
            let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365
            let doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
            let mp = (5 * doy + 2) / 153
            let month = mp < 10 ? mp + 3 : mp - 9
            return (yoe + era * 400 + (month <= 2 ? 1 : 0), month, doy - (153 * mp + 2) / 5 + 1)
        }

        /// 1 Sunday to 7 Saturday.
        var weekday: Int { ((number + 4) % 7 + 7) % 7 + 1 }

        var iso: String {
            let p = parts
            return "\(p.year)-\(p.month < 10 ? "0" : "")\(p.month)-\(p.day < 10 ? "0" : "")\(p.day)"
        }

        func adding(_ days: Int) -> Day { Day(number: number + days) }

        static func < (a: Day, b: Day) -> Bool { a.number < b.number }
    }

    private nonisolated enum DateRead {
        case one(Day)
        /// Two fair readings, earliest first.
        case two(Day, Day)
        /// It is a date, but not one to act on.
        case bad
    }

    private nonisolated struct When {
        let date: DateRead
        let time: (hour: Int, minute: Int)?
    }

    // MARK: - The reader

    /// Lower case, without accents, emoji or punctuation: how names are compared here and in `AskContext`.
    static func folded(_ text: String) -> String { Reader.fold(text) }
    /// `folded`, less a leading "the", "my" or "our".
    static func bareFolded(_ text: String) -> String { Reader.bare(Reader.fold(text)) }

    private nonisolated struct Reader {
        let input: Input
        let us: Bool
        let quotes: [String]
        /// As typed (quotes swapped out), and the same in lower case without trailing commas and colons, for matching.
        let words: [String]
        let low: [String]
        let today: Day
        let minuteNow: Int

        init(input: Input, us: Bool, quotes: [String], words: [String]) {
            var words = words
            var low = words.map(Self.key)
            func drop(_ lead: String) -> Bool {
                let parts = lead.split(separator: " ").map(String.init)
                guard low.count > parts.count, Array(low.prefix(parts.count)) == parts else { return false }
                words.removeFirst(parts.count)
                low.removeFirst(parts.count)
                return true
            }
            let politeness = ["please", "can you", "could you", "would you", "will you", "hey clearlist", "ok clearlist", "tell me"]
            while politeness.contains(where: drop) {}
            for tail in [["please"], ["thanks"], ["thank", "you"]] where low.count > tail.count && Array(low.suffix(tail.count)) == tail {
                // "add thank you" is a card to buy, not manners.
                if low.count == tail.count + 1 && ["add", "open", "find"].contains(low[0]) { continue }
                words.removeLast(tail.count)
                low.removeLast(tail.count)
            }
            self.input = input
            self.us = us
            self.quotes = quotes
            self.words = words
            self.low = low
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = input.timeZone
            let now = calendar.dateComponents([.year, .month, .day, .hour, .minute], from: input.now)
            today = Day(now.year ?? 1970, now.month ?? 1, now.day ?? 1) ?? Day(number: 0)
            minuteNow = (now.hour ?? 0) * 60 + (now.minute ?? 0)
        }

        static func key(_ word: String) -> String {
            var text = word.lowercased()
            while let last = text.last, ",;:?!".contains(last) { text.removeLast() }
            return text == "whats" ? "what's" : text
        }

        func read() -> Outcome {
            // The whole sentence is a name ("Add ons"): opening it is harmless, so that comes first.
            let whole = named(all: words, kinds: nil, exactOnly: true)
            if !whole.isEmpty { return pick(whole) { .open(id: $0.id) } }
            if let refused = refusal() { return refused }
            let grammars: [() -> Outcome?] = [
                arithmetic, dueQuery, clashes, convert, scale, setDate, tick, contents, open, add,
            ]
            for grammar in grammars {
                if let outcome = grammar() { return outcome }
            }
            return .notUnderstood(.unknown)
        }

        // MARK: Words

        /// What follows one of these opening phrases; nil when none opens the sentence. The longest wins.
        func rest(after leads: [String], in list: [String]? = nil) -> Int? {
            let list = list ?? low
            var best: Int?
            for lead in leads {
                let parts = lead.split(separator: " ").map(String.init)
                if list.count >= parts.count, Array(list.prefix(parts.count)) == parts, parts.count > (best ?? 0) { best = parts.count }
            }
            return best
        }

        func restored(_ text: String) -> String {
            var out = ""
            for scalar in text.unicodeScalars {
                if scalar.value >= NativeCommand.quoteBase, scalar.value < NativeCommand.quoteBase + UInt32(quotes.count) {
                    out += quotes[Int(scalar.value - NativeCommand.quoteBase)]
                } else {
                    out.unicodeScalars.append(scalar)
                }
            }
            return out
        }

        func phrase(_ slice: ArraySlice<String>) -> String { restored(slice.joined(separator: " ")) }

        // MARK: Names

        /// Lower case, without accents, emoji or punctuation.
        static func fold(_ text: String) -> String {
            var out = String.UnicodeScalarView()
            for scalar in text.lowercased().decomposedStringWithCanonicalMapping.unicodeScalars {
                if (0x300...0x36F).contains(scalar.value) || scalar == "'" || scalar.value == 0x2019 { continue }
                if scalar == "&" { out.append(contentsOf: " and ".unicodeScalars); continue }
                let category = scalar.properties.generalCategory
                let kept: Bool
                switch category {
                case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter, .decimalNumber,
                     .letterNumber, .otherNumber, .nonspacingMark, .spacingMark:
                    // Not the selector that makes a symbol an emoji.
                    kept = !(0xFE00...0xFE0F).contains(scalar.value)
                default: kept = false
                }
                out.append(kept ? scalar : " ")
            }
            var folded = String(out).split(separator: " ").joined(separator: " ")
            // A name that is only emoji or symbols still has to match itself.
            if folded.isEmpty { folded = text.lowercased().split(separator: " ").joined(separator: " ") }
            return folded
        }

        static func bare(_ folded: String) -> String {
            for lead in ["the ", "my ", "our "] where folded.hasPrefix(lead) && folded.count > lead.count {
                return String(folded.dropFirst(lead.count))
            }
            return folded
        }

        private static let suffixes: [(String, Kind)] = [
            (" list", .list), (" group", .group), (" folder", .group), (" project", .project), (" trip", .trip), (" recipe", .recipe),
        ]

        static func variants(_ name: String) -> [String] {
            var out: [String] = []
            for (suffix, _) in suffixes where name.hasSuffix(suffix) { out.append(String(name.dropLast(suffix.count))) }
            if name.hasPrefix("trip to ") { out.append(String(name.dropFirst(8))) }
            return out
        }

        /// The targets a phrase names: the best tier of exact matches, else (unless `exactOnly`) names holding all its words.
        func named(all slice: [String], kinds: Set<Kind>?, exactOnly: Bool = false) -> [Target] {
            let found = matches(phrase(slice[...]), kinds: kinds)
            if !found.exact.isEmpty || exactOnly { return found.exact }
            return found.partial
        }

        func matches(_ text: String, kinds: Set<Kind>?) -> (exact: [Target], partial: [Target]) {
            let wanted = Self.bare(Self.fold(text))
            guard !wanted.isEmpty else { return ([], []) }
            let pool = input.targets.filter { kinds?.contains($0.kind) ?? true }
            let names = pool.map { Self.bare(Self.fold($0.name)) }
            var exact = pool.indices.filter { names[$0] == wanted }
            var stem = wanted
            var hint: Kind?
            for (suffix, kind) in Self.suffixes where wanted.hasSuffix(suffix) && wanted.count > suffix.count {
                stem = String(wanted.dropLast(suffix.count))
                hint = kind
            }
            if wanted.hasPrefix("trip to ") { stem = String(wanted.dropFirst(8)); hint = .trip }
            if exact.isEmpty {
                exact = pool.indices.filter { i in
                    if Self.variants(names[i]).contains(wanted) { return true }
                    guard let hint, pool[i].kind == hint else { return false }
                    return names[i] == stem || Self.variants(names[i]).contains(stem)
                }
            }
            if !exact.isEmpty { return (exact.map { pool[$0] }, []) }
            let needed = stem.split(separator: " ")
            let partial = pool.indices.filter { i in
                if let hint, pool[i].kind != hint { return false }
                let have = Set(names[i].split(separator: " "))
                return needed.allSatisfy(have.contains)
            }
            return ([], partial.map { pool[$0] })
        }

        /// One candidate that was named exactly is used; anything else is asked about.
        func pick(_ found: [Target], sure: Bool = true, _ make: (Target) -> Outcome) -> Outcome {
            if found.count == 1, sure { return make(found[0]) }
            return .choose(.target, found.prefix(NativeCommand.maxCandidates).map { Candidate(label: $0.name, outcome: make($0)) })
        }

        /// The named target, a question, or nil when nothing goes by that name.
        func resolve(_ text: String, kinds: Set<Kind>?, _ make: (Target) -> Outcome) -> Outcome? {
            let found = matches(text, kinds: kinds)
            if !found.exact.isEmpty { return pick(found.exact, make) }
            if !found.partial.isEmpty { return pick(found.partial, sure: false, make) }
            return nil
        }

        static let browsable: Set<Kind> = [.list, .group, .project, .trip, .recipe]

        // MARK: Refusals

        private static let verbs: [String: (Refusal, Place)] = [
            "delete": (.delete, .list), "remove": (.delete, .list), "erase": (.delete, .list), "trash": (.delete, .list),
            "bin": (.delete, .list), "wipe": (.delete, .list), "clear": (.delete, .list), "empty": (.delete, .list),
            "cancel": (.delete, .list), "share": (.share, .shareSheet), "unshare": (.share, .shareSheet),
            "invite": (.invite, .members), "pay": (.pay, .balances), "settle": (.pay, .balances),
            "transfer": (.pay, .balances), "order": (.pay, .balances), "send": (.message, .messagingApp),
            "message": (.message, .messagingApp), "text": (.message, .messagingApp), "email": (.message, .messagingApp),
            "whatsapp": (.message, .messagingApp), "forward": (.message, .messagingApp), "tell": (.message, .messagingApp),
        ]

        private static let determiners: Set<String> = ["the", "my", "our", "this", "that", "it", "them", "all", "everything", "a", "an"]

        func refusal() -> Outcome? {
            func refused(_ kind: Refusal, _ place: Place, _ from: Int) -> Outcome {
                let found = from < words.count ? matches(phrase(words[from...]), kinds: nil).exact : []
                return .refused(kind, by: place, targetID: found.count == 1 ? found[0].id : nil)
            }
            // "Pay rent is due on Friday" sets a date on an item.
            let dated = low.indices.dropFirst().contains { low[$0] == "due" && low[$0 - 1] == "is" }
            if !dated, let first = low.first, let (kind, place) = Self.verbs[first] {
                // "bin bags" and "share bags" are things to buy: these need "the …" or a name after them.
                let needsObject = ["bin", "trash", "wipe", "clear", "empty", "cancel", "share", "order", "transfer", "forward", "tell"]
                if !needsObject.contains(first) || low.count > 1 && (Self.determiners.contains(low[1])
                    || !matches(phrase(words[1...]), kinds: nil).exact.isEmpty) {
                    return refused(kind, place, 1)
                }
            }
            if rest(after: ["get rid of"]) != nil { return refused(.delete, .list, 3) }
            if let n = rest(after: ["add someone", "add somebody", "add a member", "add a person", "add member"]) {
                return refused(.invite, .members, n)
            }
            // "add bread and share the list": the second half is not for us either.
            for i in low.indices.dropFirst() where i + 1 < low.count && (low[i - 1] == "and" || low[i - 1] == "then") {
                if let (kind, place) = Self.verbs[low[i]], Self.determiners.contains(low[i + 1]) {
                    return refused(kind, place, i + 1)
                }
            }
            return nil
        }

        // MARK: Dates

        private static let weekdays = ["sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday"]
        private static let months: [String: Int] = [
            "january": 1, "jan": 1, "february": 2, "feb": 2, "march": 3, "mar": 3, "april": 4, "apr": 4, "may": 5,
            "june": 6, "jun": 6, "july": 7, "jul": 7, "august": 8, "aug": 8, "september": 9, "sep": 9, "sept": 9,
            "october": 10, "oct": 10, "november": 11, "nov": 11, "december": 12, "dec": 12,
        ]
        private static let numbers = [
            "a": 1, "an": 1, "one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6, "seven": 7, "eight": 8,
            "nine": 9, "ten": 10, "eleven": 11, "twelve": 12,
        ]

        static func digits(_ text: String, max: Int = 4) -> Int? {
            guard !text.isEmpty, text.count <= max, text.allSatisfy({ $0.isASCII && $0.isNumber }) else { return nil }
            return Int(text)
        }

        static func ordinal(_ word: String) -> Int? {
            for suffix in ["st", "nd", "rd", "th"] where word.hasSuffix(suffix) { return digits(String(word.dropLast(2)), max: 2) }
            return nil
        }

        /// The date these words say and nothing else; nil when they aren't a date. `past`: looking back.
        func date(_ all: [String], past: Bool = false) -> DateRead? {
            var w = all
            if w.count > 1, w[0] == "the" { w.removeFirst() }
            guard !w.isEmpty, w.count <= 6 else { return nil }
            let joined = w.joined(separator: " ")
            switch joined {
            case "today": return .one(today)
            case "tomorrow": return .one(today.adding(1))
            case "yesterday": return .one(today.adding(-1))
            case "day after tomorrow": return .one(today.adding(2))
            default: break
            }
            if let read = weekday(w, past: past) { return read }
            if let read = offset(w) { return read }
            if w.count == 1 {
                if let read = numeric(w[0], past: past) { return read }
                if let day = Self.ordinal(w[0]) { return dayOfMonth(day, past: past) }
                return nil
            }
            // "14 march", "14th of march", "march 14", each with an optional year.
            var year: Int?
            if let last = w.last, last.count == 4, let y = Self.digits(last), y >= 1900 { year = y; w.removeLast() }
            if w.count == 3, w[1] == "of" { w.remove(at: 1) }
            guard w.count == 2 else { return nil }
            if let month = Self.months[w[1]], let day = Self.ordinal(w[0]) ?? Self.digits(w[0], max: 2) {
                return dayMonth(day, month, year, past: past)
            }
            if let month = Self.months[w[0]], let day = Self.ordinal(w[1]) ?? Self.digits(w[1], max: 2) {
                return dayMonth(day, month, year, past: past)
            }
            return nil
        }

        func weekStart(_ day: Day) -> Day { day.adding(-((day.weekday - input.firstWeekday + 7) % 7)) }

        func weekday(_ w: [String], past: Bool) -> DateRead? {
            guard w.count <= 2, let name = w.last, let index = Self.weekdays.firstIndex(of: name) else { return nil }
            let word = w.count == 2 ? w[0] : ""
            guard ["", "this", "next", "last", "coming"].contains(word) else { return nil }
            let ahead = (index + 1 - today.weekday + 7) % 7
            let back = (today.weekday - index - 1 + 7) % 7
            if word == "last" || (past && word.isEmpty) { return .one(today.adding(-(back == 0 ? 7 : back))) }
            let coming = today.adding(ahead == 0 ? 7 : ahead)
            switch word {
            case "this": return .one(today.adding(ahead))
            case "coming": return .one(coming)
            case "next":
                // "Next Friday" is the coming one to some and the one after to others, unless the coming one is already
                // in next week.
                return weekStart(coming) == weekStart(today) ? .two(coming, coming.adding(7)) : .one(coming)
            default:
                // Said on a Friday, "Friday" may be today or in a week.
                return ahead == 0 ? .two(today, coming) : .one(coming)
            }
        }

        /// "in 3 days", "3 weeks from today", "10 days from friday".
        func offset(_ w: [String]) -> DateRead? {
            var w = w
            var base = today
            if w.first == "in" {
                w.removeFirst()
                guard w.count == 2 else { return nil }
            } else {
                guard w.count >= 4, w[2] == "from" else { return nil }
                let from = Array(w.dropFirst(3))
                if from != ["now"] {
                    guard case .one(let day)? = date(from) else { return .bad }
                    base = day
                }
                w = Array(w.prefix(2))
            }
            guard let n = Self.digits(w[0]) ?? Self.numbers[w[0]] else { return nil }
            guard n <= 3660 else { return .bad }
            switch w[1] {
            case "day", "days": return .one(base.adding(n))
            case "week", "weeks": return .one(base.adding(n * 7))
            case "month", "months", "year", "years":
                let p = base.parts
                let total = p.year * 12 + p.month - 1 + n * (w[1].hasPrefix("y") ? 12 : 1)
                // 31 January plus a month is no one day.
                guard let day = Day(total / 12, total % 12 + 1, p.day) else { return .bad }
                return .one(day)
            default: return nil
            }
        }

        /// "14/3", "14/03/2027" (day first in the UK, month first in the US) and "2027-03-14".
        func numeric(_ word: String, past: Bool) -> DateRead? {
            let iso = word.split(separator: "-", omittingEmptySubsequences: false).map(String.init)
            if iso.count == 3, iso[0].count == 4, let y = Self.digits(iso[0]), let m = Self.digits(iso[1], max: 2),
               let d = Self.digits(iso[2], max: 2) {
                return Day(y, m, d).map { .one($0) } ?? .bad
            }
            let parts = word.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
            guard parts.count == 2 || parts.count == 3, let a = Self.digits(parts[0], max: 2), let b = Self.digits(parts[1], max: 2)
            else { return nil }
            var year: Int?
            if parts.count == 3 {
                guard parts[2].count == 2 || parts[2].count == 4, let y = Self.digits(parts[2]) else { return .bad }
                year = parts[2].count == 2 ? 2000 + y : y
            }
            return dayMonth(us ? b : a, us ? a : b, year, past: past)
        }

        func dayMonth(_ day: Int, _ month: Int, _ year: Int?, past: Bool) -> DateRead {
            if let year { return Day(year, month, day).map { .one($0) } ?? .bad }
            // The next one (or the last one), within a year: 29 February may have neither.
            let thisYear = today.parts.year
            for y in past ? [thisYear, thisYear - 1] : [thisYear, thisYear + 1] {
                if let found = Day(y, month, day), past ? found <= today : found >= today { return .one(found) }
            }
            return .bad
        }

        /// "the 31st".
        func dayOfMonth(_ day: Int, past: Bool) -> DateRead {
            guard (1...31).contains(day) else { return .bad }
            var (year, month, now) = today.parts
            if past ? day > now : day < now {
                month += past ? -1 : 1
                if month == 0 { month = 12; year -= 1 }
                if month == 13 { month = 1; year += 1 }
            }
            if let found = Day(year, month, day) { return .one(found) }
            // A month too short for it: the end of that month, or the next month that has it.
            guard !past, let end = Day(year, month, Day.length(year, month)),
                  let later = Day(month == 12 ? year + 1 : year, month % 12 + 1, day) else { return .bad }
            return .two(end, later)
        }

        func time(_ w: [String]) -> (hour: Int, minute: Int)?? {
            var w = w
            let at = w.first == "at"
            if at { w.removeFirst() }
            if w == ["noon"] || w == ["midday"] { return .some((12, 0)) }
            if w.count == 2, w[1] == "am" || w[1] == "pm" { w = [w[0] + w[1]] }
            guard w.count == 1 else { return nil }
            var text = w[0]
            var half: String?
            if text.hasSuffix("am") || text.hasSuffix("pm") { half = String(text.suffix(2)); text.removeLast(2) }
            // A bare number ("room 5") is not a time.
            guard at || half != nil || text.contains(":") else { return nil }
            let parts = text.split(omittingEmptySubsequences: false, whereSeparator: { $0 == ":" || $0 == "." }).map(String.init)
            guard parts.count <= 2, let hour = Self.digits(parts[0], max: 2) else { return nil }
            var minute = 0
            if parts.count == 2 {
                guard parts[1].count == 2, let m = Self.digits(parts[1]) else { return nil }
                minute = m
            }
            guard minute < 60 else { return .some(nil) }
            if let half {
                guard (1...12).contains(hour) else { return .some(nil) }
                return .some((hour % 12 + (half == "pm" ? 12 : 0), minute))
            }
            // Without am or pm only the 24-hour clock is clear: "17:00", "09:30", never "5" or "9:30".
            guard text.contains(":"), hour <= 23, hour >= 13 || hour == 0 || parts[0].count == 2 && parts[0].hasPrefix("0")
            else { return .some(nil) }
            return .some((hour, minute))
        }

        /// A date, a time or both: "on friday", "tomorrow at 5pm", "at 17:00".
        func when(_ all: [String]) -> When? {
            var w = all
            if w.count > 1, ["on", "by", "for"].contains(w[0]) { w.removeFirst() }
            guard !w.isEmpty else { return nil }
            if let read = date(w) { return When(date: read, time: nil) }
            // The time comes last or first.
            for length in [3, 2, 1] where length <= w.count {
                for (timeWords, rest) in [(Array(w.suffix(length)), Array(w.dropLast(length))),
                                          (Array(w.prefix(length)), Array(w.dropFirst(length)))] {
                    guard let found = time(timeWords) else { continue }
                    var rest = rest
                    if rest.first == "on" { rest.removeFirst() }
                    if rest.isEmpty {
                        guard let found else { return When(date: .bad, time: nil) }
                        // A time alone is today's, if it is still to come.
                        return When(date: found.hour * 60 + found.minute > minuteNow ? .one(today) : .bad, time: found)
                    }
                    guard let read = date(rest) else { continue }
                    guard let found else { return When(date: .bad, time: nil) }
                    return When(date: read, time: found)
                }
            }
            return nil
        }

        /// Whether the clock shows this time on this day (it skips an hour in spring).
        func exists(_ day: Day, _ time: (hour: Int, minute: Int)) -> Bool {
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = input.timeZone
            let p = day.parts
            let wanted = DateComponents(year: p.year, month: p.month, day: p.day, hour: time.hour, minute: time.minute)
            guard let made = calendar.date(from: wanted) else { return false }
            let back = calendar.dateComponents([.hour, .minute], from: made)
            return back.hour == time.hour && back.minute == time.minute
        }

        // MARK: Date arithmetic

        func arithmetic() -> Outcome? {
            for (leads, weeks, past) in [
                (["how many days until", "how many days till", "how many days til", "how many days to", "how many days before",
                  "how many sleeps until", "how many sleeps till", "how long until", "how long till", "how long to", "days until"],
                 false, false),
                (["how many weeks until", "how many weeks till", "how many weeks to", "weeks until"], true, false),
                (["how many days since", "how long since", "days since"], false, true),
            ] {
                guard let n = rest(after: leads) else { continue }
                let tail = Array(low.dropFirst(n))
                let answer: (String?, Day) -> Outcome = { id, day in
                    .daysUntil(targetID: id, day: day.iso, days: day.number - today.number, weeks: weeks)
                }
                if let read = date(tail, past: past) { return dated(read) { answer(nil, $0) } }
                return dayOfTarget(words.dropFirst(n), answer)
            }
            if ["what day is it", "what day is it today", "what's the date", "what's the date today", "what is the date",
                "what is the date today", "what date is it", "what date is it today"].contains(low.joined(separator: " ")) {
                return .dayInfo(targetID: nil, day: today.iso, weekday: today.weekday)
            }
            guard let n = rest(after: [
                "what day is", "what day of the week is", "what day will it be", "what day was", "what's the date", "what is the date",
                "what date is", "what date will it be", "what date was",
            ]) else { return nil }
            var start = n
            if start < low.count, low[start] == "on" { start += 1 }
            let answer: (String?, Day) -> Outcome = { id, day in .dayInfo(targetID: id, day: day.iso, weekday: day.weekday) }
            if let read = date(Array(low.dropFirst(start)), past: low[..<n].contains("was")) {
                return dated(read) { answer(nil, $0) }
            }
            return dayOfTarget(words.dropFirst(start), answer)
        }

        func dayOfTarget(_ slice: ArraySlice<String>, _ answer: (String?, Day) -> Outcome) -> Outcome {
            let make: (Target) -> Outcome = { target in
                guard let day = target.start.flatMap(Day.init(iso:)) else { return .notUnderstood(.date) }
                return answer(target.id, day)
            }
            return resolve(phrase(slice), kinds: [.trip, .project], make) ?? .notUnderstood(.notFound)
        }

        func dated(_ read: DateRead, _ make: (Day) -> Outcome) -> Outcome {
            switch read {
            case .one(let day): return make(day)
            case .two(let a, let b):
                return .choose(.date, [a, b].map { Candidate(label: $0.iso, outcome: make($0)) })
            case .bad: return .notUnderstood(.date)
            }
        }

        // MARK: Due, overdue, assigned

        /// "this week" from today to its last day, "next week" whole, else a day.
        func range(_ w: [String], _ make: (Day, Day) -> Outcome) -> Outcome? {
            var w = w
            if w.first == "for" { w.removeFirst() }
            if w == ["this", "week"] { return make(today, weekStart(today).adding(6)) }
            if w == ["next", "week"] { let start = weekStart(today).adding(7); return make(start, start.adding(6)) }
            if w.first == "on" { w.removeFirst() }
            guard let read = date(w) else { return nil }
            return dated(read) { make($0, $0) }
        }

        func dueQuery() -> Outcome? {
            let sentence = low.joined(separator: " ")
            if ["overdue", "what's overdue", "what is overdue", "show overdue", "show me overdue", "show what's overdue",
                "show me what's overdue", "show my overdue tasks", "show my overdue items", "overdue tasks", "overdue items",
                "anything overdue", "is anything overdue", "what have i got overdue", "what do i have overdue"].contains(sentence) {
                return .due(.overdue, from: nil, to: nil)
            }
            if ["assigned to me", "what's assigned to me", "what is assigned to me", "show what's assigned to me",
                "show me what's assigned to me", "what's been assigned to me", "show my assignments", "my assignments",
                "what am i assigned", "what am i assigned to", "show items assigned to me", "show tasks assigned to me"]
                .contains(sentence) {
                return .due(.assigned, from: nil, to: nil)
            }
            guard let n = rest(after: [
                "what's due", "what is due", "show what's due", "show me what's due", "show me what is due", "what do i have due",
                "what have i got due", "is anything due", "anything due", "due",
            ]) else { return nil }
            return range(Array(low.dropFirst(n))) { .due(.due, from: $0.iso, to: $1.iso) } ?? .notUnderstood(.unknown)
        }

        // MARK: Clashes

        func clashes() -> Outcome? {
            let asking: Set<String> = [
                "any", "are", "there", "do", "i", "have", "is", "anything", "what", "check", "my", "calendar", "for", "show", "me",
                "the",
            ]
            guard let at = low.firstIndex(where: { ["clash", "clashes", "clashing", "conflict", "conflicts"].contains($0) }),
                  low[..<at].allSatisfy(asking.contains) else { return nil }
            var start = at + 1
            if start < low.count, ["for", "with", "during", "in"].contains(low[start]) { start += 1 }
            let tail = Array(low.dropFirst(start))
            if let outcome = range(tail, { .clashes(targetID: nil, from: $0.iso, to: $1.iso) }) { return outcome }
            guard !tail.isEmpty else { return .notUnderstood(.date) }
            let make: (Target) -> Outcome = { target in
                guard let from = target.start.flatMap(Day.init(iso:)) else { return .notUnderstood(.date) }
                let to = target.end.flatMap(Day.init(iso:)) ?? from
                return .clashes(targetID: target.id, from: from.iso, to: max(from, to).iso)
            }
            return resolve(phrase(words.dropFirst(start)), kinds: [.trip, .project], make) ?? .notUnderstood(.notFound)
        }

        // MARK: Units and recipes

        /// "2 cups", "1 1/2 lb", "a pint": an amount and a unit and nothing else, read as `RecipeMath` reads a line.
        func measure(_ w: [String]) -> (RecipeMath.Amount, RecipeMath.Unit)? {
            guard !w.isEmpty, w.count <= 5 else { return nil }
            let read = RecipeMath.parse(w.joined(separator: " ") + " zz")
            guard read.name == "zz", read.note == nil, read.pack == nil, !read.optional, let amount = read.amount, let unit = read.unit
            else { return nil }
            return (amount, unit)
        }

        func unit(_ w: [String]) -> RecipeMath.Unit? {
            var w = w
            if w.first == "a" || w.first == "an" { w.removeFirst() }
            return w.isEmpty ? nil : measure(["1"] + w)?.1
        }

        func convert() -> Outcome? {
            var w = low
            var stated: RecipeMath.Convention?
            for (word, convention) in [("us", RecipeMath.Convention.us), ("american", .us), ("uk", .uk), ("british", .uk),
                                       ("imperial", .uk), ("metric", .metric)] {
                if let i = w.firstIndex(of: word) {
                    stated = convention
                    w.remove(at: i)
                }
            }
            var from: [String] = [], to: [String] = []
            if w.starts(with: ["how", "many"]) || w.starts(with: ["how", "much"]) {
                // "how many grams are in 2 lb"
                guard let i = w.firstIndex(of: "in"), i > 2 else { return nil }
                to = Array(w[2..<i])
                if to.last == "are" || to.last == "is" { to.removeLast() }
                from = Array(w[(i + 1)...])
            } else {
                if let n = rest(after: ["convert", "what's", "what is"], in: w) {
                    w.removeFirst(n)
                }
                guard let i = w.lastIndex(where: { ["to", "in", "into", "as"].contains($0) }) else { return nil }
                from = Array(w[..<i])
                to = Array(w[(i + 1)...])
            }
            guard let target = unit(to), let (amount, source) = measure(from) else {
                return low.first == "convert" ? .notUnderstood(.notPossible) : nil
            }
            guard let result = RecipeMath.convert(amount, from: source, to: target, stated: stated, assumed: us ? .us : .uk)
            else { return .notUnderstood(.notPossible) }
            let shown = RecipeMath.show(result.amount, unit: target)
            return .convert(Conversion(from: "\(amount.text) \(source.rawValue)", exact: result.amount.text, shown: shown.text,
                                       unit: target.rawValue, rounded: shown.rounded, approximate: result.approximate))
        }

        func scale() -> Outcome? {
            guard low.first == "scale" else { return nil }
            var w = Array(low.dropFirst())
            if ["servings", "serving", "people", "portions", "persons"].contains(w.last ?? "") { w.removeLast() }
            guard w.count >= 3, let to = Self.digits(w[w.count - 1]) ?? Self.numbers[w[w.count - 1]],
                  ["to", "for"].contains(w[w.count - 2]) else { return .notUnderstood(.unknown) }
            w.removeLast(2)
            var from: Int?
            if w.count >= 3, w[w.count - 2] == "from", let n = Self.digits(w[w.count - 1]) ?? Self.numbers[w[w.count - 1]] {
                from = n
                w.removeLast(2)
            }
            guard (1...Int(RecipeMath.maxServings)).contains(to) else { return .notUnderstood(.notPossible) }
            let subject = phrase(words[1..<(1 + w.count)])
            let make: (Target) -> Outcome = { recipe in
                guard let base = from ?? recipe.servings, (1...Int(RecipeMath.maxServings)).contains(base) else {
                    return .notUnderstood(.notPossible)
                }
                return .scaleRecipe(id: recipe.id, from: base, to: to)
            }
            if let outcome = resolve(subject, kinds: [.recipe], make) { return outcome }
            // One ingredient line, when both servings are given.
            guard let from else { return .notUnderstood(.notFound) }
            let line = RecipeMath.parse(subject)
            guard line.scalable, let scaled = RecipeMath.scale(line, from: Int64(from), to: Int64(to)), let amount = scaled.amount
            else { return .notUnderstood(.notPossible) }
            let shown = RecipeMath.show(amount, unit: scaled.unit)
            return .scaleLine(amount: shown.text, unit: scaled.unit?.rawValue, name: scaled.name, rounded: shown.rounded)
        }

        // MARK: Items on lists

        func editable(_ item: NativeCommand.Item) -> Bool { list(item.listID)?.canEdit ?? false }

        func list(_ id: String?) -> Target? { input.targets.first { $0.kind == .list && $0.id == id } }

        /// The item these words name, a question, a refusal or "not found". `done`: the tick wanted, for tick and untick.
        func item(_ slice: ArraySlice<String>, done: Bool? = nil, _ make: (NativeCommand.Item) -> Outcome) -> Outcome {
            let wanted = Self.bare(Self.fold(phrase(slice)))
            var found = input.items.filter { Self.bare(Self.fold($0.name)) == wanted }
            var sure = true
            if found.isEmpty {
                // "milk on the weekly shop"
                let keys = slice.map(Self.key)
                for i in keys.indices.dropFirst() where ["on", "from", "in"].contains(keys[i]) && i + 1 < keys.count {
                    let lists = matches(phrase(slice.dropFirst(i + 1)), kinds: [.list]).exact.map(\.id)
                    if lists.isEmpty { continue }
                    let name = Self.bare(Self.fold(phrase(slice.prefix(i))))
                    found = input.items.filter { lists.contains($0.listID) && Self.bare(Self.fold($0.name)) == name }
                    break
                }
            }
            if found.isEmpty, !wanted.isEmpty {
                let needed = wanted.split(separator: " ")
                found = input.items.filter { item in
                    let have = Set(Self.fold(item.name).split(separator: " "))
                    return needed.allSatisfy(have.contains)
                }
                sure = false
            }
            guard let first = found.first else { return .notUnderstood(.notFound) }
            found = found.filter(editable)
            if found.isEmpty { return .refused(.readOnly, by: .askOwner, targetID: first.listID) }
            if let done {
                found = found.filter { $0.done != done }
                if found.isEmpty { return .notUnderstood(.alreadySo) }
            }
            // The one on screen is the better match; two equally good ones are asked about.
            let onScreen = found.filter { $0.listID == input.currentListID }
            if !onScreen.isEmpty { found = onScreen }
            if found.count == 1, sure { return make(found[0]) }
            return .choose(.item, found.prefix(NativeCommand.maxCandidates).map { entry in
                Candidate(label: "\(entry.name) (\(list(entry.listID)?.name ?? ""))", outcome: make(entry))
            })
        }

        // MARK: Due dates and reminders

        func dateProposal(_ slice: ArraySlice<String>, _ kind: DateKind, _ when: When) -> Outcome {
            guard !slice.isEmpty else { return .notUnderstood(.unknown) }
            let propose: (NativeCommand.Item, Day) -> Outcome = { entry, day in
                if day < today { return .notUnderstood(.date) }
                if let time = when.time {
                    if day == today, time.hour * 60 + time.minute <= minuteNow { return .notUnderstood(.date) }
                    if !exists(day, time) { return .notUnderstood(.date) }
                }
                let clock = when.time.map { "\($0.hour < 10 ? "0" : "")\($0.hour):\($0.minute < 10 ? "0" : "")\($0.minute)" }
                return .setDate(itemID: entry.id, kind: kind, day: day.iso, time: clock)
            }
            return item(slice) { entry in
                var read = when.date
                // "Due 15 December" said a week after it may mean the one just gone: ask.
                if case .one(let day) = read, day.number - today.number > 350 {
                    let p = day.parts
                    if let gone = Day(p.year - 1, p.month, p.day), today.number - gone.number <= 14 { read = .two(gone, day) }
                }
                return dated(read) { propose(entry, $0) }
            }
        }

        /// The item and when, with the date at the end: the longest ending that reads as one.
        func itemThenWhen(_ start: Int, _ kind: DateKind) -> Outcome {
            for i in low.indices where i > start {
                guard let found = when(Array(low[i...])) else { continue }
                var end = i
                if ["due", "to", "as"].contains(low[end - 1]) { end -= 1 }
                if end > start + 1, ["is", "be"].contains(low[end - 1]) { end -= 1 }
                if end > start + 1, low[end - 1] == "to" { end -= 1 }
                return dateProposal(words[start..<end], kind, found)
            }
            return .notUnderstood(.date)
        }

        func setDate() -> Outcome? {
            if let n = rest(after: ["remind me"]) {
                if n < low.count, ["to", "about"].contains(low[n]) { return itemThenWhen(n + 1, .reminder) }
                // "remind me tomorrow to call mum"
                for i in low.indices where i > n && ["to", "about"].contains(low[i]) {
                    if let found = when(Array(low[n..<i])) { return dateProposal(words[(i + 1)...], .reminder, found) }
                }
                return .notUnderstood(.unknown)
            }
            if let n = rest(after: [
                "set a reminder for", "set a reminder on", "set a reminder to", "set a reminder about", "set reminder for",
                "add a reminder for", "add a reminder to", "add a reminder about",
            ]) { return itemThenWhen(n, .reminder) }
            if let n = rest(after: [
                "set a due date for", "set a due date on", "set the due date for", "set the due date of", "set due date for",
                "add a due date to", "change the due date of", "change the due date for",
            ]) { return itemThenWhen(n, .due) }
            let due = low.lastIndex(of: "due")
            if let n = rest(after: ["set", "make"]), due != nil { return itemThenWhen(n, .due) }
            // "rent is due on friday"
            if let due, due > 1, low[due - 1] == "is", low.first != "what", low.first != "what's",
               let found = when(Array(low.dropFirst(due + 1))) {
                return dateProposal(words[..<(due - 1)], .due, found)
            }
            return nil
        }

        // MARK: Ticks

        func tick() -> Outcome? {
            var start = 0
            var end = low.count
            var done = true
            if let n = rest(after: ["tick off", "check off"]) {
                start = n
            } else if low.first == "tick" {
                start = 1
                if end > 2, low[end - 1] == "off" { end -= 1 }
            } else if low.first == "check", low.count > 2, low.last == "off" {
                start = 1
                end -= 1
            } else if low.first == "untick" || low.first == "uncheck" {
                start = 1
                done = false
            } else if low.first == "mark" {
                start = 1
                let states: [(String, Bool)] = [
                    ("as not done", false), ("not done", false), ("as not bought", false), ("as undone", false),
                    ("as unticked", false), ("not complete", false), ("not completed", false),
                    ("not bought", false), ("not ticked", false), ("as done", true), ("as complete", true), ("as completed", true),
                    ("as bought", true), ("as ticked", true), ("done", true), ("complete", true), ("bought", true),
                ]
                guard let state = states.first(where: { entry in
                    let parts = entry.0.split(separator: " ").map(String.init)
                    return low.count > parts.count + 1 && Array(low.suffix(parts.count)) == parts
                }) else { return .notUnderstood(.unknown) }
                done = state.1
                end -= state.0.split(separator: " ").count
            } else {
                return nil
            }
            guard start < end else { return .notUnderstood(.unknown) }
            return item(words[start..<end], done: done) { .tick(itemID: $0.id, done: done) }
        }

        // MARK: Open and show

        func contents() -> Outcome? {
            guard let n = rest(after: [
                "what's on", "what is on", "show what's on", "show me what's on", "show me what is on", "show what is on",
                "what's in", "what is in", "show what's in", "show me what's in", "read me", "read out", "read",
            ]) else { return nil }
            let tail = Array(low.dropFirst(n))
            let found = matches(phrase(words.dropFirst(n)), kinds: Self.browsable)
            if let outcome = range(tail, { .due(.due, from: $0.iso, to: $1.iso) }) {
                // A list called "Friday" makes "what's on Friday" two questions.
                return found.exact.isEmpty ? outcome : .notUnderstood(.unknown)
            }
            if !found.exact.isEmpty { return pick(found.exact) { .show(id: $0.id) } }
            if !found.partial.isEmpty { return pick(found.partial, sure: false) { .show(id: $0.id) } }
            return .notUnderstood(.notFound)
        }

        func open() -> Outcome? {
            guard let n = rest(after: ["open", "open up", "go to", "take me to", "show", "show me", "find", "view", "bring up"])
            else { return nil }
            return resolve(phrase(words.dropFirst(n)), kinds: Self.browsable) { .open(id: $0.id) } ?? .notUnderstood(.notFound)
        }

        // MARK: Adding

        func add() -> Outcome? {
            guard let verb = low.first, ["add", "put", "pop"].contains(verb), words.count > 1 else { return nil }
            if rest(after: [
                "add a reminder", "add reminder", "add a due date", "add an event", "add a new list", "add a list",
                "add a new trip", "add a trip", "add a new project", "add a project", "add a new group", "add a group", "add a new folder", "add a folder",
            ]) != nil { return .notUnderstood(.unknown) }
            let separators = low.indices.filter { i in
                i > 1 && i + 1 < low.count && ["to", "on", "onto", "into", "in"].contains(low[i])
            }
            // The first place a list can be read wins, so the longest list name does ("to my to do list").
            for i in separators {
                if let outcome = destination(i + 1, items: 1..<i) { return outcome }
            }
            for i in separators {
                let tail = Array(low.dropFirst(i + 1))
                let listLike = ["the", "my", "our"].contains(tail[0]) || ["list", "group", "folder"].contains(tail.last)
                let moving = low[i] == "to" || low[i] == "onto" || low[i] == "into"
                let found = matches(phrase(words.dropFirst(i + 1)), kinds: [.list])
                if !found.partial.isEmpty, moving || listLike {
                    return chooseList(found.partial, items: 1..<i)
                }
                if tail.last == "list" { return chooseList(allLists(), items: 1..<i) }
                if moving || date(tail) != nil { return .notUnderstood(.notFound) }
            }
            if verb != "add" { return .notUnderstood(.unknown) }
            // "add essay due friday" is asking for a date, which quick add would not set.
            for i in low.indices where i > 1 && ["due", "by", "on"].contains(low[i]) {
                if date(Array(low.dropFirst(i + 1))) != nil { return .notUnderstood(.unknown) }
            }
            return addHere(1..<words.count)
        }

        /// Adding to the list named from `start`; nil when the words there name nothing.
        func destination(_ start: Int, items: Range<Int>) -> Outcome? {
            let text = phrase(words.dropFirst(start))
            let wanted = Self.bare(Self.fold(text))
            let found = matches(text, kinds: nil).exact
            let lists = found.filter { $0.kind == .list }
            if !lists.isEmpty {
                let mine = lists.filter(\.canEdit)
                if mine.isEmpty { return .refused(.readOnly, by: .askOwner, targetID: lists[0].id) }
                return mine.count == 1 ? added(to: mine[0], items: items) : chooseList(mine, items: items)
            }
            // A trip or project takes no items here.
            if !found.isEmpty { return .notUnderstood(.unknown) }
            let tail = low.dropFirst(start).joined(separator: " ")
            if ["it", "this", "this list", "here", "there", "the current list"].contains(tail) {
                guard let current = list(input.currentListID) else { return chooseList(allLists(), items: items) }
                return current.canEdit ? added(to: current, items: items)
                    : .refused(.readOnly, by: .askOwner, targetID: current.id)
            }
            if ["list", "the list", "my list"].contains(tail) { return addHere(items) }
            let type: ListType
            switch wanted {
            case "shopping list", "shopping", "grocery list", "groceries list", "groceries", "grocery shopping": type = .grocery
            case "to do list", "todo list", "to dos", "todos": type = .todo
            case "packing list", "packing": type = .packing
            default: return nil
            }
            let ofType = allLists().filter { $0.canEdit && $0.listType == type }
            if let chosen = ofType.first(where: { $0.id == input.currentListID })
                ?? ofType.first(where: { $0.id == input.defaultListID }) ?? (ofType.count == 1 ? ofType[0] : nil) {
                return added(to: chosen, items: items)
            }
            return ofType.isEmpty ? chooseList(allLists(), items: items) : chooseList(ofType, items: items)
        }

        /// Every list; `chooseList` offers only those the person can change.
        func allLists() -> [Target] { input.targets.filter { $0.kind == .list } }

        /// No list was named: the one on screen, else the default, else the only one.
        func addHere(_ items: Range<Int>) -> Outcome {
            if let current = list(input.currentListID) {
                return current.canEdit ? added(to: current, items: items) : chooseList(allLists(), items: items)
            }
            if let usual = list(input.defaultListID), usual.canEdit { return added(to: usual, items: items) }
            let mine = allLists().filter(\.canEdit)
            return mine.count == 1 ? added(to: mine[0], items: items) : chooseList(allLists(), items: items)
        }

        func chooseList(_ lists: [Target], items: Range<Int>) -> Outcome {
            let mine = lists.filter(\.canEdit)
            guard !mine.isEmpty else {
                return lists.first.map { .refused(.readOnly, by: .askOwner, targetID: $0.id) } ?? .notUnderstood(.notFound)
            }
            var candidates: [Candidate] = []
            for target in mine.prefix(NativeCommand.maxCandidates) {
                let outcome = added(to: target, items: items)
                if case .notUnderstood = outcome { return outcome }
                candidates.append(Candidate(label: target.name, outcome: outcome))
            }
            return .choose(.list, candidates)
        }

        /// The words as items for this list. Typed text is one item, as in quick add, unless commas or an amount after
        /// "and" show a list; dictated text splits as dictation does.
        func added(to target: Target, items range: Range<Int>) -> Outcome {
            let raw = words[range].joined(separator: " ")
            let amounts = TypedAmount.applies(to: target.listType)
            // A decimal comma ("1,5 kg") is not a separator.
            let guarded = Self.guardDecimals(raw)
            func unguard(_ text: String) -> String { text.replacingOccurrences(of: "\u{F8FF}", with: ",") }
            let split = ItemNameSplitting.names(in: guarded).map(unguard)
            let commas = guarded.split(whereSeparator: { $0 == "," || $0 == ";" })
                .map { unguard($0.trimmingCharacters(in: .whitespaces)) }.filter { !$0.isEmpty }
            let whole = commas.count == 1 ? commas : [raw]
            func leading(_ part: String) -> Bool {
                amounts && part.first.map { $0.isASCII && $0.isNumber } == true && TypedAmount.parse(part) != nil
            }
            let measured = amounts && split.contains { TypedAmount.parse($0) != nil }
            var parts = split
            var other: [String]?
            if split.count > 1 {
                // Commas, or an amount after "and", make it plainly a list.
                let listed = commas.count > 1 || split.dropFirst().contains(where: leading)
                if !listed, measured {
                    // "2 kg potatoes and milk" is two things or one, and the amount goes differently: ask.
                    let readings = [split, whole]
                    var candidates: [Candidate] = []
                    for reading in readings {
                        guard let made = made(reading, amounts) else { return .notUnderstood(.unknown) }
                        candidates.append(Candidate(label: made.map(\.name).joined(separator: ", "),
                                                    outcome: proposal(target, made, nil)))
                    }
                    return .choose(.split, candidates)
                } else if !listed, input.spoken {
                    other = whole
                } else if !listed {
                    parts = whole
                    other = split
                }
            }
            guard let first = made(parts, amounts) else { return .notUnderstood(.unknown) }
            return proposal(target, first, other.flatMap { made($0, amounts) })
        }

        func proposal(_ target: Target, _ items: [NewItem], _ other: [NewItem]?) -> Outcome {
            .add(listID: target.id, items: items, other: other, now: target.id == input.currentListID)
        }

        static func guardDecimals(_ text: String) -> String {
            var chars = Array(text)
            for i in chars.indices where chars[i] == "," && i > 0 && i + 1 < chars.count {
                if chars[i - 1].isASCII, chars[i - 1].isNumber, chars[i + 1].isASCII, chars[i + 1].isNumber { chars[i] = "\u{F8FF}" }
            }
            return String(chars)
        }

        /// nil when any part is not a plain item: empty, too long, or asking for something to be worked out.
        func made(_ parts: [String], _ amounts: Bool) -> [NewItem]? {
            guard !parts.isEmpty, parts.count <= NativeCommand.maxItems else { return nil }
            var out: [NewItem] = []
            for part in parts {
                let quoted = part.unicodeScalars.contains { (0xE000..<0xE064).contains($0.value) }
                if !quoted {
                    let keys = part.split(separator: " ").map { Self.key(String($0)) }
                    let text = " " + keys.joined(separator: " ") + " "
                    let worked = [
                        " everything ", " ingredients for ", " things for ", " stuff for ", " what i need ", " what we need ",
                        " then ", " the usual ",
                    ]
                    if worked.contains(where: text.contains) || ["to", "up", "and"].contains(keys.first ?? "")
                        || text.hasPrefix(" all the ") || text.hasPrefix(" all my ") || keys.count > NativeCommand.maxItemWords
                        || part.unicodeScalars.count > NativeCommand.maxItemLength {
                        return nil
                    }
                }
                let typed = amounts ? TypedAmount.parse(part) : nil
                let name = restored(typed?.name ?? part).trimmingCharacters(in: .whitespaces)
                // Something to show: a letter, a digit or an emoji.
                guard name.unicodeScalars.contains(where: { $0.properties.isAlphabetic || $0.properties.numericType != nil
                    || $0.properties.generalCategory == .otherSymbol }),
                    name.unicodeScalars.count <= NativeCommand.maxLength else { return nil }
                out.append(NewItem(name: name, quantity: typed?.quantity ?? 1, unit: typed?.unit ?? "each"))
            }
            return out
        }
    }
}
