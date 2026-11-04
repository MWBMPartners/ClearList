// Prints what iOS's OCR scan makes of the lines `ScannedListLinesTest` and `SwiftCharacterTest` pin, with iOS's own
// code (ios/Clearlist/ViewsOCRScanSheet.swift:247-291, less the SwiftData emoji lookup) and Swift's String and
// Character, so the Kotlin port's answers are Swift's rather than guesses:
//
//     swift tools/print_ios_ocr_lines.swift            the lines and characters
//     swift tools/print_ios_ocr_lines.swift --numeric  the scalars outside Nd, Nl and No that `isNumber` counts
//                                                      (SwiftText's NUMERIC_LETTERS)
//
// Non-ASCII scalars print as \u{…}. Swift's String compares by canonical equivalence and its Character is a grapheme
// cluster: the port follows both.
import Foundation

if CommandLine.arguments.contains("--numeric") {
    var numeric: [String] = []
    for value in UInt32(0)...UInt32(0x10FFFF) {
        guard let scalar = Unicode.Scalar(value), scalar.properties.numericType != nil else { continue }
        switch scalar.properties.generalCategory {
        case .decimalNumber, .letterNumber, .otherNumber: continue
        default: numeric.append(String(format: "0x%X", value))
        }
    }
    print(numeric.count, numeric.joined(separator: ", "))
    exit(0)
}

func parseItems(from lines: [String]) -> [String] {
    var seen   = Set<String>()
    var result = [String]()
    for raw in lines {
        let cleaned = cleanLine(raw)
        // Length gate: skip very short or very long strings
        guard cleaned.count >= 2, cleaned.count <= 80 else { continue }
        // Skip short all-caps lines (likely section headers: "PRODUCE", "DAIRY")
        let letters = cleaned.filter(\.isLetter)
        if letters.count > 1,
           cleaned == cleaned.uppercased(),
           cleaned.count <= 20 { continue }
        // Deduplicate
        let key = cleaned.lowercased()
        guard !seen.contains(key) else { continue }
        seen.insert(key)
        result.append(cleaned)
    }
    return result
}

func cleanLine(_ raw: String) -> String {
    var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !s.isEmpty else { return s }

    // Strip leading bullet / dash characters
    let bullets: Set<Character> = ["-", "•", "–", "—", "*", "✓", "☑", "☐", "□", "✗", "·", "◦", "▪"]
    if let first = s.first, bullets.contains(first) {
        s = String(s.dropFirst()).trimmingCharacters(in: .whitespaces)
    } else if let first = s.first, first.isNumber {
        // Strip "1. ", "2) ", "3: " style numbering
        let afterDigits = s.drop(while: { $0.isNumber })
        if let next = afterDigits.first, ".):" .contains(next) {
            s = String(afterDigits.dropFirst()).trimmingCharacters(in: .whitespaces)
        }
    }

    guard !s.isEmpty else { return s }
    return s.prefix(1).uppercased() + s.dropFirst()
}

func show(_ s: String) -> String {
    s.unicodeScalars.map { $0.value < 0x20 || $0.value > 0x7E ? String(format: "\\u{%X}", $0.value) : String($0) }.joined()
}

let lines: [[String]] = [
    ["- milk", "Bread", "bread", "zzqx"],
    ["1. eggs", "2) flour", "3: sugar", "• butter", "✓ jam", "PRODUCE", "a", "  ", String(repeating: "x", count: 81),
     "10 apples", "SALT & PEPPER GRINDER SET"],
    ["SHOPPING LIST", "- milk", "• Bread", "2) free range eggs", "Bananas", "bread", "Greek yoghurt", "x", "Olive oil"],
    ["\u{85}milk\u{85}", "\u{1C}milk", "\u{A0}tea\u{A0}", "\u{2003}- coffee"],
    ["-\nmilk", "•\u{2028}tea", "-\u{A0}cocoa", "-\u{85}x", "1.\u{85}bc"],
    ["*\u{FE0F}\u{20E3} keycap", "-\u{301}x milk", "1\u{FE0F}\u{20E3} lemons", "\u{387} oats"],
    ["½) eggs", "①. bread", "Ⅻ: rice", "٣. lentils", "五. tofu", "²) flour", "3\u{301}. jam", "3.\u{301} ham"],
    ["ab", "AB", "A1", "ÉCLAIR", "ÉCLAIRS AND MORE PASTRY", "\u{1D400}\u{1D401}", "ⅫⅫ", "ǅungla", "12"],
    ["Café", "Cafe\u{301}", "CAFE\u{301} AU LAIT SPECIAL OFFERS", "straße", "STRASSE"],
    ["ǆem", "ßeer", "ﬁsh", "ŉx", "ǰam", "e\u{301}clair", "🍎 apples", "👨‍👩‍👧 snacks"],
    ["1.", "-", "• ", "2)", "-x", "  1. ab  ", "\u{1C}"],
    ["MILK", "Milk", "milk", "İstanbul simit", "istanbul simit"],
    ["ΟΔΟΣ τεστ", "οδοσ τεστ", "οδος τεστ", "Σ σ", "ΣΣ x"],
    ["🍎🍌", String(repeating: "e\u{301}", count: 80), String(repeating: "e\u{301}", count: 81)],
]
for group in lines { print(parseItems(from: group).map(show)) }

let characters: [Character] = ["7", "٣", "๒", "Ⅻ", "½", "⅚", "①", "²", "㊈", "五", "〇", "萬", "\u{12038}", "3\u{301}",
                               "1\u{FE0F}\u{20E3}", "a", "É", "e\u{301}", "ǅ", "日", "ڈ", "ᚨ", "\u{1D400}", "-", ".", " ",
                               "\u{301}", "🍎"]
for character in characters {
    print(show(String(character)), "isNumber", character.isNumber, "isLetter", character.isLetter)
}
for text in ["ΟΔΟΣ τεστ", "İstanbul", "MILK & Eggs"] { print(show(text), "lowercased", show(text.lowercased())) }
for text in ["ßeer", "ﬁsh", "ŉ", "ǰ", "ǅ", "🍎 apples"] { print(show(text), "uppercased", show(text.uppercased())) }
for (a, b) in [("Café", "Cafe\u{301}"), ("\u{387}", "\u{B7}"), ("ﬁ", "fi"), ("Milk", "milk")] {
    print(show(a), "==", show(b), a == b)
}
