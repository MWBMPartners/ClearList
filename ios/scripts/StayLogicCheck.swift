//
//  StayLogicCheck.swift
//  ClearList
//
//  Every case in ClearlistTests/StayVectors.json and BookingShapeVectors.json through the Swift engines
//  (ios/scripts/check-stay.sh). A case's `expected` names what must hold: an object lists only the keys it checks
//  (`null`: the key is absent), an array gives every element in order.
//

import Foundation

@main
struct StayLogicCheck {
    static func main() throws {
        let arguments = CommandLine.arguments
        var failures: [String] = []
        let stay = try run(arguments[1], StayInput.self, StayPlanner.plan, into: &failures)
        let shape = try run(arguments[2], ShapeInput.self, BookingShape.classify, into: &failures)
        guard failures.isEmpty else {
            failures.forEach { print($0) }
            print("\(failures.count) differences")
            exit(1)
        }
        print("stay planner: \(stay) cases passed; booking shape: \(shape) cases passed")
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
