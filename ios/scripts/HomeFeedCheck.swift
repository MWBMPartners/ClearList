// Runs HomeFeedVectors.json on macOS (scripts/check-homefeed.sh).
import Foundation

@main
struct HomeFeedCheck {
    static func main() throws {
        let data = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
        let result = HomeFeedVectorRunner.run(data)
        for failure in result.failures { print("FAILED \(failure)") }
        print("\(result.checked) cases, \(result.failures.count) failed")
        exit(result.failures.isEmpty && result.checked > 0 ? 0 : 1)
    }
}
