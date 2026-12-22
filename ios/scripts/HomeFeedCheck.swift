// Runs HomeFeedVectors.json on macOS (scripts/check-homefeed.sh).
import Foundation

/// `TripTime.days` reads it; nothing here calls that, and the real one needs the list model.
enum EventRange {
    nonisolated static func days(start: Date, end: Date?, in zone: TimeZone, limit: Int) -> [String] { fatalError("not used") }
}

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
