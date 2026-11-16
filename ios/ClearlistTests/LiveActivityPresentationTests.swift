import Foundation
import Testing
@testable import Clearlist

/// The shopping Live Activity leads with the next item to pick up, not a generic emoji.
@MainActor
@Suite struct LiveActivityPresentationTests {

    private typealias State = ShoppingActivityAttributes.ContentState

    private let attributes = ShoppingActivityAttributes(listID: "list", listName: "Groceries", listEmoji: "🛒",
                                                        totalItems: 12, accentColorHex: "#34C759", mode: .solo)

    private func item(_ name: String, _ emoji: String = "🥭", checked: Bool = false) -> LiveActivityItem {
        LiveActivityItem(id: name, listID: "list", name: name, emoji: emoji, isChecked: checked)
    }

    private func state(checked: Int = 3, items: [LiveActivityItem]?, total: Int? = 12) -> State {
        State(checkedCount: checked, currentAisle: "🍎 Produce", currentAisleItems: items, totalItems: total)
    }

    // MARK: Next item

    @Test func nextItemIsTheFirstUncheckedRow() {
        let rows = [item("Apples", checked: true), item("Mango"), item("Bananas")]
        #expect(state(items: rows).nextItemIndex == 1)
        #expect(state(items: rows).nextItem?.name == "Mango")
    }

    @Test func noNextItemWhenEverythingShownIsChecked() {
        #expect(state(items: [item("Apples", checked: true), item("Mango", checked: true)]).nextItem == nil)
    }

    @Test func noNextItemForAnEmptyOrMissingAisle() {
        #expect(state(items: []).nextItem == nil)
        #expect(state(items: nil).nextItem == nil)
        #expect(state(items: nil).nextItemIndex == nil)
    }

    // MARK: Expanded rows

    @Test func expandedRowsStartAtTheTopWhileTheNextItemIsAmongThem() {
        let rows = [item("A"), item("B"), item("C"), item("D"), item("E")]
        #expect(state(items: rows).islandRows(limit: 3).map(\.index) == [0, 1, 2])
        #expect(state(items: Array(rows.prefix(2))).islandRows(limit: 3).map(\.item.name) == ["A", "B"])
    }

    @Test func expandedRowsMoveAlongToKeepTheNextItemTappable() {
        let rows = [item("A", checked: true), item("B", checked: true), item("C", checked: true), item("D"), item("E")]
        #expect(state(items: rows).islandRows(limit: 3).map(\.index) == [1, 2, 3])
        let allTicked = rows.map { item($0.name, checked: true) }
        #expect(state(items: allTicked).islandRows(limit: 3).map(\.index) == [0, 1, 2])
    }

    @Test func expandedRowsHandleNoItemsAndNoRoom() {
        #expect(state(items: nil).islandRows(limit: 3).isEmpty)
        #expect(state(items: [item("A")]).islandRows(limit: 0).isEmpty)
        #expect(state(items: [item("A")]).islandRows(limit: -1).isEmpty)
    }

    // MARK: Presentation

    @Test func showsTheNextItemInsteadOfTheListEmoji() {
        let shown = ShoppingActivityPresentation(attributes, state(items: [item("Apples", "🍎", checked: true), item("Mango")]))
        #expect(shown.emoji == "🥭")
        #expect(shown.title == "Mango")
        #expect(shown.headline == "Next: Mango")
        #expect(shown.countText == "3/12")
        #expect(shown.accessibilityLabel == "Next item: Mango, 3 of 12 collected")
    }

    @Test func allCollectedShowsDone() {
        let shown = ShoppingActivityPresentation(attributes, state(checked: 12, items: nil))
        #expect(shown.isComplete)
        #expect(shown.emoji == "✅")
        #expect(shown.title == "All collected")
        #expect(shown.headline == "All collected")
        #expect(shown.countText == "12/12")
        #expect(shown.accessibilityLabel == "All 12 items collected")
    }

    @Test func withoutANextItemFallsBackToTheList() {
        let shown = ShoppingActivityPresentation(attributes, state(items: [item("Mango", checked: true)]))
        #expect(!shown.isComplete)
        #expect(shown.emoji == "🛒")
        #expect(shown.headline == "Groceries")
        #expect(shown.accessibilityLabel == "Groceries, 3 of 12 collected")
    }

    @Test func blankItemEmojiFallsBackToTheList() {
        let shown = ShoppingActivityPresentation(attributes, state(items: [item("Mango", " ")]))
        #expect(shown.emoji == "🛒")
        #expect(shown.title == "Mango")
    }

    @Test func countIsClampedAndPrefersTheLiveTotal() {
        let over = ShoppingActivityPresentation(attributes, state(checked: 15, items: nil, total: 10))
        #expect(over.countText == "10/10")
        #expect(over.fraction == 1)
        let startTotal = ShoppingActivityPresentation(attributes, state(checked: -2, items: nil, total: nil))
        #expect(startTotal.countText == "0/12")
        #expect(startTotal.fraction == 0)
        let empty = ShoppingActivityPresentation(attributes, state(checked: 0, items: nil, total: 0))
        #expect(!empty.isComplete)
        #expect(empty.fraction == 0)
    }
}

// MARK: - The activity's lifecycle, through a fake centre

#if canImport(ActivityKit) && os(iOS)
import SwiftData

/// The shopping, combined and receipt-scan activities: what starts, what updates and what ends,
/// without ActivityKit. A stale island is what goes wrong here.
@MainActor
@Suite struct ShoppingActivityLifecycleTests {

    private typealias Attributes = ShoppingActivityAttributes
    private typealias State = ShoppingActivityAttributes.ContentState

    @MainActor
    private final class FakeCentre: ShoppingActivityCentre {
        var areActivitiesEnabled = true
        var failRequests = false
        var running: [ShoppingActivitySnapshot] = []
        private(set) var updates: [(id: String, state: State, staleDate: Date?)] = []
        private(set) var ends: [(ids: [String], finalState: State?, dismissal: ShoppingActivityDismissal)] = []
        private var next = 0

        func activities() -> [ShoppingActivitySnapshot] { running }

        func request(attributes: Attributes, state: State, staleDate: Date) throws -> String {
            if failRequests { throw CocoaError(.featureUnsupported) }
            next += 1
            let id = "A\(next)"
            running.append(.init(id: id, attributes: attributes, state: state, staleDate: staleDate, isCurrent: true))
            return id
        }

        func update(_ id: String, state: State, staleDate: Date?) async {
            updates.append((id, state, staleDate))
            if let index = running.firstIndex(where: { $0.id == id }) {
                let old = running[index]
                running[index] = .init(id: id, attributes: old.attributes, state: state, staleDate: staleDate, isCurrent: old.isCurrent)
            }
        }

        func end(_ ids: [String], finalState: State?, dismissal: ShoppingActivityDismissal) async {
            ends.append((ids, finalState, dismissal))
            running.removeAll { ids.contains($0.id) }
        }

        func seed(_ id: String, mode: Attributes.ShoppingMode, listID: String = "L", total: Int = 4,
                  state: State = State(checkedCount: 0, currentAisle: nil), isCurrent: Bool = true) {
            running.append(.init(id: id, attributes: Attributes(listID: listID, listName: "Old", listEmoji: "🛒", totalItems: total,
                                                                accentColorHex: "#34C759", mode: mode),
                                 state: state, staleDate: nil, isCurrent: isCurrent))
        }
    }

    private func make(_ centre: FakeCentre) -> ShoppingActivityService {
        ShoppingActivityService(centre: centre, accountScope: { "scope-1" })
    }

    private func until(_ condition: () -> Bool) async {
        for _ in 0..<400 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    private func startCombined(_ service: ShoppingActivityService, checked: Int = 2) {
        service.startCombined(name: "Both lists", emoji: "🧺", totalItems: 9, checkedCount: checked, accentColorHex: "#FF9500")
    }

    // MARK: Combined shopping

    @Test func combinedShoppingStartsOneActivityForTheActiveAccount() {
        let centre = FakeCentre()
        startCombined(make(centre))
        #expect(centre.running.count == 1)
        let started = centre.running[0]
        #expect(started.attributes.mode == .combined)
        #expect(started.attributes.listName == "Both lists")
        #expect(started.attributes.listEmoji == "🧺")
        #expect(started.attributes.totalItems == 9)
        #expect(started.attributes.accentColorHex == "#FF9500")
        #expect(started.attributes.accountScope == "scope-1")
        #expect(started.state.checkedCount == 2)
        // Stale after 4 h.
        let stale = try! #require(started.staleDate)
        #expect(abs(stale.timeIntervalSinceNow - 4 * 3600) < 60)
    }

    @Test func startingShoppingEndsEarlierShoppingActivitiesButNotAReceiptScan() async {
        let centre = FakeCentre()
        centre.seed("old-solo", mode: .solo)
        centre.seed("old-combined", mode: .combined)
        let service = make(centre)
        let scanID = service.startReceiptScan()
        let scanActivity = centre.running.first { $0.attributes.mode == .receiptScan }!.id
        startCombined(service)
        await until { centre.running.count == 2 }
        let ids = Set(centre.running.map(\.id))
        #expect(ids.contains(scanActivity))
        #expect(!ids.contains("old-solo") && !ids.contains("old-combined"))
        #expect(centre.running.contains { $0.attributes.mode == .combined })
        _ = scanID
    }

    @Test func nothingStartsOrEndsWhenLiveActivitiesAreSwitchedOff() async {
        let centre = FakeCentre()
        centre.areActivitiesEnabled = false
        centre.seed("old", mode: .solo)
        let service = make(centre)
        startCombined(service)
        _ = service.startReceiptScan()
        service.update(checkedCount: 3, currentAisle: nil)
        try? await Task.sleep(for: .milliseconds(30))
        #expect(centre.running.map(\.id) == ["old"], "nothing new, and the earlier activity is left alone")
        #expect(centre.updates.isEmpty && centre.ends.isEmpty)
    }

    @Test func aFailedRequestLeavesNoActivityToUpdate() async {
        let centre = FakeCentre()
        centre.failRequests = true
        let service = make(centre)
        startCombined(service)
        service.update(checkedCount: 3, currentAisle: nil)
        service.end(checkedCount: 3, total: 9)
        try? await Task.sleep(for: .milliseconds(30))
        #expect(centre.running.isEmpty && centre.updates.isEmpty && centre.ends.isEmpty)
    }

    @Test func ticksUpdateTheShoppingActivityWithAtMostFiveAisleItems() async {
        let centre = FakeCentre()
        let service = make(centre)
        startCombined(service)
        let rows = (0..<8).map { LiveActivityItem(id: "i\($0)", listID: "L", name: "Item \($0)", emoji: "🥭", isChecked: false) }
        service.update(checkedCount: 4, currentAisle: "🍎 Produce", estimatedTotal: 12.5, aisleProgress: 1, totalAisles: 3,
                       currentAisleItems: rows, totalItems: 9)
        await until { !centre.updates.isEmpty }
        let update = centre.updates[0]
        #expect(update.id == centre.running[0].id)
        #expect(update.state.checkedCount == 4)
        #expect(update.state.currentAisle == "🍎 Produce")
        #expect(update.state.estimatedTotal == 12.5)
        #expect(update.state.aisleProgress == 1 && update.state.totalAisles == 3)
        #expect(update.state.currentAisleItems?.count == 5)
        #expect(update.state.totalItems == 9)
    }

    @Test func updatesBeforeAnyStartDoNothing() async {
        let centre = FakeCentre()
        let service = make(centre)
        service.update(checkedCount: 1, currentAisle: nil)
        service.end(checkedCount: 1, total: 2)
        try? await Task.sleep(for: .milliseconds(30))
        #expect(centre.updates.isEmpty && centre.ends.isEmpty)
    }

    @Test func soloShoppingCountsOnlyTheItemsInTheTrip() throws {
        let container = try ModelContainer(for: ClearList.self, ListItem.self, AppliedInboxOperation.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let list = ClearList(name: "Weekly")
        context.insert(list)
        let milk = ListItem(name: "Milk"), eggs = ListItem(name: "Eggs")
        list.addItem(milk)
        list.addItem(eggs)
        milk.isChecked = true
        let centre = FakeCentre()
        make(centre).start(for: list)
        let started = try #require(centre.running.first)
        #expect(started.attributes.mode == .solo)
        #expect(started.attributes.listID == list.id.uuidString)
        #expect(started.attributes.listName == "Weekly")
        #expect(started.attributes.totalItems == list.countedCount)
        #expect(started.state.checkedCount == list.checkedCount)
        #expect(started.state.checkedCount == 1)
    }

    // MARK: End

    @Test func doneShoppingShowsTheSummaryThenDismissesAfterFiveSeconds() async {
        let centre = FakeCentre()
        let service = make(centre)
        startCombined(service)
        let id = centre.running[0].id
        service.end(checkedCount: 8, total: 9)
        await until { !centre.ends.isEmpty }
        let end = centre.ends[0]
        #expect(end.ids == [id])
        #expect(end.finalState?.checkedCount == 8)
        #expect(end.finalState?.totalItems == 9)
        guard case .after(let date) = end.dismissal else { Issue.record("expected a lingering dismissal"); return }
        #expect(abs(date.timeIntervalSinceNow - 5) < 2)
        // The activity is no longer the service's: a second end or a tick does nothing.
        service.end(checkedCount: 9, total: 9)
        service.update(checkedCount: 9, currentAisle: nil)
        try? await Task.sleep(for: .milliseconds(30))
        #expect(centre.ends.count == 1 && centre.updates.isEmpty)
    }

    @Test func endAllEndsEverythingThereIsRightNowIncludingAScan() async {
        let centre = FakeCentre()
        centre.seed("left-behind", mode: .combined)
        let service = make(centre)
        _ = service.startReceiptScan()
        service.endAll()
        await until { centre.running.isEmpty }
        #expect(centre.running.isEmpty)
        #expect(centre.ends.last?.dismissal == .immediate)
        // Later starts are not ended by the earlier endAll.
        startCombined(service)
        try? await Task.sleep(for: .milliseconds(30))
        #expect(centre.running.count == 1)
    }

    @Test func endAllWithNothingRunningDoesNothing() async {
        let centre = FakeCentre()
        make(centre).endAll()
        try? await Task.sleep(for: .milliseconds(30))
        #expect(centre.ends.isEmpty)
    }

    // MARK: Receipt scan

    @Test func aReceiptScanHasItsOwnActivityAndToken() {
        let centre = FakeCentre()
        let token = make(centre).startReceiptScan()
        let started = centre.running[0]
        #expect(started.attributes.mode == .receiptScan)
        #expect(started.attributes.listID == token)
        #expect(started.attributes.listName == "Scanning Receipt")
        #expect(started.attributes.totalItems == 0)
        #expect(started.state.scanItemsFound == 0)
        #expect(started.attributes.accountScope == "scope-1")
    }

    @Test func scanProgressNeverLandsOnAShoppingTrip() async {
        let centre = FakeCentre()
        let service = make(centre)
        startCombined(service)
        let trip = centre.running[0].id
        let token = service.startReceiptScan()
        let scan = centre.running.first { $0.attributes.mode == .receiptScan }!.id
        service.updateReceiptScan(itemsFound: 3, storeName: "Tesco", scanID: token)
        await until { !centre.updates.isEmpty }
        #expect(centre.updates.map(\.id) == [scan])
        #expect(centre.updates[0].state.scanItemsFound == 3)
        #expect(centre.updates[0].state.scanStoreName == "Tesco")
        service.endReceiptScan(scanID: token)
        await until { !centre.ends.isEmpty }
        #expect(centre.ends[0].ids == [scan])
        #expect(centre.running.map(\.id) == [trip])
    }

    @Test func anOlderScanCannotTouchANewerScansActivity() async {
        let centre = FakeCentre()
        let service = make(centre)
        let first = service.startReceiptScan()
        let second = service.startReceiptScan()
        await until { centre.running.count == 1 && centre.running[0].attributes.listID == second }
        let current = centre.running[0].id
        service.updateReceiptScan(itemsFound: 9, storeName: "Old", scanID: first)
        service.endReceiptScan(scanID: first)
        try? await Task.sleep(for: .milliseconds(30))
        #expect(centre.updates.isEmpty)
        #expect(centre.running.map(\.id) == [current])
        // Without a token the current scan is addressed.
        service.updateReceiptScan(itemsFound: 1, storeName: nil)
        await until { !centre.updates.isEmpty }
        #expect(centre.updates.map(\.id) == [current])
    }

    @Test func startingAScanEndsAnEarlierScansActivityIncludingOneAnEarlierProcessLeft() async {
        let centre = FakeCentre()
        centre.seed("old-scan", mode: .receiptScan, listID: "gone")
        centre.seed("trip", mode: .solo)
        let service = make(centre)
        _ = service.startReceiptScan()
        await until { !centre.ends.isEmpty }
        #expect(centre.ends[0].ids == ["old-scan"])
        #expect(Set(centre.running.map(\.id)).contains("trip"))
        #expect(!centre.running.contains { $0.id == "old-scan" })
    }

    @Test func endingAScanWithNoneRunningDoesNothing() async {
        let centre = FakeCentre()
        make(centre).endReceiptScan()
        try? await Task.sleep(for: .milliseconds(30))
        #expect(centre.ends.isEmpty)
    }

    // MARK: Reflecting a tap

    private func tapState(checked: Bool = false) -> State {
        State(checkedCount: 1, currentAisle: "🍎 Produce",
              currentAisleItems: [LiveActivityItem(id: "milk", listID: "L", name: "Milk", emoji: "🥛", isChecked: checked)],
              totalItems: 4)
    }

    @Test func aTapWithNoShoppingScreenIsReflectedOnTheTappedActivity() async {
        let centre = FakeCentre()
        centre.seed("trip", mode: .solo, state: tapState())
        centre.seed("scan", mode: .receiptScan, state: tapState())
        centre.seed("ended", mode: .solo, state: tapState(), isCurrent: false)
        await make(centre).reflectTap(listID: "L", itemID: "milk", checked: true)
        #expect(centre.updates.map(\.id) == ["trip"])
        #expect(centre.updates[0].state.currentAisleItems?.first?.isChecked == true)
        #expect(centre.updates[0].state.checkedCount == 2)
    }

    @Test func aTapThatChangesNothingIsNotPushed() async {
        let centre = FakeCentre()
        centre.seed("trip", mode: .solo, state: tapState(checked: true))
        await make(centre).reflectTap(listID: "L", itemID: "milk", checked: true)
        #expect(centre.updates.isEmpty)
    }

    @Test func aRunningShoppingTripRefreshesItsOwnActivityInsteadOfReflectingTaps() async {
        let centre = FakeCentre()
        let service = make(centre)
        startCombined(service)
        await service.reflectTap(listID: "L", itemID: "milk", checked: true)
        #expect(centre.updates.isEmpty)
    }
}
#endif
