//
//  FeatureCurrencyTests.swift
//  ClearlistTests
//
//  The currency picker: where the chosen code is read from, formatting and
//  symbols following it, and the picker's catalog ordering and search.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct FeatureCurrencyTests {

    private let gb = Locale(identifier: "en_GB")

    /// Runs `body` with throwaway App Group and legacy suites, so the host app's real settings are untouched.
    private func withSuites(_ body: (_ shared: UserDefaults, _ legacy: UserDefaults) -> Void) {
        let names = (0..<2).map { _ in "FeatureCurrencyTests.\(UUID().uuidString)" }
        defer { names.forEach { UserDefaults.standard.removePersistentDomain(forName: $0) } }
        body(UserDefaults(suiteName: names[0])!, UserDefaults(suiteName: names[1])!)
    }

    // MARK: Stored code

    @Test func defaultsToGBPWhenNothingIsStored() {
        withSuites { shared, legacy in
            #expect(CurrencyFormat.currencyCode(shared: shared, legacy: legacy) == "GBP")
            // No App Group container (e.g. missing entitlement) still falls back safely.
            #expect(CurrencyFormat.currencyCode(shared: nil, legacy: legacy) == "GBP")
        }
    }

    @Test func appGroupChoiceWinsOverLegacyValue() {
        withSuites { shared, legacy in
            legacy.set("USD", forKey: CurrencyFormat.defaultsKey)
            shared.set("EUR", forKey: CurrencyFormat.defaultsKey)
            #expect(CurrencyFormat.currencyCode(shared: shared, legacy: legacy) == "EUR")
        }
    }

    @Test func legacyValueIsUsedUntilAChoiceIsMade() {
        withSuites { shared, legacy in
            legacy.set("USD", forKey: CurrencyFormat.defaultsKey)
            #expect(CurrencyFormat.currencyCode(shared: shared, legacy: legacy) == "USD")
            #expect(CurrencyFormat.currencyCode(shared: nil, legacy: legacy) == "USD")
            shared.set("", forKey: CurrencyFormat.defaultsKey)
            #expect(CurrencyFormat.currencyCode(shared: shared, legacy: legacy) == "USD")
        }
    }

    @Test func choosingEuroFormatsAmountsInEuros() {
        withSuites { shared, legacy in
            shared.set("EUR", forKey: CurrencyFormat.defaultsKey)
            let code = CurrencyFormat.currencyCode(shared: shared, legacy: legacy)
            let text = CurrencyFormat.string(1.5, fractionDigits: 2, code: code)
            #expect(text.contains("€"))
            #expect(!text.contains("£"))
            #expect(text.contains("1.50") || text.contains("1,50"))
        }
    }

    @Test func symbolLookupFollowsACodeChangeImmediately() {
        #expect(CurrencyFormat.symbol(for: "GBP", locale: gb) == "£")
        #expect(CurrencyFormat.symbol(for: "EUR", locale: gb) == "€")
        #expect(CurrencyFormat.symbol(for: "GBP", locale: gb) == "£")
        // The cache is keyed on locale too.
        #expect(CurrencyFormat.symbol(for: "USD", locale: Locale(identifier: "en_US")) == "$")
        #expect(CurrencyFormat.symbol(for: "USD", locale: gb) == "US$")
    }

    // MARK: Picker catalog

    @Test func commonCurrenciesComeFirstThenEveryOtherByName() {
        let (common, others) = CurrencyCatalog.entries(locale: gb)
        #expect(common.map(\.code) == CurrencyCatalog.commonCodes)
        #expect(common.first?.name == "British Pound")
        #expect(common[1] == CurrencyCatalog.Entry(code: "EUR", name: "Euro"))

        let otherCodes = Set(others.map(\.code))
        #expect(otherCodes.count == others.count)
        #expect(otherCodes.isDisjoint(with: CurrencyCatalog.commonCodes))
        #expect(otherCodes.union(CurrencyCatalog.commonCodes) == Set(Locale.commonISOCurrencyCodes + CurrencyCatalog.commonCodes))
        #expect(otherCodes.contains("MXN"))
        #expect(zip(others, others.dropFirst()).allSatisfy {
            $0.name.localizedStandardCompare($1.name) != .orderedDescending
        })
    }

    @Test func searchMatchesNameOrCodeIgnoringCase() {
        let (common, others) = CurrencyCatalog.entries(locale: gb)
        let all = common + others

        let euro = CurrencyCatalog.matching("euro", in: all)
        #expect(euro.map(\.code).contains("EUR"))
        #expect(euro.allSatisfy { $0.name.localizedStandardContains("euro") })

        #expect(CurrencyCatalog.matching("jpy", in: all).map(\.code) == ["JPY"])
        #expect(CurrencyCatalog.matching("  ", in: all) == all)
        #expect(CurrencyCatalog.matching("zzzz", in: all).isEmpty)
    }

    @Test func settingsSummaryShowsSymbolAndCode() {
        #expect(CurrencyCatalog.summary(for: "GBP", locale: gb) == "£ GBP")
        #expect(CurrencyCatalog.summary(for: "EUR", locale: gb) == "€ EUR")
        // A currency whose symbol is its code is not shown twice.
        #expect(CurrencyCatalog.summary(for: "CHF", locale: gb) == "CHF")
    }
}
