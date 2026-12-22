//
//  TripsLogicCheck.swift
//  ClearList
//
//  Every case in ClearlistTests/TripCopyVectors.json, TripHubVectors.json, BookingChangeVectors.json,
//  BookingPlanVectors.json and StayDraftVectors.json through the Swift rules (ios/scripts/check-trips-v2.sh). A case's `expected` names what must hold: an object lists only the keys
//  it checks (`null`: the key is absent), an array gives every element in order.
//

import Foundation

/// `TripTime.days` reads it; nothing here calls that, and the real one needs the list model.
enum EventRange {
    nonisolated static func days(start: Date, end: Date?, in zone: TimeZone, limit: Int) -> [String] { fatalError("not used") }
}

@main
struct TripsLogicCheck {
    static func main() throws {
        let arguments = CommandLine.arguments
        var failures: [String] = []
        let copy = try run(arguments[1], TripCopyInput.self, { input in
            var next = 0
            let result = TripCopy.plan(input) {
                next += 1
                return "new\(next)"
            }
            return CopyAnswer(result: result, namesWithReferences: TripCopy.namesWithReferences(input, result))
        }, into: &failures)
        let hub = try run(arguments[2], TripHubInput.self, TripHub.make, into: &failures)
        let change = try run(arguments[3], BookingChangeInput.self, BookingChange.compare, into: &failures)
        let plan = try run(arguments[4], PlanCase.self, { test in
            let comparison = BookingPlan.compare(test.compare)
            var later = test.compare
            if let edited = test.edited { later.plan = edited }
            let accepted = comparison.result.changes.filter { (test.accept ?? []).contains($0.field) }
            return PlanAnswer(compare: comparison, edit: BookingPlan.accept(accepted, later), stored: StoredCancelBy(test.stored)?.text)
        }, into: &failures)
        let stay = try run(arguments[5], StayCase.self, stayAnswer, into: &failures)
        guard failures.isEmpty else {
            failures.forEach { print($0) }
            print("\(failures.count) differences")
            exit(1)
        }
        print("trip copy: \(copy) cases passed; trip hub: \(hub) cases passed; booking change: \(change) cases passed; "
            + "booking plan: \(plan) cases passed; stay draft: \(stay) cases passed")
    }

    /// The result's own keys, and the names beside them.
    private struct CopyAnswer: Encodable {
        var result: TripCopyResult
        var namesWithReferences: [TripCopyName]

        enum Keys: String, CodingKey { case namesWithReferences }

        func encode(to encoder: Encoder) throws {
            try result.encode(to: encoder)
            var container = encoder.container(keyedBy: Keys.self)
            try container.encode(namesWithReferences, forKey: .namesWithReferences)
        }
    }

    private struct PlanCase: Decodable {
        var compare: BookingPlanInput
        /// The fields the person accepts.
        var accept: [String]?
        /// The plan as it reads by then.
        var edited: BookedPlan?
        /// A stored cancel-by date, to read and write again.
        var stored: String?
    }

    private struct PlanAnswer: Encodable {
        var compare: BookingComparison
        var edit: BookingEdit
        var stored: String?
    }

    private struct StayCase: Decodable {
        var text: String
        var trip: StayTrip?
        var estimates: [StayLeg]?
        var ownEstimates: Bool?
        /// Choose the planner's option with this many stays before accepting.
        var choose: Int?
        var days: [String: String]?
    }

    private struct StayAnswer: Encodable {
        var reading: String
        /// The draft written again, after any choice.
        var text: String?
        var booked: [BookedStay]?
        var setup: StaySetup?
        var acceptance: StayAcceptance?
    }

    private static func stayAnswer(_ test: StayCase) -> StayAnswer {
        switch StayDraft.read(test.text) {
        case .none: return StayAnswer(reading: "none")
        case .newer: return StayAnswer(reading: "newer")
        case .damaged: return StayAnswer(reading: "damaged")
        case .draft(var draft):
            guard let trip = test.trip else { return StayAnswer(reading: "draft", text: draft.text) }
            let setup = draft.setup(trip, estimates: test.ownEstimates == true ? draft.estimates(trip) : test.estimates ?? [])
            if let stays = test.choose, let option = StayPlanner.plan(setup.input).options?.first(where: { $0.stays == stays })?.plan {
                draft = draft.choosing(option, trip)
            }
            return StayAnswer(reading: "draft", text: draft.text, booked: StayDraft.booked(trip), setup: setup,
                              acceptance: draft.accept(trip, days: test.days ?? [:]))
        }
    }

    private static func run<Input: Decodable, Output: Encodable>(
        _ path: String, _ type: Input.Type, _ engine: (Input) -> Output, into failures: inout [String]
    ) throws -> Int {
        let data = try Data(contentsOf: URL(fileURLWithPath: path))
        let root = try JSONSerialization.jsonObject(with: data) as! [String: Any]
        let cases = root["cases"] as! [[String: Any]]
        for test in cases {
            let name = test["name"] as! String
            let input = try JSONDecoder().decode(Input.self, from: JSONSerialization.data(withJSONObject: test["input"]!))
            let actual = try JSONSerialization.jsonObject(with: JSONEncoder().encode(engine(input)))
            compare(test["expected"]!, actual, name, into: &failures)
        }
        return cases.count
    }

    private static func compare(_ expected: Any, _ actual: Any?, _ path: String, into failures: inout [String]) {
        if let object = expected as? [String: Any] {
            guard let other = actual as? [String: Any] else {
                failures.append("\(path): expected an object, got \(String(describing: actual))")
                return
            }
            for (key, value) in object { compare(value, other[key], "\(path).\(key)", into: &failures) }
        } else if let array = expected as? [Any] {
            guard let other = actual as? [Any], other.count == array.count else {
                failures.append("\(path): expected \(array), got \(String(describing: actual))")
                return
            }
            for (index, value) in array.enumerated() { compare(value, other[index], "\(path)[\(index)]", into: &failures) }
        } else if expected is NSNull {
            if let actual, !(actual is NSNull) { failures.append("\(path): expected nothing, got \(actual)") }
        } else if (expected as! NSObject) != (actual as? NSObject) {
            failures.append("\(path): expected \(expected), got \(String(describing: actual))")
        }
    }
}
