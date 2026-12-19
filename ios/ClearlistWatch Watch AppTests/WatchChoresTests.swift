//
//  WatchChoresTests.swift
//  ClearlistWatch Watch AppTests
//
//  What the Watch's screens decide (docs/widgets/DESIGN.md W35, §8.1, §8.4, §8.5): the List Rules as the snapshot's
//  `tick` says them, "Tick next", Home, Shopping mode and the chores model over the Watch's own snapshot.
//

import Foundation
import Testing
@testable import ClearlistWatch_Watch_App

struct WatchTickRuleTests {
    @Test func allowedAndPendingTapsAreOfferedRefusedAndWaitingAreNot() {
        #expect(WatchTick.isOffered(WatchFixtures.item("a", tick: "allowed")))
        #expect(WatchTick.isOffered(WatchFixtures.item("a", tick: "pending")))
        #expect(!WatchTick.isOffered(WatchFixtures.item("a", tick: "refused")))
        #expect(!WatchTick.isOffered(WatchFixtures.item("a", tick: "pending", pending: true)), "already waiting")
        #expect(!WatchTick.isOffered(WatchFixtures.item("a", checked: true, tick: "pending")), "a ticked item can't wait again")
        #expect(WatchTick.isOffered(WatchFixtures.item("a", checked: true, tick: "allowed")), "an allowed untick")
        #expect(!WatchTick.isOffered(WatchFixtures.item("a", checked: true, tick: "refused")))
    }

    @Test func aPhoneFromBeforeV2StillTicksAsItAlwaysDid() {
        #expect(WatchTick.isOffered(WatchFixtures.item("a", tick: nil)))
        #expect(!WatchTick.isOffered(WatchFixtures.item("a", tick: nil, pending: true)))
    }

    @Test func markersFollowTheRules() {
        #expect(WatchTick.marker(WatchFixtures.item("a", tick: "allowed")) == .button)
        #expect(WatchTick.marker(WatchFixtures.item("a", tick: "pending")) == .button)
        #expect(WatchTick.marker(WatchFixtures.item("a", tick: "pending", pending: true)) == .clock)
        #expect(WatchTick.marker(WatchFixtures.item("a", tick: "refused")) == .bullet)
    }

    @Test func tickNextIsTheFirstUntickedItemTheRulesOffer() {
        let list = WatchFixtures.list(scope: "s", items: [
            WatchFixtures.item("a", checked: true),
            WatchFixtures.item("b", tick: "refused"),
            WatchFixtures.item("c", tick: "pending", pending: true),
            WatchFixtures.item("d", tick: "pending"),
            WatchFixtures.item("e"),
        ])
        #expect(WatchTick.next(in: list)?.id == "d")
    }

    @Test func tickNextIsHiddenWhenNothingIsOfferedOrTheListIsReadOnly() {
        let none = WatchFixtures.list(scope: "s", items: [WatchFixtures.item("a", tick: "refused")])
        #expect(WatchTick.next(in: none) == nil)
        let viewOnly = WatchFixtures.list(scope: "s", items: [WatchFixtures.item("a")], readOnly: true)
        #expect(WatchTick.next(in: viewOnly) == nil)
        #expect(WatchTick.next(in: WatchFixtures.list(scope: "s", items: [])) == nil)
    }

    @Test func addingNeedsThePhoneToSayYes() {
        #expect(WatchTick.canAdd(WatchFixtures.list(scope: "s", items: [], canAdd: true)))
        #expect(!WatchTick.canAdd(WatchFixtures.list(scope: "s", items: [], canAdd: false)))
        #expect(!WatchTick.canAdd(WatchFixtures.list(scope: "s", items: [], canAdd: nil)))
        #expect(!WatchTick.canAdd(WatchFixtures.list(scope: "s", items: [], canAdd: true, readOnly: true)))
    }

    @Test func spokenTextBecomesNames() {
        #expect(WatchAdd.names(in: "eggs, milk and bread") == ["eggs", "milk", "bread"])
        #expect(WatchAdd.names(in: "  ") == [])
        #expect(WatchAdd.names(in: String(repeating: "a,", count: 40)).count == WatchAdd.maxNames)
        #expect(WatchAdd.names(in: String(repeating: "x", count: 500)).first?.count == WatchAdd.maxNameLength)
    }

    @Test func aTickShownBeforeTheAnswer() {
        let allowed = WatchToggle.shown(WatchFixtures.item("a", tick: "allowed"), targetChecked: true)
        #expect(allowed.isChecked && allowed.isPending == nil)
        let waits = WatchToggle.shown(WatchFixtures.item("a", tick: "pending"), targetChecked: true)
        #expect(!waits.isChecked && waits.isPending == true && waits.pendingMine == true)
        let untick = WatchToggle.shown(WatchFixtures.item("a", checked: true, tick: "allowed"), targetChecked: false)
        #expect(!untick.isChecked)
    }
}

struct WatchChoresModelTests {
    private let now = Date(timeIntervalSince1970: 1_800_000_000)

    /// A child's list: ticks wait for approval; the child isn't an admin.
    private var childList: WidgetListSnapshot {
        WatchFixtures.list(scope: "s", items: [
            WatchFixtures.item("c1", "Tidy room", tick: "pending", assigned: true),
            WatchFixtures.item("c2", "Dishes", checked: false, tick: "pending", pending: true, mine: true, assigned: true),
            WatchFixtures.item("c3", "Bins", checked: true, tick: "allowed", assigned: true),
        ], admin: false, approval: true, shared: true)
    }

    @Test func aChildSeesTheirChoresAndTheirCount() {
        let model = ChoresModel.make(lists: [childList], mode: .myChores, now: now)
        #expect(model.pane == .mine)
        #expect(model.mine.map(\.item.id) == ["c1", "c2"], "unticked chores, the waiting one included")
        #expect(model.done == 1 && model.waiting == 1 && model.total == 3)
        #expect(model.left == 1, "neither ticked nor waiting")
        #expect(WatchCopy.choresLeft(model.left) == "1 chore left")
    }

    @Test func anAdminSeesTheTicksToApproveOldestFirst() {
        let older = now.addingTimeInterval(-600), newer = now.addingTimeInterval(-60)
        let list = WatchFixtures.list(scope: "s", items: [
            WatchFixtures.item("n", pending: true, by: "Alex", pendingAt: newer),
            WatchFixtures.item("o", pending: true, by: "Sam", pendingAt: older),
            WatchFixtures.item("m", pending: true, mine: true, by: "Me"),
        ], admin: true, approval: true, shared: true)
        let model = ChoresModel.make(lists: [list], mode: .automatic, now: now)
        #expect(model.pane == .approvals)
        #expect(model.approvals.map(\.item.id) == ["o", "n"], "not the admin's own waiting tick")
        #expect(WatchCopy.ticksToApprove(2) == "2 ticks to approve")
    }

    @Test func nothingWaitingIsNothingToApprove() {
        let list = WatchFixtures.list(scope: "s", items: [WatchFixtures.item("a")], admin: true, approval: true, shared: true)
        #expect(ChoresModel.make(lists: [list], mode: .automatic, now: now).pane == .nothingToApprove)
        #expect(ChoresModel.make(lists: [], mode: .myChores, now: now).pane == .noChores)
    }

    @Test func theTopChoreIsTheFirstOneTheRulesOffer() {
        let model = ChoresModel.make(lists: [childList], mode: .myChores, now: now)
        #expect(model.mine.first { WatchTick.isOffered($0.item) }?.item.id == "c1")
    }
}

struct WatchHomeModelTests {
    private let now = Date(timeIntervalSince1970: 1_800_000_000)

    @Test func homeListsApprovalsChoresTheFeaturedListNextAndTheRest() {
        let groceries = WatchFixtures.list("G", scope: "s", items: [WatchFixtures.item("a"), WatchFixtures.item("b", checked: true)], name: "Groceries")
        let chores = WatchFixtures.list("C", scope: "s", items: [
            WatchFixtures.item("c1", pending: true, by: "Sam"),
            WatchFixtures.item("c2", assigned: true),
        ], admin: true, approval: true, shared: true, name: "Chores")
        let kid = WatchFixtures.list("K", scope: "s", items: [WatchFixtures.item("k1", tick: "pending", assigned: true)],
                                     admin: false, approval: true, shared: true, name: "Kid")
        let plan = WatchFixtures.plan("p1", start: now.addingTimeInterval(3_600))
        let model = WatchHomeModel.make(lists: [chores, groceries, kid], groceryID: "G", nowNext: [plan], now: now)
        #expect(model.approvals == 1)
        #expect(model.choresLeft == 1)
        #expect(model.featured?.id == "G")
        #expect(model.next?.planID == "p1")
        #expect(model.others.map(\.id) == ["C", "K"])
    }

    @Test func approvalsAndChoresAreHiddenWhenThereAreNone() {
        let groceries = WatchFixtures.list("G", scope: "s", items: [WatchFixtures.item("a")])
        let model = WatchHomeModel.make(lists: [groceries], groceryID: "G", nowNext: [], now: now)
        #expect(model.approvals == 0)
        #expect(model.choresLeft == nil)
        #expect(model.next == nil)
        #expect(model.others.isEmpty)
        #expect(!model.isEmpty)
    }

    @Test func aPlanThatHasStartedIsNotNext() {
        let past = WatchFixtures.plan("old", start: now.addingTimeInterval(-60))
        let model = WatchHomeModel.make(lists: [], groceryID: "", nowNext: [past], now: now)
        #expect(model.next == nil)
        #expect(model.isEmpty)
    }
}

struct WatchShoppingModelTests {
    private func model(_ items: [WidgetItemSnapshot]) -> WatchShoppingModel {
        WatchShoppingModel(WatchFixtures.list(scope: "s", items: items))
    }

    @Test func theNextItemAndTheRestFollowTheSnapshotOrder() {
        let m = model([WatchFixtures.item("a", "Milk"), WatchFixtures.item("b", "Eggs"), WatchFixtures.item("c", "Ham", checked: true)])
        #expect(m.left == 2 && m.ticked == 1 && m.total == 3)
        #expect(m.current(skipping: [])?.id == "a")
        #expect(m.rest(after: m.current(skipping: [])).map(\.id) == ["b"])
        #expect(abs(m.progress - 1.0 / 3.0) < 0.001)
    }

    @Test func skippingMovesOnAndWrapsRoundWhenEverythingWasSkipped() {
        let m = model([WatchFixtures.item("a"), WatchFixtures.item("b")])
        #expect(m.current(skipping: ["a"])?.id == "b")
        #expect(m.current(skipping: ["a", "b"])?.id == "a")
    }

    @Test func aWaitingTickGoesToTheEndWithAClockAndIsNotLeft() {
        let m = model([WatchFixtures.item("a", tick: "pending", pending: true), WatchFixtures.item("b"), WatchFixtures.item("c")])
        #expect(m.left == 2)
        #expect(m.current(skipping: [])?.id == "b")
        #expect(m.rest(after: m.current(skipping: [])).map(\.id) == ["c", "a"])
        #expect(WatchTick.marker(m.waiting[0]) == .clock)
    }

    @Test func aRefusedItemIsNotOfferedToTick() {
        let m = model([WatchFixtures.item("a", tick: "refused"), WatchFixtures.item("b")])
        #expect(m.toGet.map(\.id) == ["b"])
    }

    @Test func theListIsDoneWhenNothingIsLeftToGet() {
        #expect(model([WatchFixtures.item("a", checked: true)]).isDone)
        #expect(model([WatchFixtures.item("a", tick: "pending", pending: true)]).isDone, "waiting for approval isn't left")
        #expect(!model([WatchFixtures.item("a")]).isDone)
        #expect(!model([]).isDone, "an empty list isn't done")
    }

    @Test func aTickFromSomeoneElseIsAnItemLeavingWhichWasNotOurs() {
        #expect(WatchShoppingModel.someoneElseTicked(before: ["a", "b"], after: ["b"], own: []))
        #expect(!WatchShoppingModel.someoneElseTicked(before: ["a", "b"], after: ["b"], own: ["a"]))
        #expect(!WatchShoppingModel.someoneElseTicked(before: ["a"], after: ["a", "b"], own: []), "an item arriving isn't a tick")
    }
}

struct WatchReviewOverlayTests {
    @Test func confirmTicksAndRejectClearsTheWait() {
        let list = WatchFixtures.list(scope: "s", items: [WatchFixtures.item("a", pending: true, by: "Sam"),
                                                          WatchFixtures.item("b", pending: true, by: "Sam")], admin: true)
        let confirm = ReviewQueueItem(listID: "l1", itemIDs: ["a"], action: "confirm", requestedAt: .now)
        let reject = ReviewQueueItem(listID: "l1", itemIDs: ["b"], action: "reject", requestedAt: .now)
        let shown = WatchReviewOverlay.apply([confirm, reject], to: [list])[0].items
        #expect(shown[0].isChecked && shown[0].isPending == nil && shown[0].pendingBy == nil)
        #expect(!shown[1].isChecked && shown[1].isPending == nil && shown[1].tick == "allowed")
    }

    @Test func anItemNotWaitingIsLeftAlone() {
        let list = WatchFixtures.list(scope: "s", items: [WatchFixtures.item("a")], admin: true)
        let confirm = ReviewQueueItem(listID: "L1", itemIDs: ["a"], action: "confirm", requestedAt: .now)
        #expect(WatchReviewOverlay.apply([confirm], to: [list]) == [list])
    }
}

struct WatchLookTests {
    @Test func theStyleComesFromThePhoneAndDefaultsToNative() {
        #expect(WatchLook(styleRaw: nil).style == .native)
        #expect(WatchLook(styleRaw: "soft").style == .soft)
        #expect(WatchLook(styleRaw: "nonsense").style == .native)
    }

    @Test func rowsFollowTheWristTable() {
        // §3.3: Native system default; Ledger no fill, square, hairline; Tint the list's fill; Soft surface 18; Compact surface 10.
        let native = WatchLook(styleRaw: "native", listHex: "#34C759")
        #expect(native.rowFill == nil && !native.hasRule)
        let ledger = WatchLook(styleRaw: "ledger", listHex: "#34C759")
        #expect(ledger.rowFill == nil && ledger.hasRule && ledger.rowRadius == 0)
        #expect(WatchLook(styleRaw: "tint", listHex: "#34C759").rowFill != nil)
        let soft = WatchLook(styleRaw: "soft", listHex: "#34C759")
        #expect(soft.rowFill != nil && soft.rowRadius == 18)
        let compact = WatchLook(styleRaw: "compact", listHex: "#34C759")
        #expect(compact.rowFill != nil && compact.rowRadius == 10)
        #expect(compact.rowSize == 15 && native.rowSize == 17, "row text 17 pt, Compact 15")
    }

    @Test func capitalsFollowTheStyle() {
        #expect(WatchLook(styleRaw: "ledger").label("To Get") == "TO GET")
        #expect(WatchLook(styleRaw: "tint").label("To Get") == "To Get")
    }
}
