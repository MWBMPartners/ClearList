//
//  UtilitiesRecipeMath.swift
//  Clearlist
//
//  ClearList V2 Phase 6 (docs/clearlist-v2/BRIEF.md §2.7): reading an ingredient line, scaling it by servings,
//  converting and combining amounts, and passing on allergen text. Amounts are exact fractions of integers, never a
//  Double, and nothing is guessed: a line that could be read two ways keeps the whole text as its name, with no amount.
//  Android: `core/features-logic` `RecipeMath`; the shared vectors are ClearlistTests/RecipeVectors.json.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network.
//

import Foundation

nonisolated enum RecipeMath {
    // MARK: - Exact amounts

    /// A reduced fraction, zero or more. Arithmetic returns nil rather than overflow.
    nonisolated struct Fraction: Hashable, Sendable {
        let num: Int64
        let den: Int64

        static let zero = Fraction(reduced: 0, 1)

        private init(reduced num: Int64, _ den: Int64) {
            self.num = num
            self.den = den
        }

        init?(_ num: Int64, _ den: Int64 = 1) {
            guard num >= 0, den > 0 else { return nil }
            let g = RecipeMath.gcd(num, den)
            self.init(reduced: num / g, den / g)
        }

        func adding(_ other: Fraction) -> Fraction? {
            let g = RecipeMath.gcd(den, other.den)
            guard let a = RecipeMath.times(num, other.den / g), let b = RecipeMath.times(other.num, den / g),
                  let d = RecipeMath.times(den / g, other.den) else { return nil }
            let (sum, overflow) = a.addingReportingOverflow(b)
            return overflow ? nil : Fraction(sum, d)
        }

        /// Cross-reduced first, so only a result that really doesn't fit is refused.
        func multiplied(by other: Fraction) -> Fraction? {
            let g1 = RecipeMath.gcd(num, other.den), g2 = RecipeMath.gcd(other.num, den)
            guard let n = RecipeMath.times(num / g1, other.num / g2), let d = RecipeMath.times(den / g2, other.den / g1)
            else { return nil }
            return Fraction(n, d)
        }

        func divided(by other: Fraction) -> Fraction? {
            guard other.num > 0, let inverse = Fraction(other.den, other.num) else { return nil }
            return multiplied(by: inverse)
        }

        /// -1, 0 or 1. Compares whole parts, then the rest upside down, so it never multiplies and can't overflow.
        func compare(_ other: Fraction) -> Int {
            var (a, b, c, d) = (num, den, other.num, other.den)
            var sign = 1
            while true {
                let p = a / b, q = c / d
                if p != q { return p < q ? -sign : sign }
                let r = a % b, s = c % d
                if r == 0 || s == 0 { return r == s ? 0 : (r == 0 ? -sign : sign) }
                (a, b, c, d) = (b, r, d, s)
                sign = -sign
            }
        }

        /// "3/2", or "2" when whole.
        var text: String { den == 1 ? String(num) : "\(num)/\(den)" }
    }

    /// "2-3 cloves" keeps both ends; a single amount has `low == high`.
    nonisolated struct Amount: Hashable, Sendable {
        let low: Fraction
        let high: Fraction

        init(_ low: Fraction, _ high: Fraction? = nil) {
            self.low = low
            self.high = high ?? low
        }

        func map(_ transform: (Fraction) -> Fraction?) -> Amount? {
            guard let l = transform(low), let h = transform(high) else { return nil }
            return Amount(l, h)
        }

        func adding(_ other: Amount) -> Amount? {
            guard let l = low.adding(other.low), let h = high.adding(other.high) else { return nil }
            return Amount(l, h)
        }

        /// "3/2", or "2..3" for a range.
        var text: String { low == high ? low.text : "\(low.text)..\(high.text)" }
    }

    // MARK: - Units

    nonisolated enum Unit: String, CaseIterable, Sendable {
        case g, kg, mg, oz, lb
        case ml, cl, l, tsp, tbsp, cup, floz, pint
        case clove, can, pinch

        var isMass: Bool { [.g, .kg, .mg, .oz, .lb].contains(self) }
        var isVolume: Bool { [.ml, .cl, .l, .tsp, .tbsp, .cup, .floz, .pint].contains(self) }
    }

    /// What a cup, pint, fluid ounce or spoon holds.
    nonisolated enum Convention: String, CaseIterable, Sendable {
        case uk, us, metric
    }

    /// Grams or millilitres in one of the unit; nil for counted units. UK and metric spoons are 5 and 15 ml and their
    /// cup 250 ml; UK pints and fluid ounces are imperial, metric ones 500 and 30 ml; US measures are the customary ones.
    static func baseSize(_ unit: Unit, _ convention: Convention) -> Fraction? {
        let size: (Int64, Int64)
        switch unit {
        case .g, .ml: size = (1, 1)
        case .kg, .l: size = (1000, 1)
        case .mg: size = (1, 1000)
        case .cl: size = (10, 1)
        case .oz: size = (45_359_237, 1_600_000)
        case .lb: size = (45_359_237, 100_000)
        case .tsp: size = convention == .us ? (157_725_491, 32_000_000) : (5, 1)
        case .tbsp: size = convention == .us ? (473_176_473, 32_000_000) : (15, 1)
        case .cup: size = convention == .us ? (473_176_473, 2_000_000) : (250, 1)
        case .floz: size = convention == .us ? (473_176_473, 16_000_000) : (convention == .uk ? (454_609, 16_000) : (30, 1))
        case .pint: size = convention == .us ? (473_176_473, 1_000_000) : (convention == .uk ? (454_609, 800) : (500, 1))
        case .clove, .can, .pinch: return nil
        }
        return Fraction(size.0, size.1)
    }

    nonisolated struct Conversion: Hashable, Sendable {
        let amount: Amount
        /// The recipe didn't say whose measures it uses, and the answer depends on it.
        let approximate: Bool
    }

    /// Mass to mass and volume to volume only; nil for anything else (volume is never turned into mass) or on overflow.
    /// `stated` is the recipe's own convention; `assumed` is used when it states none.
    static func convert(_ amount: Amount, from: Unit, to: Unit, stated: Convention?, assumed: Convention) -> Conversion? {
        if from == to { return Conversion(amount: amount, approximate: false) }
        guard (from.isMass && to.isMass) || (from.isVolume && to.isVolume) else { return nil }
        func factor(_ c: Convention) -> Fraction? {
            guard let a = baseSize(from, c), let b = baseSize(to, c) else { return nil }
            return a.divided(by: b)
        }
        guard let f = factor(stated ?? assumed), let converted = amount.map({ $0.multiplied(by: f) }) else { return nil }
        let depends = Set(Convention.allCases.map(factor)).count > 1
        return Conversion(amount: converted, approximate: stated == nil && depends)
    }

    // MARK: - Ingredients

    nonisolated struct PackSize: Hashable, Sendable {
        let amount: Fraction
        let unit: Unit
        var text: String { "\(amount.text) \(unit.rawValue)" }
    }

    nonisolated struct Ingredient: Hashable, Sendable {
        /// The line as the source wrote it.
        let original: String
        /// nil: no amount was read, so the line is never scaled.
        var amount: Amount?
        var unit: Unit?
        var name: String
        /// Preparation or use ("finely chopped", "to taste"); anything that changes what to buy stays in the name.
        var note: String?
        var optional: Bool
        /// The size of one can ("2 x 400g tins").
        var pack: PackSize?

        var scalable: Bool { amount != nil }
    }

    static let maxLineLength = 500

    /// Reads one ingredient line. Whatever can't be read one way only comes back whole as the name, with no amount.
    static func parse(_ line: String) -> Ingredient {
        let collapsed = collapse(line)
        var result = Ingredient(original: line, amount: nil, unit: nil, name: collapsed, note: nil, optional: false, pack: nil)
        guard collapsed.unicodeScalars.count <= maxLineLength else { return result }
        var text = collapsed
        for bullet in ["- ", "* ", "• ", "· "] where starts(text, with: bullet) {
            text = string(ArraySlice(text.unicodeScalars.dropFirst(bullet.unicodeScalars.count)))
            break
        }
        let (required, optional) = removingOptional(text)
        text = required
        result.optional = optional
        var scanner = Scanner(text)
        if let first = scanner.chars.first, isDigit(first) || glyphs[first] != nil {
            guard let read = scanner.amountAndName() else { return result }
            result.amount = read.amount
            result.unit = read.unit
            result.pack = read.pack
            result.name = read.name
            result.note = read.note
            return result
        }
        // "a pinch of salt", "a can of tomatoes", "pinch of salt": one of the unit named.
        let article = scanner.skip(word: "a") || scanner.skip(word: "an")
        if let unit = scanner.unit(), article || unit == .pinch {
            if let (name, note) = scanner.name(afterUnit: true), let one = Fraction(1) {
                result.amount = Amount(one)
                result.unit = unit
                result.name = name
                result.note = note
                return result
            }
        }
        (result.name, result.note) = splitNote(text)
        return result
    }

    // MARK: - Scaling

    static let maxServings: Int64 = 1000

    /// The ingredient for `to` servings instead of `from`. A line with no amount comes back unchanged; nil for servings
    /// outside 1...1000 or an amount too large to hold. A can's size never changes, only the number of cans.
    static func scale(_ ingredient: Ingredient, from: Int64, to: Int64) -> Ingredient? {
        guard (1...maxServings).contains(from), (1...maxServings).contains(to), let factor = Fraction(to, from) else { return nil }
        guard let amount = ingredient.amount else { return ingredient }
        guard let scaled = amount.map({ $0.multiplied(by: factor) }) else { return nil }
        var result = ingredient
        result.amount = scaled
        return result
    }

    // MARK: - Showing an amount

    nonisolated struct Shown: Hashable, Sendable {
        /// "1½", "250", "2–3"; a decimal point, not localised. The unit is the caller's to word.
        let text: String
        /// The text isn't the exact amount.
        let rounded: Bool
    }

    /// Rounded for a kitchen; the exact amount is the caller's to keep. Grams, millilitres and milligrams are whole from
    /// 10 up and one decimal below; kilograms, litres and centilitres two decimals; everything else (spoons, cups,
    /// ounces, counts) goes to ⅛ ¼ ⅓ ½ ⅔ ¾, or to halves from 10 up. A positive amount never shows as nothing.
    static func show(_ amount: Amount, unit: Unit?) -> Shown {
        let low = show(amount.low, unit), high = show(amount.high, unit)
        return Shown(text: low.text == high.text ? low.text : "\(low.text)–\(high.text)", rounded: low.rounded || high.rounded)
    }

    private static func show(_ value: Fraction, _ unit: Unit?) -> Shown {
        var whole = value.num / value.den
        let rest = Fraction(value.num % value.den, value.den) ?? .zero
        let places: Int
        switch unit {
        case .g, .ml, .mg: places = value.num / value.den >= 10 ? 0 : 1
        case .kg, .l, .cl: places = 2
        default: return showKitchen(value, whole, rest)
        }
        let scale: Int64 = places == 0 ? 1 : (places == 1 ? 10 : 100)
        // Half up: the largest step k with rest >= (2k - 1) / 2scale.
        var k: Int64 = 0
        while k < scale, let half = Fraction(2 * k + 1, 2 * scale), rest.compare(half) >= 0 { k += 1 }
        if k == scale { whole += 1; k = 0 }
        if whole == 0, k == 0, value.num > 0 { k = 1 }
        var text = String(whole)
        if k > 0 {
            var digits = String(k)
            while digits.count < places { digits = "0" + digits }
            while digits.hasSuffix("0") { digits.removeLast() }
            text += "." + digits
        }
        return Shown(text: text, rounded: Fraction(k, scale) != rest || whole != value.num / value.den)
    }

    private static func showKitchen(_ value: Fraction, _ wholePart: Int64, _ rest: Fraction) -> Shown {
        // (numerator, denominator, glyph, the midpoint below the next step)
        let fine: [(Int64, Int64, String, Int64, Int64)] = [
            (0, 1, "", 1, 16), (1, 8, "⅛", 3, 16), (1, 4, "¼", 7, 24), (1, 3, "⅓", 5, 12), (1, 2, "½", 7, 12),
            (2, 3, "⅔", 17, 24), (3, 4, "¾", 7, 8), (1, 1, "", 2, 1),
        ]
        let halves: [(Int64, Int64, String, Int64, Int64)] = [(0, 1, "", 1, 4), (1, 2, "½", 3, 4), (1, 1, "", 2, 1)]
        let steps = wholePart >= 10 ? halves : fine
        var step = steps[steps.count - 1]
        for candidate in steps where rest.compare(Fraction(candidate.3, candidate.4) ?? .zero) < 0 {
            step = candidate
            break
        }
        var whole = wholePart
        var (n, d, glyph) = (step.0, step.1, step.2)
        if n == d { whole += 1; n = 0; d = 1; glyph = "" }
        if whole == 0, n == 0, value.num > 0 { (n, d, glyph) = (1, 8, "⅛") }
        let text = whole == 0 && !glyph.isEmpty ? glyph : "\(whole)\(glyph)"
        return Shown(text: text, rounded: Fraction(n, d) != rest || whole != wholePart)
    }

    // MARK: - Combining

    nonisolated struct Source: Hashable, Sendable {
        let recipe: String
        /// Already scaled to the servings wanted.
        let ingredient: Ingredient
        /// Whose cups and spoons the recipe says it uses; nil when it doesn't say.
        var convention: Convention? = nil
    }

    nonisolated struct Line: Hashable, Sendable {
        let key: String
        let name: String
        var amount: Amount?
        var unit: Unit?
        let pack: PackSize?
        let optional: Bool
        /// Part of the total rests on an assumed cup, pint or spoon.
        var approximate: Bool
        var sources: [Source]
    }

    /// Adds up ingredients from several recipes, in first-seen order. Only the same name (case, spacing and a few
    /// plurals aside), can size, optional flag and family (mass, volume, one counted unit, a bare count or no amount)
    /// go together, so chopped tomatoes stay apart from tomatoes and salted butter from unsalted.
    static func combine(_ sources: [Source], assumed: Convention) -> [Line] {
        var lines: [Line] = []
        for source in sources {
            let item = source.ingredient
            let key = itemKey(item.name, unit: item.unit, hasAmount: item.amount != nil, pack: item.pack)
                + (item.optional ? "|optional" : "")
            if let i = lines.firstIndex(where: { $0.key == key }), let merged = adding(source, to: lines[i], assumed: assumed) {
                lines[i] = merged
            } else {
                // A total too large to hold starts a second line, so nothing is lost.
                lines.append(Line(key: key, name: item.name, amount: item.amount, unit: item.unit, pack: item.pack,
                                  optional: item.optional, approximate: false, sources: [source]))
            }
        }
        return lines
    }

    private static func adding(_ source: Source, to line: Line, assumed: Convention) -> Line? {
        var result = line
        result.sources.append(source)
        guard let total = line.amount, let more = source.ingredient.amount else { return result }
        if let unit = line.unit, let other = source.ingredient.unit, unit.isMass || unit.isVolume {
            // Kept in the shared unit when every source means the same size by it; otherwise grams or millilitres.
            let sizes = Set(result.sources.map { baseSize(unit, $0.convention ?? assumed) })
            let base: Unit = unit.isMass ? .g : .ml
            let shared = result.sources.allSatisfy { $0.ingredient.unit == unit } && sizes.count == 1
            var sum: Amount?
            var approximate = false
            if shared {
                sum = total.adding(more)
            } else {
                // Summed again from the sources, each with its own convention.
                for s in result.sources {
                    guard let amount = s.ingredient.amount, let from = s.ingredient.unit,
                          let c = convert(amount, from: from, to: base, stated: s.convention, assumed: assumed) else { return nil }
                    approximate = approximate || c.approximate
                    if let soFar = sum { guard let next = soFar.adding(c.amount) else { return nil }; sum = next } else { sum = c.amount }
                }
            }
            guard let sum, other.isMass == unit.isMass else { return nil }
            result.amount = sum
            result.unit = shared ? unit : base
            result.approximate = approximate
            return result
        }
        guard let sum = total.adding(more) else { return nil }
        result.amount = sum
        return result
    }

    /// What two entries must share to be the same thing to buy.
    static func itemKey(_ name: String, unit: Unit?, hasAmount: Bool, pack: PackSize?) -> String {
        let family: String
        if !hasAmount { family = "none" }
        else if let unit { family = unit.isMass ? "mass" : (unit.isVolume ? "volume" : unit.rawValue) }
        else { family = "count" }
        return "\(normalisedName(name))|\(family)|\(pack?.text ?? "")"
    }

    static func normalisedName(_ name: String) -> String {
        // Only some languages' lower-casing writes a final sigma: one form, so both platforms agree.
        let lowered = name.lowercased().precomposedStringWithCanonicalMapping.unicodeScalars.map { $0 == "ς" ? "σ" : $0 }
        var text = collapse(string(lowered[...]))
        while let last = text.unicodeScalars.last, [",", ".", ";", ":"].contains(last) { text.unicodeScalars.removeLast() }
        var words = text.unicodeScalars.split(separator: " ").map { String($0) }
        // Only these plurals: a general rule would join "pepper" and "peppers".
        if let last = words.last, let single = plurals[last] { words[words.count - 1] = single }
        return words.joined(separator: " ")
    }

    private static let plurals = [
        "eggs": "egg", "onions": "onion", "tomatoes": "tomato", "potatoes": "potato", "carrots": "carrot",
        "lemons": "lemon", "limes": "lime", "apples": "apple", "bananas": "banana", "courgettes": "courgette",
        "mushrooms": "mushroom",
    ]

    // MARK: - Proposals for a list that already has items

    nonisolated struct Existing: Hashable, Sendable {
        let id: String
        let name: String
        let amount: Amount?
        let unit: Unit?
        var pack: PackSize? = nil
        /// The person typed or changed this quantity.
        let userEdited: Bool
    }

    nonisolated enum ProposalKind: String, Sendable {
        /// Nothing on the list matches.
        case add
        /// A matching item nobody edited has another amount.
        case change
        /// A matching item the person edited: it stays as it is, and what the recipes need is offered beside it.
        case keepEdited
    }

    nonisolated struct Proposal: Hashable, Sendable {
        let kind: ProposalKind
        let itemID: String?
        /// What the recipes need.
        let line: Line
    }

    /// What could change on a list for these lines. Nothing is applied here; a line the list already covers exactly
    /// gives no proposal. Each item answers for one line at most.
    static func propose(_ lines: [Line], for existing: [Existing]) -> [Proposal] {
        var used = Set<String>()
        var proposals: [Proposal] = []
        for line in lines {
            let key = itemKey(line.name, unit: line.unit, hasAmount: line.amount != nil, pack: line.pack)
            guard let item = existing.first(where: {
                !used.contains($0.id) && itemKey($0.name, unit: $0.unit, hasAmount: $0.amount != nil, pack: $0.pack) == key
            }) else {
                proposals.append(Proposal(kind: .add, itemID: nil, line: line))
                continue
            }
            used.insert(item.id)
            if item.amount == line.amount && item.unit == line.unit { continue }
            proposals.append(Proposal(kind: item.userEdited ? .keepEdited : .change, itemID: item.id, line: line))
        }
        return proposals
    }

    // MARK: - Allergens

    nonisolated struct Allergens: Hashable, Sendable {
        /// The sources' own words, each once. Never worked out from ingredients.
        let statements: [String]
        /// At least one source says nothing, so nothing can be ruled out. There is no "free from".
        let unknown: Bool
    }

    static func allergens(_ stated: [String?]) -> Allergens {
        var statements: [String] = []
        var unknown = stated.isEmpty
        for entry in stated {
            let text = collapse(entry ?? "")
            if text.isEmpty { unknown = true } else if !statements.contains(text) { statements.append(text) }
        }
        return Allergens(statements: statements, unknown: unknown)
    }

    // MARK: - Reading text

    private static let spaces: Set<Unicode.Scalar> = [" ", "\t", "\n", "\r", "\u{A0}", "\u{2009}", "\u{202F}"]

    private static let glyphs: [Unicode.Scalar: (Int64, Int64)] = [
        "½": (1, 2), "⅓": (1, 3), "⅔": (2, 3), "¼": (1, 4), "¾": (3, 4), "⅕": (1, 5), "⅖": (2, 5), "⅗": (3, 5),
        "⅘": (4, 5), "⅙": (1, 6), "⅚": (5, 6), "⅛": (1, 8), "⅜": (3, 8), "⅝": (5, 8), "⅞": (7, 8),
    ]

    private static let unitWords: [String: Unit] = {
        let names: [(Unit, String)] = [
            (.g, "g gram grams gramme grammes"), (.kg, "kg kgs kilo kilos kilogram kilograms"),
            (.mg, "mg milligram milligrams"), (.oz, "oz ounce ounces"), (.lb, "lb lbs pound pounds"),
            (.ml, "ml mls millilitre millilitres milliliter milliliters"),
            (.cl, "cl centilitre centilitres centiliter centiliters"), (.l, "l litre litres liter liters"),
            (.tsp, "tsp tsps teaspoon teaspoons"), (.tbsp, "tbsp tbsps tbs tablespoon tablespoons"), (.cup, "cup cups"),
            (.floz, "floz"), (.pint, "pint pints pt"), (.clove, "clove cloves"), (.can, "can cans tin tins"),
            (.pinch, "pinch pinches"),
        ]
        var words: [String: Unit] = [:]
        for (unit, list) in names {
            for word in list.split(separator: " ") { words[String(word)] = unit }
        }
        return words
    }()

    /// Words that make "2 …" a size or an unclear measure instead of two of something.
    private static let unclear: Set<String> = ["t", "c", "x", "cm", "mm", "inch", "inches"]

    private static let prepWords: Set<String> = [
        "finely", "roughly", "thinly", "thickly", "freshly", "chopped", "sliced", "diced", "minced", "crushed", "grated",
        "peeled", "melted", "softened", "beaten", "drained", "rinsed", "halved", "quartered", "divided", "plus", "to",
        "for", "at", "cut", "deseeded", "seeded", "trimmed", "washed", "torn", "juiced", "zested", "shredded", "cubed",
        "mashed", "sifted", "toasted", "or", "about", "removed", "stoned", "pitted", "cored", "separated",
    ]

    private static let usePhrases = [
        "to taste", "to serve", "for serving", "for frying", "for dusting", "for greasing", "to garnish", "for garnish",
        "as needed", "as required",
    ]

    fileprivate static func gcd(_ a: Int64, _ b: Int64) -> Int64 {
        var (x, y) = (a, b)
        while y != 0 { (x, y) = (y, x % y) }
        return x == 0 ? 1 : x
    }

    fileprivate static func times(_ a: Int64, _ b: Int64) -> Int64? {
        let (product, overflow) = a.multipliedReportingOverflow(by: b)
        return overflow ? nil : product
    }

    private static func isDigit(_ c: Unicode.Scalar) -> Bool { c >= "0" && c <= "9" }

    private static func isLetter(_ c: Unicode.Scalar) -> Bool { c.properties.isAlphabetic }

    private static func string(_ chars: ArraySlice<Unicode.Scalar>) -> String {
        var view = String.UnicodeScalarView()
        view.append(contentsOf: chars)
        return String(view)
    }

    private static func collapse(_ text: String) -> String {
        text.unicodeScalars.split(whereSeparator: { spaces.contains($0) })
            .map { String($0) }.joined(separator: " ")
    }

    private static func trimmed(_ text: String) -> String {
        var result = collapse(text)
        while let last = result.unicodeScalars.last, [",", ";", ":", " "].contains(last) { result.unicodeScalars.removeLast() }
        return result
    }

    /// Scalar by scalar, as Kotlin compares: `String.hasPrefix` won't match before a combining mark.
    private static func starts(_ text: String, with prefix: String) -> Bool {
        text.unicodeScalars.starts(with: prefix.unicodeScalars)
    }

    /// A–Z only: the words looked for are English, and a wider case fold differs between platforms ("İ").
    private static func folded(_ scalars: [Unicode.Scalar]) -> [Unicode.Scalar] {
        scalars.map { ("A"..."Z").contains($0) ? Unicode.Scalar(UInt8($0.value) + 32) : $0 }
    }

    private static func removingOptional(_ text: String) -> (String, Bool) {
        var result = Array(text.unicodeScalars)
        var optional = false
        let marker = Array("(optional)".unicodeScalars)
        var at = 0
        while at + marker.count <= result.count {
            if folded(Array(result[at..<(at + marker.count)])) == marker {
                result.replaceSubrange(at..<(at + marker.count), with: [" "])
                optional = true
            }
            at += 1
        }
        for suffix in [", optional", " - optional", " optional"] where folded(result).reversed().starts(with: suffix.unicodeScalars.reversed()) {
            result.removeLast(suffix.unicodeScalars.count)
            optional = true
            break
        }
        for prefix in ["optional: ", "optional "] where folded(result).starts(with: prefix.unicodeScalars) {
            result.removeFirst(prefix.unicodeScalars.count)
            optional = true
            break
        }
        return optional ? (trimmed(string(result[...])), true) : (text, false)
    }

    /// Takes preparation and use out of a name: brackets and text after a comma that start with a preparation word (or,
    /// in brackets, a measure), and closing phrases like "to taste". Anything else stays part of the name.
    private static func splitNote(_ text: String) -> (String, String?) {
        let chars = Array(text.unicodeScalars)
        var kept: [Unicode.Scalar] = []
        var notes: [String] = []
        var i = 0
        var commaNote: String?
        while i < chars.count {
            if chars[i] == "(", let close = chars[i...].firstIndex(of: ")") {
                let inside = trimmed(string(chars[(i + 1)..<close]))
                if let first = inside.unicodeScalars.first,
                   isDigit(first) || glyphs[first] != nil || prepWords.contains(firstWord(inside)) {
                    notes.append(inside)
                } else {
                    kept.append(contentsOf: chars[i...close])
                }
                i = close + 1
                continue
            }
            if chars[i] == "," {
                let after = trimmed(string(chars[(i + 1)...]))
                if prepWords.contains(firstWord(after)) {
                    commaNote = after
                    break
                }
            }
            kept.append(chars[i])
            i += 1
        }
        if let commaNote { notes.append(commaNote) }
        var name = trimmed(string(kept[...]))
        for phrase in usePhrases {
            let scalars = Array(name.unicodeScalars)
            let ending = Array((" " + phrase).unicodeScalars)
            if folded(scalars).reversed().starts(with: ending.reversed()) {
                notes.append(string(scalars.suffix(ending.count - 1)))
                name = trimmed(string(scalars.dropLast(ending.count)))
                break
            }
        }
        if name.isEmpty { return (text, nil) }
        return (name, notes.isEmpty ? nil : notes.joined(separator: "; "))
    }

    private static func firstWord(_ text: String) -> String {
        string(Array(text.unicodeScalars.prefix(while: isLetter))[...]).lowercased()
    }

    /// Walks the start of a line: a number, maybe a range, maybe a unit, then the name.
    private struct Scanner {
        let chars: [Unicode.Scalar]
        var i = 0

        init(_ text: String) { chars = Array(text.unicodeScalars) }

        struct Read {
            let amount: Amount
            let unit: Unit?
            let pack: PackSize?
            let name: String
            let note: String?
        }

        func at(_ index: Int) -> Unicode.Scalar? { index >= 0 && index < chars.count ? chars[index] : nil }
        func digit(_ index: Int) -> Bool { at(index).map(isDigit) ?? false }

        mutating func skipSpace() {
            if at(i) == " " { i += 1 }
        }

        /// Skips `word` and the space after it.
        mutating func skip(word: String) -> Bool {
            let w = Array(word.unicodeScalars)
            guard i + w.count < chars.count, string(chars[i..<(i + w.count)]).lowercased() == word, chars[i + w.count] == " "
            else { return false }
            i += w.count + 1
            return true
        }

        /// 1-6 digits, without a leading zero.
        mutating func digits(max: Int) -> (value: Int64, count: Int)? {
            var j = i
            var value: Int64 = 0
            while digit(j), j - i <= max {
                value = value * 10 + Int64(chars[j].value - 48)
                j += 1
            }
            let count = j - i
            guard count >= 1, count <= max else { return nil }
            i = j
            return (value, count)
        }

        /// "2", "1.5", "1,5", "3/4", "½", "1½", "1 1/2". nil when it isn't a number that reads one way only.
        mutating func number() -> Fraction? {
            if let c = at(i), let glyph = glyphs[c] {
                i += 1
                return Fraction(glyph.0, glyph.1)
            }
            let start = i
            guard let whole = digits(max: 6) else { return nil }
            let zeroFirst = chars[start] == "0"
            if zeroFirst && whole.count > 1 { return nil }   // "00 flour"
            var value: Fraction?
            if at(i) == "." || at(i) == ",", digit(i + 1) {
                i += 1
                guard let part = digits(max: 4) else { return nil }
                // "1,000" is a thousand to some and one to others.
                if part.count == 3 && whole.value != 0 { return nil }
                var scale: Int64 = 1
                for _ in 0..<part.count { scale *= 10 }
                value = Fraction(whole.value * scale + part.value, scale)
            } else if at(i) == "/" || at(i) == "\u{2044}" {
                i += 1
                guard let den = digits(max: 3), (1...100).contains(den.value), whole.value >= 1, whole.value <= 1000 else { return nil }
                value = Fraction(whole.value, den.value)
            } else {
                value = Fraction(whole.value)
                let space = at(i) == " " ? 1 : 0
                if let c = at(i + space), let glyph = glyphs[c], let part = Fraction(glyph.0, glyph.1) {
                    i += space + 1
                    value = value?.adding(part)
                } else if space == 1, digit(i + 1) {
                    // A mixed number only when what follows is a proper fraction.
                    var j = i + 1
                    while digit(j) { j += 1 }
                    if at(j) == "/" || at(j) == "\u{2044}" {
                        i += 1
                        guard let n = digits(max: 3) else { return nil }
                        i += 1
                        guard let d = digits(max: 3), d.value <= 100, n.value >= 1, n.value < d.value,
                              let part = Fraction(n.value, d.value) else { return nil }
                        value = value?.adding(part)
                    }
                }
            }
            if at(i) == "/" || at(i) == "\u{2044}" { return nil }
            if at(i) == "." || at(i) == ",", digit(i + 1) { return nil }
            return value
        }

        /// The dash or "to" between the ends of a range, only when a number follows.
        mutating func rangeSeparator() -> Bool {
            var j = i
            if at(j) == " " { j += 1 }
            if at(j) == "-" || at(j) == "–" || at(j) == "—" {
                j += 1
            } else if j > i, at(j) == "t", at(j + 1) == "o", at(j + 2) == " " {
                j += 2
            } else {
                return false
            }
            if at(j) == " " { j += 1 }
            guard let c = at(j), isDigit(c) || glyphs[c] != nil else { return false }
            i = j
            return true
        }

        /// The word here, letters only, in lower case, and where it ends (past a closing full stop).
        func word(at index: Int) -> (String, Int) {
            var j = index
            while let c = at(j), isLetter(c) { j += 1 }
            let text = string(chars[index..<j]).lowercased()
            if at(j) == "." { j += 1 }
            return (text, j)
        }

        /// A unit word here that ends at a space, comma, bracket, slash or the end of the line.
        mutating func unit() -> Unit? {
            var (text, end) = word(at: i)
            var found = unitWords[text]
            if (text == "fl" || text == "fluid") && at(end) == " " {
                let (next, nextEnd) = word(at: end + 1)
                if next == "oz" || next == "ounce" || next == "ounces" { found = .floz; end = nextEnd }
            }
            // A capital T is a tablespoon to some, a small one a teaspoon: neither is read.
            guard let found, at(end) == nil || [" ", ",", "(", "/", ")"].contains(chars[end]) else { return nil }
            i = end
            return found
        }

        /// "400g" or "14 oz": one weight or volume, the size of a can.
        mutating func packSize() -> PackSize? {
            let start = i
            if let amount = number() {
                skipSpace()
                if let unit = unit(), unit.isMass || unit.isVolume, amount.num > 0 { return PackSize(amount: amount, unit: unit) }
            }
            i = start
            return nil
        }

        /// "(400g)" at this point, with the space after it.
        mutating func bracketedPack() -> PackSize? {
            let start = i
            if at(i) == "(" {
                i += 1
                if let pack = packSize(), at(i) == ")" {
                    i += 1
                    skipSpace()
                    return pack
                }
            }
            i = start
            return nil
        }

        mutating func canUnit() -> Bool {
            let start = i
            if unit() == .can { skipSpace(); return true }
            i = start
            return false
        }

        mutating func amountAndName() -> Read? {
            guard let low = number() else { return nil }
            var high = low
            if rangeSeparator() {
                guard let second = number(), second.compare(low) > 0, !rangeSeparator() else { return nil }
                high = second
            }
            guard low.num > 0 else { return nil }
            var amount = Amount(low, high)
            var unit: Unit?
            var pack: PackSize?
            let attached = at(i) != nil && at(i) != " "
            skipSpace()
            var times = false
            if at(i) == "x" || at(i) == "X" || at(i) == "×", at(i + 1) == " " || digit(i + 1) {
                i += 1
                skipSpace()
                times = true
            }
            let beforeSize = i
            let bracketed = bracketedPack()
            if let size = bracketed ?? packSize() {
                // "2 x 400g tins", "2 (14 oz) cans": anything else with two numbers is unclear.
                skipSpace()
                guard canUnit() else { return nil }
                unit = .can
                pack = size
            } else if !times {
                i = beforeSize
                unit = self.unit()
                if unit == nil {
                    if attached { return nil }   // "7up", "2%", "1st", "3-in-1"
                    if unclear.contains(word(at: i).0) { return nil }
                } else {
                    if at(i) == "/" { return nil }   // "200g/7oz"
                    skipSpace()
                    if let weighed = unit, weighed.isMass || weighed.isVolume, canUnit() {
                        // "400g tin of tomatoes": one can of that size.
                        guard low == high, let one = Fraction(1) else { return nil }
                        pack = PackSize(amount: low, unit: weighed)
                        amount = Amount(one)
                        unit = .can
                    } else if unit == .can {
                        pack = bracketedPack()
                    }
                }
            } else if attached && digit(i) {
                return nil
            }
            skipSpace()
            guard let (name, note) = name(afterUnit: unit != nil) else { return nil }
            return Read(amount: amount, unit: unit, pack: pack, name: name, note: note)
        }

        /// The rest of the line as a name; nil when it can't be one ("2 eggs plus 1 yolk", "1 and a half cups").
        mutating func name(afterUnit: Bool) -> (String, String?)? {
            skipSpace()
            _ = skip(word: "of")
            let rest = string(chars[min(i, chars.count)...])
            let lower = rest.lowercased()
            if ["plus ", "and ", "or ", "+", "&"].contains(where: { starts(lower, with: $0) }) { return nil }
            // Checked after the notes are out, so "1 cup (240ml) milk" is milk.
            let (name, note) = splitNote(rest)
            guard let first = name.unicodeScalars.first, name.unicodeScalars.contains(where: isLetter) else { return nil }
            if isDigit(first) {
                // Names that start with a number: "00 flour", "70% chocolate", "5 spice".
                let after = string(ArraySlice(name.lowercased().unicodeScalars.drop(while: isDigit)))
                guard starts(name, with: "00 ") || ["%", " spice", "-spice"].contains(where: { starts(after, with: $0) })
                else { return nil }
            } else if !isLetter(first) && !["'", "\"", "‘", "“"].contains(first) {
                return nil
            }
            if !afterUnit && (name.lowercased() == "spice" || starts(name.lowercased(), with: "spice ")) { return nil }
            let padded = name.lowercased().unicodeScalars.split(separator: " ").map { String($0) }
            for (index, word) in padded.enumerated() {
                if word == "plus" || word == "+" { return nil }
                let next = index + 1 < padded.count ? padded[index + 1].unicodeScalars.first : nil
                if word == "and" || word == "or", let next, isDigit(next) || glyphs[next] != nil { return nil }
            }
            return (name, note)
        }
    }
}
