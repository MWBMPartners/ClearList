//
//  ScheduleReminderTests.swift
//  ClearlistTests
//
//  F3 §7 (docs/plans/designs/F3-fewer-taps-everywhere.md): switching on "Remind me to finish" on a list that doesn't
//  repeat stores the time the picker shows, so a reminder left there fires.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct ScheduleReminderTests {
    private func date(_ text: String) -> Date { ISO8601DateFormatter().date(from: text)! }

    @Test func oneTimeReminderArmsAnHourOnToTheMinute() {
        var london = Calendar(identifier: .gregorian)
        london.timeZone = TimeZone(identifier: "Europe/London")!
        let now = date("2026-10-28T09:41:27Z")
        let list = ClearList(name: "Packing")
        list.reminderEnabled = true
        ListScheduleSheet.armReminder(list, now: now, calendar: london)
        #expect(list.reminderDate == date("2026-10-28T10:41:00Z"))
        #expect(list.reminderHour == 10 && list.reminderMinute == 41)

        // A date already chosen is kept.
        list.reminderDate = date("2026-11-01T18:00:00Z")
        ListScheduleSheet.armReminder(list, now: now, calendar: london)
        #expect(list.reminderDate == date("2026-11-01T18:00:00Z"))

        // Switched off, or on a repeating list (which reminds at a time of day), nothing is stored.
        let off = ClearList(name: "Off")
        ListScheduleSheet.armReminder(off, now: now, calendar: london)
        #expect(off.reminderDate == nil)
        let weekly = ClearList(name: "Weekly")
        weekly.reminderEnabled = true
        weekly.recurrence = .weekly
        ListScheduleSheet.armReminder(weekly, now: now, calendar: london)
        #expect(weekly.reminderDate == nil && weekly.reminderHour == 17 && weekly.reminderMinute == 0)
    }
}
