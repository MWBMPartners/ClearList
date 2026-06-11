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
//  The currency code defaults to GBP (the app's home currency, so existing UK
//  output — "£1.50" — is unchanged) and reads from `clearlist.currencyCode`,
//  ready for a future Settings picker / the synced `clearlist_profiles.currency`.
//

import Foundation

enum CurrencyFormat {

    static let defaultsKey = "clearlist.currencyCode"

    /// The active ISO 4217 currency code. Defaults to GBP when unset/empty.
    static var currencyCode: String {
        let stored = UserDefaults.standard.string(forKey: defaultsKey)
        return (stored?.isEmpty == false) ? stored! : "GBP"
    }

    /// Formats `value` as currency with a fixed number of fraction digits,
    /// using the active currency code and the current locale.
    static func string(_ value: Double, fractionDigits: Int) -> String {
        value.formatted(
            .currency(code: currencyCode).precision(.fractionLength(fractionDigits))
        )
    }
}

extension Double {
    /// Localised currency string with 2 decimal places, e.g. "£1.50".
    var asCurrency: String { CurrencyFormat.string(self, fractionDigits: 2) }

    /// Localised currency string with no decimal places, e.g. "£42".
    var asCurrencyWhole: String { CurrencyFormat.string(self, fractionDigits: 0) }
}
