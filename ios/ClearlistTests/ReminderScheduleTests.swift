//
//  ReminderScheduleTests.swift
//  ClearlistTests
//
//  IOS-T37: a list's recurring reset and completion reminder. What is scheduled (ids, words, triggers) through a fake
//  notification centre (no real notifications), the labels, and the weekly and monthly components across DST and
//  month ends, as the system's calendar resolves them.
//

import Foundation
import SwiftData
import Testing
import UserNotifications
@testable import Clearlist

/// A notification centre that only remembers (keyed by id, as the real one replaces a request with the same id).
final class FakeNotificationCenter: NotificationScheduling, @unchecked Sendable {
    private let lock = NSLock()
    private var pending: [String: UNNotificationRequest] = [:]
    private var removedBatches: [[String]] = []
    private var addCount = 0
    private var delivered: Set<String> = []

    func schedule(_ request: UNNotificationRequest) { record(request) }
    func add(_ request: UNNotificationRequest) async throws { record(request) }
    private func record(_ request: UNNotificationRequest) {
        lock.lock(); defer { lock.unlock() }
        pending[request.identifier] = request
        addCount += 1
    }
    func removePendingNotificationRequests(withIdentifiers identifiers: [String]) {
        lock.lock(); defer { lock.unlock() }
        removedBatches.append(identifiers)
        for id in identifiers { pending[id] = nil }
    }
    func pendingNotificationRequests() async -> [UNNotificationRequest] {
        lock.withLock { Array(pending.values) }
    }

    func deliveredIdentifiers() async -> [String] { lock.withLock { Array(delivered) } }
    func removeDeliveredNotifications(withIdentifiers identifiers: [String]) {
        lock.withLock { delivered.subtract(identifiers) }
    }
    func deliver(_ ids: [String]) { lock.withLock { delivered.formUnion(ids) } }
    var deliveredIDs: Set<String> { lock.withLock { delivered } }

    func request(_ id: String) -> UNNotificationRequest? { lock.lock(); defer { lock.unlock() }; return pending[id] }
    var ids: Set<String> { lock.lock(); defer { lock.unlock() }; return Set(pending.keys) }
    var removed: [[String]] { lock.lock(); defer { lock.unlock() }; return removedBatches }
    var adds: Int { lock.lock(); defer { lock.unlock() }; return addCount }
    func seed(_ ids: [String]) {
        for id in ids {
            record(UNNotificationRequest(identifier: id, content: UNMutableNotificationContent(), trigger: nil))
        }
        lock.lock(); addCount = 0; lock.unlock()
    }
}

private func zoneCalendar(_ zone: String) -> Calendar {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: zone) ?? .gmt
    return calendar
}

/// Local wall-clock text of `date` in `zone`: "2026-03-29 09:00 +01:00".
private func wall(_ date: Date?, _ zone: String) -> String {
    guard let date else { return "nil" }
    let formatter = DateFormatter()
    formatter.locale = Locale(identifier: "en_GB")
    formatter.timeZone = TimeZone(identifier: zone)
    formatter.dateFormat = "yyyy-MM-dd HH:mm xxx"
    return formatter.string(from: date)
}

private func calendarTrigger(_ request: UNNotificationRequest?) -> UNCalendarNotificationTrigger? {
    request?.trigger as? UNCalendarNotificationTrigger
}

@MainActor
@Suite struct ReminderScheduleTests {
    private let center = FakeNotificationCenter()
    private var service: NotificationService { NotificationService(center: center) }

    private func resetID(_ list: ClearList) -> String { "clearlist.reset.\(list.id.uuidString)" }
    private func reminderID(_ list: ClearList) -> String { "clearlist.reminder.\(list.id.uuidString)" }

    private func list(_ name: String = "Packing", open: Int = 2) -> ClearList {
        let list = ClearList(name: name, emoji: "🧳", listType: .todo)
        for index in 0..<open { ListItem(name: "Item \(index)").list = list }
        return list
    }

    // MARK: Labels

    @Test func theFrequencyLabelsAndRawValues() {
        #expect(RecurrenceFrequency.allCases.map(\.label) == ["Off", "Daily", "Weekly", "Monthly"])
        #expect(RecurrenceFrequency.allCases.map(\.rawValue) == [0, 1, 2, 3])
        let l = list()
        #expect(l.recurrence == .off && !l.isRecurring && !l.hasSchedule)
        l.recurrenceFrequency = 99
        #expect(l.recurrence == .off)
        l.recurrence = .weekly
        #expect(l.recurrenceFrequency == 2 && l.isRecurring && l.hasSchedule)
        l.recurrence = .off
        l.reminderEnabled = true
        #expect(l.hasSchedule && !l.isRecurring)
    }

    // MARK: Components

    @Test func resetAndReminderComponentsPerFrequency() {
        let l = list()
        #expect(l.recurrenceComponents == nil && l.reminderComponents == nil)
        l.recurrenceHour = 7; l.recurrenceMinute = 45; l.reminderHour = 18; l.reminderMinute = 15
        l.recurrence = .daily
        #expect(l.recurrenceComponents == DateComponents(hour: 7, minute: 45))
        #expect(l.reminderComponents == DateComponents(hour: 18, minute: 15))
        l.recurrence = .weekly
        // Weekly: Sunday unless set; the reminder's own weekday, else the reset's, else Sunday.
        #expect(l.recurrenceComponents == DateComponents(hour: 7, minute: 45, weekday: 1))
        #expect(l.reminderComponents == DateComponents(hour: 18, minute: 15, weekday: 1))
        l.recurrenceWeekday = 6
        #expect(l.recurrenceComponents == DateComponents(hour: 7, minute: 45, weekday: 6))
        #expect(l.reminderComponents == DateComponents(hour: 18, minute: 15, weekday: 6))
        l.reminderWeekday = 4
        #expect(l.reminderComponents == DateComponents(hour: 18, minute: 15, weekday: 4))
        #expect(l.recurrenceComponents == DateComponents(hour: 7, minute: 45, weekday: 6))
        l.recurrence = .monthly
        // Monthly: the 1st unless set; the reminder follows the reset's day, never a day of its own.
        #expect(l.recurrenceComponents == DateComponents(day: 1, hour: 7, minute: 45))
        #expect(l.reminderComponents == DateComponents(day: 1, hour: 18, minute: 15))
        l.recurrenceDay = 31
        #expect(l.recurrenceComponents == DateComponents(day: 31, hour: 7, minute: 45))
        #expect(l.reminderComponents == DateComponents(day: 31, hour: 18, minute: 15))
    }

    // MARK: Scheduling the reset

    @Test func aRecurringListSchedulesARepeatingResetWithItsWords() throws {
        let l = list("Packing")
        l.recurrence = .weekly; l.recurrenceWeekday = 2; l.recurrenceHour = 8; l.recurrenceMinute = 30
        service.refresh(l)
        let request = try #require(center.request(resetID(l)))
        #expect(request.content.title == "🧳 Packing")
        #expect(request.content.body == "Your list has reset — time to get everything ready.")
        #expect(request.content.userInfo["listID"] as? String == l.id.uuidString)
        let trigger = try #require(calendarTrigger(request))
        #expect(trigger.repeats)
        #expect(trigger.dateComponents == DateComponents(hour: 8, minute: 30, weekday: 2))
        // Both ids are cleared first, every time (then the reminder's again as it is re-armed).
        #expect(center.removed == [[resetID(l), reminderID(l)], [reminderID(l)]])
        // Arming starts the reset clock now, once.
        let started = try #require(l.lastResetAt)
        #expect(abs(started.timeIntervalSinceNow) < 5)
        l.lastResetAt = Date(timeIntervalSince1970: 1_000)
        service.refresh(l)
        #expect(l.lastResetAt == Date(timeIntervalSince1970: 1_000))
    }

    @Test func aListWithNoRecurrenceOrAnArchivedOneSchedulesNoReset() {
        let plain = list()
        service.refresh(plain)
        #expect(center.ids.isEmpty && plain.lastResetAt == nil)
        let archived = list()
        archived.recurrence = .daily; archived.reminderEnabled = true; archived.isArchived = true
        service.refresh(archived)
        #expect(center.ids.isEmpty && archived.lastResetAt == nil)
        // Cancelled all the same (the ids are removed before the guard).
        #expect(center.removed.last == [resetID(archived), reminderID(archived)])
    }

    @Test func refreshReplacesWhatWasScheduled() throws {
        let l = list()
        l.recurrence = .daily; l.recurrenceHour = 6
        service.refresh(l)
        l.recurrenceHour = 21
        service.refresh(l)
        #expect(center.ids == [resetID(l)])
        #expect(calendarTrigger(center.request(resetID(l)))?.dateComponents == DateComponents(hour: 21, minute: 0))
        l.recurrence = .off
        service.refresh(l)
        #expect(center.ids.isEmpty)
        service.cancel(l)
        #expect(center.removed.last == [resetID(l), reminderID(l)])
    }

    // MARK: Scheduling the reminder

    @Test func aRecurringListsReminderRepeatsWithoutACount() throws {
        let l = list(open: 3)
        l.recurrence = .monthly; l.recurrenceDay = 15; l.reminderEnabled = true; l.reminderHour = 17; l.reminderMinute = 5
        service.refresh(l)
        #expect(center.ids == [resetID(l), reminderID(l)])
        let request = try #require(center.request(reminderID(l)))
        #expect(request.content.title == "🧳 Packing")
        #expect(request.content.body == "Check you have everything on your list.")
        #expect(request.content.userInfo["listID"] as? String == l.id.uuidString)
        let trigger = try #require(calendarTrigger(request))
        #expect(trigger.repeats && trigger.dateComponents == DateComponents(day: 15, hour: 17, minute: 5))
    }

    @Test func aOneTimeReminderNamesTheRemainingCountAndFiresOnce() throws {
        let l = list(open: 3)
        l.reminderEnabled = true
        let due = Date().addingTimeInterval(3 * 86_400)
        l.reminderDate = due
        service.scheduleReminder(l)
        let request = try #require(center.request(reminderID(l)))
        #expect(request.content.body == "3 items still to collect. Check you have everything.")
        let trigger = try #require(calendarTrigger(request))
        #expect(!trigger.repeats)
        #expect(trigger.dateComponents == Calendar.current.dateComponents([.year, .month, .day, .hour, .minute], from: due))
        // One left: the singular.
        l.items[0].isChecked = true
        l.items[1].setCrossedOut(true, by: nil, at: Date())
        service.scheduleReminder(l)
        #expect(center.request(reminderID(l))?.content.body == "1 item still to collect. Check you have everything.")
        #expect(center.ids == [reminderID(l)])
    }

    @Test func noReminderWhenOffNothingRemainsOrTheTimeHasPassed() {
        let l = list(open: 2)
        l.reminderDate = Date().addingTimeInterval(86_400)
        service.scheduleReminder(l)
        #expect(center.ids.isEmpty)            // not switched on
        l.reminderEnabled = true
        l.reminderDate = Date().addingTimeInterval(-60)
        service.scheduleReminder(l)
        #expect(center.ids.isEmpty)            // a one-time reminder in the past
        l.reminderDate = nil
        service.scheduleReminder(l)
        #expect(center.ids.isEmpty)            // no date at all
        l.reminderDate = Date().addingTimeInterval(86_400)
        for item in l.items { item.isChecked = true }
        service.scheduleReminder(l)
        #expect(center.ids.isEmpty)            // everything ticked: never nags
        let archived = list()
        archived.reminderEnabled = true; archived.reminderDate = Date().addingTimeInterval(86_400); archived.isArchived = true
        service.scheduleReminder(archived)
        #expect(center.ids.isEmpty)
    }

    @Test func tickingTheLastItemCancelsAndUntickingRearms() {
        let l = list(open: 2)
        l.reminderEnabled = true; l.reminderDate = Date().addingTimeInterval(86_400)
        service.scheduleReminder(l)
        #expect(center.ids == [reminderID(l)])
        l.items[0].isChecked = true
        service.cancelReminderIfComplete(l)
        #expect(center.request(reminderID(l))?.content.body == "1 item still to collect. Check you have everything.")
        l.items[1].isChecked = true
        service.cancelReminderIfComplete(l)
        #expect(center.ids.isEmpty)
        l.items[1].isChecked = false
        service.cancelReminderIfComplete(l)
        #expect(center.ids == [reminderID(l)])
        // An empty list is not "complete": the reminder stays armed for it? No items: nothing remains to tick.
        let empty = list(open: 0)
        empty.reminderEnabled = true; empty.reminderDate = Date().addingTimeInterval(86_400)
        service.cancelReminderIfComplete(empty)
        #expect(center.request(reminderID(empty)) == nil)
    }

    // MARK: Reconcile

    @Test func reconcileResetsADueListOnceAndRearmsItsSchedules() throws {
        let container = try ModelContainer(for: ClearList.self, configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let due = list("Chores", open: 0)
        due.recurrence = .daily; due.recurrenceHour = 6
        due.lastResetAt = Date().addingTimeInterval(-3 * 86_400)
        let item = ListItem(name: "Bins"); item.list = due
        item.isChecked = true; item.checkedAt = Date().addingTimeInterval(-86_400)
        let off = list("Plain", open: 0)
        context.insert(due); context.insert(off)
        service.reconcile(in: context)
        #expect(!item.isChecked)
        #expect(abs(try #require(due.lastResetAt).timeIntervalSinceNow) < 5)
        #expect(center.ids == [resetID(due)])
        // Idempotent: a second pass finds nothing new due.
        let stamp = due.lastResetAt
        item.isChecked = true; item.checkedAt = Date()
        service.reconcile(in: context)
        #expect(item.isChecked && due.lastResetAt == stamp)
    }

    // MARK: Due reminders

    @Test func dueRemindersAreArmedForTheNearestOpenItemsAndStaleOnesDropped() async throws {
        let container = try ModelContainer(for: ClearList.self, configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let l = list("Chores", open: 0)
        context.insert(l)
        let now = Date()
        let soon = ListItem(name: "Bins", emoji: "🗑️"); soon.dueDate = now.addingTimeInterval(3_600); soon.list = l
        let later = ListItem(name: "Rent"); later.dueDate = now.addingTimeInterval(7_200); later.list = l
        let past = ListItem(name: "Old"); past.dueDate = now.addingTimeInterval(-60); past.list = l
        let done = ListItem(name: "Done"); done.dueDate = now.addingTimeInterval(1_800); done.isChecked = true; done.list = l
        try context.save()
        center.seed(["clearlist.due.stale", "clearlist.reset.x", "clearlist.leave.y"])
        await service.refreshDueReminders(in: context, now: now)
        #expect(center.ids == ["clearlist.reset.x", "clearlist.leave.y",
                               "clearlist.due.\(soon.id.uuidString)", "clearlist.due.\(later.id.uuidString)"])
        let request = try #require(center.request("clearlist.due.\(soon.id.uuidString)"))
        #expect(request.content.title == "⏰ 🗑️ Bins")
        #expect(request.content.body == "Due now · 🧳 Chores")
        let trigger = try #require(calendarTrigger(request))
        #expect(!trigger.repeats)
        #expect(trigger.dateComponents == Calendar.current.dateComponents([.year, .month, .day, .hour, .minute], from: soon.dueDate!))
    }
}

// MARK: - Clock changes and month ends

/// What the list's own calendar maths gives today (`nextResetDate`, `Calendar.nextDate` with `.nextTime`), in the
/// zones that change their clocks. Pinned as iOS does it: this is the reference the Android app follows.
@MainActor
@Suite struct ReminderCalendarTests {
    private func list(_ frequency: RecurrenceFrequency, hour: Int, minute: Int = 0, weekday: Int? = nil, day: Int? = nil) -> ClearList {
        let list = ClearList(name: "Chores", listType: .todo)
        list.recurrence = frequency
        list.recurrenceHour = hour; list.recurrenceMinute = minute
        list.recurrenceWeekday = weekday; list.recurrenceDay = day
        list.reminderHour = hour; list.reminderMinute = minute
        return list
    }

    private func start(_ zone: String, _ y: Int, _ m: Int, _ d: Int) -> Date {
        zoneCalendar(zone).date(from: DateComponents(year: y, month: m, day: d, hour: 12)) ?? .distantPast
    }

    /// The next `count` reset instants as wall-clock text.
    private func resets(_ list: ClearList, _ zone: String, from: Date, count: Int, length: Int = 22) -> [String] {
        let calendar = zoneCalendar(zone)
        var cursor = from
        var out: [String] = []
        for _ in 0..<count {
            guard let next = list.nextResetDate(after: cursor, calendar: calendar) else { out.append("nil"); break }
            out.append(String(wall(next, zone).prefix(length)))
            cursor = next
        }
        return out
    }

    // MARK: Weekly across DST

    @Test func weeklyAcrossSpringForwardInLondon() {
        let from = start("Europe/London", 2026, 3, 20)
        // 29 March 2026: 01:00 GMT jumps to 02:00 BST. A 01:30 reset that Sunday does not exist and lands on 02:00.
        #expect(resets(list(.weekly, hour: 1, minute: 30, weekday: 1), "Europe/London", from: from, count: 4, length: 28)
                == ["2026-03-22 01:30 +00:00", "2026-03-29 02:00 +01:00", "2026-04-05 01:30 +01:00", "2026-04-12 01:30 +01:00"])
        // 02:30 exists once the clock has jumped: same wall time, new offset.
        #expect(resets(list(.weekly, hour: 2, minute: 30, weekday: 1), "Europe/London", from: from, count: 3, length: 28)
                == ["2026-03-22 02:30 +00:00", "2026-03-29 02:30 +01:00", "2026-04-05 02:30 +01:00"])
    }

    @Test func weeklyAcrossFallBackInLondon() {
        let from = start("Europe/London", 2026, 10, 20)
        // 25 October 2026: 02:00 BST falls back to 01:00 GMT, so 01:30 happens twice; the first one is used.
        #expect(resets(list(.weekly, hour: 1, minute: 30, weekday: 1), "Europe/London", from: from, count: 3, length: 28)
                == ["2026-10-25 01:30 +01:00", "2026-11-01 01:30 +00:00", "2026-11-08 01:30 +00:00"])
        #expect(resets(list(.weekly, hour: 2, minute: 30, weekday: 1), "Europe/London", from: from, count: 3, length: 28)
                == ["2026-10-25 02:30 +00:00", "2026-11-01 02:30 +00:00", "2026-11-08 02:30 +00:00"])
        // Past the first 01:30 the second is not used: the next one is a week on.
        let zone = "Europe/London"
        let first = ISO8601DateFormatter().date(from: "2026-10-25T01:30:00+01:00") ?? .distantPast
        let l = list(.weekly, hour: 1, minute: 30, weekday: 1)
        #expect(wall(l.nextResetDate(after: first, calendar: zoneCalendar(zone)), zone) == "2026-11-01 01:30 +00:00")
        let daily = list(.daily, hour: 1, minute: 30)
        #expect(wall(daily.nextResetDate(after: first, calendar: zoneCalendar(zone)), zone) == "2026-10-26 01:30 +00:00")
    }

    @Test func weeklyAcrossBothClockChangesInNewYork() {
        // 8 March 2026: 02:00 EST jumps to 03:00 EDT. 01:30 is fine, 03:00 is fine. A weekly 02:30, inside the gap,
        // isn't asserted here: today it skips that Sunday, a defect (docs/IOS_RECOMMENDED_CHANGES.md 1.44).
        let spring = start("America/New_York", 2026, 3, 1)
        #expect(resets(list(.weekly, hour: 1, minute: 30, weekday: 1), "America/New_York", from: spring, count: 3, length: 28)
                == ["2026-03-08 01:30 -05:00", "2026-03-15 01:30 -04:00", "2026-03-22 01:30 -04:00"])
        #expect(resets(list(.weekly, hour: 3, minute: 0, weekday: 1), "America/New_York", from: spring, count: 2, length: 28)
                == ["2026-03-08 03:00 -04:00", "2026-03-15 03:00 -04:00"])
        // 1 November 2026: 02:00 EDT falls back to 01:00 EST.
        let autumn = start("America/New_York", 2026, 10, 20)
        #expect(resets(list(.weekly, hour: 1, minute: 30, weekday: 1), "America/New_York", from: autumn, count: 3, length: 28)
                == ["2026-10-25 01:30 -04:00", "2026-11-01 01:30 -04:00", "2026-11-08 01:30 -05:00"])
        #expect(resets(list(.weekly, hour: 2, minute: 30, weekday: 1), "America/New_York", from: autumn, count: 3, length: 28)
                == ["2026-10-25 02:30 -04:00", "2026-11-01 02:30 -05:00", "2026-11-08 02:30 -05:00"])
    }

    // MARK: Monthly across DST

    @Test func monthlyAcrossClockChanges() {
        // London, 28 March 2027 (spring) and 31 October 2027 (autumn); New York, 14 March and 7 November 2027.
        let london = "Europe/London", newYork = "America/New_York"
        #expect(resets(list(.monthly, hour: 1, minute: 30, day: 28), london, from: start(london, 2027, 2, 15), count: 3, length: 28)
                == ["2027-02-28 01:30 +00:00", "2027-03-28 02:00 +01:00", "2027-04-28 01:30 +01:00"])
        #expect(resets(list(.monthly, hour: 2, minute: 30, day: 28), london, from: start(london, 2027, 2, 15), count: 3, length: 28)
                == ["2027-02-28 02:30 +00:00", "2027-03-28 02:30 +01:00", "2027-04-28 02:30 +01:00"])
        #expect(resets(list(.monthly, hour: 2, minute: 30, day: 14), newYork, from: start(newYork, 2027, 2, 15), count: 3, length: 28)
                == ["2027-03-14 03:00 -04:00", "2027-04-14 02:30 -04:00", "2027-05-14 02:30 -04:00"])
        #expect(resets(list(.monthly, hour: 1, minute: 30, day: 7), newYork, from: start(newYork, 2027, 10, 15), count: 3, length: 28)
                == ["2027-11-07 01:30 -04:00", "2027-12-07 01:30 -05:00", "2028-01-07 01:30 -05:00"])
        #expect(resets(list(.monthly, hour: 2, minute: 30, day: 7), newYork, from: start(newYork, 2027, 10, 15), count: 3, length: 28)
                == ["2027-11-07 02:30 -05:00", "2027-12-07 02:30 -05:00", "2028-01-07 02:30 -05:00"])
    }

    @Test func theRemindersComponentsResolveLikeTheResets() throws {
        // The reminder uses the same weekday / day as the reset, at its own time; resolved here with the same
        // calendar rule as the reset (the system trigger applies its own equivalent).
        let zone = "Europe/London"
        let l = list(.weekly, hour: 20, weekday: 1)
        l.reminderHour = 1; l.reminderMinute = 30
        let comps = try #require(l.reminderComponents)
        let calendar = zoneCalendar(zone)
        let spring = calendar.nextDate(after: start(zone, 2026, 3, 23), matching: comps, matchingPolicy: .nextTime)
        #expect(wall(spring, zone) == "2026-03-29 02:00 +01:00")
        let autumn = calendar.nextDate(after: start(zone, 2026, 10, 21), matching: comps, matchingPolicy: .nextTime)
        #expect(wall(autumn, zone) == "2026-10-25 01:30 +01:00")
        // A reminder on its own weekday, in New York.
        let ny = list(.weekly, hour: 20, weekday: 1)
        ny.reminderWeekday = 2; ny.reminderHour = 9; ny.reminderMinute = 0
        let nyZone = "America/New_York"
        let monday = zoneCalendar(nyZone).nextDate(after: start(nyZone, 2026, 3, 5), matching: try #require(ny.reminderComponents), matchingPolicy: .nextTime)
        #expect(wall(monday, nyZone) == "2026-03-09 09:00 -04:00")
    }

    // MARK: Month ends

    /// Reset dates (date and time to the minute) of a monthly list on the 29th-31st, December 2027 to March 2029,
    /// through short months and the leap day of February 2028. A month without the day resets at 00:00 on the 1st
    /// of the next month (an extra row), and the cycle then carries on from the real day.
    private func monthEnd(_ day: Int, _ zone: String) -> [String] {
        resets(list(.monthly, hour: 9, day: day), zone, from: start(zone, 2027, 12, 15), count: 16, length: 16)
    }

    @Test func monthlyResetsOnTheTwentyNinthSkipOnlyAMonthWithoutTheDay() {
        let expected = ["2027-12-29 09:00", "2028-01-29 09:00", "2028-02-29 09:00", "2028-03-29 09:00", "2028-04-29 09:00",
                        "2028-05-29 09:00", "2028-06-29 09:00", "2028-07-29 09:00", "2028-08-29 09:00", "2028-09-29 09:00",
                        "2028-10-29 09:00", "2028-11-29 09:00", "2028-12-29 09:00", "2029-01-29 09:00",
                        "2029-03-01 00:00",   // February 2029 has no 29th
                        "2029-03-29 09:00"]
        for zone in ["Europe/London", "America/New_York"] { #expect(monthEnd(29, zone) == expected, "\(zone)") }
    }

    @Test func monthlyResetsOnTheThirtiethFallToMidnightOnTheFirstAfterFebruary() {
        let expected = ["2027-12-30 09:00", "2028-01-30 09:00",
                        "2028-03-01 00:00",   // February 2028 (a leap year) has no 30th
                        "2028-03-30 09:00", "2028-04-30 09:00", "2028-05-30 09:00", "2028-06-30 09:00", "2028-07-30 09:00",
                        "2028-08-30 09:00", "2028-09-30 09:00", "2028-10-30 09:00", "2028-11-30 09:00", "2028-12-30 09:00",
                        "2029-01-30 09:00", "2029-03-01 00:00", "2029-03-30 09:00"]
        for zone in ["Europe/London", "America/New_York"] { #expect(monthEnd(30, zone) == expected, "\(zone)") }
    }

    @Test func monthlyResetsOnTheThirtyFirstFallToMidnightOnTheFirstAfterEveryShortMonth() {
        let expected = ["2027-12-31 09:00", "2028-01-31 09:00",
                        "2028-03-01 00:00",   // February
                        "2028-03-31 09:00",
                        "2028-05-01 00:00",   // April
                        "2028-05-31 09:00",
                        "2028-07-01 00:00",   // June
                        "2028-07-31 09:00", "2028-08-31 09:00",
                        "2028-10-01 00:00",   // September
                        "2028-10-31 09:00",
                        "2028-12-01 00:00",   // November
                        "2028-12-31 09:00", "2029-01-31 09:00", "2029-03-01 00:00", "2029-03-31 09:00"]
        for zone in ["Europe/London", "America/New_York"] { #expect(monthEnd(31, zone) == expected, "\(zone)") }
    }

    @Test func aMidnightFirstOfMonthResetIsWhatReconcileSeesAsDue() throws {
        // Reset on the 31st, last done 31 March 09:00; by 2 May the due reset is the one at 00:00 on 1 May
        // (April has no 31st), not one at 09:00.
        let zone = "Europe/London"
        let calendar = zoneCalendar(zone)
        let l = list(.monthly, hour: 9, day: 31)
        let last = try #require(calendar.date(from: DateComponents(year: 2028, month: 3, day: 31, hour: 9)))
        let now = try #require(calendar.date(from: DateComponents(year: 2028, month: 5, day: 2, hour: 12)))
        #expect(wall(l.latestResetDate(after: last, now: now, calendar: calendar), zone) == "2028-05-01 00:00 +01:00")
        // Before the 1st has begun there is nothing due; a day later still the same reset.
        let before = try #require(calendar.date(from: DateComponents(year: 2028, month: 4, day: 30, hour: 23, minute: 59)))
        #expect(l.latestResetDate(after: last, now: before, calendar: calendar) == nil)
        // One missed cycle is one reset (the latest), not two.
        let june = try #require(calendar.date(from: DateComponents(year: 2028, month: 5, day: 31, hour: 10)))
        #expect(wall(l.latestResetDate(after: last, now: june, calendar: calendar), zone) == "2028-05-31 09:00 +01:00")
    }

    @Test func aMonthlyListWithoutADayResetsOnTheFirstAt() {
        let zone = "Europe/London"
        let l = list(.monthly, hour: 6, minute: 15)
        #expect(resets(l, zone, from: start(zone, 2026, 12, 15), count: 3, length: 16) == ["2027-01-01 06:15", "2027-02-01 06:15", "2027-03-01 06:15"])
        #expect(list(.off, hour: 6).nextResetDate(after: Date(), calendar: zoneCalendar(zone)) == nil)
        #expect(list(.daily, hour: 6).nextResetDate(after: start(zone, 2026, 3, 28), calendar: zoneCalendar(zone)).map { wall($0, zone) } == "2026-03-29 06:00 +01:00")
    }

    // MARK: The notification trigger at a month end

    @Test func theSystemsTriggerFiresOnTheFirstAtTheOwnTimeWhereTheDayDoesNotExist() throws {
        // The reset's calendar maths puts a day-less month's reset at 00:00 on the 1st; the notification
        // trigger (a notice, not the reset) instead fires on the 1st at the notice's own time.
        for zone in ["Europe/London", "America/New_York"] {
            for (year, month, day, expected) in [(2027, 4, 31, "2027-05-01 09:00"), (2027, 2, 29, "2027-03-01 09:00"),
                                                (2027, 2, 30, "2027-03-01 09:00"), (2028, 2, 30, "2028-03-01 09:00"),
                                                (2027, 6, 31, "2027-07-01 09:00"), (2028, 2, 29, "2028-02-29 09:00")] {
                var components = DateComponents(year: year, month: month, day: day, hour: 9, minute: 0)
                components.timeZone = TimeZone(identifier: zone)
                let trigger = UNCalendarNotificationTrigger(dateMatching: components, repeats: false)
                let fires = try #require(trigger.nextTriggerDate(), "\(zone) \(year)-\(month)-\(day)")
                #expect(String(wall(fires, zone).prefix(16)) == expected, "\(zone) \(year)-\(month)-\(day)")
            }
        }
    }

    @Test func aRepeatingMonthEndTriggerNeverFiresOnADayThatIsNotThere() throws {
        // Whatever today is: the next fire of the 31st is at 09:00 on a 31st, or at 09:00 on the 1st after a
        // month without one; the 29th and 30th likewise.
        for zone in ["Europe/London", "America/New_York"] {
            for day in [29, 30, 31] {
                let l = list(.monthly, hour: 9, day: day)
                var components = try #require(l.recurrenceComponents)
                components.timeZone = TimeZone(identifier: zone)
                let trigger = UNCalendarNotificationTrigger(dateMatching: components, repeats: true)
                let fires = try #require(trigger.nextTriggerDate())
                let calendar = zoneCalendar(zone)
                let parts = calendar.dateComponents([.day, .hour, .minute, .month, .year], from: fires)
                #expect(parts.hour == 9 && parts.minute == 0, "\(zone) \(day)")
                if parts.day != day {
                    #expect(parts.day == 1, "\(zone) \(day)")
                    let eve = try #require(calendar.date(byAdding: .day, value: -1, to: fires))
                    #expect(calendar.component(.day, from: eve) < day, "the day before the 1st is the end of a month with no \(day)")
                }
            }
        }
    }
}
