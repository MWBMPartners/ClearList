//
//  ItemFactsLogicCheck.swift
//  ClearList
//
//  Every case of the vectors for things of any kind through the Swift rules (ios/scripts/check-item-facts.sh). A case's
//  `expected` names what must hold: an object lists only the keys it checks (`null`: the key is absent), an array gives
//  every element in order.
//

import Foundation

@main
struct ItemFactsLogicCheck {
    static func main() throws {
        let folder = CommandLine.arguments[1]
        var failures: [String] = []
        for (file, answer) in [
            ("ItemFactsVectors", ItemFactsAnswer.answer),
            ("ItemDatesVectors", ItemDatesAnswer.answer),
            ("ListPurposeVectors", ListPurposeAnswer.answer),
            ("ListMenuVectors", ListPurposeAnswer.menu),
            ("PlaceMatchVectors", PlaceMatchAnswer.answer),
            ("ItemDetailsVectors", ItemDetailsAnswer.answer),
            ("TextBlocksVectors", TextBlocksAnswer.answer),
            ("AmountSignVectors", { ["text": AmountSigns.settled($0["text"] as! String, by: $0["others"] as! [[String]])] }),
        ] {
            let data = try Data(contentsOf: URL(fileURLWithPath: "\(folder)/\(file).json"))
            let cases = (try JSONSerialization.jsonObject(with: data) as! [String: Any])["cases"] as! [[String: Any]]
            let before = failures.count
            for test in cases {
                compare(test["expected"]!, answer(test["input"] as! [String: Any]), test["name"] as! String, into: &failures)
            }
            print("\(file): \(cases.count) cases, \(failures.count - before) differences")
        }
        let speed = ListPurposeSpeed.seconds()
        print("2,000 lists, 20,000 items: \(speed)")
        if max(speed.profiles, speed.suggest, speed.cluster) > 5 { failures.append("filing is too slow") }
        failures.forEach { print($0) }
        if !failures.isEmpty { exit(1) }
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
