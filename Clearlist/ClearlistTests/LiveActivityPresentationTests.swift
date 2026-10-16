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
