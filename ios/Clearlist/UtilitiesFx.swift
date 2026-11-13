//
//  UtilitiesFx.swift
//  Clearlist
//
//  Exchange rates for display (holiday plan M8, docs/plans/designs/M8-balances.md §2.5): the ECB's daily
//  reference rates from the `fx` function as integer micro-units per euro, and conversion between
//  currencies' minor units with integer half-away-from-zero rounding, so both platforms show the same
//  pennies. Pure, and the same on Android (`Fx.kt`, `BigInteger` where this uses `Int128`).
//

import Foundation

/// One day's rates: micro-units of each currency per euro ("0.83595" → 835,950).
nonisolated struct FxTable: Hashable, Sendable {
    /// The rates' day, "yyyy-MM-dd".
    var date: String
    /// Micro-units per euro, by ISO 4217 code; `EUR` is always 1,000,000.
    var micros: [String: Int64]

    /// A table from the `fx` reply's `date` and `rates` (decimal strings). Malformed entries are dropped;
    /// nil when the date isn't a real "yyyy-MM-dd" day, or no rate other than the euro's is left.
    static func parse(date: String?, rates: [String: String]?) -> FxTable? {
        guard let date, BillDraft.validDate(date) != nil, let rates else { return nil }
        var micros: [String: Int64] = [:]
        for (code, rate) in rates where code != "EUR" && isCode(code) {
            if let value = Self.micros(rate) { micros[code] = value }
        }
        guard !micros.isEmpty else { return nil }
        micros["EUR"] = 1_000_000
        return FxTable(date: date, micros: micros)
    }

    /// `parse(date:rates:)` over a JSON object with "date" and "rates" (the reply, or the disk cache).
    static func parse(json: Data) -> FxTable? {
        guard let object = (try? JSONSerialization.jsonObject(with: json)) as? [String: Any],
              let rates = object["rates"] as? [String: Any] else { return nil }
        return parse(date: object["date"] as? String, rates: rates.compactMapValues { $0 as? String })
    }

    /// A rate string as micro-units: `^[0-9]{1,9}(\.[0-9]{1,6})?$`, checked character by character, and > 0;
    /// whole × 10⁶ + the decimals padded to 6 ("20225.76" → 20,225,760,000).
    static func micros(_ rate: String) -> Int64? {
        let pieces = rate.split(separator: ".", maxSplits: 1, omittingEmptySubsequences: false)
        let whole = pieces[0]
        let fraction = pieces.count == 2 ? pieces[1] : nil
        guard (1...9).contains(whole.count), whole.allSatisfy(isDigit) else { return nil }
        if let fraction { guard (1...6).contains(fraction.count), fraction.allSatisfy(isDigit) else { return nil } }
        var value: Int64 = 0
        for digit in whole { value = value * 10 + Int64(digit.asciiValue! - 48) }
        var decimals: Int64 = 0
        let digits = Array(fraction ?? "")
        for index in 0..<6 { decimals = decimals * 10 + (index < digits.count ? Int64(digits[index].asciiValue! - 48) : 0) }
        let micros = value * 1_000_000 + decimals
        return micros > 0 ? micros : nil
    }

    /// Whether `code` has a rate.
    func has(_ code: String) -> Bool { micros[code] != nil }

    private static func isDigit(_ character: Character) -> Bool { character.isASCII && character.isNumber }

    private static func isCode(_ code: String) -> Bool {
        code.utf8.count == 3 && code.utf8.allSatisfy { (65...90).contains($0) }
    }
}

/// Converted amounts and the total of them (§2.5, D10).
nonisolated struct FxTotal: Hashable, Sendable {
    /// Σ of `converted`; nil when the home currency itself has no rate (nothing converts).
    var total: Int64?
    /// The currencies left out for want of a rate, ascending (`[home]` when home has none).
    var missing: [String]
    /// Each currency's amount in the home currency, rounded on its own.
    var converted: [String: Int64]
}

nonisolated enum FxMath {
    /// `minor` of `from` in `to`'s minor units: m × micros[to] × 10^exp(to) ÷ (micros[from] × 10^exp(from)),
    /// rounded half away from zero, in 128 bits. Nil when a rate is missing or the result doesn't fit Int64.
    static func convert(_ minor: Int64, from: String, to: String, table: FxTable) -> Int64? {
        if from == to { return minor }
        guard let rateFrom = table.micros[from], let rateTo = table.micros[to] else { return nil }
        let numerator = Int128(minor).magnitude * UInt128(rateTo) * power(MinorUnits.exponent(to))
        let denominator = UInt128(rateFrom) * power(MinorUnits.exponent(from))
        var (quotient, remainder) = numerator.quotientAndRemainder(dividingBy: denominator)
        if remainder * 2 >= denominator { quotient += 1 }
        guard quotient <= UInt128(Int64.max) else { return nil }
        return minor < 0 ? -Int64(quotient) : Int64(quotient)
    }

    /// Each currency's amount converted to `home` and rounded on its own, then summed, so the figures shown
    /// beside each currency add up to the total shown. Currencies without a rate are left out and listed.
    static func total(_ amounts: [String: Int64], to home: String, table: FxTable) -> FxTotal {
        guard table.has(home) else { return FxTotal(total: nil, missing: [home], converted: [:]) }
        var converted: [String: Int64] = [:]
        var missing: [String] = []
        var total: Int64? = 0
        for (code, amount) in amounts {
            guard let value = convert(amount, from: code, to: home, table: table) else {
                missing.append(code)
                continue
            }
            converted[code] = value
            // A sum past Int64 (never from real balances) shows no total rather than a wrong one.
            total = total.flatMap { sum in
                let (added, overflow) = sum.addingReportingOverflow(value)
                return overflow ? nil : added
            }
        }
        return FxTotal(total: total, missing: missing.sorted(), converted: converted)
    }

    private static func power(_ exponent: Int) -> UInt128 {
        (0..<max(0, exponent)).reduce(UInt128(1)) { value, _ in value * 10 }
    }
}
