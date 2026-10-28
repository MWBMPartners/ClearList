//
//  ServicesProductNaming.swift
//  Clearlist
//
//  The one rule that turns a receipt or list line ("Tesco Perfectly Ripe Mango")
//  into the generic product it is ("mango"), so prices compare across stores.
//

import Foundation

/// Cross-store product keys. Receipt lines (AI and on-device), list items and analytics
/// queries are all keyed through `canonical`, so "TESCO PERFECTLY RIPE MANGO",
/// "Sainsbury's Mango Each" and "ASDA Mango" compare as "mango".
///
/// Rules, in order:
/// 1. Lowercase, fold accents, expand receipt shorthand ("S/S MILK" → "semi skimmed milk",
///    "F/R" → "free range", "yoghurt" → "yogurt").
/// 2. Remove multi-buys ("2 for £3"), sizes ("500g", "4 pints", "6x25g"), pack counts
///    ("6pk", "x4", "pack of 4") and prices ("£1.50", "50p", "/kg").
/// 3. Drop punctuation that isn't part of a word ("50/50", "2%" and "1.5" survive; "&" reads "and").
/// 4. Remove `noise` (store names, own-brand ranges, marketing and promotion words)
///    wherever it appears, except inside `keptPhrases` and multi-word catalog names
///    ("sweet potatoes", "essential oils").
///    Deliberately kept, because each is a different product or price tier: organic,
///    free range, fat content, cut (breast vs thighs), colour, flavour, smoked/unsmoked,
///    and manufacturer brands (a Hovis loaf compares with Hovis in any store).
/// 5. Drop bare numbers, and joining words ("and", "with", …) left at either end.
/// 6. When the words end with an item catalog name, singular or plural, that ending
///    takes the catalog's spelling ("banana" → "bananas", "mangoes" → "mango"), and the
///    words before it stay ("strawberry yogurt", "mango chutney"). Only names count:
///    catalog keywords are search aliases ("cheddar" for Cheese, "juice" for Orange Juice)
///    and would merge different products.
///
/// Never empty for a non-blank name: falls back to the step-3 words, then the raw name.
/// Idempotent, so a stored key can be passed through again.
nonisolated enum ProductName {

    /// Generic, lowercased product key for a raw receipt/list name.
    static func canonical(_ raw: String) -> String {
        let cleaned = words(in: applying(quantities, to: applying(shorthand, to: folded(raw))))
        let product = trimmingJoiners(withoutNoise(cleaned).filter { !isBareNumber($0) })
        if !product.isEmpty { return catalogSpelling(of: product).joined(separator: " ") }
        if !cleaned.isEmpty { return cleaned.joined(separator: " ") }
        return raw.lowercased().split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }

    // MARK: - Word lists

    /// Removed wherever they appear: they say where or how a product is sold, not what it is.
    private static let noise: [[String]] = phrases([
        // Stores
        "tesco", "tescos", "sainsburys", "sainsbury", "js", "asda", "morrisons", "morrison", "waitrose",
        "aldi", "lidl", "co op", "coop", "co operative", "m and s", "marks and spencer", "marks and spencers",
        "marks spencer", "iceland", "ocado", "spar", "booths", "budgens", "costco", "amazon", "whole foods",
        // Own-brand ranges
        "finest", "taste the difference", "ttd", "by sainsburys", "extra special", "essential", "essentials",
        "just essentials", "everyday essentials", "everyday", "value", "smart price", "simply", "basics",
        "savers", "m savers", "the best", "specially selected", "deluxe", "cook", "gastro", "gastropub",
        "collection", "no 1", "irresistible", "duchy", "kirkland",
        // Own-label farm brands printed on fresh food
        "redmere farms", "rosedene farms", "suntrail farms", "willow farms", "boswell farms", "woodside farms",
        "nightingale farms", "creamfields", "stockwell and co", "hearty food co", "natures pick", "cowbelle",
        "ashfield farm", "oaklands", "milbona",
        // Marketing, grading and packaging words
        "perfectly", "ripe", "ripened", "ripe and ready", "ready to eat", "fresh", "freshly", "freshly squeezed",
        "loose", "large", "small", "medium", "jumbo", "giant", "premium", "classic", "original", "traditional",
        "british", "scottish", "imported", "selected", "sweet", "juicy", "crunchy", "smooth", "tasty",
        "delicious", "succulent", "luxury", "pure", "100%", "fairtrade", "fair trade", "seasonal", "class 1",
        "class i", "style", "fillet", "fillets", "punnet", "each", "ea", "approx", "value pack", "multipack",
        "multi pack", "family pack", "twin pack", "big pack", "sharing pack", "sharing bag",
        // Promotions
        "clubcard price", "clubcard", "cc price", "nectar price", "nectar", "price", "price match", "offer",
        "special offer", "promo", "promotion", "multibuy", "meal deal", "reduced to clear", "saving", "savings",
        "save", "discount", "half price", "bogof", "rollback", "was", "now",
    ])

    /// Products whose name contains a noise word.
    private static let keptPhrases = phrases([
        "sweet chilli", "sweet and sour", "sweet pepper", "fresh pasta", "fillet steak", "cook in sauce",
    ])

    private static let joiners: Set<String> = ["and", "or", "with", "in", "of", "the", "by", "a", "for", "per", "at"]

    private static let shorthand = rewrites([
        (#"\bs/s(?= milk\b)"#, "semi skimmed"),
        (#"\bs/skim(?:med)?\b"#, "semi skimmed"),
        (#"\bsemi skim\b"#, "semi skimmed"),
        (#"\bw/s(?= milk\b)"#, "whole"),
        (#"\bsk(?= milk\b)"#, "skimmed"),
        (#"\bchkn"#, "chicken"),
        (#"\bbrst\b"#, "breast"),
        (#"\borg\b"#, "organic"),
        (#"\bf/r(?:ange)?\b"#, "free range"),
        (#"\byoghurt"#, "yogurt"),
    ])

    /// Multi-buys, sizes, pack counts, prices and per-unit rates, in that order.
    private static let quantities = rewrites([
        #"\b(?:any\s+)?\d+\s*for\s*£?\s*\d+(?:\.\d+)?p?\b"#,
        #"\b\d+\s*[x×]\s*\d+(?:\.\d+)?\s*(?:kg|g|ml|cl|l|oz)?\b"#,
        #"\b\d+(?:\.\d+)?\s*(?:kgs?|kilos?|grams?|gms?|gr|g|mg|mcg|ug|µg|iu|ml|cl|ltrs?|litres?|liters?|lt|l|pints?|pts?|oz|lbs?)\b"#,
        #"\b\d+\s*(?:pks?|packs?|pcs?|pieces?|ct|count)\b"#,
        #"\b\d+s\b"#,
        #"\bpack\s+of\s+\d+\b"#,
        #"(?<![\p{L}\p{N}])[x×]\s*\d+\b"#,
        #"\b\d+\s*[x×](?!\S)"#,
        #"-?\s*£\s*-?\d+(?:\.\d{1,2})?"#,
        #"\b\d+(?:\.\d+)?p\b"#,
        #"-?\b\d+\.\d{2}\b"#,
        #"/\s*(?:100g|kg|g|l|ltr|litre|ea|each)\b"#,
        #"\bper\s+(?:100g|kg|g|l|ltr|litre|ea|each)\b"#,
    ].map { (pattern: $0, template: " ") })

    /// In-word punctuation only: apostrophes join ("sainsbury's" → "sainsburys"), "/" stays
    /// between letters or digits, "." between digits and "%" after a digit.
    private static let punctuation = rewrites([
        (#"[’‘`']"#, ""),
        (#"&"#, " and "),
        (#"(?<![0-9])\.|\.(?![0-9])"#, " "),
        (#"(?<![\p{L}\p{N}])/|/(?![\p{L}\p{N}])"#, " "),
        (#"(?<![0-9])%"#, " "),
        (#"[^\p{L}\p{N}./%\s]"#, " "),
    ])

    /// Catalog names as words, grouped by word count.
    private static let catalog: [Int: [[String]]] = Dictionary(
        grouping: EmojiMatchingService.itemNames.map { words(in: folded($0)) }.filter { !$0.isEmpty },
        by: \.count
    )

    /// `keptPhrases` plus the multi-word catalog names that noise removal would change.
    private static let protectedPhrases: [[String]] = (keptPhrases + catalog.values.joined().filter {
        $0.count > 1 && withoutNoise($0, protecting: keptPhrases) != $0
    }).sorted { ($0.count, $0.joined(separator: " ")) > ($1.count, $1.joined(separator: " ")) }

    // MARK: - Steps

    private static func phrases(_ list: [String]) -> [[String]] {
        list.map { $0.split(separator: " ").map(String.init) }.sorted { $0.count > $1.count }
    }

    private static func rewrites(_ rules: [(pattern: String, template: String)]) -> [(NSRegularExpression, String)] {
        rules.compactMap { rule in (try? NSRegularExpression(pattern: rule.pattern)).map { ($0, rule.template) } }
    }

    private static func applying(_ rules: [(NSRegularExpression, String)], to text: String) -> String {
        rules.reduce(text) { text, rule in
            rule.0.stringByReplacingMatches(in: text, range: NSRange(text.startIndex..., in: text), withTemplate: rule.1)
        }
    }

    private static func folded(_ text: String) -> String {
        text.lowercased().folding(options: .diacriticInsensitive, locale: nil)
    }

    private static func words(in text: String) -> [String] {
        applying(punctuation, to: text).split(whereSeparator: \.isWhitespace).map(String.init)
    }

    private static func withoutNoise(_ words: [String]) -> [String] {
        withoutNoise(words, protecting: protectedPhrases)
    }

    private static func withoutNoise(_ words: [String], protecting kept: [[String]]) -> [String] {
        var result: [String] = []
        var index = 0
        while index < words.count {
            let rest = words[index...]
            if let phrase = kept.first(where: { startsWithItem(rest, $0) }) {
                result += rest.prefix(phrase.count)
                index += phrase.count
            } else if let phrase = noise.first(where: { rest.starts(with: $0) }) {
                index += phrase.count
            } else {
                result.append(words[index])
                index += 1
            }
        }
        return result
    }

    private static func isBareNumber(_ word: String) -> Bool {
        word.allSatisfy { $0.isASCII && ($0.isNumber || $0 == ".") }
    }

    private static func trimmingJoiners(_ words: [String]) -> [String] {
        var slice = words[...]
        while let first = slice.first, joiners.contains(first) { slice = slice.dropFirst() }
        while let last = slice.last, joiners.contains(last) { slice = slice.dropLast() }
        return Array(slice)
    }

    /// The longest ending that names a catalog item, respelled as the catalog does.
    private static func catalogSpelling(of words: [String]) -> [String] {
        for length in stride(from: words.count, through: 1, by: -1) {
            let tail = Array(words.suffix(length))
            let names = catalog[length, default: []].filter { startsWithItem(tail[...], $0) }
            if let name = names.first(where: { $0 == tail }) ?? names.first {
                return words.dropLast(length) + name
            }
        }
        return words
    }

    /// Whether `words` starts with `item`, its last word singular or plural.
    private static func startsWithItem(_ words: ArraySlice<String>, _ item: [String]) -> Bool {
        guard let last = item.last, words.count >= item.count else { return false }
        let candidate = words.prefix(item.count)
        return candidate.dropLast().elementsEqual(item.dropLast()) && isInflection(candidate.last ?? "", of: last)
    }

    private static func isInflection(_ a: String, of b: String) -> Bool {
        func isPlural(_ plural: String, of singular: String) -> Bool {
            plural == singular + "s" || plural == singular + "es"
                || (singular.hasSuffix("y") && plural == singular.dropLast() + "ies")
        }
        return a == b || isPlural(a, of: b) || isPlural(b, of: a)
    }
}
