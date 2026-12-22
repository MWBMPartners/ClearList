//
//  DestinationLogicCheck.swift
//  ClearList
//
//  Every case in ClearlistTests/DestinationVectors.json through the Swift engines
//  (ios/scripts/check-destinations.sh). A case's `expected` names what must hold: an object lists only the keys it
//  checks (`null`: the key is absent), an array gives every element in order.
//

import Foundation

/// One step of a learning case.
struct LearningOp: Decodable {
    var op: String
    var type: String?
    var sender: String?
    var choice: Destination?
    var to: Destination?
    var day: String?
    var key: String?
    var containers: [DestinationContainer]?
}

struct LearningInput: Decodable {
    var today: String
    var ops: [LearningOp]
}

struct LearningOutput: Encodable {
    var rules: [DestinationRule]
    var keys: [String]
}

@main
struct DestinationLogicCheck {
    static func main() throws {
        let data = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
        let root = try JSONSerialization.jsonObject(with: data) as! [String: Any]
        var failures: [String] = []
        let suggest = try run(root["suggest"], DestinationInput.self, DestinationSuggest.suggest, into: &failures)
        let learning = try run(root["learning"], LearningInput.self, learn, into: &failures)
        let calendar = try run(root["calendar"], CalendarDraftInput.self, CalendarDraft.make, into: &failures)
        guard failures.isEmpty else {
            failures.forEach { print($0) }
            print("\(failures.count) differences")
            exit(1)
        }
        print("destinations: \(suggest) cases passed; learning: \(learning) cases passed; calendar: \(calendar) cases passed")
    }

    /// The steps in order, the state saved and read back after each, as the app keeps it.
    private static func learn(_ input: LearningInput) -> LearningOutput {
        var state = DestinationLearningState()
        for step in input.ops {
            let type = step.type ?? "", choice = step.choice ?? Destination(calendar: false)
            let day = step.day.flatMap(CivilDate.day) ?? 0
            switch step.op {
            case "record":
                state = DestinationLearning.record(state, type: type, sender: step.sender, choice: choice, today: day)
            case "undo":
                state = DestinationLearning.undo(state, type: type, sender: step.sender, choice: choice)
            case "correct":
                state = DestinationLearning.correct(state, type: type, sender: step.sender, from: choice, to: step.to!,
                                                    today: day)
            case "reset": state = DestinationLearning.reset(state, key: step.key!)
            case "resetAll": state = DestinationLearningState()
            case "prune": state = DestinationLearning.prune(state, containers: step.containers!)
            default: fatalError("unknown step \(step.op)")
            }
            state = try! JSONDecoder().decode(DestinationLearningState.self, from: JSONEncoder().encode(state))
        }
        return LearningOutput(rules: DestinationLearning.rules(state, today: CivilDate.day(input.today)!),
                              keys: state.entries.map(\.key).sorted())
    }

    private static func run<Input: Decodable, Output: Encodable>(
        _ cases: Any?, _ type: Input.Type, _ engine: (Input) -> Output, into failures: inout [String]
    ) throws -> Int {
        let cases = cases as! [[String: Any]]
        for test in cases {
            let name = test["name"] as! String
            let input = try JSONDecoder().decode(Input.self, from: JSONSerialization.data(withJSONObject: test["input"]!))
            let actual = try JSONSerialization.jsonObject(with: JSONEncoder().encode(engine(input)), options: .fragmentsAllowed)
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
