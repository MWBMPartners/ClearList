import Foundation
import Testing
@testable import Clearlist

struct NumericCrashSafetyTests {
    @Test func malformedStoredMoneyDoesNotPreventListTotals() {
        let invalid = [Double.nan, .infinity, -.infinity,
                       .greatestFiniteMagnitude, -.greatestFiniteMagnitude, 1e17, -1e17]
        #expect((invalid + [1.25, 2.50, -0.25]).moneySum == 3.50)
        #expect(invalid.moneySum == 0)
    }

    @Test func centConversionRejectsRoundedIntegerUpperBoundary() {
        // Double(Int64.max) rounds up to 2^63; a normal Int conversion traps.
        let boundary = Double(Int64.max) / 100
        #expect([boundary, 1.25].moneySum == 1.25)
        #expect(CurrencyFormat.parseInput("92233720368547760", locale: Locale(identifier: "en_GB")) == nil)
    }

    @Test func largeValidTotalsAndRefundsDoNotOverflow() {
        let amount = 50_000_000_000_000_000.0
        #expect([amount, amount].moneySum == 100_000_000_000_000_000)
        // The intermediate total exceeds Int64 cents, but the refund must
        // still cancel it exactly rather than losing value to saturation.
        #expect([amount, amount, -amount, -amount, 0.01].moneySum == 0.01)
        #expect([0.125, -0.125, 0.125].moneySum == 0.13)
    }

    @Test func pastedOutOfRangePricesAreRejected() {
        let locale = Locale(identifier: "en_GB")
        for input in ["100000000000000000", "-100000000000000000", String(repeating: "9", count: 300)] {
            #expect(CurrencyFormat.parseInput(input, locale: locale) == nil)
        }
        #expect(CurrencyFormat.parseInput("1999.95", locale: locale) == 1999.95)
        #expect(CurrencyFormat.parseInput("-12.50", locale: locale) == -12.50)
    }

    @Test func avatarIndexHandlesEveryIntegerSignIncludingMinimum() {
        let count = Collaborator.avatarPalette.count
        for hash in [Int.min, Int.min + 1, -7, -1, 0, 1, 7, Int.max] {
            let index = Collaborator.avatarPaletteIndex(forHash: hash)
            #expect((0..<count).contains(index))
            #expect(index == Int(hash.magnitude % UInt(count)))
        }
        #expect(Collaborator.avatarPaletteIndex(forHash: -3) == 3)
    }
}
