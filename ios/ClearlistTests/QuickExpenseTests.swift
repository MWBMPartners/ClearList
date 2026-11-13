//
//  QuickExpenseTests.swift
//  ClearlistTests
//
//  Quick expenses (holiday plan M8, docs/plans/designs/M8-balances.md §2.7, §6, §11.2), the pure parts:
//  one line split equally or by shares as parts of one unit, then `BillMath.split` with its own
//  tie-breaking. The store tests (T6) join these.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct QuickExpenseTests {
    private let file = BalanceVectors.shared

    /// The expense as the stores save it: one line (c1), a place per person (a1, a2, …) and their parts.
    private func input(_ expense: QuickExpense, bill: String = "b1") -> BillMath.Input {
        let draft = expense.draft()
        let people = expense.people.indices.map { file.id("a\($0 + 1)") }
        let line = BillMath.Line(id: file.id("c1"), position: 0, quantity: 1, totalMinor: draft.lines[0].totalMinor)
        return BillMath.Input(billID: file.id(bill), participants: people, lines: [line],
                              claims: zip(people, expense.parts()).map { BillMath.Claim(lineID: line.id, participantID: $0, parts: $1) })
    }

    @Test func theTaxiSplitsAsTheVectorSays() throws {
        // B1: £40.00 three ways on bill b1, paid by Me: the extra penny goes to Sam by rank.
        let taxi = QuickExpense(name: "Taxi", amountMinor: 4000, currency: "GBP", date: "2026-11-12", payer: .me,
                                people: [.me, .member(userID: file.userID("e2")), .member(userID: file.userID("e3"))], weights: nil)
        #expect(taxi.validate() == [])
        let result = try #require(BillMath.split(input(taxi)))
        #expect(result.unclaimed.total == 0)
        #expect(["a1", "a2", "a3"].map { result.shares[file.id($0)]?.total } == [1333, 1334, 1333])
        // The same as the shared vector's claims and nets.
        let b1 = file.vector("B1")
        #expect(b1.bills[0].claims.map(\.parts) == taxi.parts())
        #expect(file.ledger(b1).nets["GBP"]?[file.key("m:e2")] == -1334)
        // £30.00 three ways is exact whatever the ids (the UI test's case).
        var thirty = taxi
        thirty.amountMinor = 3000
        let exact = try #require(BillMath.split(input(thirty, bill: "b9")))
        #expect(exact.shares.values.map(\.total) == [1000, 1000, 1000])
    }

    @Test func sharesBecomeParts() throws {
        for vector in file.recurrence.parts {
            let people = vector.weights.indices.map { BillPerson.guest(name: "Guest \($0)") }
            let expense = QuickExpense(name: "Rent", amountMinor: 100_000, currency: "GBP", date: "2026-11-12", payer: .me,
                                       people: people, weights: vector.weights)
            #expect(expense.parts() == vector.parts, "\(vector.weights)")
            #expect(expense.validate() == [], "\(vector.weights)")
            // Parts cover the line, so the whole amount is owed and nothing is left unclaimed.
            let result = try #require(BillMath.split(input(expense)))
            #expect(result.unclaimed.total == 0, "\(vector.weights)")
            #expect(result.shares.values.reduce(0) { $0 + $1.total } == 100_000, "\(vector.weights)")
        }
        // £100.00 by shares 2 : 1 : 1.
        let byShares = QuickExpense(name: "Groceries", amountMinor: 10_000, currency: "GBP", date: "2026-11-12", payer: .me,
                                    people: [.me, .guest(name: "Sam"), .guest(name: "Alex")], weights: [2, 1, 1])
        let result = try #require(BillMath.split(input(byShares)))
        #expect(["a1", "a2", "a3"].map { result.shares[file.id($0)]?.total } == [5000, 2500, 2500])
        // A share past 99 doesn't save.
        var tooMany = byShares
        tooMany.weights = [100, 1, 1]
        #expect(tooMany.validate() == [.shares])
    }
}
