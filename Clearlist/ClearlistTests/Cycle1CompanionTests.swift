import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct Cycle1CompanionTests {

    // MARK: AI permissions

    @Test func aiSubPermissionsFollowSettingsDefaultsOnceTheMasterSwitchIsOn() throws {
        let suiteName = "cycle1.ai.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let keys = [AISettings.addingItemsKey, AISettings.readingListsKey, AISettings.readingSpendingKey,
                     AISettings.creatingListsKey, AISettings.checkingOffKey]

        #expect(keys.allSatisfy { !AISettings.allows($0, in: defaults) })

        // Settings shows every sub-toggle ON but never writes it until touched.
        defaults.set(true, forKey: AISettings.masterKey)
        #expect(keys.allSatisfy { AISettings.allows($0, in: defaults) })

        defaults.set(false, forKey: AISettings.checkingOffKey)
        #expect(!AISettings.allows(AISettings.checkingOffKey, in: defaults))
        #expect(AISettings.allows(AISettings.addingItemsKey, in: defaults))

        defaults.set(false, forKey: AISettings.masterKey)
        #expect(!AISettings.allows(AISettings.addingItemsKey, in: defaults))
        #expect(!AISettings.allows(AISettings.addingItemsKey, in: nil))
    }

    // MARK: Primary list

    private func snapshot(_ id: String, pinned: Bool = false, readOnly: Bool? = false) -> WidgetListSnapshot {
        WidgetListSnapshot(id: id, name: id, emoji: "🛒", accentColorHex: "#34C759", isPinned: pinned,
                           items: [], accountScope: "alice", isReadOnly: readOnly)
    }

    @Test func primaryListPrefersGroceryThenPinnedThenFirst() {
        let lists = [snapshot("todo"), snapshot("packing", pinned: true), snapshot("grocery")]
        #expect(WidgetListSnapshot.primary(in: lists, groceryID: "grocery")?.id == "grocery")
        // A deleted/archived grocery list (or none recorded) falls back instead of failing.
        #expect(WidgetListSnapshot.primary(in: lists, groceryID: "deleted")?.id == "packing")
        #expect(WidgetListSnapshot.primary(in: lists, groceryID: nil)?.id == "packing")
        #expect(WidgetListSnapshot.primary(in: [snapshot("a"), snapshot("b")], groceryID: "")?.id == "a")
        #expect(WidgetListSnapshot.primary(in: [], groceryID: "grocery") == nil)
    }

    @Test func writesNeverTargetAViewOnlyList() {
        let lists = [snapshot("shared", pinned: true, readOnly: true), snapshot("legacy", readOnly: nil), snapshot("mine")]
        #expect(WidgetListSnapshot.primary(in: lists, groceryID: "shared")?.id == "shared")
        #expect(WidgetListSnapshot.primary(in: lists, groceryID: "shared", writable: true)?.id == "mine")
        #expect(WidgetListSnapshot.primary(in: [snapshot("shared", readOnly: true), snapshot("legacy", readOnly: nil)],
                                           groceryID: "shared", writable: true) == nil)
    }

    // MARK: Companion check-off attribution

    @Test func companionCheckOffOnASharedListIsAttributedLikeAnInAppCheck() {
        let list = ClearList(name: "Shared")
        list.isSharedRemotely = true
        list.shareRole = "owner"
        let item = ListItem(name: "Milk")
        item.list = list
        func toggle(_ checked: Bool) -> ToggleQueueItem {
            ToggleQueueItem(listID: list.id.uuidString, itemID: item.id.uuidString, targetChecked: checked, requestedAt: .now)
        }
        #expect(ExtensionItemMutation.apply(toggle(true), to: item))
        #expect(item.checkedBy == SharedListSyncEngine.shared.myDisplayNameIfLoaded)
        #expect(ExtensionItemMutation.apply(toggle(false), to: item))
        #expect(item.checkedBy == nil)

        // Personal lists never show "checked by".
        list.isSharedRemotely = false
        #expect(ExtensionItemMutation.apply(toggle(true), to: item))
        #expect(item.isChecked && item.checkedBy == nil)
    }
}
