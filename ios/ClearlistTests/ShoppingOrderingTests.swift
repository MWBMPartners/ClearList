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
}
