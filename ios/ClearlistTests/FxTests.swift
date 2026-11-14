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

// MARK: - The service (T6): `FxRates` over the `fx` function (§4.4, API_CONTRACT §3.17)

private func fxJSON(_ object: Any) -> Data { (try? JSONSerialization.data(withJSONObject: object)) ?? Data() }
private func fxReply(date: String = "2026-11-12", stale: Bool = false, expiresIn: Int = 3600) -> [String: Any] {
    ["source": "ECB", "base": "EUR", "date": date, "rates": ["GBP": "0.83595", "USD": "1.1", "JPY": "177.13", "EUR": "1"],
     "fetchedAt": "2026-11-12T16:03:00Z", "stale": stale, "expiresIn": expiresIn]
}

extension FxTests {
    @Test func fxRepliesDecode() throws {
        let now = Date(timeIntervalSince1970: 1_794_480_000)
        let seconds = Int(now.timeIntervalSince1970)
        guard case let .rates(fresh) = FxReplies.outcome(status: 200, data: fxJSON(fxReply(expiresIn: 86_123)), now: now) else {
            Issue.record("A 200 has rates")
            return
        }
        #expect(fresh.date == "2026-11-12" && fresh.rates["GBP"] == "0.83595" && !fresh.stale && fresh.expiresAt == seconds + 86_123)
        #expect(fresh.fetchedAt == Int(try #require(SupabaseTimestamp.parse("2026-11-12T16:03:00Z")).timeIntervalSince1970))
        #expect(fresh.table?.micros["GBP"] == 835_950 && fresh.table?.micros["EUR"] == 1_000_000)
        func expiry(_ reply: [String: Any]) -> Int? {
            guard case let .rates(entry) = FxReplies.outcome(status: 200, data: fxJSON(reply), now: now) else { return nil }
            return entry.expiresAt - seconds
        }
        // Fresh rates keep 300 s…1 day; stale ones (the upstream down: the last good rates, still dated) 60…900 s.
        #expect(expiry(fxReply(expiresIn: 10)) == 300 && expiry(fxReply(expiresIn: 1_000_000)) == 86_400)
        #expect(expiry(fxReply(stale: true, expiresIn: 5_000)) == 900 && expiry(fxReply(stale: true, expiresIn: 10)) == 60)
        if case let .rates(stale) = FxReplies.outcome(status: 200, data: fxJSON(fxReply(stale: true)), now: now) { #expect(stale.stale) }
        // 429: its retryAfter, 60 s…1 day; 503: 60 s…6 h (6 h without one).
        func gate(_ status: Int, _ retryAfter: Int?) -> FxOutcome {
            var body: [String: Any] = ["error": "Too soon", "code": status == 429 ? "rate_limited" : "fx_unavailable"]
            body["retryAfter"] = retryAfter
            return FxReplies.outcome(status: status, data: fxJSON(body), now: now)
        }
        #expect(gate(429, 120) == .retryAfter(120) && gate(429, 5) == .retryAfter(60) && gate(429, 10_000_000) == .retryAfter(86_400))
        #expect(gate(429, nil) == .retryAfter(60))
        #expect(gate(503, 300) == .unavailable(300) && gate(503, 10) == .unavailable(60) && gate(503, nil) == .unavailable(21_600))
        // Anything else is a failure (5 minutes): another status, no rates, a bad date, no usable rate.
        #expect(FxReplies.outcome(status: 500, data: fxJSON(["error": "x"]), now: now) == .failed)
        #expect(FxReplies.outcome(status: 401, data: fxJSON(["error": "Unauthorized"]), now: now) == .failed)
        var broken = fxReply()
        broken["rates"] = nil
        #expect(FxReplies.outcome(status: 200, data: fxJSON(broken), now: now) == .failed)
        broken = fxReply(date: "2026-13-01")
        #expect(FxReplies.outcome(status: 200, data: fxJSON(broken), now: now) == .failed)
        broken = fxReply()
        broken["rates"] = ["GBP": "-1", "EUR": "1"]
        #expect(FxReplies.outcome(status: 200, data: fxJSON(broken), now: now) == .failed)
        #expect(FxReplies.outcome(status: 200, data: Data("not json".utf8), now: now) == .failed)
        #expect(FxReplies.failureBackoff == 300)
    }

    @Test func ratesCacheRoundTripsAndExpires() async throws {
        let device = BillDevice()
        defer { device.remove() }
        let clock = device.clock
        let url = device.directory.appendingPathComponent("fx-rates.json")
        let calls = { device.server.log.filter { $0.path == "/functions/v1/fx" } }
        device.server.scripted["/functions/v1/fx"] = [(200, fxReply(expiresIn: 3600))]
        let rates = FxRates(supabase: device.manager, cacheURL: url, now: { clock.now })
        #expect(rates.table == nil && rates.needsRefresh)
        await rates.refreshIfNeeded()
        #expect(rates.table?.micros["GBP"] == 835_950 && !rates.isStale && !rates.needsRefresh)
        let call = try #require(calls().first)
        #expect(calls().count == 1 && call.method == "POST" && (call.body as? NSDictionary) == [:] && call.timeout == 15, "POST {}")
        // On disk: {"v":1,"date","rates","fetchedAt","expiresAt","stale"}, the reply's own strings.
        let object = try #require(try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
        #expect(Set(object.keys) == ["v", "date", "rates", "fetchedAt", "expiresAt", "stale"] && object["v"] as? Int == 1)
        #expect((object["rates"] as? [String: String])?["GBP"] == "0.83595" && object["date"] as? String == "2026-11-12")
        #expect(object["expiresAt"] as? Int == Int(clock.now.timeIntervalSince1970) + 3600 && object["stale"] as? Bool == false)
        // A new launch reads it, and keeps it until it expires.
        let relaunched = FxRates(supabase: device.manager, cacheURL: url, now: { clock.now })
        #expect(relaunched.table == rates.table && !relaunched.needsRefresh)
        await relaunched.refreshIfNeeded()
        #expect(calls().count == 1, "Not asked again before it expires")
        clock.now = clock.now.addingTimeInterval(3600)
        #expect(relaunched.needsRefresh)
        device.server.scripted["/functions/v1/fx"] = [(200, fxReply(date: "2026-11-11", stale: true, expiresIn: 600))]
        await relaunched.refreshIfNeeded()
        #expect(calls().count == 2 && relaunched.isStale && relaunched.table?.date == "2026-11-11", "Old rates keep their old date")
        // An account switch keeps the public rates.
        relaunched.resetForAccountTransition()
        #expect(relaunched.table?.date == "2026-11-11")
        // A file this build can't read is no cache.
        try Data(#"{"v":2,"date":"2026-11-12","rates":{"GBP":"0.8"},"fetchedAt":1,"expiresAt":2}"#.utf8).write(to: url)
        #expect(FxRates(supabase: device.manager, cacheURL: url, now: { clock.now }).table == nil)
    }

    @Test func refreshWaitsOutRetryAfter() async throws {
        let device = BillDevice()
        defer { device.remove() }
        let clock = device.clock
        let url = device.directory.appendingPathComponent("fx-rates.json")
        let calls = { device.server.log.filter { $0.path == "/functions/v1/fx" }.count }
        let rates = FxRates(supabase: device.manager, cacheURL: url, now: { clock.now })
        // 503 (no rates, upstream down): not again for its retryAfter.
        device.server.scripted["/functions/v1/fx"] = [(503, ["error": "Rates aren't available", "code": "fx_unavailable", "retryAfter": 120]),
                                                      (429, ["error": "Too soon", "code": "rate_limited", "retryAfter": 600])]
        await rates.refreshIfNeeded()
        #expect(calls() == 1 && rates.table == nil && rates.notBefore == clock.now.addingTimeInterval(120))
        clock.now = clock.now.addingTimeInterval(119)
        await rates.refreshIfNeeded()
        #expect(calls() == 1 && !rates.needsRefresh)
        clock.now = clock.now.addingTimeInterval(1)
        await rates.refreshIfNeeded()
        // 429 (the account's limit): its retryAfter.
        #expect(calls() == 2 && rates.notBefore == clock.now.addingTimeInterval(600))
        clock.now = clock.now.addingTimeInterval(600)
        // Anything else: 5 minutes. The network too.
        device.server.offline = true
        await rates.refreshIfNeeded()
        #expect(calls() == 3 && rates.notBefore == clock.now.addingTimeInterval(300))
        device.server.offline = false
        clock.now = clock.now.addingTimeInterval(300)
        device.server.scripted["/functions/v1/fx"] = [(500, ["error": "Server error"])]
        await rates.refreshIfNeeded()
        #expect(calls() == 4 && rates.notBefore == clock.now.addingTimeInterval(300))
        // An account switch: the back-off was that account's.
        rates.resetForAccountTransition()
        #expect(rates.notBefore == nil && rates.needsRefresh)
        // One request at a time: callers share it.
        let server = device.server
        server.scripted["/functions/v1/fx"] = [(200, fxReply())]
        server.intercept = { request in
            guard request.url?.path == "/functions/v1/fx" else { return nil }
            try? await Task.sleep(for: .milliseconds(50))
            return server.respond(request)
        }
        async let first: Void = rates.refreshIfNeeded()
        async let second: Void = rates.refreshIfNeeded()
        _ = await (first, second)
        #expect(calls() == 5 && rates.table != nil && rates.notBefore == nil)
    }
}
