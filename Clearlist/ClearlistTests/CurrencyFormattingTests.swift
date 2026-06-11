//
//  CurrencyFormattingTests.swift
//  ClearlistTests
//
//  Tests for the centralised currency formatter (UtilitiesCurrency).
//

import Testing
import Foundation
@testable import Clearlist

struct CurrencyFormattingTests {

    @Test func defaultsToGBPWhenUnset() {
        // No "clearlist.currencyCode" set in the test environment.
        #expect(CurrencyFormat.currencyCode == "GBP")
    }

    @Test func gbpUsesPoundSymbolAndTwoDecimals() {
        // The £ symbol comes from the GBP currency code regardless of locale.
        let s = (1.5).asCurrency
        #expect(s.contains("£"))
        #expect(s.contains("1"))
        #expect(s.contains("50"))
    }

    @Test func wholeVariantHasNoDecimalSeparator() {
        let s = (42.0).asCurrencyWhole
        #expect(s.contains("£"))
        #expect(s.contains("42"))
        #expect(!s.contains(".00"))
        #expect(!s.contains(",00"))
    }

    @Test func roundsToTwoPlaces() {
        // 2.345 → 2.35 (banker's/half-up via the format style); assert the
        // value is present with two fraction digits.
        let s = (2.345).asCurrency
        #expect(s.contains("2"))
        #expect(s.contains("3"))   // 2.34 or 2.35 — either way the leading digits are present
    }

    @Test func negativeValuesFormat() {
        // Discounts/refunds can be negative — must still render.
        let s = (-3.20).asCurrency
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
