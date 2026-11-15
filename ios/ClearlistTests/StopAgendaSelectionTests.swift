//
//  StopAgendaSelectionTests.swift
//  ClearlistTests
//
//  The stop screen's selection (F1 §1.3, §1.4): where it opens, how it reconciles, and where the add bar's plan goes.
//

import Foundation
import Testing
@testable import Clearlist

private let days = ["2026-06-01", "2026-06-02", "2026-06-03"]
private let gb = Locale(identifier: "en_GB")

struct StopAgendaSelectionTests {
    @Test func opensOnTodayWhenItIsOneOfTheDays() {
        #expect(StopAgendaSelection.opening(days: days, today: "2026-06-02") == .day("2026-06-02"))
    }

    @Test func opensOnTheFirstDayWhenTodayIsOutOfRange() {
        #expect(StopAgendaSelection.opening(days: days, today: "2026-05-31") == .day("2026-06-01"))
        #expect(StopAgendaSelection.opening(days: days, today: "2026-06-04") == .day("2026-06-01"))
    }

    @Test func opensOnNothingWithoutDays() {
        #expect(StopAgendaSelection.opening(days: [], today: "2026-06-02") == nil)
    }

    @Test func todayIsTakenInTheStopsZoneNotThePhones() {
        // 2026-06-02 23:30 in London is already 2026-06-03 in Tokyo; the stop's zone decides.
        let instant = TripTime.instant(day: "2026-06-02", minute: 23 * 60 + 30, zone: TimeZone(identifier: "Europe/London")!)!
        let tokyo = TimeZone(identifier: "Asia/Tokyo")!
        let london = TimeZone(identifier: "Europe/London")!
        #expect(StopAgendaSelection.opening(days: days, today: TripTime.localDate(instant, zone: tokyo)) == .day("2026-06-03"))
        #expect(StopAgendaSelection.opening(days: days, today: TripTime.localDate(instant, zone: london)) == .day("2026-06-02"))
    }

    @Test func reconcileKeepsIdeasAllAndAnExistingDay() {
        #expect(StopAgendaSelection.reconciled(.ideas, days: days, today: "2026-06-02") == .ideas)
        #expect(StopAgendaSelection.reconciled(.all, days: days, today: "2026-06-02") == .all)
        #expect(StopAgendaSelection.reconciled(.day("2026-06-03"), days: days, today: "2026-06-01") == .day("2026-06-03"))
    }

    @Test func reconcileAppliesTheOpeningRuleWhenTheSelectedDayIsGone() {
        #expect(StopAgendaSelection.reconciled(.day("2026-06-09"), days: days, today: "2026-06-02") == .day("2026-06-02"))
        #expect(StopAgendaSelection.reconciled(.day("2026-06-09"), days: days, today: "2026-07-01") == .day("2026-06-01"))
        #expect(StopAgendaSelection.reconciled(nil, days: days, today: "2026-07-01") == .day("2026-06-01"))
    }

    @Test func reconcileLeavesNothingWhenTheDaysAreGone() {
        #expect(StopAgendaSelection.reconciled(.day("2026-06-02"), days: [], today: "2026-06-02") == nil)
        #expect(StopAgendaSelection.reconciled(.ideas, days: [], today: "2026-06-02") == nil)
        #expect(StopAgendaSelection.reconciled(.all, days: [], today: "2026-06-02") == nil)
    }

    @Test func addBarFollowsADaySelection() {
        // The scroll position and ideasAtTop don't matter on a day.
        #expect(TripAddBar.targetDay(selection: .day("2026-06-02"), days: days, dayInView: "2026-06-03", ideasAtTop: true) == "2026-06-02")
        #expect(TripAddBar.placeholder(selection: .day("2026-06-02"), days: days, dayInView: nil, ideasAtTop: true, locale: gb)
            == "Add a plan to 2 Jun…")
    }

    @Test func addBarOnIdeasAddsAnIdea() {
        #expect(TripAddBar.targetDay(selection: .ideas, days: days, dayInView: "2026-06-02", ideasAtTop: false) == nil)
        #expect(TripAddBar.placeholder(selection: .ideas, days: days, dayInView: "2026-06-02", ideasAtTop: false, locale: gb)
            == "Add an idea…")
    }

    @Test func addBarInAllKeepsTodaysRule() {
        #expect(TripAddBar.targetDay(selection: .all, days: days, dayInView: "2026-06-02", ideasAtTop: false) == "2026-06-02")
        #expect(TripAddBar.targetDay(selection: .all, days: days, dayInView: "2026-06-02", ideasAtTop: true) == nil)
        #expect(TripAddBar.targetDay(selection: .all, days: days, dayInView: nil, ideasAtTop: false) == "2026-06-01")
        #expect(TripAddBar.placeholder(selection: .all, days: days, dayInView: "2026-06-03", ideasAtTop: false, locale: gb)
            == "Add a plan to 3 Jun…")
        #expect(TripAddBar.placeholder(selection: .all, days: days, dayInView: "2026-06-03", ideasAtTop: true, locale: gb)
            == "Add an idea…")
    }

    @Test func addBarWithoutADaySelectionOrDaysAddsAnIdea() {
        #expect(TripAddBar.targetDay(selection: nil, days: [], dayInView: nil, ideasAtTop: false) == nil)
    }
}
