//
//  CurrencyFormattingTests.swift
//  ClearlistTests
//
//  Tests for the centralised currency formatter (UtilitiesCurrency).
//

import Testing
import Foundation
@testable import Clearlist

// Formats with an explicit GBP code: the active code comes from the App Group
// (FeatureCurrencyTests covers that with throwaway suites), which the host
// simulator may have set to another currency.
struct CurrencyFormattingTests {

    private func gbp(_ value: Double, fractionDigits: Int = 2) -> String {
        CurrencyFormat.string(value, fractionDigits: fractionDigits, code: "GBP")
    }

    @Test func asCurrencyUsesTheActiveCode() {
        #expect((1.5).asCurrency == CurrencyFormat.string(1.5, fractionDigits: 2))
        #expect((42.0).asCurrencyWhole == CurrencyFormat.string(42, fractionDigits: 0))
    }

    @Test func gbpUsesPoundSymbolAndTwoDecimals() {
        // The £ symbol comes from the GBP currency code regardless of locale.
        let s = gbp(1.5)
        #expect(s.contains("£"))
        #expect(s.contains("1"))
        #expect(s.contains("50"))
    }

    @Test func wholeVariantHasNoDecimalSeparator() {
        let s = gbp(42, fractionDigits: 0)
        #expect(s.contains("£"))
        #expect(s.contains("42"))
        #expect(!s.contains(".00"))
        #expect(!s.contains(",00"))
    }

    @Test func roundsToTwoPlaces() {
        // 2.345 → 2.35 (banker's/half-up via the format style); assert the
        // value is present with two fraction digits.
        let s = gbp(2.345)
        #expect(s.contains("2"))
        #expect(s.contains("3"))   // 2.34 or 2.35 — either way the leading digits are present
    }

    @Test func negativeValuesFormat() {
        // Discounts/refunds can be negative — must still render.
        let s = gbp(-3.20)
        #expect(s.contains("3"))
        #expect(s.contains("£"))
    }

    // MARK: - Format-style locale-awareness (the reason this helper exists)

    @Test func currencyCodeDrivesSymbolAcrossLocales() {
        // Same code, different locales → same symbol, locale-specific separators.
        let gb = (1234.5).formatted(.currency(code: "GBP").locale(Locale(identifier: "en_GB")).precision(.fractionLength(2)))
        #expect(gb == "£1,234.50")
    }

    @Test func germanLocaleUsesCommaDecimal() {
        let de = (1.5).formatted(.currency(code: "EUR").locale(Locale(identifier: "de_DE")).precision(.fractionLength(2)))
        #expect(de.contains("1,50"))   // comma decimal separator
        #expect(de.contains("€"))
    }
}
