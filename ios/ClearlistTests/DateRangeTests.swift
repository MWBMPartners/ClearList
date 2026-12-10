//
//  DateRangeTests.swift
//  ClearlistTests
//
//  The range calendar (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §4.3): two taps set a range, and a month laid
//  out in weeks. Android: `core/features-logic` `DateRangePickTest` and `CalendarMonthTest` (same names, same answers).
//

import Foundation
import Testing
@testable import Clearlist

private let gb = Locale(identifier: "en_GB")

@Suite struct DateRangePickTests {
    @Test func firstTapStarts() {
        let pick = DateRangePick().tap("2026-06-03")
        #expect(pick == DateRangePick(first: "2026-06-03"))
        #expect(pick.awaitingLast)
    }

    @Test func anEarlierDayMovesTheStart() {
        #expect(DateRangePick(first: "2026-06-03").tap("2026-06-01") == DateRangePick(first: "2026-06-01"))
    }

    @Test func theSameDayMakesOneDay() {
        let pick = DateRangePick(first: "2026-06-03").tap("2026-06-03")
        #expect(pick == DateRangePick(first: "2026-06-03", last: "2026-06-03"))
        #expect(!pick.awaitingLast)
        #expect(pick.saved?.first == "2026-06-03" && pick.saved?.last == "2026-06-03")
        #expect(pick.dayCount == 1)
    }

    @Test func aLaterDayEndsTheRange() {
        let pick = DateRangePick(first: "2026-06-03").tap("2026-06-06")
        #expect(pick == DateRangePick(first: "2026-06-03", last: "2026-06-06"))
        #expect(pick.dayCount == 4)
        #expect(pick.contains("2026-06-03") && pick.contains("2026-06-04") && pick.contains("2026-06-06"))
        #expect(!pick.contains("2026-06-02") && !pick.contains("2026-06-07"))
        // Across a month and a year.
        #expect(DateRangePick(first: "2026-12-31").tap("2027-01-02").dayCount == 3)
    }

    @Test func aTapAfterAWholeRangeStartsAgain() {
        let range = DateRangePick(first: "2026-06-03", last: "2026-06-06")
        #expect(range.tap("2026-06-10") == DateRangePick(first: "2026-06-10"))
        #expect(range.tap("2026-06-01") == DateRangePick(first: "2026-06-01"))
        #expect(range.tap("2026-06-04") == DateRangePick(first: "2026-06-04"))
    }

    /// F5 §2 (docs/plans/designs/F5-trip-setup.md): Add Stop's and Add Stay's proposal keeps its first day.
    @Test func aProposalTakesALaterDayAsItsLastDay() {
        let proposal = DateRangePick(first: "2027-03-01", last: "2027-03-15", proposed: true)
        #expect(proposal.tap("2027-03-08") == DateRangePick(first: "2027-03-01", last: "2027-03-08"))
        #expect(proposal.tap("2027-03-20") == DateRangePick(first: "2027-03-01", last: "2027-03-20"))
        // A proposal with only its first day (a one-day stop) takes a later day the same way.
        #expect(DateRangePick(first: "2027-03-01", proposed: true).tap("2027-03-02")
                == DateRangePick(first: "2027-03-01", last: "2027-03-02"))
        // Once tapped it is an ordinary range: the next tap starts again.
        #expect(proposal.tap("2027-03-08").tap("2027-03-10") == DateRangePick(first: "2027-03-10"))
    }

    @Test func aProposalStartsAgainOnItsFirstDayOrEarlier() {
        let proposal = DateRangePick(first: "2027-03-08", last: "2027-03-15", proposed: true)
        #expect(proposal.tap("2027-03-08") == DateRangePick(first: "2027-03-08"))
        #expect(proposal.tap("2027-03-05") == DateRangePick(first: "2027-03-05"))
        #expect(proposal.saved?.first == "2027-03-08" && proposal.saved?.last == "2027-03-15")
        #expect(!proposal.awaitingLast)
    }

    @Test func anUnsetLastDaySavesAsTheFirst() {
        let pick = DateRangePick(first: "2026-06-03")
        #expect(pick.saved?.first == "2026-06-03" && pick.saved?.last == "2026-06-03")
        #expect(pick.dayCount == 1)
        #expect(pick.contains("2026-06-03"))
        #expect(DateRangePick().saved == nil)
        #expect(DateRangePick().dayCount == nil)
        #expect(!DateRangePick().contains("2026-06-03"))
        #expect(!DateRangePick().awaitingLast)
    }

    @Test func theLastDayStaysWithinTheDayLimit() {
        let pick = DateRangePick(first: "2026-06-01")
        // 1 June to 31 August is 92 days, a stop's most; 1 September would be the 93rd.
        #expect(pick.canTap("2026-08-31"))
        #expect(pick.tap("2026-08-31").dayCount == TripTime.dayLimit)
        #expect(!pick.canTap("2026-09-01"))
        // A day before the first is a new first day; with a whole range, or nothing, every day starts one.
        #expect(pick.canTap("2025-01-01"))
        #expect(DateRangePick(first: "2026-06-01", last: "2026-06-02").canTap("2027-06-01"))
        #expect(DateRangePick().canTap("2027-06-01"))
    }
}

@Suite struct CalendarMonthTests {
    private let sunday = 1, monday = 2

    @Test func leadingBlanksForMondayAndSundayStarts() {
        // 1 June 2026 is a Monday.
        let mondayFirst = CalendarMonth.weeks(year: 2026, month: 6, firstWeekday: monday)
        #expect(mondayFirst[0][0] == "2026-06-01")
        let sundayFirst = CalendarMonth.weeks(year: 2026, month: 6, firstWeekday: sunday)
        #expect(Array(sundayFirst[0].prefix(2)) == [nil, "2026-06-01"])
        #expect(mondayFirst.count == 5 && sundayFirst.count == 5)
        #expect((mondayFirst + sundayFirst).allSatisfy { $0.count == 7 })
        // The last row is filled out with blanks: Tuesday 30 June, then five blanks (Monday start).
        #expect(mondayFirst.last == ["2026-06-29", "2026-06-30", nil, nil, nil, nil, nil])
    }

    @Test func aTwentyEightDayFebruaryFillsFourRowsExactly() {
        // 1 February 2026 is a Sunday.
        let weeks = CalendarMonth.weeks(year: 2026, month: 2, firstWeekday: sunday)
        #expect(weeks.count == 4)
        #expect(weeks[0][0] == "2026-02-01" && weeks[3][6] == "2026-02-28")
        #expect(weeks.joined().allSatisfy { $0 != nil })
    }

    @Test func aSixRowMonth() {
        // 1 March 2026 is a Sunday: six blanks before it when weeks start on Monday.
        let weeks = CalendarMonth.weeks(year: 2026, month: 3, firstWeekday: monday)
        #expect(weeks.count == 6)
        #expect(weeks[0] == [nil, nil, nil, nil, nil, nil, "2026-03-01"])
        #expect(weeks[5] == ["2026-03-30", "2026-03-31", nil, nil, nil, nil, nil])
        #expect(weeks.joined().compactMap { $0 }.count == 31)
    }

    @Test func leapYears() {
        func lastDay(_ year: Int) -> String? {
            CalendarMonth.weeks(year: year, month: 2, firstWeekday: monday).joined().compactMap { $0 }.last
        }
        #expect(lastDay(2028) == "2028-02-29")
        #expect(lastDay(2000) == "2000-02-29")
        #expect(lastDay(2100) == "2100-02-28")
        #expect(lastDay(2026) == "2026-02-28")
    }

    @Test func monthsStepAcrossYears() {
        func step(_ months: Int, _ year: Int, _ month: Int) -> [Int] {
            let next = CalendarMonth.adding(months, year: year, month: month)
            return [next.year, next.month]
        }
        #expect(step(1, 2026, 12) == [2027, 1])
        #expect(step(-1, 2026, 1) == [2025, 12])
        #expect(step(0, 2026, 6) == [2026, 6])
        #expect(step(12, 2026, 6) == [2027, 6])
        #expect(step(-25, 2026, 6) == [2024, 5])
        #expect(CalendarMonth.length(year: 2026, month: 4) == 30)
    }

    @Test func weekdaysCountFromSunday() {
        #expect(CalendarMonth.weekday(year: 2026, month: 6, day: 1) == monday)
        #expect(CalendarMonth.weekday(year: 2026, month: 2, day: 1) == sunday)
        #expect(CalendarMonth.weekday(year: 2026, month: 6, day: 6) == 7)
        #expect(CalendarMonth.weekdayOrder(firstWeekday: monday) == [2, 3, 4, 5, 6, 7, 1])
        #expect(CalendarMonth.weekdayOrder(firstWeekday: sunday) == [1, 2, 3, 4, 5, 6, 7])
        #expect(CalendarMonth.weekdayOrder(firstWeekday: 7).first == 7)
        // The phone's calendar numbers weekdays the same way.
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        let june1 = Date(timeIntervalSince1970: TimeInterval(TripTime.daysFromCivil(2026, 6, 1) * 86_400 + 43_200))
        #expect(calendar.component(.weekday, from: june1) == monday)
    }

    @Test func theCalendarsWords() {
        #expect(TripText.monthTitle(year: 2026, month: 6, locale: gb) == "June 2026")
        #expect(TripText.dayCount(1) == "1 day")
        #expect(TripText.dayCount(4) == "4 days")
    }
}

/// F5 §1: several places in New List share the trip's days, a travel day between each two.
@Suite struct TripSplitTests {
    private func pairs(_ ranges: [(first: String, last: String)]) -> [String] { ranges.map { "\($0.first)/\($0.last)" } }

    @Test func splitDaysShareTheTravelDays() {
        #expect(pairs(TripSplit.ranges(first: "2027-03-01", last: "2027-03-15", count: 2))
                == ["2027-03-01/2027-03-08", "2027-03-08/2027-03-15"])
        #expect(pairs(TripSplit.ranges(first: "2027-03-01", last: "2027-03-15", count: 1)) == ["2027-03-01/2027-03-15"])
        // Across a month end: 28 February to 6 March over three places.
        #expect(pairs(TripSplit.ranges(first: "2027-02-28", last: "2027-03-06", count: 3))
                == ["2027-02-28/2027-03-02", "2027-03-02/2027-03-04", "2027-03-04/2027-03-06"])
        #expect(TripSplit.ranges(first: "2027-03-01", last: "2027-03-15", count: 0).isEmpty)
        #expect(TripSplit.ranges(first: "March", last: "2027-03-15", count: 2).isEmpty)
    }

    @Test func splitDaysGiveTheSpareDayToTheEarlierStops() {
        #expect(pairs(TripSplit.ranges(first: "2027-03-01", last: "2027-03-14", count: 2))
                == ["2027-03-01/2027-03-08", "2027-03-08/2027-03-14"])
        #expect(pairs(TripSplit.ranges(first: "2027-03-01", last: "2027-03-10", count: 3))
                == ["2027-03-01/2027-03-04", "2027-03-04/2027-03-07", "2027-03-07/2027-03-10"])
        #expect(pairs(TripSplit.ranges(first: "2027-03-01", last: "2027-03-09", count: 3))
                == ["2027-03-01/2027-03-04", "2027-03-04/2027-03-07", "2027-03-07/2027-03-09"])
    }

    @Test func splitDaysPutEveryPlaceOnADayWhenThereAreMorePlacesThanDays() {
        #expect(pairs(TripSplit.ranges(first: "2027-03-01", last: "2027-03-01", count: 3))
                == ["2027-03-01/2027-03-01", "2027-03-01/2027-03-01", "2027-03-01/2027-03-01"])
        #expect(pairs(TripSplit.ranges(first: "2027-03-01", last: "2027-03-02", count: 3))
                == ["2027-03-01/2027-03-02", "2027-03-02/2027-03-02", "2027-03-02/2027-03-02"])
    }

    /// F7 §1: a place whose days the user set keeps them; the others share the rest around it.
    @Test func splitDaysShareTheRestAroundTheUsersOwnDays() {
        let (first, last) = ("2027-03-01", "2027-03-15")
        #expect(pairs(TripSplit.ranges(first: first, last: last, count: 3, pinned: [:]))
                == pairs(TripSplit.ranges(first: first, last: last, count: 3)))
        #expect(pairs(TripSplit.ranges(first: first, last: last, count: 3, pinned: [0: ("2027-03-01", "2027-03-04")]))
                == ["2027-03-01/2027-03-04", "2027-03-04/2027-03-10", "2027-03-10/2027-03-15"])
        #expect(pairs(TripSplit.ranges(first: first, last: last, count: 3, pinned: [1: ("2027-03-06", "2027-03-09")]))
                == ["2027-03-01/2027-03-06", "2027-03-06/2027-03-09", "2027-03-09/2027-03-15"])
        #expect(pairs(TripSplit.ranges(first: first, last: last, count: 3, pinned: [2: ("2027-03-12", "2027-03-15")]))
                == ["2027-03-01/2027-03-07", "2027-03-07/2027-03-12", "2027-03-12/2027-03-15"])
        // A place given the whole trip leaves the others its last day.
        #expect(pairs(TripSplit.ranges(first: first, last: last, count: 3, pinned: [0: (first, last)]))
                == ["2027-03-01/2027-03-15", "2027-03-15/2027-03-15", "2027-03-15/2027-03-15"])
        #expect(TripSplit.ranges(first: first, last: "March", count: 2, pinned: [:]).isEmpty)
    }
}
