//
//  UtilitiesReceiptSearch.swift
//  Clearlist
//
//  Finding a receipt by what it says (the owner, 25 December 2026): the Receipts page's search, and what is typed or
//  said in "Add or ask anything" about receipts, their shops and their prices. All on this device, with no model:
//  "Tesco receipts", "receipts for milk in November", "how much did I spend at Boots last month", "what did I buy at
//  Lidl", "when did I last buy batteries", "how much was the coffee". English only, as `NativeCommand`.
//  Android: `core/features-logic` `ReceiptSearch`; the shared cases are ClearlistTests/ReceiptSearchVectors.json.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network, no clock (the caller passes the day).
//

import Foundation

nonisolated enum ReceiptSearch {
    typealias Day = NativeCommand.Day

    nonisolated struct Line: Equatable, Sendable {
        let name: String
        var quantity = 1
        var total: Double

        var each: Double { total / Double(max(quantity, 1)) }
    }

    nonisolated struct Record: Sendable {
        let id: String
        let store: String
        var address: String?
        var payment: String?
        var notes: String?
        /// "yyyy-MM-dd".
        let day: String
        let total: Double
        var lines: [Line] = []
    }

    /// The days a question is about, and how it is said back: "in November 2026".
    nonisolated struct Span: Equatable, Sendable {
        let from: String
        let to: String
        let words: String
    }

    // MARK: - The page's search

    /// Everything a receipt can be found by, folded once and kept: a search looks at it on every key.
    static func text(of record: Record) -> String {
        let day = Day(iso: record.day).map { "\($0.parts.day) \(months[$0.parts.month - 1]) \($0.parts.year)" } ?? ""
        let total = String(format: "%.2f", locale: Locale(identifier: "en_US_POSIX"), record.total)
        return NativeCommand.folded(([record.store, record.address ?? "", record.payment ?? "", record.notes ?? "", day, total]
            + record.lines.map(\.name)).joined(separator: " "))
    }

    /// Every word typed is in it somewhere, one item or many.
    static func matches(_ typed: String, text: String) -> Bool {
        split(typed).allSatisfy { text.contains($0) || text.contains(stem($0)) }
    }

    // MARK: - What was asked

    nonisolated struct Question: Equatable, Sendable {
        nonisolated enum Kind: String, Sendable {
            case find, spent, bought, lastBought, lastVisit, price
        }

        var kind: Kind
        /// What it has to hold: a shop, an item, or either where the words don't say which.
        var any: [String] = []
        var store: [String] = []
        var item: [String] = []
        var span: Span?
        /// Only the newest that fits.
        var latest = false
        /// It says "receipt": with nothing to show, that is the answer.
        var saysReceipt = false

        var words: [String] { any + item + store }
    }

    /// nil when it isn't about receipts.
    static func read(_ typed: String, today: Day, firstWeekday: Int) -> Question? {
        guard typed.unicodeScalars.count <= NativeCommand.maxLength else { return nil }
        var words = split(typed)
        while let lead = polite.first(where: { starts(words, with: $0) }) { words.removeFirst(lead.count) }
        while let last = words.last, last == "please" || last == "thanks" { words.removeLast() }
        guard !words.isEmpty else { return nil }

        let saysReceipt = words.contains { $0 == "receipt" || $0 == "receipts" }
        var question: Question
        var asked = false
        if saysReceipt {
            question = Question(kind: .find, saysReceipt: true)
            if let lead = finds.first(where: { starts(words, with: $0) }) {
                asked = true
                words.removeFirst(lead.count)
            }
        } else {
            guard let (kind, lead, tail) = questions.first(where: { Array(words.prefix($0.lead.count)) == $0.lead && ($0.tail == nil || words.last == $0.tail) })
            else { return nil }
            question = Question(kind: kind)
            words.removeFirst(lead.count)
            if tail != nil { words.removeLast() }
        }

        question.span = span(in: &words, today: today, firstWeekday: firstWeekday)
        if let at = words.indices.first(where: { ["last", "latest", "newest"].contains(words[$0]) || (words[$0] == "recent" && $0 > 0 && words[$0 - 1] == "most") }) {
            question.latest = true
            words.remove(at: at)
        }
        // "Receipts for milk" is a search. "Keep the receipt for Tom" and "receipt book" aren't, unless a receipt has all of it.
        let looksUp = asked || question.latest || question.span != nil || words.first?.hasPrefix("receipt") == true && (words.count == 1 || ["for", "from", "at", "with", "in", "on", "of"].contains(words[1]))
        var into = \Question.any
        for word in words {
            switch word {
            case "at" where question.kind != .find, "from" where question.kind != .find: into = \.store
            case "in" where question.kind == .spent || question.kind == .bought: into = \.store
            case "on" where question.kind != .find, "for" where question.kind != .find: into = \.item
            case _ where fillers.contains(word): continue
            case _ where question.latest && ["shop", "shops", "time", "visit"].contains(word): continue
            case _ where (question.kind == .find || question.kind == .spent) && generic.contains(word): continue
            default: question[keyPath: into].append(word)
            }
        }
        // "On my last Tesco shop": the shop, not something bought.
        if question.latest, question.kind == .spent || question.kind == .bought { (question.any, question.item) = (question.any + question.item, []) }
        if question.kind == .lastBought || question.kind == .price { (question.item, question.any) = (question.any + question.item, []) }
        if question.kind == .lastVisit { (question.store, question.any) = (question.any + question.store, []) }
        switch question.kind {
        case .lastBought, .price: if question.item.isEmpty { return nil }
        case .lastVisit: if question.store.isEmpty { return nil }
        // "What did I buy for dinner?" is no receipt's to answer.
        case .bought: if !question.item.isEmpty { return nil }
        case .find: if !looksUp { question.saysReceipt = false }
        case .spent: break
        }
        return question
    }

    // MARK: - The answer

    nonisolated enum Answer: Equatable, Sendable {
        /// The Receipts page itself.
        case page
        /// Newest first, never empty.
        case found([String])
        /// `known`: the shop or the item is on some receipt, only not on those days.
        case nothing(known: Bool)
        /// `items`: what was counted, when only the lines that name it were ("milk" is also in "Milk chocolate", so it is shown).
        case spent(Double, from: [String], items: [Line])
        case bought([Line], from: [String])
        /// The newest line that names it.
        case line(Line, on: String)
    }

    /// nil: nothing here answers it, and it may well be about something else.
    static func answer(_ question: Question, from records: [Record]) -> Answer? {
        let all = records.enumerated().sorted { ($1.element.day, $0.offset) < ($0.element.day, $1.offset) }.map { Keyed($0.element) }
        let days = all.filter { receipt in question.span.map { $0.from <= receipt.record.day && receipt.record.day <= $0.to } ?? true }
        func ids(_ found: [Keyed]) -> [String] { found.map(\.record.id) }
        func found(_ found: [Keyed]) -> Answer { .found(question.latest ? [found[0].record.id] : ids(found)) }

        var (store, item) = (question.store, question.item)
        switch question.kind {
        case .find:
            if question.any.isEmpty, question.span == nil, !question.latest { return .page }
            let fits = { (receipt: Keyed) in receipt.everything.isSuperset(of: keys(question.any)) }
            let some = days.filter(fits)
            if !some.isEmpty { return found(some) }
            return question.saysReceipt ? .nothing(known: all.contains(where: fits)) : nil
        case .spent, .bought:
            if !question.any.isEmpty {
                // A shop by that name, else something bought.
                if question.kind == .bought || all.contains(where: { $0.store.isSuperset(of: keys(question.any)) }) { store = question.any + store }
                else { item = question.any + item }
            }
            if question.kind == .bought, store.isEmpty, question.span == nil, !question.latest { return .page }
        case .lastBought, .lastVisit, .price: break
        }

        let shops = days.filter { $0.store.isSuperset(of: keys(store)) }
        let isKnown = all.contains { $0.store.isSuperset(of: keys(store)) && (item.isEmpty || $0.line(naming: item) != nil) }
        switch question.kind {
        case .find: return nil
        case .lastVisit: return shops.first.map { .found([$0.record.id]) }
        case .lastBought, .price:
            for receipt in shops { if let line = receipt.line(naming: item) { return .line(line, on: receipt.record.id) } }
            return question.kind == .price ? nil : .nothing(known: isKnown)
        case .spent, .bought:
            guard item.isEmpty else {
                let lines = shops.map { ($0.record.id, $0.lines(naming: item)) }.filter { !$0.1.isEmpty }
                if lines.isEmpty { return .nothing(known: isKnown) }
                return .spent(sum(lines.flatMap { $0.1.map(\.total) }), from: lines.map(\.0), items: merged(lines.flatMap(\.1)))
            }
            guard !shops.isEmpty else { return .nothing(known: isKnown) }
            if question.latest { return found(shops) }
            if question.kind == .spent { return .spent(sum(shops.map(\.record.total)), from: ids(shops), items: []) }
            return shops.count == 1 ? found(shops) : .bought(merged(shops.flatMap(\.record.lines)), from: ids(shops))
        }
    }

    /// Added in pennies, so 0.1 and 0.2 make 0.3.
    static func sum(_ amounts: [Double]) -> Double {
        amounts.filter { $0.isFinite && abs($0) < 10_000_000 }.reduce(0) { $0 + ($1 * 100).rounded() } / 100
    }

    /// Each thing once, with all of it added up.
    private static func merged(_ all: [Line]) -> [Line] {
        var order: [String] = [], lines: [String: Line] = [:]
        for line in all where line.total > 0 {
            let key = NativeCommand.folded(line.name)
            if let earlier = lines[key] {
                lines[key] = Line(name: earlier.name, quantity: earlier.quantity + line.quantity, total: sum([earlier.total, line.total]))
            } else {
                order.append(key)
                lines[key] = line
            }
        }
        return order.compactMap { lines[$0] }
    }

    /// A receipt with its words ready to compare.
    private nonisolated struct Keyed {
        let record: Record
        let store: Set<String>, lines: [Set<String>], everything: Set<String>

        init(_ record: Record) {
            self.record = record
            // "Co-op" is also "coop".
            store = ReceiptSearch.keys(split(record.store)).union([stem(split(record.store).joined())])
            lines = record.lines.map { ReceiptSearch.keys(split($0.name)) }
            everything = lines.reduce(store.union(ReceiptSearch.keys(split([record.address, record.payment, record.notes]
                .compactMap { $0 }.joined(separator: " "))))) { $0.union($1) }
        }

        func lines(naming words: [String]) -> [Line] {
            let wanted = ReceiptSearch.keys(words)
            return record.lines.indices.filter { lines[$0].isSuperset(of: wanted) && record.lines[$0].total > 0 }.map { record.lines[$0] }
        }

        /// "Milk" before "Milk chocolate".
        func line(naming words: [String]) -> Line? {
            lines(naming: words).min { split($0.name).count < split($1.name).count }
        }
    }

    // MARK: - Words

    private static func split(_ text: String) -> [String] { NativeCommand.folded(text).split(separator: " ").map(String.init) }

    private static func keys(_ words: [String]) -> Set<String> { Set(words.filter { !fillers.contains($0) }.map(stem)) }

    /// One of a thing and many of it are the same word.
    static func stem(_ word: String) -> String {
        guard word.count > 3 else { return word }
        if word.hasSuffix("ies") { return word.dropLast(3) + "y" }
        if ["oes", "ches", "shes", "xes", "sses"].contains(where: word.hasSuffix) { return String(word.dropLast(2)) }
        return word.hasSuffix("s") && !word.hasSuffix("ss") ? String(word.dropLast()) : word
    }

    private static func starts(_ words: [String], with lead: [String]) -> Bool { words.count > lead.count && Array(words.prefix(lead.count)) == lead }

    private static func phrases(_ all: [String]) -> [[String]] {
        all.map { $0.split(separator: " ").map(String.init) }.sorted { $0.count > $1.count }
    }

    private static let polite = phrases(["please", "can you", "could you", "hey clearlist", "ok clearlist", "tell me", "do you know"])

    private static let finds = phrases([
        "show me", "show", "find me", "find", "open up", "open", "look up", "look for", "search for", "search", "bring up", "pull up",
        "go to", "take me to", "get me", "see", "view", "list", "where is", "wheres", "where are", "what is", "whats", "what was",
        "do i have", "do we have", "have i got", "have we got", "is there", "are there", "how many", "how much was", "how much is",
        "what is on", "whats on", "what was on", "what did i buy on", "what did i get on", "how much did i spend on",
    ])

    /// How each question starts; "I" is also "we". `tail` is the word it has to end with.
    private static let questions: [(kind: Question.Kind, lead: [String], tail: String?)] = {
        let leads: [(Question.Kind, [String], String?)] = [
            (.spent, ["how much did i spend", "how much have i spent", "how much i spent", "how much i have spent", "how much do i spend",
                      "how much money did i spend", "how much money have i spent", "what did i spend", "what have i spent", "what do i spend",
                      "how much was spent", "total spent", "total spend"], nil),
            (.bought, ["what did i buy", "what have i bought", "what did i purchase", "what i bought", "show me what i bought", "show what i bought"], nil),
            (.lastBought, ["when did i last buy", "when did i last purchase", "when did i last get", "when did i buy", "when did i purchase",
                           "when was the last time i bought", "when was the last time i got", "last time i bought", "where did i last buy",
                           "where did i buy", "where did i purchase", "where have i bought", "have i bought", "did i buy"], nil),
            (.lastVisit, ["when did i last go to", "when did i last shop at", "when did i last shop in", "when did i last visit", "when was i last at",
                          "when was i last in", "when was the last time i went to", "when was the last time i shopped at", "last time i went to"], nil),
            (.price, ["how much did i pay for", "what did i pay for", "how much have i paid for"], nil),
            (.price, ["how much did", "how much do", "how much does", "what did", "what do", "what does"], "cost"),
            (.price, ["how much was", "how much were", "how much is", "how much are", "what was the price of", "what is the price of",
                      "whats the price of", "what was the cost of", "what is the cost of", "price of", "cost of"], nil),
        ]
        let all = leads.flatMap { kind, texts, tail in
            (texts + texts.map { $0.replacingOccurrences(of: " i ", with: " we ") }).map { (kind, $0.split(separator: " ").map(String.init), tail) }
        }
        return all.enumerated().sorted { ($1.element.1.count, $0.offset) < ($0.element.1.count, $1.offset) }.map(\.element)
    }()

    private static let fillers: Set<String> = [
        "receipt", "receipts", "my", "the", "our", "all", "any", "a", "an", "some", "and", "of", "for", "from", "with", "at", "in", "on",
        "i", "we", "do", "did", "have", "has", "got", "that", "it", "me", "paid", "by", "using", "containing", "including", "recent", "most", "ever", "old", "far", "so", "total", "altogether",
    ]

    /// Said of any shop, so they narrow nothing.
    private static let generic: Set<String> = [
        "shopping", "grocery", "groceries", "food", "shop", "shops", "store", "stores", "supermarket", "supermarkets", "everything", "stuff", "things",
    ]

    // MARK: - Days

    static let months = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"]
    private static let weekdays = ["sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday"]
    private static let numbers = ["one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve"]

    /// Takes the days out of the words. Always the past: the newest that has begun.
    private static func span(in words: inout [String], today: Day, firstWeekday: Int) -> Span? {
        for start in words.indices {
            guard let (length, from, to, name, lead) = days(Array(words[start...]), after: start > 0 ? words[start - 1] : nil,
                                                             today: today, firstWeekday: firstWeekday) else { continue }
            words.removeSubrange(start..<(start + length))
            var before = start, isSince = false
            while before > 0, ["in", "on", "during", "for", "from", "since", "over", "within", "the", "of"].contains(words[before - 1]) {
                before -= 1
                isSince = isSince || words[before] == "since"
                words.remove(at: before)
            }
            return isSince ? Span(from: from.iso, to: today.iso, words: "since \(name)")
                : Span(from: from.iso, to: to.iso, words: lead.isEmpty ? name : "\(lead) \(name)")
        }
        return nil
    }

    private static func days(_ words: [String], after before: String?, today: Day, firstWeekday: Int)
        -> (length: Int, from: Day, to: Day, name: String, lead: String)? {
        let now = today.parts
        func month(_ number: Int, _ year: Int) -> (Day, Day)? {
            guard let from = Day(year, number, 1), let to = Day(year, number, Day.length(year, number)) else { return nil }
            return (from, to)
        }
        func said(_ day: Day) -> String { "\(day.parts.day) \(months[day.parts.month - 1]) \(day.parts.year)" }
        // "Yesterday's", "last week's", "November's".
        let first = words[0] == "todays" || words[0] == "yesterdays" ? stem(words[0]) : words[0]
        let second = words.count > 1 ? stem(words[1]) : ""

        if first == "today" { return (1, today, today, "today", "") }
        if first == "yesterday" { return (1, today.adding(-1), today.adding(-1), "yesterday", "") }
        if first == "this" || ["last", "past", "previous"].contains(first) {
            let back = first == "this" ? 0 : 1, name = "\(back == 0 ? "this" : "last") \(second)"
            switch second {
            case "week":
                let from = today.adding(-((today.weekday - firstWeekday + 7) % 7) - 7 * back)
                return (2, from, from.adding(6), name, "")
            case "month":
                let total = now.year * 12 + now.month - 1 - back
                return month(total % 12 + 1, total / 12).map { (2, $0.0, $0.1, name, "") }
            case "year":
                guard let from = Day(now.year - back, 1, 1), let to = Day(now.year - back, 12, 31) else { return nil }
                return (2, from, to, name, "")
            default: break
            }
            // "The last three months", up to today.
            if back == 1, words.count > 2, let count = Int(words[1]) ?? numbers.firstIndex(of: words[1]).map({ $0 + 1 }), (1...366).contains(count) {
                let unit = stem(words[2]), name = "the last \(count) \(unit)\(count == 1 ? "" : "s")"
                switch unit {
                case "day": return (3, today.adding(1 - count), today, name, "in")
                case "week": return (3, today.adding(1 - 7 * count), today, name, "in")
                case "month", "year":
                    let total = now.year * 12 + now.month - 1 - count * (unit == "year" ? 12 : 1)
                    let (year, number) = (total / 12, total % 12 + 1)
                    return Day(year, number, min(now.day, Day.length(year, number))).map { (3, $0.adding(1), today, name, "in") }
                default: break
                }
            }
        }
        let isLast = ["last", "past", "previous"].contains(first), skipped = isLast ? 1 : 0
        let rest = Array(words.dropFirst(skipped))
        guard let word = rest.first else { return nil }
        if let weekday = weekdays.firstIndex(of: word) {
            // With its date after it ("Saturday 19 December"), the date says it.
            if let dated = days(Array(rest.dropFirst()) + [""], after: "on", today: today, firstWeekday: firstWeekday), dated.lead == "on", dated.length > 1 {
                return (skipped + 1 + dated.length, dated.from, dated.to, dated.name, "on")
            }
            var ago = (today.weekday - 1 - weekday + 7) % 7
            if ago == 0, isLast { ago = 7 }
            let day = today.adding(-ago)
            return (skipped + 1, day, day, said(day), "on")
        }
        func number(_ text: String?) -> Int? {
            guard var text else { return nil }
            for ending in ["st", "nd", "rd", "th"] where text.hasSuffix(ending) { text.removeLast(2) }
            return text.count <= 2 ? Int(text) : nil
        }
        func monthNumber(_ text: String?) -> Int? {
            guard let text, text.count >= 3 else { return nil }
            return months.firstIndex { $0.lowercased() == text || $0.lowercased() + "s" == text || (text.count == 3 || text == "sept") && $0.lowercased().hasPrefix(text) }.map { $0 + 1 }
        }
        func year(_ text: String?) -> Int? { text.flatMap { $0.count == 4 ? Int($0) : nil }.flatMap { (2000...2100).contains($0) ? $0 : nil } }
        func at(_ index: Int) -> String? { rest.indices.contains(index) ? rest[index] : nil }

        // "3 November", "3rd of November", "November 3", each with or without its year.
        var date: (day: Int, month: Int, length: Int)?
        if let day = number(word), let month = monthNumber(at(1)) { date = (day, month, 2) }
        else if let day = number(word), at(1) == "of", let month = monthNumber(at(2)) { date = (day, month, 3) }
        else if let month = monthNumber(word), let day = number(at(1)) { date = (day, month, 2) }
        if let date {
            let given = year(at(date.length))
            guard let day = given.map({ Day($0, date.month, date.day) })
                ?? [now.year, now.year - 1].lazy.compactMap({ Day($0, date.month, date.day) }).first(where: { $0 <= today }) else { return nil }
            return (skipped + date.length + (given == nil ? 0 : 1), day, day, said(day), "on")
        }
        if let number = monthNumber(word) {
            let given = year(at(1))
            // "May" and "march" are words too.
            if ["may", "march", "mar"].contains(word), given == nil, !isLast, !["in", "during", "since", "from", "for"].contains(before) { return nil }
            let found = given ?? (number < now.month || number == now.month && !isLast ? now.year : now.year - 1)
            return month(number, found).map { (skipped + (given == nil ? 1 : 2), $0.0, $0.1, "\(months[number - 1]) \(found)", "in") }
        }
        if !isLast, let found = year(word), ["in", "during", "since", "from", "for"].contains(before), let from = Day(found, 1, 1), let to = Day(found, 12, 31) {
            return (1, from, to, "\(found)", "in")
        }
        return nil
    }
}
