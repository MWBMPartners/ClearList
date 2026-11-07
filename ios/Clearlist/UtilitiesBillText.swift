//
//  UtilitiesBillText.swift
//  Clearlist
//
//  Bill text that isn't a translated string (holiday plan M7): how much of a
//  line someone had, as a fraction ("½", "1⅔", "1/7"). Pure, and the same on
//  Android (`BillText.kt`); docs/plans/designs/M7-bills.md §2.6.
//

import Foundation

nonisolated enum BillText {
    /// The single-character fractions, keyed by reduced numerator and denominator.
    private static let glyphs: [Int64: [Int64: String]] = [
        2: [1: "½"],
        3: [1: "⅓", 2: "⅔"],
        4: [1: "¼", 3: "¾"],
        5: [1: "⅕", 2: "⅖", 3: "⅗", 4: "⅘"],
        6: [1: "⅙", 5: "⅚"],
        8: [1: "⅛", 3: "⅜", 5: "⅝", 7: "⅞"],
    ]

    /// `parts` as units of a line: "1", "½", "1½", "1/7", else the decimal to 2 places
    /// ("0.06"), rounded half up, with `locale`'s decimal mark and ASCII digits like the whole
    /// numbers beside it. Negative parts read as 0.
    static func units(_ parts: Int64, locale: Locale = .current) -> String {
        let unit = BillMath.partsPerUnit
        let parts = max(0, parts)
        let whole = parts / unit
        let rest = parts % unit
        guard rest > 0 else { return "\(whole)" }
        let divisor = gcd(rest, unit)
        let (numerator, denominator) = (rest / divisor, unit / divisor)
        if let glyph = glyphs[denominator]?[numerator] { return (whole > 0 ? "\(whole)" : "") + glyph }
        if denominator <= 16 { return (whole > 0 ? "\(whole) " : "") + "\(numerator)/\(denominator)" }
        let hundredths = (parts * 200 + unit) / (2 * unit)
        let cents = hundredths % 100
        return "\(hundredths / 100)\(locale.decimalSeparator ?? ".")\(cents < 10 ? "0" : "")\(cents)"
    }

    private static func gcd(_ a: Int64, _ b: Int64) -> Int64 { b == 0 ? a : gcd(b, a % b) }
}
