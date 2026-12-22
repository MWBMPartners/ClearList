//
//  StepOrderTests.swift
//  ClearlistTests
//
//  The recipe editor's step order: `StepOrderVectors.json`, and what the editor's fields save. Made-up data.
//

import Foundation
import Testing
@testable import Clearlist

private final class StepOrderBundleToken {}

private struct Vectors: Decodable {
    struct Row: Decodable { var id: String, after: [String]? }
    struct Look: Decodable {
        var name: String, rows: [Row], index: Int, waits: [String], before: [String], sideBySide: Bool, suggestion: [String]
    }
    struct Change: Decodable {
        var name: String, rows: [Row], op: String, index: Int, to: Int?, id: String?, on: Bool?, blocked: [Int]?, expect: [Row]
    }
    struct Words: Decodable { var kind: String, numbers: [Int], text: String }
    var looks: [Look], changes: [Change], words: [Words]

    static func load() throws -> Vectors {
        let url = Bundle(for: StepOrderBundleToken.self).url(forResource: "StepOrderVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("StepOrderVectors.json")
        return try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: url))
    }
}

private func order(_ rows: [Vectors.Row]) -> [StepOrder.Row<String>] { rows.map { StepOrder.Row(id: $0.id, after: $0.after) } }

struct StepOrderVectorTests {
    @Test func looks() throws {
        for c in try Vectors.load().looks {
            let rows = order(c.rows)
            #expect(StepOrder.waits(rows, c.index) == c.waits, "\(c.name)")
            #expect(StepOrder.before(rows, c.index) == Set(c.before), "\(c.name)")
            #expect(StepOrder.isSideBySide(rows, c.index) == c.sideBySide, "\(c.name)")
            #expect(StepOrder.suggestion(rows, c.index) == c.suggestion, "\(c.name)")
        }
    }

    @Test func changes() throws {
        for c in try Vectors.load().changes {
            let rows = order(c.rows)
            let result: [StepOrder.Row<String>]
            switch c.op {
            case "move":
                let blocked = StepOrder.blocked(rows, from: c.index, to: c.to ?? 0)
                #expect(blocked.map { [$0.later, $0.earlier] } == c.blocked, "\(c.name)")
                result = StepOrder.moved(rows, from: c.index, to: c.to ?? 0) ?? rows
            case "remove": result = StepOrder.removing(rows, c.index)
            case "toggle": result = StepOrder.toggled(rows, c.index, c.id ?? "")
            case "sideBySide": result = StepOrder.settingSideBySide(rows, c.index, c.on == true)
            case "accept": result = StepOrder.accepting(rows, c.index)
            default:
                Issue.record("unknown op \(c.op)")
                continue
            }
            #expect(result == order(c.expect), "\(c.name)")
        }
    }

    @Test func words() throws {
        for c in try Vectors.load().words {
            let text: String = switch c.kind {
            case "starts": StepOrderText.starts(after: c.numbers)
            case "sideBySide": StepOrderText.sideBySide(with: c.numbers[0])
            case "usual": StepOrderText.usual(after: c.numbers[0])
            case "suggest": StepOrderText.suggest(c.numbers)
            default: StepOrderText.blocked(later: c.numbers[0], earlier: c.numbers[1])
            }
            #expect(text == c.text)
        }
    }

    /// No run of moves, ticks and removals can leave a step waiting for one that isn't above it.
    @Test func nothingCanWaitInACircle() {
        var generator = SystemRandomNumberGenerator()
        var rows = (0..<8).map { StepOrder.Row(id: $0, after: nil) }
        for _ in 0..<2000 {
            let i = Int.random(in: 0..<rows.count, using: &generator), j = Int.random(in: 0..<rows.count, using: &generator)
            switch Int.random(in: 0..<5, using: &generator) {
            case 0: rows = StepOrder.moved(rows, from: i, to: j) ?? rows
            case 1: rows = StepOrder.toggled(rows, i, rows[j].id)
            case 2: rows = StepOrder.settingSideBySide(rows, i, Bool.random(using: &generator))
            case 3: rows = StepOrder.accepting(rows, i)
            default:
                rows = StepOrder.removing(rows, i)
                rows.append(StepOrder.Row(id: (rows.map(\.id).max() ?? 0) + 1, after: nil))
            }
            var seen: Set<Int> = []
            for row in rows {
                #expect((row.after ?? []).allSatisfy(seen.contains))
                seen.insert(row.id)
            }
        }
    }

    @Test func theEditorSavesWhatWasChosenAndKeepsItThroughMovesAndRemovals() throws {
        var form = RecipeForm()
        form.title = "Pasta"
        form.steps = [.init(text: "Boil water"), .init(text: "Chop onions"), .init(text: "Cook pasta")]
        form.setSteps(StepOrder.settingSideBySide(form.stepRows, 1, true))
        form.setSteps(StepOrder.accepting(form.stepRows, 2))
        let saved = try #require(form.document(over: RecipeDocument()))
        let ids = saved.steps.map(\.id)
        #expect(saved.steps.map(\.after) == [nil, [], [ids[0], ids[1]]])
        // Read back and saved again, nothing changes.
        #expect(RecipeForm(saved).document(over: saved) == saved)

        var again = RecipeForm(saved)
        again.setSteps(try #require(StepOrder.moved(again.stepRows, from: 1, to: 0)))
        #expect(again.document(over: saved)?.steps.map(\.after) == [[], nil, [ids[0], ids[1]]])
        // A step emptied of its words goes as a removed one does.
        again = RecipeForm(saved)
        again.steps[1].text = " "
        #expect(again.document(over: saved)?.steps.map(\.after) == [nil, [ids[0]]])
    }
}
