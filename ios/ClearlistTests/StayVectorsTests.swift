//
//  StayVectorsTests.swift
//  ClearlistTests
//
//  StayVectors.json and StayDraftVectors.json through `StayPlanner` and `StayDraft`, as Android's StayVectorsTest.kt
//  runs them. A case's `expected` names what must hold: an object lists only the keys it checks (null: the key is
//  absent), an array gives every element in order.
//

import Foundation
import Testing
@testable import Clearlist

struct StayVectorsTests {
    private static func cases(_ file: String) throws -> [[String: Any]] {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent(file)
        let top = try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any]
        return try #require(top?["cases"] as? [[String: Any]])
    }

    private static func decode<T: Decodable>(_ type: T.Type, _ json: Any) throws -> T {
        try JSONDecoder().decode(type, from: JSONSerialization.data(withJSONObject: json))
    }

    private static func json<T: Encodable>(_ value: T) throws -> Any {
        try JSONSerialization.jsonObject(with: JSONEncoder().encode(value), options: .fragmentsAllowed)
    }

    private static func differences(_ expected: Any, _ actual: Any?, _ path: String) -> [String] {
        if expected is NSNull { return actual == nil || actual is NSNull ? [] : ["\(path): expected nothing, got \(actual!)"] }
        guard let actual else { return ["\(path): missing"] }
        if let object = expected as? [String: Any] {
            guard let got = actual as? [String: Any] else { return ["\(path): not an object"] }
            return object.flatMap { differences($0.value, got[$0.key], "\(path).\($0.key)") }
        }
        if let array = expected as? [Any] {
            guard let got = actual as? [Any], got.count == array.count else { return ["\(path): \(actual) is not \(array)"] }
            return array.indices.flatMap { differences(array[$0], got[$0], "\(path)[\($0)]") }
        }
        return (expected as! NSObject).isEqual(actual) ? [] : ["\(path): expected \(expected), got \(actual)"]
    }

    @Test func everyStayVector() throws {
        let cases = try Self.cases("StayVectors.json")
        #expect(cases.count >= 40)
        let wrong = try cases.flatMap { entry -> [String] in
            let input = try Self.decode(StayInput.self, try #require(entry["input"]))
            return Self.differences(try #require(entry["expected"]), try Self.json(StayPlanner.plan(input)), "\(entry["name"] ?? "")")
        }
        #expect(wrong == [])
    }

    @Test func everyStayDraftVector() throws {
        let cases = try Self.cases("StayDraftVectors.json")
        #expect(cases.count >= 30)
        let wrong = try cases.flatMap { entry -> [String] in
            let answer = try Self.answer(try #require(entry["input"] as? [String: Any]))
            return Self.differences(try #require(entry["expected"]), answer, "\(entry["name"] ?? "")")
        }
        #expect(wrong == [])
    }

    private static func answer(_ input: [String: Any]) throws -> [String: Any] {
        let draft: StayDraft
        switch StayDraft.read(input["text"] as? String) {
        case .none: return ["reading": "none"]
        case .newer: return ["reading": "newer"]
        case .damaged: return ["reading": "damaged"]
        case .draft(let read): draft = read
        }
        var result: [String: Any] = ["reading": "draft"]
        result["text"] = draft.text
        guard let tripJSON = input["trip"] else { return result }
        let trip = try decode(StayTrip.self, tripJSON)
        // `ownEstimates`: the draft's own guesses, not ones the case gives.
        let estimates = input["ownEstimates"] as? Bool == true ? draft.estimates(trip)
            : try decode([StayLeg].self, input["estimates"] ?? [Any]())
        let setup = draft.setup(trip, estimates: estimates)
        let choice = input["choose"] as? Int
        let option = StayPlanner.plan(setup.input).options?.first { $0.stays == choice }?.plan
        let chosen = option.map { draft.choosing($0, trip) } ?? draft
        result["text"] = chosen.text
        result["booked"] = try json(StayDraft.booked(trip))
        result["setup"] = try json(setup)
        result["acceptance"] = try json(chosen.accept(trip, days: input["days"] as? [String: String] ?? [:]))
        return result
    }
}
