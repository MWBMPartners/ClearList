import Testing
import Foundation
@testable import Clearlist

/// docs/widgets/DESIGN.md §4.4 and §11.3: the shared vectors again inside the app's test host (`scripts/check-widgets.sh` runs
/// them on macOS without a simulator), plus the few behaviours a vector can't hold.
@Suite struct WidgetModelsTests {
    private static func vectors() throws -> Data {
        let url = Bundle(for: WidgetVectorsBundleToken.self).url(forResource: "WidgetVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("WidgetVectors.json")
        return try Data(contentsOf: url)
    }

    @Test func everySharedVectorHolds() throws {
        let result = WidgetVectorRunner.run(try Self.vectors())
        for group in WidgetVectorRunner.groups { #expect((result.perGroup[group] ?? 0) > 0, "\(group) has no cases") }
        #expect(result.failures.isEmpty, "\(result.failures.joined(separator: "\n"))")
        #expect(result.checked > 100)
    }

    @Test func theKindsAreDistinctAndTheSnapshotFeedsFour() {
        let all = [WidgetKinds.list, WidgetKinds.today, WidgetKinds.group, WidgetKinds.chores, WidgetKinds.inbox, WidgetKinds.nowNext]
        #expect(Set(all).count == all.count)
        #expect(WidgetKinds.snapshotFed == [WidgetKinds.list, WidgetKinds.today, WidgetKinds.group, WidgetKinds.chores])
    }

    @Test func timelinesNeverRunBackwards() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let dates = WidgetTimelines.listDates(eventDate: now.addingTimeInterval(7_200), dueDates: [now], now: now, calendar: .current)
        #expect(dates == dates.sorted() && Set(dates).count == dates.count && dates.first == now)
    }
}

private final class WidgetVectorsBundleToken {}
