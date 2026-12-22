import Foundation
import Testing
@testable import Clearlist

/// Learning from what a person files, over time, through the app's own memory and its storage: every case and every floor of
/// FilingLearningScenarios.json (made by supabase/eval/learning/make.mjs). Android's FilingLearningTest reads the same file,
/// and `bash ios/scripts/check-filing-learning.sh` prints the same curve without a simulator.
@MainActor
@Suite struct FilingLearningTests {
    @Test func theRightListComesFirstMoreOftenAsAPersonFilesAndEveryCaseHolds() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("FilingLearningScenarios.json")
        let bundled = Bundle(for: FilingLearningBundleToken.self).url(forResource: "FilingLearningScenarios", withExtension: "json")
        let suite = "FilingLearningTests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defaults.removePersistentDomain(forName: suite)
        defer { defaults.removePersistentDomain(forName: suite) }
        let outcome = FilingLearningRunner.run(try Data(contentsOf: bundled ?? url), defaults: defaults)
        print(outcome.lines.joined(separator: "\n"))
        #expect(outcome.failures.isEmpty, "\(outcome.failures.joined(separator: "\n"))")
    }
}

private final class FilingLearningBundleToken {}
