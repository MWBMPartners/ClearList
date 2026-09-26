import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct ExtensionItemMutationTests {
    @Test func viewerCannotCheckOffThroughAnExtension() {
        let list = ClearList(name: "Shared")
        list.isSharedRemotely = true
        list.shareRole = "viewer"
        let item = ListItem(name: "Milk")
        item.list = list
        let toggle = ToggleQueueItem(listID: list.id.uuidString, itemID: item.id.uuidString, targetChecked: true, requestedAt: .now)
        #expect(!ExtensionItemMutation.apply(toggle, to: item))
        #expect(!item.isChecked)
    }

    @Test func toggleMustMatchTheOwningList() {
        let list = ClearList(name: "Groceries")
        let item = ListItem(name: "Milk")
        item.list = list
        let toggle = ToggleQueueItem(listID: UUID().uuidString, itemID: item.id.uuidString, targetChecked: true, requestedAt: .now)
        #expect(!ExtensionItemMutation.apply(toggle, to: item))
        #expect(!item.isChecked)
    }

    @Test func checkAndUncheckKeepMetadataConsistent() {
        let list = ClearList(name: "Groceries")
        let item = ListItem(name: "Milk", checkedBy: "Previous shopper")
        item.list = list
        let date = Date(timeIntervalSince1970: 123456)
        #expect(ExtensionItemMutation.apply(ToggleQueueItem(listID: list.id.uuidString.lowercased(), itemID: item.id.uuidString, targetChecked: true, requestedAt: date), to: item))
        #expect(item.isChecked)
        #expect(item.checkedAt == date)
        #expect(item.checkedBy == nil)
        #expect(ExtensionItemMutation.apply(ToggleQueueItem(listID: list.id.uuidString, itemID: item.id.uuidString, targetChecked: false, requestedAt: date), to: item))
        #expect(!item.isChecked)
        #expect(item.checkedAt == nil)
    }
}
