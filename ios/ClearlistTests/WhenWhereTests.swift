//
//  WhenWhereTests.swift
//  ClearlistTests
//
//  Location at capture and date reminders (V2 A12, UNI-05 and UNI-06): the shared cases, then what the phone keeps,
//  sends and schedules. Made-up data only.
//

import Foundation
import SwiftData
import Testing
import UserNotifications
@testable import Clearlist

@MainActor @Suite struct WhenWhereTests {

    private struct Vectors: Decodable {
        struct Without: Decodable { var name: String; var reminders: [ItemReminder]; var others: [Int]; var hasCancelBy: Bool; var zone: String; var expected: [String] }
        struct Undelivered: Decodable { var name: String; var reminders: [ItemReminder]; var ledger: [String: Int]; var now: Int; var expected: [String] }
        struct Ledger: Decodable { var name: String; var old: [String: Int]; var scheduled: [String: Int]; var now: Int; var expected: [String: Int] }
        struct Usable: Decodable { var name: String; var fix: PlaceMatch.Fix; var takenAt: Int; var expected: Bool }
        struct Degrees: Decodable { var value: Double; var expected: String }
        struct Search: Decodable { var name: String; var facts: InboxJSON; var title: String; var expected: String? }
        struct Poster: Decodable { var name: String; var facts: InboxJSON; var expected: Bool }
        struct Held: Decodable { var name: String; var reminders: [ItemReminder]; var hold: ReminderHold; var end: Int?; var now: Int; var expected: [String] }
        struct Choices: Decodable { var name: String; var now: Int; var end: Int; var time: String; var quietFrom: String?; var quietTo: String?; var zone: String; var expected: [[Choice]] }
        /// A choice's word or its time.
        enum Choice: Decodable, Equatable {
            case word(String), at(Int)
            init(from decoder: Decoder) throws {
                let value = try decoder.singleValueContainer()
                self = try (try? value.decode(Int.self)).map(Choice.at) ?? .word(value.decode(String.self))
            }
            var time: Int { if case .at(let at) = self { at } else { 0 } }
            var choice: SnoozeChoice? { if case .word(let word) = self { SnoozeChoice(rawValue: word) } else { nil } }
        }
        struct Time: Decodable { var name: String; var asked: SnoozeChoice; var choices: [[Choice]]; var expected: Int? }
        struct Next: Decodable { var name: String; var dated: [Int]; var others: [Int]; var now: Int; var expected: Int? }
        struct End: Decodable { var name: String; var facts: InboxJSON; var dateID: String; var day: String; var now: Int; var zone: String; var expected: Int? }
        var held: [Held]
        var snoozeChoices: [Choices]
        var snoozeTime: [Time]
        var next: [Next]
        var end: [End]
        var without: [Without]
        var undelivered: [Undelivered]
        var ledger: [Ledger]
        var usable: [Usable]
        var degrees: [Degrees]
        var searchName: [Search]
        var poster: [Poster]
    }

    @Test func theSharedCases() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("WhenWhereVectors.json")
        let v = try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: url))
        for t in v.held {
            #expect(ReminderPlan.held(t.reminders, hold: t.hold, end: t.end, now: t.now).map(\.id) == t.expected, "\(t.name)")
        }
        for t in v.snoozeChoices {
            let zone = try #require(TimeZone(identifier: t.zone))
            let out = ReminderPlan.snoozeChoices(now: t.now, end: t.end, time: t.time, quietFrom: t.quietFrom,
                                                 quietTo: t.quietTo, zone: zone)
            #expect(out.map { [.word($0.choice.rawValue), .at($0.at)] } == t.expected, "\(t.name)")
        }
        for t in v.snoozeTime {
            let choices = try t.choices.map { (choice: try #require($0[0].choice), at: $0[1].time) }
            #expect(ReminderPlan.snoozeTime(t.asked, among: choices) == t.expected, "\(t.name)")
        }
        for t in v.next { #expect(ReminderPlan.next(dated: t.dated, others: t.others, now: t.now) == t.expected, "\(t.name)") }
        for t in v.end {
            let zone = try #require(TimeZone(identifier: t.zone))
            #expect(ItemDates.end(dateID: t.dateID, day: t.day, facts: InboxFacts.read(t.facts), now: t.now, zone: zone)
                    == t.expected, "\(t.name)")
        }
        for t in v.without {
            let zone = try #require(TimeZone(identifier: t.zone))
            let out = ReminderPlan.without(t.reminders, others: t.others, hasCancelBy: t.hasCancelBy, zone: zone)
            #expect(out.map(\.id) == t.expected, "\(t.name)")
        }
        for t in v.undelivered {
            #expect(ReminderPlan.undelivered(t.reminders, ledger: t.ledger, now: t.now).map(\.id) == t.expected, "\(t.name)")
        }
        for t in v.ledger { #expect(ReminderPlan.ledger(t.old, scheduled: t.scheduled, now: t.now) == t.expected, "\(t.name)") }
        for t in v.usable { #expect(CapturePlace.usable(t.fix, takenAt: t.takenAt) == t.expected, "\(t.name)") }
        for t in v.degrees { #expect(CapturePlace.degrees(t.value) == t.expected, "\(t.value)") }
        for t in v.searchName { #expect(CapturePlace.searchName(InboxFacts.read(t.facts), title: t.title) == t.expected, "\(t.name)") }
        for t in v.poster { #expect(CapturePlace.isPoster(InboxFacts.read(t.facts)) == t.expected, "\(t.name)") }
    }

    private let fix = PlaceMatch.Fix(lat: 54.5, lon: -3.2, accuracy: 11.2, at: 1_800_000_000)

    @Test func whereAPhotoWasTakenStaysOnThePhoneAndCanBeRemoved() throws {
        let facts = CapturePlace.adding(fix, to: ItemFacts())
        let taken = try #require(CapturePlace.taken(facts))
        #expect((taken.lat, taken.lon, taken.accuracy) == ("54.50000", "-3.20000", "12"))
        // Once, and never twice.
        #expect(CapturePlace.adding(fix, to: facts) == facts)
        #expect(facts.sharedCopy(keep: Set(facts.shareableParts)).places.isEmpty)
        let text = try #require(facts.stored)
        UniversalColumns.$override.withValue(true) {
            #expect(ItemFactsWire.shared(text)?.contains("54.5") != true)
        }
        #expect(CapturePlace.taken(facts.remove("places:\(taken.id)")) == nil)
    }

    @Test func aChosenPlaceTakesANamelessOnesPlaceAndLeavesWhereThePhotoWasTaken() throws {
        var facts = CapturePlace.adding(fix, to: ItemFacts())
        facts = try #require(facts.setPlace(ItemFacts.Place(id: "", role: .event, name: "Kiln")))
        let chosen = try #require(CapturePlace.choosing(name: "The Kiln", address: "4 Mill Lane", lat: 54.5002, lon: -3.2,
                                                        maps: nil, in: facts))
        #expect(chosen.places.map(\.role) == [.taken, .event])
        #expect(chosen.places[1].name == "The Kiln")
        #expect(CapturePlace.isPlaced(chosen))
    }

    private func defaults() -> UserDefaults {
        let name = "WhenWhereTests.\(UUID().uuidString)"
        return UserDefaults(suiteName: name)!
    }

    @Test func aCapturesPlaceIsKeptForAMonthAndForgottenWithTheAccount() {
        let defaults = defaults()
        let store = CaptureLocationStore(defaults: defaults, scope: "a")
        let capture = UUID(), item = UUID()
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        store.add(.init(captureID: capture, fix: fix, takenAt: 1_800_000_000, lines: ["THE KILN"]), now: now)
        store.link(capture: capture, item: item)
        #expect(store.record(item: item, now: now)?.captureID == capture)
        #expect(CaptureLocationStore(defaults: defaults, scope: "b").record(capture: capture, now: now) == nil)
        store.add(.init(captureID: UUID(), fix: fix, takenAt: 1_800_000_000 + 31 * 86_400, lines: []),
                  now: now.addingTimeInterval(31 * 86_400))
        #expect(store.record(capture: capture) == nil)
        AccountDataMigration.removeDeletedAccountConsent(scope: "a", defaults: defaults)
        #expect(defaults.data(forKey: CaptureLocationStore.key("a")) == nil)
    }

    @Test func anOldCapturePlaceGoesOnReadingAndAtLaunchWithNoNewPhoto() {
        let defaults = defaults()
        let store = CaptureLocationStore(defaults: defaults, scope: "a")
        let capture = UUID(), item = UUID()
        let taken = 1_800_000_000
        let then = Date(timeIntervalSince1970: TimeInterval(taken))
        let later = then.addingTimeInterval(31 * 86_400)
        store.add(.init(captureID: capture, itemID: item, fix: fix, takenAt: taken, lines: []), now: then)
        #expect(store.record(capture: capture, now: then) != nil && store.record(item: item, now: then) != nil)
        #expect(store.record(capture: capture, now: later) == nil && store.record(item: item, now: later) == nil)
        CaptureLocationStore.prune(defaults: defaults, now: later)
        #expect(defaults.data(forKey: CaptureLocationStore.key("a")) == nil)
    }

    private func dated(_ context: ModelContext, role: String = "expires", day: String = "2027-03-10") -> (ClearList, ListItem) {
        let list = ClearList(name: "Cupboard", emoji: "📦", listType: .general)
        context.insert(list)
        let item = ListItem(name: "Voucher")
        context.insert(item)
        list.items.append(item)
        item.factsJSON = #"{"v":1,"dates":[{"id":"d1","role":"\#(role)","start":"\#(day)","exact":"day","basis":"printed"}]}"#
        return (list, item)
    }

    private func context() throws -> ModelContext {
        ModelContext(try ModelContainer(for: ClearList.self, ListItem.self,
                                        configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)))
    }

    /// 2027-01-15, 08:00 in London.
    private let now = Date(timeIntervalSince1970: 1_800_000_000)
    private let london = TimeZone(identifier: "Europe/London")!

    @Test func remindersAreOffUntilChosenAndTheItemsOwnChoiceWins() throws {
        let context = try context()
        let (list, item) = dated(context)
        let store = DateReminderStore(defaults: defaults())
        func requests() -> [String] {
            ItemReminders.requests(in: context, now: now, zone: london, myUserID: nil, store: store).map(\.request.identifier)
        }
        #expect(requests().isEmpty)
        var settings = ReminderSettings()
        settings.on = true
        settings.daysBefore = [1, 7]
        store.set(settings, list: list.id)
        let both = requests()
        #expect(both.count == 2)
        #expect(both.allSatisfy { $0.hasPrefix(NotificationService.dateReminderPrefix) })
        // The same again, never a second copy.
        #expect(requests() == both)
        var override = ReminderOverride()
        override.on = false
        store.set(override, item: item.id)
        #expect(requests().isEmpty)
        override.on = true
        override.daysBefore = [3]
        store.set(override, item: item.id)
        #expect(requests().count == 1)
        item.isChecked = true
        #expect(requests().isEmpty)
    }

    @Test func aChangedDateReplacesItsReminderAndADueReminderIsNotRepeated() throws {
        let context = try context()
        let (list, item) = dated(context)
        let store = DateReminderStore(defaults: defaults())
        var settings = ReminderSettings()
        settings.on = true
        store.set(settings, list: list.id)
        func ids() -> [String] {
            ItemReminders.requests(in: context, now: now, zone: london, myUserID: nil, store: store).map(\.reminder.id)
        }
        let before = ids()
        item.factsJSON = item.factsJSON?.replacingOccurrences(of: "2027-03-10", with: "2027-03-20")
        let after = ids()
        #expect(after.count == 1)
        #expect(before != after)
        item.dueDate = Date(timeIntervalSince1970: TimeInterval(try #require(
            ItemReminders.requests(in: context, now: now, zone: london, myUserID: nil, store: store).first).reminder.at))
        #expect(ids().isEmpty)
    }

    @Test func passedIsWorkedOutAndTheItemIsNotTouched() throws {
        let context = try context()
        let (_, item) = dated(context, day: "2027-01-10")
        let facts = item.factsJSON
        #expect(ItemReminders.passed([item], now: now, zone: london) == [item.id])
        #expect(ItemReminders.passed([item], now: Date(timeIntervalSince1970: 1_799_000_000), zone: london).isEmpty)
        #expect(item.factsJSON == facts)
        #expect(!item.isChecked && !item.isCrossedOut)
    }

    @Test func aSnoozedReminderSurvivesARelaunchComesOnceAndEndsWithTheItem() throws {
        let context = try context()
        let (list, item) = dated(context)
        let store = DateReminderStore(defaults: defaults())
        var settings = ReminderSettings()
        settings.on = true
        settings.followUps = 2
        settings.daysBefore = [7]
        store.set(settings, list: list.id)
        func pending(_ at: Date) -> [ItemReminder] {
            ItemReminders.requests(in: context, now: at, zone: london, myUserID: nil, store: store).map(\.reminder)
        }
        let first = try #require(pending(now).first)
        let came = Date(timeIntervalSince1970: TimeInterval(first.at + 60))
        store.ledger = [first.id: first.at]
        let facts = item.factsJSON
        ItemReminders.answer(ReminderResponse(thing: item.id, reminder: first, choice: .tomorrow), in: context, now: came,
                             zone: london, myUserID: nil, store: store)
        #expect(item.factsJSON == facts)
        // Read again from what was saved.
        let snoozed = pending(came).filter { $0.kind == "snooze" }
        #expect(snoozed.count == 1)
        let at = try #require(snoozed.first).at
        store.ledger = ReminderPlan.ledger(store.ledger, scheduled: [snoozed[0].id: at], now: Int(came.timeIntervalSince1970))
        #expect(pending(Date(timeIntervalSince1970: TimeInterval(at + 60))).allSatisfy { $0.kind != "snooze" })
        item.isChecked = true
        #expect(pending(came).isEmpty)
    }

    @Test func dismissingAReminderStopsItAndItsFollowUpsAndLeavesTheItem() throws {
        let context = try context()
        let (list, item) = dated(context)
        let store = DateReminderStore(defaults: defaults())
        var settings = ReminderSettings()
        settings.on = true
        settings.followUps = 2
        settings.daysBefore = [8]
        store.set(settings, list: list.id)
        func pending() -> [ItemReminder] {
            ItemReminders.requests(in: context, now: now, zone: london, myUserID: nil, store: store).map(\.reminder)
        }
        let all = pending()
        #expect(all.map(\.kind) == ["before", "followUp", "followUp"])
        let facts = item.factsJSON
        let response = try #require(ReminderResponse(action: ReminderResponse.dismiss, userInfo: [
            ReminderResponse.itemKey: item.id.uuidString, "reminderID": all[0].id, "reminderAt": all[0].at,
            "reminderDate": all[0].dateID, "reminderRole": all[0].role, "reminderDay": all[0].day,
        ]))
        ItemReminders.answer(response, in: context, now: now, zone: london, myUserID: nil, store: store)
        #expect(pending().isEmpty)
        #expect(item.factsJSON == facts && !item.isChecked)
        // A tap on the notification itself still opens the list.
        #expect(ReminderResponse(action: UNNotificationDefaultActionIdentifier, userInfo: [:]) == nil)
        #expect(ReminderResponse.category([.hour, .tomorrow, .week]) == "clearlist.dateReminder.hour.tomorrow")
    }

    @Test func aRowThatShowsAPassedItemHasPassedToo() throws {
        let context = try context()
        let (_, item) = dated(context, day: "2027-01-10")
        let other = ClearList(name: "Week", emoji: "🗓️", listType: .general)
        context.insert(other)
        let row = ListItem(name: "Voucher")
        row.sameItemID = item.id
        context.insert(row)
        other.items.append(row)
        #expect(ItemReminders.passed(other.items, in: context, now: now, zone: london) == [row.id])
        context.delete(item)
        try context.save()
        #expect(ItemReminders.passed(other.items, in: context, now: now, zone: london).isEmpty)
    }

    /// The item on its own list, and a row for it on another, as `ItemPlaces.show` leaves them; reminders on for both.
    private func inTwoLists(_ context: ModelContext, copyHasDates: Bool) -> (main: ListItem, copy: ListItem, store: DateReminderStore) {
        let (list, main) = dated(context)
        let other = ClearList(name: "Gifts", emoji: "🎁", listType: .general)
        context.insert(other)
        let copy = ListItem(name: "Voucher")
        context.insert(copy)
        other.items.append(copy)
        copy.sameItemID = main.id
        if copyHasDates { copy.factsJSON = main.factsJSON }
        let store = DateReminderStore(defaults: defaults())
        var settings = ReminderSettings()
        settings.on = true
        store.set(settings, list: list.id)
        store.set(settings, list: other.id)
        return (main, copy, store)
    }

    private func requests(_ context: ModelContext, _ store: DateReminderStore) -> [(reminder: ItemReminder, request: UNNotificationRequest)] {
        ItemReminders.requests(in: context, now: now, zone: london, myUserID: nil, store: store)
    }

    @Test func anItemInTwoListsRemindsOnce() throws {
        let context = try context()
        let (main, _, store) = inTwoLists(context, copyHasDates: false)
        let found = requests(context, store)
        #expect(found.count == 1)
        #expect(found.first?.reminder.id.hasPrefix(main.id.uuidString.lowercased()) == true)
    }

    @Test func aSharedCopyThatCarriesTheDatesDoesNotRemindAgain() throws {
        let context = try context()
        let (main, _, store) = inTwoLists(context, copyHasDates: true)
        #expect(requests(context, store).count == 1)
        // The item's own choice covers its copies.
        var off = ReminderOverride()
        off.on = false
        store.set(off, item: main.id)
        #expect(requests(context, store).isEmpty)
    }

    @Test func afterTheItemIsDeletedOneRowTakesOverAndRemindsOnce() throws {
        let context = try context()
        let (main, copy, store) = inTwoLists(context, copyHasDates: false)
        let first = try #require(requests(context, store).first).reminder
        // Delivered before the item was deleted.
        store.ledger = [first.id: Int(now.timeIntervalSince1970) - 60]
        ItemPlaces.handOver([main], in: context, reminders: store)
        main.list?.removeItem(main)
        context.delete(main)
        #expect(copy.sameItemID == nil && copy.factsJSON != nil)
        #expect(requests(context, store).isEmpty)
        store.ledger = [:]
        #expect(requests(context, store).count == 1)
    }

    @Test func copiesLeftWithoutTheirItemRemindOnceBetweenThem() throws {
        let context = try context()
        let (main, copy, store) = inTwoLists(context, copyHasDates: true)
        let second = ListItem(name: "Voucher")
        context.insert(second)
        try #require(copy.list).items.append(second)
        second.sameItemID = main.id
        second.factsJSON = copy.factsJSON
        main.list?.removeItem(main)
        context.delete(main)
        #expect(requests(context, store).count == 1)
    }
}
