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

    static let defaultsKey = "clearlist.currencyCode"

    /// Where the chosen code is stored; shared with the widget, Live Activity and intents.
    static let sharedDefaults = UserDefaults(suiteName: AppGroup.identifier)

    /// The active ISO 4217 currency code.
    static var currencyCode: String { currencyCode(shared: sharedDefaults, legacy: .standard) }

    /// The App Group choice, else a value stored in `legacy` before the picker existed, else GBP.
    static func currencyCode(shared: UserDefaults?, legacy: UserDefaults) -> String {
        for defaults in [shared, legacy] {
            if let code = defaults?.string(forKey: defaultsKey), !code.isEmpty { return code }
        }
        return "GBP"
    }

    /// The bare symbol for the active currency ("£", "€", "US$"), for input
    /// field prefixes.
    static var symbol: String { symbol(for: currencyCode, locale: .current) }

    /// The last symbol looked up: building a NumberFormatter per render is costly,
    /// and the answer only changes with the currency code or the locale.
    private static var lastSymbol: (code: String, locale: String, symbol: String)?

    static func symbol(for code: String, locale: Locale) -> String {
        if let last = lastSymbol, last.code == code, last.locale == locale.identifier { return last.symbol }
        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.locale = locale
        formatter.currencyCode = code
        let symbol = formatter.currencySymbol ?? code
        lastSymbol = (code, locale.identifier, symbol)
        return symbol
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
    /// using the active currency code and the current locale.
    static func string(_ value: Double, fractionDigits: Int, code: String = currencyCode) -> String {
        value.formatted(
            .currency(code: code).precision(.fractionLength(fractionDigits))
        )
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
    /// Rounded to the nearest minor unit (penny/cent).
    var roundedToCents: Double { (self * 100).rounded() / 100 }

    /// Localised currency string with 2 decimal places, e.g. "£1.50".
    var asCurrency: String { CurrencyFormat.string(self, fractionDigits: 2) }

    /// Localised currency string with no decimal places, e.g. "£42".
    var asCurrencyWhole: String { CurrencyFormat.string(self, fractionDigits: 0) }
}
