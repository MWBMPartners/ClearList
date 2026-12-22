//
//  TripsLogicCheck.swift
//  ClearList
//
//  Every case in ClearlistTests/TripCopyVectors.json, TripHubVectors.json and BookingChangeVectors.json through the
//  Swift rules (ios/scripts/check-trips-v2.sh). A case's `expected` names what must hold: an object lists only the keys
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
            return TripCopy.plan(input) {
                next += 1
                return "new\(next)"
            }
        }, into: &failures)
        let hub = try run(arguments[2], TripHubInput.self, TripHub.make, into: &failures)
        let change = try run(arguments[3], BookingChangeInput.self, BookingChange.compare, into: &failures)
        guard failures.isEmpty else {
            failures.forEach { print($0) }
            print("\(failures.count) differences")
            exit(1)
        }
        print("trip copy: \(copy) cases passed; trip hub: \(hub) cases passed; booking change: \(change) cases passed")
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
