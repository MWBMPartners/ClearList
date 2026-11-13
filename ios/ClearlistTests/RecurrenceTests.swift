//
//  RecurrenceTests.swift
//  ClearlistTests
//
//  Recurring shared bills and quick expenses, the pure parts (holiday plan M8,
//  docs/plans/designs/M8-balances.md §2.7, §2.8, §6, §11.2): occurrence dates clamped to the month's end
//  from the anchor, "due" on the device's own date, and shares as parts of one unit, from
//  BalanceVectors.json's `recurrence`.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct RecurrenceTests {
    private let file = BalanceVectors.shared

    @Test func occurrencesClampToMonthEnds() {
        for vector in file.recurrence.dates {
            #expect(RecurrenceDates.date(anchor: vector.anchor, repeats: vector.repeats, index: vector.index) == vector.date,
                    "\(vector.anchor) \(vector.repeats) \(vector.index)")
        }
        #expect(RecurrenceDates.repeatsValues == RecurringInterval.allCases.map(\.rawValue))
        // Always from the anchor: the 31st comes back after a short month.
        let monthly = (0..<14).compactMap { RecurrenceDates.date(anchor: "2026-01-31", repeats: "monthly", index: $0) }
        #expect(monthly == ["2026-01-31", "2026-02-28", "2026-03-31", "2026-04-30", "2026-05-31", "2026-06-30", "2026-07-31",
                            "2026-08-31", "2026-09-30", "2026-10-31", "2026-11-30", "2026-12-31", "2027-01-31", "2027-02-28"])
        #expect(RecurrenceDates.date(anchor: "2024-02-29", repeats: "monthly", index: 12) == "2025-02-28")
        #expect(RecurrenceDates.date(anchor: "2024-02-29", repeats: "monthly", index: 48) == "2028-02-29")
        #expect(RecurrenceDates.date(anchor: "2026-11-02", repeats: "weekly", index: 0) == "2026-11-02")
        #expect(RecurrenceDates.date(anchor: "2026-12-31", repeats: "weekly", index: 1) == "2027-01-07")
        #expect(RecurrenceDates.date(anchor: "2026-03-28", repeats: "biweekly", index: 2) == "2026-04-25")
        // Unknown repeats, a negative index or an anchor that isn't a real day: no date.
        #expect(RecurrenceDates.date(anchor: "2026-01-31", repeats: "yearly", index: 1) == nil)
        #expect(RecurrenceDates.date(anchor: "2026-01-31", repeats: "monthly", index: -1) == nil)
        #expect(RecurrenceDates.date(anchor: "2026-02-30", repeats: "monthly", index: 1) == nil)
        #expect(RecurrenceDates.date(anchor: "31/01/2026", repeats: "monthly", index: 1) == nil)
        // Every date of a year of templates is a real day, in order.
        for repeats in RecurrenceDates.repeatsValues {
            let dates = (0..<60).compactMap { RecurrenceDates.date(anchor: "2026-08-31", repeats: repeats, index: $0) }
            #expect(dates.count == 60 && dates == dates.sorted() && Set(dates).count == 60, "\(repeats)")
            #expect(dates.allSatisfy { BillDraft.validDate($0) != nil })
        }
    }

    @Test func dueWhenTheLocalDateArrives() throws {
        for vector in file.recurrence.due {
            #expect(RecurrenceDates.isDue(nextDue: vector.nextDue, today: vector.today) == vector.due, "\(vector)")
        }
        #expect(!RecurrenceDates.isDue(nextDue: "not a date", today: "2026-12-01"))
        #expect(!RecurrenceDates.isDue(nextDue: "2026-12-01", today: ""))
        // The device's own date: 23:30 UTC on 30 November is still the 30th in London, already 1 December in Tokyo.
        let moment = try #require(ISO8601DateFormatter().date(from: "2026-11-30T23:30:00Z"))
        func calendar(_ zone: String) -> Calendar {
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = TimeZone(identifier: zone) ?? .gmt
            return calendar
        }
        #expect(RecurrenceDates.today(moment, calendar: calendar("Europe/London")) == "2026-11-30")
        #expect(RecurrenceDates.today(moment, calendar: calendar("Asia/Tokyo")) == "2026-12-01")
        #expect(!RecurrenceDates.isDue(nextDue: "2026-12-01", today: RecurrenceDates.today(moment, calendar: calendar("Europe/London"))))
        #expect(RecurrenceDates.isDue(nextDue: "2026-12-01", today: RecurrenceDates.today(moment, calendar: calendar("Asia/Tokyo"))))
        // A paused template is never due.
        var template = RecurrenceSnapshot(id: file.id("d1"), listID: file.id("10"), createdBy: nil, name: "Rent", currency: "GBP",
                                          amountMinor: 120_000, repeats: "monthly", anchorDate: "2026-01-31", payer: nil,
                                          shares: [], nextIndex: 1, nextDue: "2026-02-28")
        #expect(template.isDue(today: "2026-02-28"))
        #expect(!template.isDue(today: "2026-02-27"))
        #expect(template.date(index: 2) == "2026-03-31")
        template.paused = true
        #expect(!template.isDue(today: "2027-01-01"))
    }

    @Test func partsFromWeightsAddUpToOneUnit() {
        let unit = BillMath.partsPerUnit
        for vector in file.recurrence.parts {
            #expect(QuickSplit.parts(weights: vector.weights) == vector.parts, "\(vector.weights)")
            #expect(vector.parts.reduce(0, +) == unit)
        }
        // Weights of 0 take no part; with none above 0, nothing is shared.
        #expect(QuickSplit.parts(weights: [0, 1, 1]) == [0, 360_360, 360_360])
        #expect(QuickSplit.parts(weights: [0, 0]) == [0, 0])
        #expect(QuickSplit.parts(weights: []) == [])
        // Over 1,000 random splits (1–17 people, weights 1–1000): one unit exactly, each within one part of
        // exact, and the extra parts to the larger remainders, ties to the lower position.
        var rng = SplitMix64(state: 0x5EA2_E5)
        for trial in 0..<1000 {
            let weights = (0..<(1 + rng.r(17))).map { _ in 1 + rng.r(1000) }
            let parts = QuickSplit.parts(weights: weights)
            let whole = weights.reduce(0, +)
            #expect(parts.reduce(0, +) == unit, "trial \(trial)")
            for (index, weight) in weights.enumerated() {
                let floor = unit * weight / whole
                #expect(parts[index] == floor || parts[index] == floor + 1, "trial \(trial)")
            }
            for first in weights.indices {
                for second in weights.indices where first < second {
                    let (r1, r2) = (unit * weights[first] % whole, unit * weights[second] % whole)
                    let (up1, up2) = (parts[first] > unit * weights[first] / whole, parts[second] > unit * weights[second] / whole)
                    if up2 && !up1 { #expect(r2 > r1, "trial \(trial)") }
                }
            }
        }
        // A quick expense's parts: equal, or by its shares.
        let taxi = QuickExpense(name: "Taxi", amountMinor: 4000, currency: "GBP", date: "2026-11-12", payer: .me,
                                people: [.me, .guest(name: "Sam"), .guest(name: "Alex")], weights: nil)
        #expect(taxi.parts() == [240_240, 240_240, 240_240])
        var shares = taxi
        shares.weights = [2, 1, 1]
        #expect(shares.parts() == [360_360, 180_180, 180_180])
        #expect(taxi.validate() == [] && shares.validate() == [])
        let draft = taxi.draft()
        #expect(draft.source == .expense && draft.merchant == "Taxi" && draft.billDate == "2026-11-12" && draft.currency == "GBP")
        #expect(draft.lines.map(\.totalMinor) == [4000] && draft.lines.map(\.quantity) == [1] && draft.lines.map(\.name) == ["Taxi"])
        #expect(draft.lines.map(\.id) == [taxi.lineID])
        var broken = taxi
        broken.name = "   "
        broken.amountMinor = 0
        broken.people = []
        broken.payer = nil
        broken.weights = [1, 100]
        #expect(broken.validate() == [.name, .amount, .people, .payer, .shares])
        broken = taxi
        broken.weights = [1, 1]
        #expect(broken.validate() == [.shares])
        broken.weights = [0, 1, 1]
        #expect(broken.validate() == [.shares])
        broken.weights = nil
        broken.amountMinor = BillMath.maxMinor + 1
        #expect(broken.validate() == [.amount])
    }
}
