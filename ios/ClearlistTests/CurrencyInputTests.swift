import Foundation
import Testing
@testable import Clearlist

struct CurrencyInputTests {
    @Test func decimalCommaDoesNotBecomeHundreds() {
        #expect(CurrencyFormat.parseInput("1,50", locale: Locale(identifier: "de_DE")) == 1.5)
        #expect(CurrencyFormat.parseInput(" 80,25 ", locale: Locale(identifier: "fr_FR")) == 80.25)
    }

    @Test func plainDecimalStillWorksForExistingDrafts() {
        #expect(CurrencyFormat.parseInput("1.50", locale: Locale(identifier: "de_DE")) == 1.5)
        #expect(CurrencyFormat.parseInput("-2.50", locale: Locale(identifier: "en_GB")) == -2.5)
    }

    @Test func invalidOrAmbiguousMoneyIsRejected() {
        for text in ["", "NaN", "inf", "1e309", "12oops", "1.2.3", "1,234", "1,234.50"] {
            #expect(CurrencyFormat.parseInput(text, locale: Locale(identifier: "en_GB")) == nil)
        }
    }
}
