//
//  CompanionRulesTests.swift
//  ClearlistTests
//
//  Companion writes obey the List Rules on the phone (docs/widgets/DESIGN.md W11, W16; iOS bug 1.54): a queued widget, Watch
//  or Live Activity tick is refused, held for approval or applied as an in-app tick would be, and the toggle intent only
//  queues what the snapshot offers. No network. Android ports each under the same name (`ListRepository.applyCompanionToggle`).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private let alex = "00000000-0000-4000-a000-000000000001"
private let sam = "00000000-0000-4000-a000-000000000002"
private let someTime = Date(timeIntervalSince1970: 1_800_000_000)

private func editor() -> ItemActor { ItemActor(role: "editor", isAdmin: false, userID: sam) }
private let admin = ItemActor(role: "editor", isAdmin: true, userID: alex)
private let viewer = ItemActor(role: "viewer", isAdmin: false, userID: sam)

@MainActor
private struct Board {
    let container: ModelContainer
    let context: ModelContext
    let list: ClearList

    init(rules: ListRules, shared: Bool = true) throws {
        container = try ModelContainer(for: ClearList.self,
                                       configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        context = ModelContext(container)
        list = ClearList(name: "Chores")
        if shared {
            list.isSharedRemotely = true
            list.shareRole = "editor"
            list.sharedAccountScope = "acct"
        }
        list.rules = rules
        context.insert(list)
    }

    func item(_ name: String, by author: String? = alex, checked: Bool = false) -> ListItem {
        let item = ListItem(name: name, isChecked: checked, sortOrder: list.items.count)
        item.list = list
        item.addedByUserID = author
        context.insert(item)
        return item
    }

    func toggle(_ item: ListItem, to checked: Bool) -> ToggleQueueItem {
        ToggleQueueItem(listID: list.id.uuidString, itemID: item.id.uuidString, targetChecked: checked, requestedAt: someTime)
    }
}

@MainActor
@Suite struct CompanionRulesTests {
    @Test func aRefusedTickLeavesTheItemAlone() throws {
        let board = try Board(rules: ListRules(membersTick: false))
        let milk = board.item("Milk")
        let applied = ExtensionItemMutation.apply(board.toggle(milk, to: true), to: milk, actor: editor(), me: sam, name: "Sam")
        #expect(!applied && !milk.isChecked && !milk.isTickPending && milk.checkedAt == nil)
    }

    @Test func aTickUnderApprovalWaitsLikeAnInAppTick() throws {
        let board = try Board(rules: .chores)
        let milk = board.item("Milk")
        let applied = ExtensionItemMutation.apply(board.toggle(milk, to: true), to: milk, actor: editor(), me: sam, name: "Sam")
        #expect(applied)
        // The item is not ticked, and it waits, signed by the person, as `askTick` leaves it.
        #expect(!milk.isChecked && milk.isTickPending)
        #expect(milk.tickPendingBy == sam && milk.tickPendingName == "Sam" && milk.tickPendingAt == someTime)
        #expect(milk.tickAsked == true)
    }

    @Test func aSecondTapOnAWaitingItemChangesNothing() throws {
        let board = try Board(rules: .chores)
        let milk = board.item("Milk")
        _ = ExtensionItemMutation.apply(board.toggle(milk, to: true), to: milk, actor: editor(), me: sam, name: "Sam")
        let again = ExtensionItemMutation.apply(board.toggle(milk, to: true), to: milk, actor: editor(), me: sam, name: "Sam")
        #expect(!again && milk.isTickPending && !milk.isChecked)
    }

    @Test func anAdminsTickStandsEvenUnderApproval() throws {
        let board = try Board(rules: .chores)
        let milk = board.item("Milk", by: sam)
        #expect(ExtensionItemMutation.apply(board.toggle(milk, to: true), to: milk, actor: admin, me: alex, name: "Alex"))
        #expect(milk.isChecked && !milk.isTickPending && milk.checkedAt == someTime)
    }

    @Test func anAllowedTickStands() throws {
        let board = try Board(rules: .everyday)
        let milk = board.item("Milk")
        #expect(ExtensionItemMutation.apply(board.toggle(milk, to: true), to: milk, actor: editor(), me: sam, name: "Sam"))
        #expect(milk.isChecked && !milk.isTickPending)
    }

    @Test func aMemberMayTickTheirOwnItemWhenMembersMayNot() throws {
        let board = try Board(rules: ListRules(membersTick: false))
        let mine = board.item("Mine", by: sam)
        #expect(ExtensionItemMutation.apply(board.toggle(mine, to: true), to: mine, actor: editor(), me: sam, name: "Sam"))
        #expect(mine.isChecked)
    }

    @Test func anUntickTheRulesRefuseLeavesTheItemTicked() throws {
        let board = try Board(rules: ListRules(membersTick: false))
        let done = board.item("Done", by: alex, checked: true)
        #expect(!ExtensionItemMutation.apply(board.toggle(done, to: false), to: done, actor: editor(), me: sam, name: "Sam"))
        #expect(done.isChecked)
        let own = board.item("Own", by: sam, checked: true)
        #expect(ExtensionItemMutation.apply(board.toggle(own, to: false), to: own, actor: editor(), me: sam, name: "Sam"))
        #expect(!own.isChecked)
    }

    @Test func aViewerChangesNothing() throws {
        let board = try Board(rules: .everyday)
        let milk = board.item("Milk")
        #expect(!ExtensionItemMutation.apply(board.toggle(milk, to: true), to: milk, actor: viewer, me: sam, name: "Sam"))
        #expect(!milk.isChecked)
    }

    @Test func aPersonalListIsNeverHeld() throws {
        let board = try Board(rules: .chores, shared: false)
        let milk = board.item("Milk", by: nil)
        // The rules only bind a shared list, so a personal list ticks directly, as before.
        #expect(ExtensionItemMutation.apply(board.toggle(milk, to: true), to: milk, actor: viewer, me: sam, name: "Sam"))
        #expect(milk.isChecked)
    }

    // MARK: The toggle intent's guard (W16)

    @Test func theIntentOffersATapOnlyWhenTheSnapshotSaysSo() {
        func item(_ tick: String?, checked: Bool = false, pending: Bool? = nil) -> WidgetItemSnapshot {
            WidgetItemSnapshot(id: "i", name: "Milk", emoji: "", quantity: 1, unit: "each", isChecked: checked, isPending: pending, tick: tick)
        }
        #expect(ToggleItemIntent.tapIsOffered(item("allowed")))
        #expect(ToggleItemIntent.tapIsOffered(item("allowed", checked: true)))
        #expect(ToggleItemIntent.tapIsOffered(item("pending")))
        #expect(!ToggleItemIntent.tapIsOffered(item("pending", pending: true)), "an item already waiting has no tap target")
        #expect(!ToggleItemIntent.tapIsOffered(item("refused")))
        #expect(!ToggleItemIntent.tapIsOffered(item(nil)), "a snapshot from before v2 offers nothing")
    }
}
