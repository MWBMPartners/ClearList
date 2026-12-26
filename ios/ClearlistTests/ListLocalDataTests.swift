//
//  ListLocalDataTests.swift
//  ClearlistTests
//
//  What is kept beside a list goes with it and not before, and an account switch takes the old account's item reminders.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct ListLocalDataTests {
    private let defaults = UserDefaults(suiteName: "ListLocalDataTests.\(UUID().uuidString)")!

    private func keys(list: UUID, item: UUID) -> [String] {
        ["clearlist.listDetails.\(list.uuidString)", "clearlist.purpose.suggested.\(list.uuidString.lowercased())",
         DateReminderStore.listKey(list), DateReminderStore.itemKey(item)]
    }

    private func held(_ list: UUID, _ item: UUID) -> Int {
        let store = DateReminderStore(defaults: defaults)
        return keys(list: list, item: item).filter { defaults.object(forKey: $0) != nil }.count
            + (store.since[item.uuidString] == nil ? 0 : 1)
            + store.ledger.keys.filter { $0.hasPrefix(ItemDates.prefix(item: item.uuidString.lowercased())) }.count
    }

    @Test func aListsLocalDataGoesWhenTheListDoesAndNotBefore() throws {
        let container = try inMemory(ClearList.self)
        let context = ModelContext(container)
        let lists = [ClearList(name: "Cupboard"), ClearList(name: "Shed")]
        let items = [ListItem(name: "Jam"), ListItem(name: "Saw")]
        for (list, item) in zip(lists, items) {
            context.insert(list)
            context.insert(item)
            item.list = list
        }
        try context.save()
        let store = DateReminderStore(defaults: defaults)
        for (list, item) in zip(lists, items) {
            for key in keys(list: list.id, item: item.id) { defaults.set("words", forKey: key) }
            store.since[item.id.uuidString] = .init(mark: "m", at: 1)
            store.ledger[ItemDates.prefix(item: item.id.uuidString.lowercased()) + "d1.20270101.0"] = 1
        }
        let (gone, goneItem, kept, keptItem) = (lists[0].id, items[0].id, lists[1].id, items[1].id)

        ListLocalData.sweep(in: context, defaults: defaults)
        #expect(held(gone, goneItem) == 6 && held(kept, keptItem) == 6)

        context.delete(lists[0])
        try context.save()
        ListLocalData.sweep(in: context, defaults: defaults)
        #expect(held(gone, goneItem) == 0 && held(kept, keptItem) == 6)

        // A store with nothing in it has not loaded: nothing is forgotten.
        context.delete(lists[1])
        try context.save()
        ListLocalData.sweep(in: context, defaults: defaults)
        #expect(held(kept, keptItem) == 6)
    }

    /// The choices of an item kept in several lists are under the id its rows share, which may be no row's own.
    @Test func aSharedItemsChoicesLastWhileAnyRowShowsIt() throws {
        let context = ModelContext(try inMemory(ClearList.self))
        let list = ClearList(name: "Cupboard"), thing = UUID(), rows = [ListItem(name: "Jam"), ListItem(name: "Jam")]
        context.insert(list)
        for row in rows {
            context.insert(row)
            row.list = list
            row.sameItemID = thing
        }
        try context.save()
        for key in keys(list: list.id, item: thing) { defaults.set("words", forKey: key) }

        context.delete(rows[0])
        try context.save()
        ListLocalData.sweep(in: context, defaults: defaults)
        #expect(held(list.id, thing) == 4)

        context.delete(rows[1])
        try context.save()
        ListLocalData.sweep(in: context, defaults: defaults)
        #expect(held(list.id, thing) == 3, "the list's own choices stay")
    }

    @Test func anAccountSwitchTakesPendingAndDeliveredItemReminders() async {
        let center = FakeNotificationCenter()
        let service = NotificationService(center: center)
        center.seed(["clearlist.due.a", "clearlist.due.date.b", "clearlist.reset.x"])
        center.deliver(["clearlist.due.c", "clearlist.due.date.d", "clearlist.reset.y"])
        await service.accountSwitched(in: nil).value
        #expect(center.ids == ["clearlist.reset.x"])
        #expect(center.deliveredIDs == ["clearlist.reset.y"])
    }
}
