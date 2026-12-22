import Foundation
import Testing
@testable import Clearlist

private final class ProjectVectorsBundleToken {}

/// The project summary's shared cases (`ProjectVectors.json`); scripts/check-projects.sh runs the same ones on macOS.
@Suite struct ProjectSummaryTests {
    @Test func everySharedVectorHolds() throws {
        let url = Bundle(for: ProjectVectorsBundleToken.self).url(forResource: "ProjectVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("ProjectVectors.json")
        let result = ProjectVectorRunner.run(try Data(contentsOf: url))
        #expect(result.failures.isEmpty, "\(result.failures.joined(separator: "\n"))")
        #expect(result.checked > 0)
    }
}
