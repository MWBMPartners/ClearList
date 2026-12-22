//
//  TripHubTextTests.swift
//  ClearlistTests
//
//  What V2's trip screens say and decide (P7-1 to P7-4): money, cancel-by dates, the hub's bookings, typed travellers and
//  budget, a booking's change rows, what a copy leaves behind, and where-to-stay estimates.
//

import Foundation
import Testing
@testable import Clearlist

private let gb = Locale(identifier: "en_GB")
private func epoch(_ text: String) -> Int { Int(ISO8601DateFormatter().date(from: text)!.timeIntervalSince1970) }

struct TripHubTextTests {
    @Test func cancelByNamesItsZoneAndSaysWhenItWasAssumed() throws {
        let now = epoch("2027-04-01T12:00:00Z")
        let later = try #require(TripHubText.cancelBy("2027-05-01 18:00 Europe/Rome", now: now, locale: gb))
        #expect(later.hasPrefix("Cancel by Sat"))
        #expect(later.hasSuffix("18:00 (Rome time)"))
        let assumed = try #require(TripHubText.cancelBy("2027-04-03 Europe/London assumed", now: now, locale: gb))
        #expect(assumed.hasSuffix("(London time, assumed): 2 days left"))
        let passed = try #require(TripHubText.cancelBy("2027-03-01 Europe/London", now: now, locale: gb))
        #expect(passed.hasPrefix("Cancel-by date passed"))
        #expect(TripHubText.cancelBy(nil, now: now) == nil)
        #expect(TripHubText.cancelBy("soon", now: now) == nil)
    }

    @Test func aStayIsOneBookingAndCancelledOnesStayListed() {
        let plans = [
            TripHubPlan(id: "c", name: "Check out: Hotel Roma", day: "2027-05-04", booking: true),
            TripHubPlan(id: "b", name: "Check in: Hotel Roma", day: "2027-05-01", booking: true),
            TripHubPlan(id: "a", name: "Flight BA 2490", day: "2027-05-01", start: 1, bookingRef: "XK42QP", cancelled: true),
            TripHubPlan(id: "d", name: "Walk", day: "2027-05-02"),
        ]
        let bookings = TripHubText.bookings(plans)
        #expect(bookings.map(\.id) == ["a", "b"])
        #expect(bookings[0].cancelled)
    }

    @Test func spendingNeverAddsBillsToCostsAndSaysWhenOver() {
        let over = TripHubSpending(currency: "GBP", budgetMinor: 1000, bookedMinor: 1200, billedMinor: 300, leftAtMostMinor: -200, over: true)
        #expect(TripHubText.spending(over, locale: gb) == ["Budget £10.00", "Costs on plans £12.00", "Bills £3.00", "Over budget by at least £2.00"])
        let none = TripHubSpending(currency: "GBP", budgetMinor: nil, bookedMinor: 0, billedMinor: 500, leftAtMostMinor: nil, over: false)
        #expect(TripHubText.spending(none, locale: gb) == ["Bills £5.00"])
        #expect(TripHubText.unknownAmounts(0) == nil)
    }

    @Test @MainActor func typedTravellersAndBudget() {
        #expect(TripHubText.typedTravellers("") == .some(nil))
        #expect(TripHubText.typedTravellers(" 4 ") == .some(4))
        #expect(TripHubText.typedTravellers("0") == nil)
        #expect(TripHubText.typedTravellers("100") == nil)
        #expect(TripHubText.typedBudget("", currency: "GBP", locale: gb) == .some(nil))
        #expect(TripHubText.typedBudget("12.50", currency: "GBP", locale: gb) == .some(TripHubMoney(minor: 1250, currency: "GBP")))
        #expect(TripHubText.typedBudget("0", currency: "GBP", locale: gb) == nil)
        #expect(TripHubText.typedBudget("lots", currency: "GBP", locale: gb) == nil)
    }

    @Test func changeValuesReadAsAPersonWrites() {
        #expect(BookingChangeText.value("cost", "2600 GBP", locale: gb) == "£26.00")
        #expect(BookingChangeText.value("start", "2027-05-01 15:40 Europe/Rome", locale: gb).hasSuffix("15:40 (Rome time)"))
        #expect(BookingChangeText.value("place", nil) == "Not set")
        #expect(BookingChangeText.value("number", "BA 2490") == "BA 2490")
    }

    /// Accepting one change can move another: the row shows what it replaces now, and who edited it as first told.
    @Test func changeRowsFollowThePlanAfterAnAccept() {
        let start = BookingFieldChange(field: "start", old: "2027-05-01 10:00", new: "2027-05-01 11:00", byHand: "no")
        let end = BookingFieldChange(field: "end", old: "2027-05-01 12:00", new: "2027-05-01 14:00", byHand: "no")
        let cost = BookingFieldChange(field: "cost", old: "100 GBP", new: "200 GBP", byHand: "yes")
        let movedEnd = BookingFieldChange(field: "end", old: "2027-05-01 13:00", new: "2027-05-01 14:00", byHand: "yes")
        let rows = BookingChangeText.rows(first: [start, end, cost], current: [movedEnd], done: ["start": .updated])
        #expect(rows.map(\.state) == [.updated, .offered, .already])
        #expect(rows[1].change.old == "2027-05-01 13:00")
        #expect(rows[1].change.byHand == "no")
        let edit = BookingEdit(plan: BookedPlan(name: "x"), applied: ["start"], already: ["cost"], kept: ["end"])
        #expect(["start", "cost", "end"].map { BookingChangeText.state($0, edit) } == [.updated, .already, .kept])
    }

    @Test func whatACopyLeavesBehind() {
        #expect(TripCopyText.leftOut(TripCopyLeftOut(what: "bookingReferences", why: "oldBooking", count: 1))
                == "1 booking reference (from the old booking)")
        #expect(TripCopyText.leftOut(TripCopyLeftOut(what: "members", why: "people", count: 2)) == "2 people (other people aren't copied)")
        #expect(TripCopyText.leftOut(TripCopyLeftOut(what: "providerIDs", why: "oldTrip", count: 3)) == nil)
        #expect(TripCopyText.counts(TripCopyCounts(lists: 3, plans: 2, places: 1)) == ["2 plans", "1 idea"])
    }

    @Test func typedTimesAreReadAs24HourTimes() {
        #expect(StayText.clock("9:00") == "09:00")
        #expect(StayText.clock(" 15.30 ") == "15:30")
        #expect(StayText.clock("3pm") == nil)
        #expect(StayText.clock("24:00") == nil)
    }

    @Test func estimatesTakeTheQuickerOfWalkingAndARide() {
        #expect(StayPlanner.estimatedMinutes(meters: 0, mode: nil) == 0)
        #expect(StayPlanner.estimatedMinutes(meters: 400, mode: nil) == 7)     // 520 m on foot
        #expect(StayPlanner.estimatedMinutes(meters: 10_000, mode: nil) == 45) // 13 km: 40 min and 5
        #expect(StayText.duration(45) == "45 min")
        #expect(StayText.duration(120) == "2 h")
        #expect(StayText.duration(135) == "2 h 15 min")
        #expect(StayText.travel(StayTravel(estimatedMinutes: 30, unknownLegs: 1))
                == ["About 30 min of travel, estimated from straight-line distances", "1 journey's time is unknown"])
    }
}
