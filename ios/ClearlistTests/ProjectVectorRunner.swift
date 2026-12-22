//
//  ProjectVectorRunner.swift
//  The project summary's shared cases (`ProjectVectors.json`), read and checked with no test framework, so the app's tests and
//  scripts/check-projects.sh (macOS, no simulator) run the same ones. Android reads the same file.
//

import Foundation
#if canImport(Clearlist)
@testable import Clearlist
#endif

enum ProjectVectorRunner {
    struct Result {
        var checked = 0
        var failures: [String] = []
    }

    private struct Fail: Error { let text: String }

    static func run(_ data: Data) -> Result {
        var result = Result()
        guard let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any], let cases = root["cases"] as? [[String: Any]], !cases.isEmpty else {
            result.failures.append("ProjectVectors.json has no cases")
            return result
        }
        for item in cases {
            result.checked += 1
            let name = item["name"] as? String ?? "?"
            do {
                let tasks = try (item["tasks"] as? [[String: Any]] ?? []).map(task), costs = try (item["costs"] as? [[String: Any]] ?? []).map(cost)
                // Backwards too: nothing depends on the order the records come in.
                for backwards in [false, true] {
                    let made = ProjectSummary.make(
                        me: item["me"] as? String, now: try whole(item, "now"), startOfTomorrow: try whole(item, "startOfTomorrow"),
                        tasks: backwards ? tasks.reversed() : tasks, costs: backwards ? costs.reversed() : costs,
                        budget: try (item["budget"] as? [String: Any]).map { ProjectBudget(minor: try whole($0, "minor"), currency: try text($0, "currency")) },
                        linkStates: item["linkStates"] as? [String] ?? [])
                    try compare(made, item["expected"])
                }
            } catch let error as Fail {
                result.failures.append("\(name): \(error.text)")
            } catch {
                result.failures.append("\(name): \(error)")
            }
        }
        return result
    }

    /// Every key of the summary, against the expected object: a value the summary leaves out (nil) isn't in it.
    private static func compare(_ made: ProjectSummary, _ expected: Any?) throws {
        guard let expected = expected as? [String: Any],
              let got = try JSONSerialization.jsonObject(with: JSONEncoder().encode(made)) as? [String: Any] else { throw Fail(text: "no expected object") }
        for key in Set(got.keys).union(expected.keys).sorted() {
            guard let l = got[key] as? NSObject, let r = expected[key] as? NSObject, l == r else {
                throw Fail(text: "\(key): got \(got[key] ?? "nothing"), expected \(expected[key] ?? "nothing")")
            }
        }
    }

    // MARK: - Reading a case

    private static let taskKeys: Set = ["id", "isDone", "isCrossedOut", "isWaiting", "assigneeID", "assigneeName", "due", "sortOrder"]
    private static let costKeys: Set = ["id", "kind", "minor", "currency"]

    private static func task(_ raw: [String: Any]) throws -> ProjectTask {
        try known(raw, taskKeys)
        return ProjectTask(id: try text(raw, "id"), isDone: raw["isDone"] as? Bool ?? false, isCrossedOut: raw["isCrossedOut"] as? Bool ?? false,
                           isWaiting: raw["isWaiting"] as? Bool ?? false, assigneeID: raw["assigneeID"] as? String, assigneeName: raw["assigneeName"] as? String,
                           due: raw["due"] == nil ? nil : try whole(raw, "due"), sortOrder: raw["sortOrder"] as? Int ?? 0)
    }

    private static func cost(_ raw: [String: Any]) throws -> ProjectCost {
        try known(raw, costKeys)
        guard let kind = ProjectCost.Kind(rawValue: try text(raw, "kind")) else { throw Fail(text: "unknown kind") }
        return ProjectCost(id: try text(raw, "id"), kind: kind, minor: raw["minor"] == nil ? nil : try whole(raw, "minor"), currency: raw["currency"] as? String)
    }

    /// A misspelt key would test nothing.
    private static func known(_ raw: [String: Any], _ keys: Set<String>) throws {
        if let key = raw.keys.first(where: { !keys.contains($0) }) { throw Fail(text: "unknown key \(key)") }
    }

    private static func text(_ raw: [String: Any], _ key: String) throws -> String {
        guard let value = raw[key] as? String else { throw Fail(text: "missing text \(key)") }
        return value
    }

    private static func whole(_ raw: [String: Any], _ key: String) throws -> Int64 {
        guard let value = raw[key] as? Int64 else { throw Fail(text: "missing whole number \(key)") }
        return value
    }
}
