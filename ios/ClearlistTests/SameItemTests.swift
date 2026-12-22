//
//  SameItemTests.swift
//  ClearlistTests
//
//  SameItemVectors.json through `SameItem`, shared with Android.
//

import Foundation
import Testing
@testable import Clearlist

@Suite struct SameItemTests {
    private struct Vectors: Decodable { var cases: [Case] }
    private struct Case: Decodable { var name: String; var input: Input; var expected: Expected }
    private struct Input: Decodable {
        struct Row: Decodable { var id: String; var same: String?; var shared: Bool?; var done: Bool?; var records: Bool?; var amount: Double?; var since: Bool? }
        var op: String
        var changed: [String]?
        var unticked: [String]?
        var rows: [Row]?
        var counted: [String]?
        var row: String?
        var done: Bool?
        var mainDone: Bool?
        var shared: Bool?
    }
    private struct Expected: Decodable {
        var total: Int?, done: DoneValue?, left: Int?, shown: [String]?, doneShown: [String]?, amount: Double?
        var changed: [String]?, purchase: String?, purchaseRow: String?, amountRow: String?
    }
    /// `done` is a count for "combined" and a flag for "startsDone".
    private enum DoneValue: Decodable, Equatable {
        case count(Int), flag(Bool)
        init(from decoder: Decoder) throws {
            let value = try decoder.singleValueContainer()
            if let flag = try? value.decode(Bool.self) { self = .flag(flag) } else { self = .count(try value.decode(Int.self)) }
        }
    }

    @Test func theSharedCases() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("SameItemVectors.json")
        let cases = try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: url)).cases
        #expect(cases.count >= 30)
        for test in cases {
            let input = test.input, want = test.expected
            let rows = (input.rows ?? []).map {
                SameItem.Row(id: $0.id, same: $0.same, shared: $0.shared == true, done: $0.done == true,
                             records: $0.records == true, amount: $0.amount, since: $0.since == true)
            }
            switch input.op {
            case "combined":
                let sum = SameItem.combined(rows, counted: input.counted ?? [])
                #expect(want.total == sum.total && want.done == .count(sum.done) && want.left == sum.left, "\(test.name)")
                #expect(want.shown == sum.shown && want.doneShown == sum.doneShown && want.amount == sum.amount, "\(test.name)")
            case "tick":
                let tick = SameItem.tick(rows, id: input.row!, done: input.done == true)
                #expect(tick == SameItem.Tick(changed: want.changed ?? [], purchase: want.purchase, purchaseRow: want.purchaseRow),
                        "\(test.name)")
            case "undo":
                let undo = SameItem.undo(rows, changed: input.changed ?? [], done: input.done == true)
                #expect(undo == SameItem.Tick(changed: want.changed ?? [], purchase: want.purchase, purchaseRow: want.purchaseRow),
                        "\(test.name)")
            case "reset":
                #expect(SameItem.reset(rows, unticked: input.unticked ?? []) == want.changed, "\(test.name)")
            case "amount":
                #expect(SameItem.amountRow(rows, id: input.row!) == want.amountRow, "\(test.name)")
                #expect(SameItem.amount(rows, id: input.row!) == want.amount, "\(test.name)")
            default:
                #expect(want.done == .flag(SameItem.startsDone(mainDone: input.mainDone == true, sharedTarget: input.shared == true)),
                        "\(test.name)")
            }
        }
    }
}
