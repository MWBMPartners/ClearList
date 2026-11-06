//
//  CollaborationExtrasTests.swift
//  ClearlistTests
//
//  Due dates, event details and "who's coming", stars on chores lists, note
//  and shop alerts, muting, and which device reminds about a due item.
//

import Foundation
import SwiftData
import SwiftUI
import Testing
@testable import Clearlist

private func utc(_ string: String) -> Date {
    ISO8601DateFormatter().date(from: string) ?? .distantPast
}

private var gmt: Calendar {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = .gmt
    return calendar
}

private let gb = Locale(identifier: "en_GB")

@MainActor
@Suite struct CollaborationExtrasTests {

    // MARK: Sync

    @Test func dueDatesSyncAsAWholeSecondAndOnlyOnceSet() {
        let cake = ListItem(name: "Cake")
        let none = SyncedItemFields(cake)
        #expect(none.fullBodyFields["due_at"] == nil)
        cake.dueDate = utc("2026-10-25T18:00:00Z").addingTimeInterval(0.4)
        let due = SyncedItemFields(cake)
        #expect(due.dueAt == 1_792_951_200)
        #expect(due.fullBodyFields["due_at"] as? String == SupabaseTimestamp.string(from: utc("2026-10-25T18:00:00Z")))
        #expect(due.changes(since: none)["due_at"] as? String != nil)
        #expect(none.changes(since: due)["due_at"] is NSNull)
        // A rename from a collaborator keeps this device's new due date.
        var remote = none
        remote.name = "Chocolate cake"
        let merged = remote.merging(localEdits: due, since: none)
        #expect(merged.name == "Chocolate cake" && merged.dueAt == due.dueAt)
        let copy = ListItem(name: "Cake")
        merged.apply(to: copy)
        #expect(copy.dueDate == utc("2026-10-25T18:00:00Z"))
    }

    @Test func eventDetailsSyncWithTheListAndStayOutOfFirstPushesUntilSet() {
        let party = ClearList(name: "Party", emoji: "🎉", listType: .grocery, accentColorHex: "#FF2D55")
        let plain = SyncedListMetadata(party)
        #expect(plain.changes(since: nil)["event_at"] == nil)
        #expect(plain.eventFields.isEmpty)
        party.eventDate = utc("2026-10-25T19:00:00Z")
        party.eventPlace = "12 High St"
        let event = SyncedListMetadata(party)
        #expect(event.changes(since: nil)["event_place"] as? String == "12 High St")
        #expect(event.changes(since: plain)["event_at"] as? String == SupabaseTimestamp.string(from: utc("2026-10-25T19:00:00Z")))
        #expect(plain.changes(since: event)["event_place"] is NSNull)
        #expect(Set(event.eventFields.keys) == ["event_at", "event_place"])
        let other = ClearList(name: "Party", emoji: "🎉", listType: .grocery, accentColorHex: "#FF2D55")
        event.apply(to: other)
        #expect(other.eventDate == party.eventDate && other.eventPlace == "12 High St")
    }

    @Test func remoteRowsCarryDueDatesEventsAndMutes() throws {
        let item = try JSONDecoder().decode(RemoteListItem.self, from: Data("""
        {"id":"\(UUID().uuidString)","list_id":"\(UUID().uuidString)","name":"Cake","quantity":1,"unit":"each",
         "category":"bakery","sort_order":0,"is_checked":false,"updated_at":"2026-10-17T09:00:00Z","due_at":"2026-10-25T18:00:00+00:00"}
        """.utf8))
        #expect(SyncedItemFields(item, fallback: ListItem(name: "Cake")).dueAt == 1_792_951_200)
        let list = try JSONDecoder().decode(RemoteList.self, from: Data("""
        {"id":"\(UUID().uuidString)","user_id":"\(UUID().uuidString)","name":"Party","emoji":"🎉","list_type":"grocery",
         "accent_color_hex":"#FF2D55","updated_at":"2026-10-17T09:00:00Z","event_at":"2026-10-25T19:00:00Z","event_place":"Hall"}
        """.utf8))
        #expect(SyncedListMetadata(list).eventPlace == "Hall")
        #expect(SyncedListMetadata(list).eventAt == 1_792_954_800)
        let member = try JSONDecoder().decode(ListShareMember.self, from: Data(#"""
        {"id":"m","list_id":"l","user_id":"u","role":"editor","display_name":"Sam","alerts_muted":true}
        """#.utf8))
        #expect(member.alertsMuted == true)
        let older = try JSONDecoder().decode(ListShareMember.self, from: Data(#"""
        {"id":"m","list_id":"l","user_id":"u","role":"editor","display_name":"Sam"}
        """#.utf8))
        #expect(older.alertsMuted == nil)
    }

    // MARK: Wording

    @Test func dueTextSaysWhenInPlainWords() {
        let now = utc("2026-10-20T12:00:00Z")   // a Tuesday
        #expect(DueText.text(utc("2026-10-20T18:00:00Z"), now: now, calendar: gmt, locale: gb) == "Due today, 18:00")
        #expect(DueText.text(utc("2026-10-21T09:00:00Z"), now: now, calendar: gmt, locale: gb) == "Due tomorrow, 09:00")
        #expect(DueText.text(utc("2026-10-23T18:00:00Z"), now: now, calendar: gmt, locale: gb) == "Due Fri, 18:00")
        #expect(DueText.text(utc("2026-11-05T18:00:00Z"), now: now, calendar: gmt, locale: gb) == "Due 5 Nov")
        #expect(DueText.text(utc("2026-10-19T18:00:00Z"), now: now, calendar: gmt, locale: gb) == "Overdue · Mon, 18:00")
        #expect(DueText.text(utc("2026-10-20T09:00:00Z"), now: now, calendar: gmt, locale: gb) == "Overdue · today, 09:00")
    }

    @Test func eventCountdownAndRepliesReadSimply() {
        let now = utc("2026-10-20T12:00:00Z")
        #expect(EventText.liveCountdown(to: utc("2026-10-20T19:00:05Z"), now: now) == "07:00:05")
        #expect(EventText.liveCountdown(to: utc("2026-10-23T14:30:59Z"), now: now) == "3d 2h 30m")
        #expect(EventText.liveCountdown(to: utc("2026-10-21T12:05:00Z"), now: now) == "1d 0h 05m")
        #expect(EventText.liveCountdown(to: now, now: now) == nil)
        #expect(EventText.liveCountdown(to: utc("2026-10-20T09:00:00Z"), now: now) == nil)
        #expect(EventText.liveCountdown(to: utc("2026-10-20T19:00:05Z"), now: now, showsSeconds: false) == "7h 00m")
        // Minute ticks on the boundaries until the final day, then seconds, then the
        // event and the end of its celebration.
        let event = utc("2026-10-22T12:00:02Z")
        let schedule = Array(CountdownSchedule(date: event).entries(from: utc("2026-10-21T11:58:30Z"), mode: .normal))
        #expect(schedule.prefix(4) == [utc("2026-10-21T11:58:30Z"), utc("2026-10-21T11:59:02Z"),
                                       utc("2026-10-21T12:00:02Z"), utc("2026-10-21T12:00:03Z")])
        #expect(schedule.suffix(2) == [event, utc("2026-10-22T13:00:02Z")])
        #expect(schedule.count == 3 + 86_400 + 1)
        // Low-frequency updates (always-on) tick each minute right to the end.
        let quiet = Array(CountdownSchedule(date: event).entries(from: utc("2026-10-22T11:58:30Z"), mode: .lowFrequency))
        #expect(quiet == [utc("2026-10-22T11:58:30Z"), utc("2026-10-22T11:59:02Z"), event, utc("2026-10-22T13:00:02Z")])
        // Started inside the celebration: one update now, one when it ends.
        let late = Array(CountdownSchedule(date: event).entries(from: utc("2026-10-22T12:30:00Z"), mode: .normal))
        #expect(late == [utc("2026-10-22T12:30:00Z"), utc("2026-10-22T13:00:02Z")])
        #expect(EventPhase(date: event, now: utc("2026-10-22T12:00:01Z")) == .upcoming)
        #expect(EventPhase(date: event, now: event) == .celebrating)
        #expect(EventPhase(date: event, now: utc("2026-10-22T13:00:01Z")) == .celebrating)
        #expect(EventPhase(date: event, now: utc("2026-10-22T13:00:02Z")) == .over)
        #expect(EventText.when(utc("2026-10-25T19:00:00Z"), locale: gb, timeZone: .gmt).contains("25 Oct"))
        #expect(RSVPStatus.summary([:]) == nil)
        #expect(RSVPStatus.summary(["a": "going", "b": "going", "c": "maybe", "d": "not_going"]) == "2 going · 1 maybe")
        #expect(RSVPStatus.summary(["d": "not_going"]) == nil)
        let start = ListEventSheet.defaultStart(now: utc("2026-10-20T20:00:00Z"), calendar: gmt)
        #expect(start == utc("2026-10-21T19:00:00Z"))
        #expect(ItemDetailSheet.defaultDue(now: utc("2026-10-20T08:00:00Z"), calendar: gmt) == utc("2026-10-20T18:00:00Z"))
    }

    // MARK: Chores

    @Test func theCrownGoesToWhoeverDidMostAndFinishersAreNoticed() {
        let lily = AssignablePerson(name: "Lily", userID: nil, colorHex: "#FF6B6B", isMe: false)
        let sam = AssignablePerson(name: "Sam", userID: nil, colorHex: "#5856D6", isMe: false)
        let items = (0..<5).map { ListItem(name: "Job \($0)") }
        items[0].assign(to: lily); items[1].assign(to: lily); items[2].assign(to: sam); items[3].assign(to: sam)
        #expect(ListAssignments.leader(among: [lily, sam], in: items) == nil)          // nothing done yet
        items[0].toggleChecked()
        #expect(ListAssignments.leader(among: [lily, sam], in: items) == lily)
        items[2].toggleChecked()
        #expect(ListAssignments.leader(among: [lily, sam], in: items) == nil)          // a tie
        #expect(ListAssignments.finished([lily, sam], in: items).isEmpty)
        items[1].toggleChecked()
        #expect(ListAssignments.finished([lily, sam], in: items) == [lily.id])
        #expect(ListAssignments.leader(among: [lily, sam], in: items) == lily)
    }

    // MARK: Reminders and alerts

    @Test func dueRemindersGoToTheUserForTheirOwnAndNobodysItems() throws {
        let container = try ModelContainer(for: ClearList.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let chores = ClearList(name: "Chores", emoji: "🧹", listType: .todo, accentColorHex: "#34C759")
        context.insert(chores)
        func item(_ name: String) -> ListItem {
            let item = ListItem(name: name)
            item.dueDate = utc("2030-01-01T18:00:00Z")
            item.list = chores
            context.insert(item)
            return item
        }
        let mine = item("Mine"), theirs = item("Theirs"), nobodys = item("Nobody's"), done = item("Done")
        mine.assign(to: AssignablePerson(name: "Me", userID: "ME", colorHex: "#000000", isMe: true))
        theirs.assign(to: AssignablePerson(name: "Sam", userID: "sam", colorHex: "#000000", isMe: false))
        done.toggleChecked()
        // A personal list reminds about everything open.
        #expect([mine, theirs, nobodys, done].map { NotificationService.remindsHere($0, myUserID: "me") } == [true, true, true, false])
        chores.isSharedRemotely = true
        #expect([mine, theirs, nobodys, done].map { NotificationService.remindsHere($0, myUserID: "me") } == [true, false, true, false])
        nobodys.dueDate = nil
        #expect(!NotificationService.remindsHere(nobodys, myUserID: "me"))
        chores.isArchived = true
        #expect(!NotificationService.remindsHere(mine, myUserID: "me"))
    }

    @Test func noteBatchesRemoveOnlyWhatWasSent() {
        let list = UUID(), cake = UUID(), dip = UUID()
        var waiting = ListAlerts.Pending(scope: "a")
        waiting.noted = [list: [cake, dip]]
        #expect(waiting.items(.noted, in: list) == [cake, dip])
        #expect(waiting.reports.map(\.kind) == [.noted])
        waiting.remove(.noted, items: [cake], in: list)
        #expect(waiting.noted == [list: [dip]])
        waiting.remove(.noted, items: [dip], in: list)
        #expect(waiting.noted.isEmpty && waiting.isEmpty)
        #expect(waiting.items(.shopping, in: list).isEmpty)
    }
}
