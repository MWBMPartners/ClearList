//
//  FxTests.swift
//  ClearlistTests
//
//  Exchange rates (holiday plan M8, docs/plans/designs/M8-balances.md §2.5, §11.2): the rates as
//  micro-units, conversion with integer half-away-from-zero rounding, and totals that add up to the
//  figures shown, from BalanceVectors.json's `fx` (the ECB's rates of 12 November 2026).
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct FxTests {
    private let file = BalanceVectors.shared

    @Test func sharedVectorsConvertExactly() {
        let table = file.table
        #expect(table.date == "2026-11-12")
        #expect(table.micros.count == file.fx.rates.count + 1)
        #expect(table.micros["EUR"] == 1_000_000)
        for vector in file.fx.conversions {
            #expect(FxMath.convert(vector.amount, from: vector.from, to: vector.to, table: table) == vector.result,
                    "\(vector.amount) \(vector.from) → \(vector.to)")
        }
        // £10,000,000.00 → IDR needs 128 bits on the way: 10⁹ × 20,225,760,000 > Int64.max.
        let (_, overflow) = Int64(1_000_000_000).multipliedReportingOverflow(by: table.micros["IDR"] ?? 0)
        #expect(overflow)
    }

    @Test func ratesParseToMicros() throws {
        #expect(FxTable.micros("0.83595") == 835_950)
        #expect(FxTable.micros("20225.76") == 20_225_760_000)
        #expect(FxTable.micros("1") == 1_000_000)
        #expect(FxTable.micros("136.6") == 136_600_000)
        #expect(FxTable.micros("0.000001") == 1)
        #expect(FxTable.micros("999999999.999999") == 999_999_999_999_999)
        #expect(FxTable.micros("007.5") == 7_500_000)
        for bad in ["", ".", ".5", "5.", "1.1234567", "1234567890", "-1", "+1", "1e3", "0", "0.0", "0.000000", " 1", "1 ",
                    "1,5", "1.2.3", "0x1", "١", "１", "NaN", "inf"] {
            #expect(FxTable.micros(bad) == nil, "\(bad)")
        }
        // Malformed entries are dropped; EUR is always 1; a reply without a real date or any rate is refused.
        let table = try #require(FxTable.parse(date: "2026-11-12", rates: ["GBP": "0.83595", "EUR": "2", "gbp": "1", "USDX": "1",
                                                                           "JPY": "-176.96", "CHF": "0"]))
        #expect(table.micros == ["GBP": 835_950, "EUR": 1_000_000])
        #expect(FxTable.parse(date: nil, rates: ["GBP": "0.83595"]) == nil)
        #expect(FxTable.parse(date: "2026-02-30", rates: ["GBP": "0.83595"]) == nil)
        #expect(FxTable.parse(date: "12 Nov 2026", rates: ["GBP": "0.83595"]) == nil)
        #expect(FxTable.parse(date: "2026-11-12", rates: nil) == nil)
        #expect(FxTable.parse(date: "2026-11-12", rates: [:]) == nil)
        #expect(FxTable.parse(date: "2026-11-12", rates: ["GBP": "x", "EUR": "1"]) == nil)
        // The `fx` reply (§4.3), whose rates are strings; numbers aren't read (they'd go through a Double).
        let reply = Data("""
        {"source":"ECB","base":"EUR","date":"2026-11-12","rates":{"AUD":"1.6246","EUR":"1","GBP":"0.83595","USD":1.1081},\
        "fetchedAt":"2026-11-12T16:03:00Z","stale":false,"expiresIn":86123}
        """.utf8)
        let parsed = try #require(FxTable.parse(json: reply))
        #expect(parsed == FxTable(date: "2026-11-12", micros: ["AUD": 1_624_600, "EUR": 1_000_000, "GBP": 835_950]))
        #expect(FxTable.parse(json: Data("{\"date\":\"2026-11-12\"}".utf8)) == nil)
        #expect(FxTable.parse(json: Data("[]".utf8)) == nil)
        #expect(FxTable.parse(json: Data("not json".utf8)) == nil)
    }

    @Test func halfwayRoundsAwayFromZero() throws {
        let table = file.table
        // €100.00 is exactly £83.595: up to £83.60, and −€100.00 down to −£83.60.
        #expect(FxMath.convert(10_000, from: "EUR", to: "GBP", table: table) == 8360)
        #expect(FxMath.convert(-10_000, from: "EUR", to: "GBP", table: table) == -8360)
        // At half a pound to the euro: 0.5 → 1, 1.5 → 2, 2.5 → 3 (not to even), and the same below zero.
        let half = try #require(FxTable.parse(date: "2026-11-12", rates: ["GBP": "0.5", "SEK": "0.499999"]))
        for (euros, pounds) in [(Int64(1), Int64(1)), (3, 2), (5, 3), (4, 2), (0, 0)] {
            #expect(FxMath.convert(euros, from: "EUR", to: "GBP", table: half) == pounds, "\(euros)")
            #expect(FxMath.convert(-euros, from: "EUR", to: "GBP", table: half) == -pounds, "\(-euros)")
        }
        // Just below half rounds down.
        #expect(FxMath.convert(1, from: "EUR", to: "SEK", table: half) == 0)
        #expect(FxMath.convert(-1, from: "EUR", to: "SEK", table: half) == 0)
        // Exponents: yen have none, dinars three (KWD has no ECB rate, so a table that has one).
        #expect(FxMath.convert(100, from: "GBP", to: "JPY", table: table) == 212)
        let dinar = try #require(FxTable.parse(date: "2026-11-12", rates: ["KWD": "0.3", "JPY": "150"]))
        #expect(FxMath.convert(1000, from: "KWD", to: "JPY", table: dinar) == 500)
        #expect(FxMath.convert(500, from: "JPY", to: "KWD", table: dinar) == 1000)
        // Past Int64 is no answer, never a wrapped one.
        #expect(FxMath.convert(.max, from: "GBP", to: "IDR", table: table) == nil)
        #expect(FxMath.convert(.min, from: "GBP", to: "IDR", table: table) == nil)
        #expect(FxMath.convert(.max, from: "GBP", to: "GBP", table: table) == .max)
    }

    @Test func missingRatesLeaveAmountsUnconverted() {
        let table = file.table
        #expect(FxMath.convert(12_345, from: "KWD", to: "GBP", table: table) == nil)
        #expect(FxMath.convert(2340, from: "GBP", to: "AED", table: table) == nil)
        // The same currency needs no rate.
        #expect(FxMath.convert(2340, from: "AED", to: "AED", table: table) == 2340)
        let total = FxMath.total(["EUR": 1000, "KWD": 12_345, "AED": 500, "GBP": 2340], to: "GBP", table: table)
        #expect(total.total == Int64(836 + 2340))
        #expect(total.missing == ["AED", "KWD"])
        #expect(total.converted == ["EUR": 836, "GBP": 2340])
        // When the home currency has no rate nothing converts and no total shows.
        let aed = FxMath.total(["EUR": 1000, "GBP": 2340], to: "AED", table: table)
        #expect(aed == FxTotal(total: nil, missing: ["AED"], converted: [:]))
        #expect(FxMath.total([:], to: "GBP", table: table) == FxTotal(total: 0, missing: [], converted: [:]))
    }

    @Test func convertedFiguresAddUpToTheTotalShown() {
        let table = file.table
        let mixed = FxMath.total(["EUR": 1000, "USD": -500, "JPY": 150_000, "GBP": 2340], to: "GBP", table: table)
        #expect(mixed.converted == ["EUR": 836, "USD": -377, "JPY": 70_859, "GBP": 2340])
        #expect(mixed.total == Int64(836 - 377 + 70_859 + 2340))
        // Rounding each currency on its own can differ from rounding the sum: three halves.
        let halves = FxMath.total(["EUR": 1, "CHF": 1, "SEK": 1], to: "GBP", table: FxTable(date: "2026-11-12",
            micros: ["EUR": 1_000_000, "GBP": 500_000, "CHF": 1_000_000, "SEK": 1_000_000]))
        #expect(halves.total == 3)
        #expect(halves.converted.values.reduce(0, +) == 3)
        // Over 1,000 random mixes the figures shown always add up to the total shown.
        var rng = SplitMix64(state: 0xF0_0D)
        let codes = file.fx.rates.keys.sorted() + ["EUR", "KWD"]
        for trial in 0..<1000 {
            var amounts: [String: Int64] = [:]
            for _ in 0..<(1 + rng.r(6)) {
                let code = codes[Int(rng.r(Int64(codes.count)))]
                amounts[code] = rng.r(2_000_000_001) - 1_000_000_000
            }
            let home = codes[Int(rng.r(Int64(codes.count - 1)))]
            let total = FxMath.total(amounts, to: home, table: table)
            #expect(total.total == total.converted.values.reduce(0, +), "trial \(trial)")
            #expect(Set(total.converted.keys).union(total.missing) == Set(amounts.keys), "trial \(trial)")
            for (code, value) in total.converted {
                #expect(FxMath.convert(amounts[code] ?? 0, from: code, to: home, table: table) == value, "trial \(trial)")
            }
        }
        // A sum past Int64 shows no total rather than a wrong one.
        let huge = FxMath.total(["GBP": .max, "EUR": 1_000_000_000_000], to: "GBP", table: table)
        #expect(huge.total == nil && huge.converted.count == 2)
    }
}
