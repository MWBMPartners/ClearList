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
        let suggest = try runCases(root["suggest"], DestinationInput.self, DestinationSuggest.suggest, into: &failures)
        let learning = try runCases(root["learning"], LearningInput.self, learn, into: &failures)
        let calendar = try runCases(root["calendar"], CalendarDraftInput.self, CalendarDraft.make, into: &failures)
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
}
