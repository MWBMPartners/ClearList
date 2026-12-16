//
//  UtilitiesCurrency.swift
//  Clearlist
//
//  Centralised, locale-aware currency formatting.
//
//  Replaces the ~50 scattered `"£\(String(format: "%.2f", x))"` interpolations
//  that hardcoded the £ symbol and ignored the user's locale (decimal/grouping
//  separators, symbol placement). Uses the modern `.formatted(.currency(code:))`
//  format style, which derives the symbol from the currency code and the number
//  formatting from the current locale.
//
//  The currency code comes from the Settings picker, stored in the App Group
//  suite so the widget, Live Activity and intents follow it. It defaults to
//  GBP (the app's home currency, so existing UK output — "£1.50" — is unchanged).
//

import Foundation

enum CurrencyFormat {

    /// Decimal-pad input has no grouping separators. Accept the user's decimal
    /// separator and plain dot decimals from existing drafts without silently
    /// removing punctuation or accepting a numeric prefix of invalid text.
    static func parseInput(_ text: String, locale: Locale = .current) -> Double? {
        var input = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let separator = locale.decimalSeparator ?? "."
        if separator != ".", input.contains(separator) {
            guard !input.contains(".") else { return nil }
            input = input.replacingOccurrences(of: separator, with: ".")
        }
        guard !input.isEmpty,
              input.allSatisfy({ "0123456789.+-".contains($0) }),
              let value = Double(input), minorUnits(value) != nil else { return nil }
        return value
    }

    /// Use a checked conversion for both user input and old/synced prices.
    /// Int64(exactly:) also rejects nonfinite and out-of-range rounded values.
    fileprivate static func minorUnits(_ value: Double) -> Int64? {
        guard value.isFinite else { return nil }
        return Int64(exactly: (value * 100).rounded())
    }

    nonisolated static let defaultsKey = "clearlist.currencyCode"

    /// Where the chosen code is stored; shared with the widget, Live Activity and intents. UserDefaults is
    /// thread-safe but not marked Sendable, hence `unsafe`.
    nonisolated(unsafe) static let sharedDefaults = UserDefaults(suiteName: AppGroup.identifier)

    /// The active ISO 4217 currency code.
    nonisolated static var currencyCode: String { currencyCode(shared: sharedDefaults, legacy: .standard) }

    /// The App Group choice, else a value stored in `legacy` before the picker existed, else GBP.
    nonisolated static func currencyCode(shared: UserDefaults?, legacy: UserDefaults) -> String {
        for defaults in [shared, legacy] {
            if let code = defaults?.string(forKey: defaultsKey), !code.isEmpty { return code }
        }
        return "GBP"
    }

    /// The bare symbol for the active currency ("£", "€", "US$"), for input
    /// field prefixes.
    static var symbol: String { symbol(for: currencyCode, locale: .current) }

    /// Symbols and minor-unit digits already looked up: building a NumberFormatter per
    /// render is costly, and the answers only change with the code (or the locale).
    /// Locked, because the widget and intents call this off the main actor.
    private static let symbols = LookupCache<String>()
    private static let digits = LookupCache<Int>()

    static func symbol(for code: String, locale: Locale) -> String {
        symbols.value(for: "\(code)|\(locale.identifier)") {
            let formatter = NumberFormatter()
            formatter.numberStyle = .currency
            formatter.locale = locale
            formatter.currencyCode = code
            return formatter.currencySymbol ?? code
        }
    }

    /// The currency's standard number of minor-unit digits (GBP 2, JPY 0, BHD 3).
    static func fractionDigits(for code: String) -> Int {
        digits.value(for: code) {
            let formatter = NumberFormatter()
            formatter.numberStyle = .currency
            formatter.locale = Locale(identifier: "en_US_POSIX")
            formatter.currencyCode = code
            return min(max(formatter.maximumFractionDigits, 0), 4)
        }
    }

    /// SF Symbol for budget affordances that matches the active currency.
    static var symbolName: String {
        switch currencyCode {
        case "GBP": "sterlingsign.circle"
        case "EUR": "eurosign.circle"
        case "JPY", "CNY": "yensign.circle"
        case "INR": "indianrupeesign.circle"
        case "USD", "CAD", "AUD", "NZD": "dollarsign.circle"
        default: "banknote"
        }
    }

    /// Formats `value` as currency with a fixed number of fraction digits,
    /// using the active currency code and the current locale (or `locale`).
    nonisolated static func string(_ value: Double, fractionDigits: Int, code: String = currencyCode,
                                   locale: Locale = .autoupdatingCurrent) -> String {
        value.formatted(
            .currency(code: code).precision(.fractionLength(fractionDigits)).locale(locale)
        )
    }
}

/// Integer amounts in a currency's minor unit (pence, cents, yen), as link
/// previews carry prices. The digits come from ISO 4217's table, the same on
/// iOS, Android and the server, not CLDR's (`CurrencyFormat.fractionDigits`):
/// ISO gives IQD 3 where CLDR gives 0, for example.
enum MinorUnits {
    nonisolated private static let none: Set<String> = ["BIF", "CLP", "DJF", "GNF", "ISK", "JPY", "KMF", "KRW", "PYG",
                                                        "RWF", "UGX", "UYI", "VND", "VUV", "XAF", "XOF", "XPF"]
    nonisolated private static let three: Set<String> = ["BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND"]
    nonisolated private static let four: Set<String> = ["CLF", "UYW"]

    /// The ISO 4217 exponent: the number of minor-unit digits (GBP 2, JPY 0, KWD 3, CLF 4).
    /// Pure, so the nonisolated maths (`FxMath`, `PaymentLinks`) can call it from any context.
    nonisolated static func exponent(_ code: String) -> Int {
        let code = code.uppercased()
        if none.contains(code) { return 0 }
        if three.contains(code) { return 3 }
        if four.contains(code) { return 4 }
        return 2
    }

    /// `minor` minor units of `code` as currency text in `locale`, with the
    /// code's ISO digits ("£239.00", "¥1,500", "KWD 1.234").
    nonisolated static func text(_ minor: Int64, code: String, locale: Locale = .current) -> String {
        let digits = exponent(code)
        let value = Double(minor) / pow(10, Double(digits))
        return CurrencyFormat.string(value, fractionDigits: digits, code: code, locale: locale)
    }
}

/// A small lookup cache safe to use from any thread.
nonisolated final class LookupCache<Value: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var values: [String: Value] = [:]

    /// The cached value for `key`, computing and storing it on first use.
    func value(for key: String, compute: () -> Value) -> Value {
        lock.lock()
        if let cached = values[key] {
            lock.unlock()
            return cached
        }
        lock.unlock()
        let computed = compute()
        lock.lock()
        // Keys (locales, codes, list colours) are few, but never let a long session grow it unbounded.
        if values.count > 256 { values.removeAll() }
        values[key] = computed
        lock.unlock()
        return computed
    }
}

extension Sequence where Element == Double {
    /// Sums rounded minor units without overflowing an integer accumulator.
    /// Ignore malformed or unrepresentable legacy/synced prices so one bad
    /// value cannot crash every attempt to open its list. Valid refunds remain
    /// signed, and each amount keeps the existing nearest-cent rounding rule.
    var moneySum: Double {
        let cents = reduce(Decimal.zero) { total, value in
            guard let units = CurrencyFormat.minorUnits(value) else { return total }
            return total + Decimal(units)
        }
        return NSDecimalNumber(decimal: cents / 100).doubleValue
    }
}

extension Double {
    /// Localised currency string with the currency's usual decimals, e.g. "£1.50", "¥150".
    var asCurrency: String {
        let code = CurrencyFormat.currencyCode
        return CurrencyFormat.string(self, fractionDigits: CurrencyFormat.fractionDigits(for: code), code: code)
    }

    /// Localised currency string with no decimal places, e.g. "£42".
    var asCurrencyWhole: String { CurrencyFormat.string(self, fractionDigits: 0) }
}
