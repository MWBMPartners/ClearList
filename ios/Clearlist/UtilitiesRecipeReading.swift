//
//  UtilitiesRecipeReading.swift
//  Clearlist
//
//  Reading a recipe's own words (ClearList V2 Phase 6): times found in a step (offered, never applied), ISO 8601
//  durations, servings, and a schema.org Recipe in JSON-LD. Nothing is fetched; V1's `RecipeImportService` keeps its
//  own reading, and its `extractJSONLD` gives the blocks this takes. Android: `core/features-logic` `RecipeReading`;
//  the shared vectors are ClearlistTests/RecipeDocumentVectors.json.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network.
//

import Foundation

nonisolated enum RecipeReading {
    /// A time found in text, in whole minutes (rounded up); `low == high` unless it is a range.
    nonisolated struct Duration: Hashable, Sendable {
        let low: Int
        let high: Int
        /// The words it was read from.
        let text: String
    }

    static let maxDurations = 10

    // MARK: - Times in text

    /// Every time the text mentions. These are suggestions for a person to confirm: a schedule never takes one.
    static func durations(_ text: String) -> [Duration] {
        let finder = Finder(text, bareM: false)
        return finder.all().map(\.duration)
    }

    /// Minutes when the whole text is one time and nothing else ("1h 30m", "25 minutes").
    static func wholeMinutes(_ text: String) -> Int? {
        let finder = Finder(text, bareM: true)
        guard !finder.tokens.isEmpty, let found = finder.duration(0), found.next == finder.tokens.count,
              found.duration.low == found.duration.high else { return nil }
        return found.duration.low
    }

    /// As V1 writes a time: "1h 30m".
    static func timeText(_ minutes: Int) -> String {
        let (h, m) = (minutes / 60, minutes % 60)
        if h > 0 && m > 0 { return "\(h)h \(m)m" }
        return h > 0 ? "\(h)h" : "\(m)m"
    }

    private struct Token {
        enum Kind { case number, word, mark }
        let kind: Kind
        /// Words in lower case.
        let text: String
        var value: RecipeMath.Fraction?
        /// Code point range in the source.
        let start: Int
        var end: Int
        var spaced: Bool
    }

    private static let glyphs: [Unicode.Scalar: (Int64, Int64)] = [
        "½": (1, 2), "⅓": (1, 3), "⅔": (2, 3), "¼": (1, 4), "¾": (3, 4), "⅛": (1, 8),
    ]

    private static let numberWords: [String: Int64] = [
        "one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6, "seven": 7, "eight": 8, "nine": 9, "ten": 10,
        "eleven": 11, "twelve": 12,
    ]

    private static let unitSeconds: [String: Int64] = [
        "h": 3600, "hr": 3600, "hrs": 3600, "hour": 3600, "hours": 3600, "min": 60, "mins": 60, "minute": 60,
        "minutes": 60, "sec": 1, "secs": 1, "second": 1, "seconds": 1,
    ]

    private static let spaces: Set<Unicode.Scalar> = [" ", "\t", "\n", "\r", "\u{A0}", "\u{2009}", "\u{202F}"]

    private static func isDigit(_ c: Unicode.Scalar) -> Bool { c >= "0" && c <= "9" }

    private static func string<S: Sequence>(_ chars: S) -> String where S.Element == Unicode.Scalar {
        var view = String.UnicodeScalarView()
        view.append(contentsOf: chars)
        return String(view)
    }

    private static func tokens(_ chars: [Unicode.Scalar]) -> [Token] {
        var tokens: [Token] = []
        var i = 0
        var spaced = false
        while i < chars.count {
            let c = chars[i]
            let start = i
            if spaces.contains(c) {
                spaced = true
                i += 1
                continue
            }
            if isDigit(c) {
                var whole: Int64 = 0
                var scale: Int64 = 1
                var long = false
                while i < chars.count, isDigit(chars[i]) {
                    if i - start < 6 { whole = whole * 10 + Int64(chars[i].value - 48) } else { long = true }
                    i += 1
                }
                if i + 1 < chars.count, chars[i] == "." || chars[i] == ",", isDigit(chars[i + 1]) {
                    i += 1
                    var places = 0
                    while i < chars.count, isDigit(chars[i]) {
                        if places < 3 {
                            whole = whole * 10 + Int64(chars[i].value - 48)
                            scale *= 10
                        } else {
                            long = true
                        }
                        places += 1
                        i += 1
                    }
                }
                tokens.append(Token(kind: .number, text: string(chars[start..<i]),
                                    value: long ? nil : RecipeMath.Fraction(whole, scale), start: start, end: i, spaced: spaced))
            } else if let glyph = glyphs[c] {
                i += 1
                tokens.append(Token(kind: .number, text: string([c]), value: RecipeMath.Fraction(glyph.0, glyph.1),
                                    start: start, end: i, spaced: spaced))
            } else if c.properties.isAlphabetic {
                while i < chars.count, chars[i].properties.isAlphabetic { i += 1 }
                let word = string(chars[start..<i].map { c in
                    c >= "A" && c <= "Z" ? Unicode.Scalar(c.value + 32) ?? c : c
                })
                tokens.append(Token(kind: .word, text: word, start: start, end: i, spaced: spaced))
            } else {
                i += 1
                tokens.append(Token(kind: .mark, text: string([c]), start: start, end: i, spaced: spaced))
            }
            spaced = false
        }
        return tokens
    }

    private struct Finder {
        let chars: [Unicode.Scalar]
        let tokens: [Token]
        /// A lone "m" is minutes: in a time field, not in a step, where it may be metres.
        let bareM: Bool

        init(_ text: String, bareM: Bool) {
            chars = Array(text.unicodeScalars.prefix(RecipeDocument.maxStepText))
            tokens = RecipeReading.tokens(chars)
            self.bareM = bareM
        }

        func all() -> [(duration: Duration, next: Int)] {
            var found: [(duration: Duration, next: Int)] = []
            var i = 0
            while i < tokens.count, found.count < maxDurations {
                if let next = duration(i) {
                    found.append(next)
                    i = next.next
                } else {
                    i += 1
                }
            }
            return found
        }

        func word(_ i: Int) -> String? { i < tokens.count && tokens[i].kind == .word ? tokens[i].text : nil }
        func mark(_ i: Int) -> String? { i < tokens.count && tokens[i].kind == .mark ? tokens[i].text : nil }
        func number(_ i: Int) -> RecipeMath.Fraction? {
            i >= 0 && i < tokens.count && tokens[i].kind == .number ? tokens[i].value : nil
        }

        func whole(_ i: Int) -> Int64? {
            guard let n = number(i), n.den == 1, tokens[i].text.unicodeScalars.allSatisfy(isDigit) else { return nil }
            return n.num
        }

        /// "25", "1.5", "1½", "1 1/2", "3/4", "two", "1 and a half", "half an", "an".
        func quantity(_ i: Int) -> (value: RecipeMath.Fraction, next: Int)? {
            if word(i) == "half", word(i + 1) == "an" || word(i + 1) == "a", let half = RecipeMath.Fraction(1, 2) {
                return (half, i + 2)
            }
            if word(i) == "an" || word(i) == "a", word(i + 1) == "hour", let one = RecipeMath.Fraction(1) { return (one, i + 1) }
            var value: RecipeMath.Fraction
            var next = i + 1
            if let n = number(i) {
                value = n
                if whole(i) != nil {
                    if let part = number(i + 1), part.num < part.den, tokens[i + 1].text.unicodeScalars.count == 1,
                       !isDigit(tokens[i + 1].text.unicodeScalars.first ?? "0"), let sum = value.adding(part) {
                        value = sum
                        next = i + 2
                    } else if let n = whole(i + 1), mark(i + 2) == "/", let d = whole(i + 3), n < d, d <= 100,
                              let part = RecipeMath.Fraction(n, d), let sum = value.adding(part) {
                        value = sum
                        next = i + 4
                    } else if mark(i + 1) == "/", let d = whole(i + 2), d > 0, d <= 100,
                              let part = RecipeMath.Fraction(value.num, d) {
                        value = part
                        next = i + 3
                    }
                }
            } else if let w = word(i), let n = numberWords[w], let f = RecipeMath.Fraction(n) {
                value = f
            } else {
                return nil
            }
            if word(next) == "and", word(next + 1) == "a", word(next + 2) == "half",
               let half = RecipeMath.Fraction(1, 2), let sum = value.adding(half) {
                value = sum
                next += 3
            }
            return (value, next)
        }

        /// A unit word here, a hyphen before it allowed ("30-minute").
        func unit(_ i: Int, afterHours: Bool) -> (seconds: Int64, next: Int)? {
            let at = mark(i) == "-" && word(i + 1) != nil ? i + 1 : i
            guard let w = word(at) else { return nil }
            if let seconds = unitSeconds[w] { return (seconds, at + 1) }
            if w == "m", bareM || afterHours { return (60, at + 1) }
            return nil
        }

        /// One number (or range) and its unit, as seconds.
        func part(_ i: Int, afterHours: Bool) -> (low: RecipeMath.Fraction, high: RecipeMath.Fraction, unit: Int64, next: Int)? {
            guard let first = quantity(i) else { return nil }
            var high = first.value
            var next = first.next
            let separator = mark(next).map { ["-", "–", "—"].contains($0) } ?? false || word(next) == "to" || word(next) == "or"
            if separator, let second = quantity(next + 1), unit(second.next, afterHours: afterHours) != nil {
                guard second.value.compare(first.value) > 0 else { return nil }
                high = second.value
                next = second.next
            }
            guard let found = unit(next, afterHours: afterHours) else { return nil }
            var (low, end) = (first.value, found.next)
            if word(end) == "and", word(end + 1) == "a", word(end + 2) == "half", let half = RecipeMath.Fraction(1, 2),
               let l = low.adding(half), let h = high.adding(half) {
                low = l
                high = h
                end += 3
            }
            return (low, high, found.seconds, end)
        }

        /// Parts from the largest unit down: "1 hr 10 min", "1h30", "2 hours and 15 minutes".
        func duration(_ i: Int) -> (duration: Duration, next: Int)? {
            // Not the middle of a number ("1.2.3", "1/2" read from its 2).
            if i > 0, number(i) != nil, mark(i - 1) == "/" || mark(i - 1) == ".", !tokens[i].spaced, number(i - 2) != nil {
                return nil
            }
            guard let first = part(i, afterHours: false) else { return nil }
            var low: Int64 = 0
            var high: Int64 = 0
            func add(_ l: RecipeMath.Fraction, _ h: RecipeMath.Fraction, _ unit: Int64) -> Bool {
                guard l.num <= 100_000_000, h.num <= 100_000_000 else { return false }
                low += (l.num * unit + l.den - 1) / l.den
                high += (h.num * unit + h.den - 1) / h.den
                return true
            }
            guard add(first.low, first.high, first.unit) else { return nil }
            var next = first.next
            var last = first.unit
            var end = tokens[next - 1].end
            while last > 1 {
                var at = next
                if mark(at) == "," || word(at) == "and" { at += 1 }
                if let more = part(at, afterHours: last == 3600), more.unit < last, add(more.low, more.high, more.unit) {
                    next = more.next
                    last = more.unit
                } else if last == 3600, at == next, let minutes = whole(at), minutes < 60, !tokens[at].spaced,
                          unit(at + 1, afterHours: true) == nil, let m = RecipeMath.Fraction(minutes), add(m, m, 60) {
                    next = at + 1
                    last = 60
                } else {
                    break
                }
                end = tokens[next - 1].end
            }
            let (l, h) = ((low + 59) / 60, (high + 59) / 60)
            guard l >= 1, h >= l, h <= Int64(CookPlan.maxMinutes) else { return nil }
            return (Duration(low: Int(l), high: Int(h), text: string(chars[tokens[i].start..<end])), next)
        }
    }

    /// "PT1H30M", "P1DT2H", "PT1.5H" as whole minutes, rounded up. nil for none, zero, over a week, or months and years.
    static func isoMinutes(_ text: String) -> Int? {
        let chars = Array(text.uppercased().unicodeScalars)
        guard chars.count <= 64, chars.first == "P" else { return nil }
        var i = 1
        var inTime = false
        var seconds: Int64 = 0
        var any = false
        while i < chars.count {
            if chars[i] == "T", !inTime {
                inTime = true
                i += 1
                continue
            }
            var whole: Int64 = 0
            var scale: Int64 = 1
            var digits = 0
            var point = false
            while i < chars.count, isDigit(chars[i]) || chars[i] == "." || chars[i] == "," {
                if isDigit(chars[i]) {
                    digits += 1
                    if digits > 9 { return nil }
                    whole = whole * 10 + Int64(chars[i].value - 48)
                    if point { scale *= 10 }
                } else if point {
                    return nil
                } else {
                    point = true
                }
                i += 1
            }
            guard digits > 0, i < chars.count else { return nil }
            let unit: Int64
            switch (chars[i], inTime) {
            case ("Y", false), ("M", false): unit = 0
            case ("W", false): unit = 604_800
            case ("D", false): unit = 86_400
            case ("H", true): unit = 3600
            case ("M", true): unit = 60
            case ("S", true): unit = 1
            default: return nil
            }
            if unit == 0, whole != 0 { return nil }
            seconds += (whole * unit + scale - 1) / scale
            any = true
            i += 1
        }
        let minutes = (seconds + 59) / 60
        guard any, minutes >= 1, minutes <= Int64(CookPlan.maxMinutes) else { return nil }
        return Int(minutes)
    }

    // MARK: - Servings

    private static let sizeWords: Set<String> = ["inch", "inches", "cm", "g", "kg", "ml", "l", "oz", "lb"]

    /// The number of servings when the words give exactly one; "4-6", "1 1/2" and "a 9-inch cake" give none.
    static func servings(_ words: [String]) -> Int? {
        var numbers = Set<Int64>()
        for text in words {
            let all = tokens(Array(text.unicodeScalars.prefix(RecipeDocument.maxWords)))
            for (i, token) in all.enumerated() where token.kind == .number {
                guard let value = token.value, value.den == 1, token.text.unicodeScalars.allSatisfy(isDigit) else { return nil }
                let next = i + 1 < all.count && all[i + 1].text == "-" ? i + 2 : i + 1
                if next < all.count, sizeWords.contains(all[next].text) { return nil }
                numbers.insert(value.num)
            }
        }
        guard numbers.count == 1, let only = numbers.first, (1...RecipeMath.maxServings).contains(only) else { return nil }
        return Int(only)
    }

    // MARK: - Page text

    static let maxFieldLength = 100_000

    private static let entities: [String: String] = [
        "amp": "&", "lt": "<", "gt": ">", "quot": "\"", "apos": "'", "nbsp": "\u{A0}", "frac12": "½", "frac13": "⅓",
        "frac23": "⅔", "frac14": "¼", "frac34": "¾", "frac18": "⅛", "deg": "°", "ndash": "–", "mdash": "—",
        "hellip": "…", "rsquo": "’", "lsquo": "‘", "rdquo": "”", "ldquo": "“", "times": "×", "eacute": "é",
        "egrave": "è", "ecirc": "ê", "agrave": "à", "acirc": "â", "ccedil": "ç", "icirc": "î", "iuml": "ï",
        "ocirc": "ô", "uuml": "ü", "ouml": "ö", "auml": "ä", "ntilde": "ñ", "copy": "©", "reg": "®", "trade": "™",
        "middot": "·", "bull": "•",
    ]

    private static let breaks: Set<String> = ["br", "p", "li", "div", "ul", "ol", "tr", "h1", "h2", "h3", "h4", "h5", "h6"]

    /// HTML taken out of a field: tags dropped (block ones end a line), entities decoded once, spaces tidied, empty
    /// lines and control characters removed. A field too long to be a recipe's gives nothing.
    static func lines(_ text: String) -> [String] {
        let chars = Array(text.unicodeScalars.prefix(maxFieldLength + 1))
        guard chars.count <= maxFieldLength else { return [] }
        var plain: [Unicode.Scalar] = []
        var i = 0
        // The next ">" from here, so a page full of "<a" is read once.
        var close = -1
        while i < chars.count {
            let c = chars[i]
            if c == "<", i + 1 < chars.count, chars[i + 1].properties.isAlphabetic || chars[i + 1] == "/" || chars[i + 1] == "!" {
                if close <= i { close = chars[(i + 1)...].firstIndex(of: ">") ?? chars.count }
                if close < chars.count {
                    var j = i + 1
                    if chars[j] == "/" { j += 1 }
                    var name = ""
                    while j < close, name.utf8.count < 8, chars[j].isASCII,
                          chars[j].properties.isAlphabetic || isDigit(chars[j]) {
                        name.unicodeScalars.append(chars[j])
                        j += 1
                    }
                    if breaks.contains(name.lowercased()) { plain.append("\n") }
                    i = close + 1
                    continue
                }
            }
            if c == "&", let (value, next) = entity(chars, i) {
                plain.append(contentsOf: value.unicodeScalars)
                i = next
                continue
            }
            plain.append(c)
            i += 1
        }
        return plain.split(separator: "\n").compactMap { line in
            let words = line.split { spaces.contains($0) }.map { word in
                string(word.filter { $0.value >= 0x20 && !(0x7F...0x9F).contains($0.value) })
            }.filter { !$0.isEmpty }
            return words.isEmpty ? nil : words.joined(separator: " ")
        }
    }

    private static func entity(_ chars: [Unicode.Scalar], _ start: Int) -> (String, Int)? {
        var j = start + 1
        while j < chars.count, j - start <= 10, chars[j] != ";" { j += 1 }
        guard j < chars.count, chars[j] == ";", j > start + 1 else { return nil }
        let name = string(chars[(start + 1)..<j])
        if let value = entities[name] { return (value, j + 1) }
        guard name.hasPrefix("#") else { return nil }
        let hex = name.hasPrefix("#x") || name.hasPrefix("#X")
        let digits = name.dropFirst(hex ? 2 : 1)
        guard !digits.isEmpty, digits.allSatisfy({ $0.isASCII && (hex ? $0.isHexDigit : $0.isNumber) }),
              let code = UInt32(digits, radix: hex ? 16 : 10), let scalar = Unicode.Scalar(code) else { return nil }
        return (string([scalar]), j + 1)
    }

    /// The host of an http or https address, without "www.".
    static func host(_ url: String) -> String? {
        let lower = url.lowercased()
        guard let scheme = ["https://", "http://"].first(where: lower.hasPrefix) else { return nil }
        var rest = Array(lower.unicodeScalars.dropFirst(scheme.count).prefix { !["/", "?", "#"].contains($0) })
        if let at = rest.lastIndex(of: "@") { rest.removeFirst(at + 1) }
        if let colon = rest.lastIndex(of: ":"), rest[(colon + 1)...].allSatisfy(isDigit) { rest.removeSubrange(colon...) }
        var host = string(rest)
        if host.hasPrefix("www.") { host = String(host.dropFirst(4)) }
        return host.isEmpty || !RecipeDocument.fits(host, RecipeDocument.maxWords) ? nil : host
    }

    // MARK: - JSON-LD

    static let maxBlockBytes = 5 * 1024 * 1024
    static let maxBlocks = 50
    static let maxNodes = 5000

    /// The first schema.org Recipe in a page's JSON-LD blocks, as a document. `url` is the address the person gave,
    /// never one the page claims. nil when there is none, or it is too big to keep whole.
    static func document(jsonLD blocks: [String], url: String?) -> RecipeDocument? {
        for block in blocks.prefix(maxBlocks) {
            guard let root = RecipeJSON.parse(block, maxBytes: maxBlockBytes) else { continue }
            var queue = [root]
            var found: [RecipeJSON.Object] = []
            var byID: [Data: RecipeJSON.Object] = [:]
            var next = 0
            while next < queue.count, next < maxNodes {
                let node = queue[next]
                next += 1
                if let items = node.arrayValue {
                    queue.append(contentsOf: items.prefix(maxNodes))
                } else if let object = node.objectValue {
                    if types(object).contains("Recipe") { found.append(object) }
                    if let id = object["@id"]?.stringValue, object["name"] != nil || object["url"] != nil {
                        byID[Data(id.utf8)] = object
                    }
                    for key in ["@graph", "mainEntity", "mainEntityOfPage", "author", "publisher", "image"] {
                        if let value = object[key] { queue.append(value) }
                    }
                }
            }
            let reader = JSONLD(byID: byID)
            for object in found {
                if let document = reader.document(object, url: url) { return document }
            }
        }
        return nil
    }

    private static func types(_ object: RecipeJSON.Object) -> [String] {
        let value = object["@type"]
        let names = value?.arrayValue?.compactMap(\.stringValue) ?? value?.stringValue.map { [$0] } ?? []
        return names.map(bare)
    }

    /// "https://schema.org/Recipe" and "schema:Recipe" are "Recipe".
    private static func bare(_ name: String) -> String {
        for prefix in ["https://schema.org/", "http://schema.org/", "schema:"] where name.hasPrefix(prefix) {
            return String(name.dropFirst(prefix.count))
        }
        return name
    }

    private struct JSONLD {
        let byID: [Data: RecipeJSON.Object]

        /// `{"@id": …}` pointing elsewhere in the block.
        func resolved(_ value: RecipeJSON?) -> RecipeJSON? {
            guard let object = value?.objectValue, object["name"] == nil, object["url"] == nil,
                  let id = object["@id"]?.stringValue, let target = byID[Data(id.utf8)] else { return value }
            return .object(target)
        }

        func list(_ value: RecipeJSON?) -> [RecipeJSON] {
            guard let value, value != .null else { return [] }
            return value.arrayValue ?? [value]
        }

        /// A field as one line.
        func line(_ value: RecipeJSON?) -> String? {
            guard let text = value?.stringValue else { return nil }
            let joined = lines(text).joined(separator: " ")
            return joined.isEmpty ? nil : joined
        }

        func names(_ value: RecipeJSON?) -> String? {
            var names: [String] = []
            for entry in list(value).prefix(20) {
                let found = resolved(entry)
                if let name = line(found) ?? line(found?["name"]), !names.contains(name) { names.append(name) }
            }
            return names.isEmpty ? nil : RecipeDocument.prefix(names.joined(separator: ", "), RecipeDocument.maxWords)
        }

        func webURL(_ text: String?) -> String? {
            guard let text, host(text) != nil, RecipeDocument.fits(text, RecipeDocument.maxURL) else { return nil }
            return text
        }

        func image(_ value: RecipeJSON?) -> String? {
            for entry in list(value).prefix(20) {
                let found = resolved(entry)
                if let url = webURL(found?.stringValue ?? found?["url"]?.stringValue ?? found?["contentUrl"]?.stringValue) {
                    return url
                }
            }
            return nil
        }

        /// The ISO minutes and V1's words for them; anything else kept as written.
        func time(_ value: RecipeJSON?) -> (Int?, String?) {
            guard let text = line(value) else { return (nil, nil) }
            if let minutes = isoMinutes(text) { return (minutes, timeText(minutes)) }
            // "PT0M" says nothing.
            if text.uppercased().hasPrefix("P"), text.unicodeScalars.dropFirst().first.map({ $0 == "T" || isDigit($0) }) == true {
                return (nil, nil)
            }
            return (wholeMinutes(text), RecipeDocument.prefix(text, RecipeDocument.maxWords))
        }

        func yield(_ value: RecipeJSON?) -> (Int?, String?) {
            var words: [String] = []
            for entry in list(value).prefix(10) {
                if case .number(let n) = entry {
                    words.append(n.hasSuffix(".0") ? String(n.dropLast(2)) : n)
                } else if let text = line(entry) {
                    words.append(text)
                } else if let object = entry.objectValue {
                    let amount = yield(object["value"]).1
                    if let amount { words.append([amount, line(object["unitText"])].compactMap { $0 }.joined(separator: " ")) }
                }
            }
            // The fullest wording; the first of equals.
            var longest: String?
            for word in words where word.unicodeScalars.count > (longest?.unicodeScalars.count ?? 0) { longest = word }
            return (servings(words), longest.map { RecipeDocument.prefix($0, RecipeDocument.maxWords) })
        }

        func ingredientLines(_ value: RecipeJSON?) -> [String] {
            if let text = value?.stringValue { return lines(text) }
            var result: [String] = []
            for entry in list(value) {
                if let text = line(entry) ?? line(entry["name"]) ?? line(entry["text"]) { result.append(text) }
                if result.count > RecipeDocument.maxIngredients { break }
            }
            return result
        }

        func steps(_ value: RecipeJSON, section: String?, depth: Int, into out: inout [RecipeDocument.Step]) {
            guard depth <= 8, out.count <= RecipeDocument.maxSteps else { return }
            if let text = value.stringValue {
                for text in lines(text) where out.count <= RecipeDocument.maxSteps {
                    out.append(RecipeDocument.Step(id: "", text: text, section: section))
                }
            } else if let items = value.arrayValue {
                for item in items { steps(item, section: section, depth: depth + 1, into: &out) }
            } else if let object = value.objectValue {
                let kinds = types(object)
                let children = object["itemListElement"] ?? object["steps"]
                if let children, kinds.contains("HowToSection") || line(object["text"]) == nil {
                    let name = kinds.contains("HowToSection")
                        ? line(object["name"]).map { RecipeDocument.prefix($0, RecipeDocument.maxWords) } : nil
                    steps(children, section: name ?? section, depth: depth + 1, into: &out)
                } else if let item = object["item"] {
                    steps(item, section: section, depth: depth + 1, into: &out)
                } else if let text = line(object["text"]) ?? line(object["name"]) {
                    let minutes = [object["timeRequired"], object["performTime"]].compactMap { $0?.stringValue }
                        .compactMap(isoMinutes).first
                    out.append(RecipeDocument.Step(id: "", text: text, section: section, minutes: minutes))
                }
            }
        }

        func document(_ object: RecipeJSON.Object, url: String?) -> RecipeDocument? {
            guard let title = names(object["name"]) ?? line(object["headline"]) else { return nil }
            var doc = RecipeDocument()
            doc.title = RecipeDocument.prefix(title, RecipeDocument.maxTitle)
            let ingredients = ingredientLines(object["recipeIngredient"] ?? object["ingredients"])
            var found: [RecipeDocument.Step] = []
            if let instructions = object["recipeInstructions"] { steps(instructions, section: nil, depth: 0, into: &found) }
            // Part of a recipe would look like all of it.
            guard !ingredients.isEmpty || !found.isEmpty, ingredients.count <= RecipeDocument.maxIngredients,
                  found.count <= RecipeDocument.maxSteps else { return nil }
            for text in ingredients { doc.ingredients.append(.reading(text, id: doc.nextID("i"))) }
            for var step in found {
                step.id = doc.nextID("s")
                doc.steps.append(step)
            }
            (doc.servings, doc.servingsText) = yield(object["recipeYield"] ?? object["yield"])
            (doc.prepMinutes, doc.prepText) = time(object["prepTime"])
            (doc.cookMinutes, doc.cookText) = time(object["cookTime"])
            doc.imageURL = image(object["image"])
            let address = url.flatMap { RecipeDocument.fits($0, RecipeDocument.maxURL) ? $0 : nil }
            doc.source = RecipeDocument.Source(url: address, site: address.flatMap(host), author: names(object["author"]),
                                               publisher: names(object["publisher"]), typed: false)
            for entry in list(object["suitableForDiet"]).prefix(RecipeDocument.maxDietary) {
                guard let text = line(entry) ?? line(entry["name"]) ?? line(entry["@id"]) else { continue }
                doc.dietary.append(.init(text: RecipeDocument.prefix(bare(text), RecipeDocument.maxDietaryText),
                                         fromSource: true))
            }
            return doc.encoded() == nil ? nil : doc
        }
    }
}
