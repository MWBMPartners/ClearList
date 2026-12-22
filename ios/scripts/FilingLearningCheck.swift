//
//  FilingLearningCheck.swift
//  ClearList
//
//  Runs FilingLearningScenarios.json through the app's own learning code on macOS and prints the learning curve.
//  check-filing-learning.sh compiles it; with --exact it prints the curve as floors.json's `exact` wants it.
//

import Foundation

/// The app's `ListType` (ModelsEnums.swift) without its colours, which would drag in SwiftUI and the theme.
nonisolated enum ListType: String, Sendable { case grocery, todo, packing, gift, general }

@main
struct FilingLearningCheck {
    static func main() throws {
        let arguments = CommandLine.arguments
        let data = try Data(contentsOf: URL(fileURLWithPath: arguments[1]).appendingPathComponent("FilingLearningScenarios.json"))
        // A suite of its own, emptied before and after: nothing of the Mac's own settings is read or left behind.
        let suite = "clearlist.filing-learning-check.\(ProcessInfo.processInfo.processIdentifier)"
        let defaults = UserDefaults(suiteName: suite)!
        defaults.removePersistentDomain(forName: suite)
        defer { defaults.removePersistentDomain(forName: suite) }
        let outcome = FilingLearningRunner.run(data, defaults: defaults)
        if arguments.contains("--exact") {
            print(String(decoding: try JSONSerialization.data(withJSONObject: outcome.lines, options: [.prettyPrinted]), as: UTF8.self))
            return
        }
        outcome.lines.forEach { print($0) }
        outcome.failures.forEach { print("FAILED: \($0)") }
        print(outcome.failures.isEmpty ? "filing learning: every case and floor holds" : "filing learning: \(outcome.failures.count) failure(s)")
        if !outcome.failures.isEmpty { exit(1) }
    }
}
