//  How a vector case is judged, for ClearlistTests and the check scripts that compile this file.

import Foundation

/// Holds `actual` to what a case's `expected` names: an object lists only the keys it checks (`null`: the key is
/// absent), an array gives every element in order.
func compare(_ expected: Any, _ actual: Any?, _ path: String, into failures: inout [String]) {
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

/// The `cases` of a vector file.
func vectorCases(_ path: String) throws -> Any? {
    let data = try Data(contentsOf: URL(fileURLWithPath: path))
    return (try JSONSerialization.jsonObject(with: data) as! [String: Any])["cases"]
}

/// Each case's input through `engine`, its answer held to `expected`; returns how many cases ran.
func runCases<Input: Decodable, Output: Encodable>(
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
