import Foundation
import Testing
@testable import Clearlist

struct ShoppingOrderingTests {
    @Test func partialRouteKeepsEveryAvailableAisle() {
        let order = ShoppingItemOrdering.categories(
            preferred: [.dairy], available: [.produce, .dairy, .other]
        )
        #expect(order == [.dairy, .produce, .other])
    }

    @Test func repeatedRouteAislesNeverDuplicateRows() {
        let order = ShoppingItemOrdering.categories(
            preferred: [.dairy, .dairy, .frozen], available: [.dairy, .bakery]
        )
        #expect(order == [.dairy, .bakery])
    }

    @Test func remotelyRestoredItemIsVisibleAfterCollectionAnimation() {
        let item = ListItem(name: "Milk", isChecked: true)
        #expect(ShoppingItemOrdering.visibleItems([item], recentlyChecked: []).isEmpty)
        item.isChecked = false
        #expect(ShoppingItemOrdering.visibleItems([item], recentlyChecked: []).map(\.id) == [item.id])
    }

    @Test func collectedItemRemainsVisibleOnlyDuringFlash() {
        let item = ListItem(name: "Milk", isChecked: true)
        #expect(ShoppingItemOrdering.visibleItems([item], recentlyChecked: [item.id]).count == 1)
        #expect(ShoppingItemOrdering.visibleItems([item], recentlyChecked: []).isEmpty)
    }

    /// F3 §17: the shopper's own swipe on the last row still to get opens the summary; nothing else does.
    @Test func collectingTheLastRowStillToGetOpensTheSummary() {
        let milk = ListItem(name: "Milk", isChecked: true)
        let bread = ListItem(name: "Bread")
        // Milk collected, Bread still to get: not the last.
        #expect(!ShoppingItemOrdering.collectedTheLast(wasToGet: true, rows: [milk, bread]))
        // A crossed-out row isn't to get, so it doesn't hold the summary back.
        bread.crossedOutAt = Date()
        #expect(ShoppingItemOrdering.collectedTheLast(wasToGet: true, rows: [milk, bread]))
        // Collecting the crossed-out row itself (it wasn't to get) doesn't open it.
        bread.isChecked = true
        #expect(!ShoppingItemOrdering.collectedTheLast(wasToGet: false, rows: [milk, bread]))
        // Bread was to get and now everything is collected: the summary opens.
        bread.crossedOutAt = nil
        #expect(ShoppingItemOrdering.collectedTheLast(wasToGet: true, rows: [milk, bread]))
    }
}
