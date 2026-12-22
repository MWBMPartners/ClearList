//
//  RulesLine.swift
//
//  The apps' own shared rules for the bench: one JSON question a line in, one JSON answer a line out. Compiled by rules.mjs
//  with ios/scripts/UniversalAnswers.swift, whose answers these are; nothing is decided here.
//

import Foundation

@main
struct RulesLine {
    static func main() {
        while let line = readLine() {
            let question = (try? JSONSerialization.jsonObject(with: Data(line.utf8))) as? [String: Any] ?? [:]
            var out: [String: Any] = [:]
            if let places = question["places"] as? [String: Any] { out["places"] = ListPurposeAnswer.answer(places) }
            if let dates = question["dates"] as? [String: Any] { out["dates"] = ItemDatesAnswer.answer(dates) }
            print(String(decoding: try! JSONSerialization.data(withJSONObject: out), as: UTF8.self))
            fflush(stdout)
        }
    }
}
