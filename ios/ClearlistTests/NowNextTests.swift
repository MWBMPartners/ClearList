//
//  NowNextTests.swift
//  ClearlistTests
//
//  Now and next (holiday plan M9a §2): the pure rules on the shared vectors in NowNextVectors.json (which
//  Android's NowNextTest reads a copy of), with an injected clock and time zone.
//

import Foundation
import Testing
@testable import Clearlist

private enum NowNextVectors {
    static let root: [String: Any] = {
        let url = Bundle(for: NowNextVectorsBundleToken.self).url(forResource: "NowNextVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("NowNextVectors.json")
        do {
            return try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any]
        } catch {
            fatalError("NowNextVectors.json: \(error)")
        }
    }()

    static let trip = "11111111-2222-3333-4444-555555555555"
    static let stop = "66666666-7777-8888-9999-aaaaaaaaaaaa"

    static func plan(_ row: [String: Any]) -> NowNextPlan {
        NowNextPlan(id: row["id"] as! String, tripID: trip, stopID: stop, day: "2026-06-02", name: row["name"] as! String,
                    placeName: nil, start: row["start"] as! Int, zoneID: root["zone"] as! String,
                    checked: row["checked"] as! Bool, crossedOut: row["crossedOut"] as! Bool, onDay: row["onDay"] as! Bool,
                    remindsHere: row["remindsHere"] as! Bool, travelSeconds: row["travelSeconds"] as? Int,
                    travelMode: (row["travelSeconds"] as? Int) == nil ? nil : .walk)
    }

    static var plans: [NowNextPlan] { (root["plans"] as! [[String: Any]]).map(plan) }
    static func rows(_ key: String) -> [[String: Any]] { root[key] as! [[String: Any]] }
    static func ids(_ plans: [NowNextPlan]) -> [String] { plans.map(\.id) }
}

private final class NowNextVectorsBundleToken {}

/// A bare timed plan for the rule tests.
private func plan(_ id: String = "a", start: Int, travel: Int? = nil, mode: TravelMode? = .walk, zone: String = "Europe/London",
                  checked: Bool = false, crossedOut: Bool = false, onDay: Bool = true, reminds: Bool = true) -> NowNextPlan {
    NowNextPlan(id: id, tripID: NowNextVectors.trip, stopID: NowNextVectors.stop, day: "2026-06-02", name: "Plan \(id)", placeName: nil,
                start: start, zoneID: zone, checked: checked, crossedOut: crossedOut, onDay: onDay, remindsHere: reminds,
                travelSeconds: travel, travelMode: travel == nil ? nil : mode)
}

private let london = TimeZone(identifier: "Europe/London")!
private let british = Locale(identifier: "en_GB")

@Suite struct NowNextTests {
    @Test func upcomingSkipsDoneCrossedOutAndIdeas() {
        let up = NowNext.upcoming(NowNextVectors.plans, now: 1_780_358_400)
        #expect(NowNextVectors.ids(up) == ["p1", "p2", "p7", "p3"])
        #expect(NowNext.upcoming(NowNextVectors.plans, now: 1_780_358_400, limit: 2).count == 2)
        #expect(NowNext.upcoming(NowNextVectors.plans, now: 1_780_358_400, limit: 0).isEmpty)
        // A plan that has started is "now", not "next"; the start itself is not upcoming.
        let one = [plan(start: 1_000)]
        #expect(NowNext.upcoming(one, now: 999).count == 1)
        #expect(NowNext.upcoming(one, now: 1_000).isEmpty)
        // Equal starts are ordered by id.
        let tie = [plan("b", start: 50), plan("a", start: 50)]
        #expect(NowNextVectors.ids(NowNext.upcoming(tie, now: 0)) == ["a", "b"])
    }

    @Test func momentsFollowTheVectors() {
        let plans = NowNextVectors.plans
        for row in NowNextVectors.rows("moments") {
            let now = row["now"] as! Int
            let up = NowNext.upcoming(plans, now: now, limit: 3)
            #expect(NowNextVectors.ids(up) == row["upcoming"] as! [String], "upcoming at \(now)")
            let expected = row["phase"] as? [String: Any]
            if let first = up.first, let expected {
                let until = expected["until"] as? Int ?? 0
                let want: NowNext.Phase
                switch expected["kind"] as! String {
                case "leaveIn": want = .leaveIn(until: until)
                case "timeToLeave": want = .timeToLeave(until: until)
                case "startsIn": want = .startsIn(until: until)
                default: want = .startingNow
                }
                #expect(NowNext.phase(first, now: now) == want, "phase at \(now)")
            } else {
                #expect(up.isEmpty && expected == nil, "no plan, no phase at \(now)")
            }
            #expect(NowNext.activityTarget(plans, now: now)?.id == row["activity"] as? String, "activity at \(now)")
        }
    }

    @Test func activityWindowIsEightHoursInclusive() {
        let p = [plan(start: 8 * 3_600)]
        #expect(NowNext.activityTarget(p, now: 0)?.id == "a")
        #expect(NowNext.activityTarget(p, now: -1) == nil)
        // Only the first upcoming plan is the target, even when a later one is nearer the window.
        #expect(NowNext.activityTarget([plan("a", start: 9 * 3_600), plan("b", start: 10 * 3_600)], now: 0) == nil)
    }

    @Test func phaseWithoutTravelCountsToTheStart() {
        let p = plan(start: 1_000)
        #expect(NowNext.phase(p, now: 0) == .startsIn(until: 1_000))
        #expect(NowNext.phase(p, now: 999) == .startsIn(until: 1_000))
        #expect(NowNext.phase(p, now: 1_000) == .startingNow)
        #expect(NowNext.leaveBy(p) == nil)
    }

    @Test func leaveByRoundsTravelUpToWholeMinutes() {
        let leaves = NowNextVectors.root["leaveBy"] as! [String: Any]
        for p in NowNextVectors.plans { #expect(NowNext.leaveBy(p) == leaves[p.id] as? Int, "leaveBy \(p.id)") }
        #expect(NowNext.leaveBy(plan(start: 6_000, travel: 1)) == 6_000 - 60)
        #expect(NowNext.leaveBy(plan(start: 6_000, travel: 60)) == 6_000 - 60)
        #expect(NowNext.leaveBy(plan(start: 6_000, travel: 61)) == 6_000 - 120)
        #expect(NowNext.leaveBy(plan(start: 6_000, travel: 0)) == 6_000 - 60) // at least a minute, as the gap row
        #expect(NowNext.leaveBy(plan(start: 6_000, travel: 1_330)) == 6_000 - 23 * 60)
    }

    @Test func leaveNoticesFollowTheVectors() {
        for row in NowNextVectors.rows("moments") {
            let now = row["now"] as! Int
            let got = LeaveNotices.plan(NowNextVectors.plans, now: now, fired: [:]).map { [$0.plan.id, $0.fireAt] as [AnyHashable] }
            let want = (row["notices"] as! [[Any]]).map { [$0[0] as! String, $0[1] as! Int] as [AnyHashable] }
            #expect(got == want, "notices at \(now)")
        }
        for row in NowNextVectors.rows("notices") {
            let plans: [NowNextPlan]
            if row["plans"] is String { plans = NowNextVectors.plans } else { plans = (row["plans"] as! [[String: Any]]).map(NowNextVectors.plan) }
            let fired = (row["fired"] as! [String: Int])
            let got = LeaveNotices.plan(plans, now: row["now"] as! Int, fired: fired).map { [$0.plan.id, $0.fireAt] as [AnyHashable] }
            let want = (row["expect"] as! [[Any]]).map { [$0[0] as! String, $0[1] as! Int] as [AnyHashable] }
            #expect(got == want, Comment(rawValue: row["name"] as! String))
        }
    }

    @Test func leaveNoticesCarryTheirIdAndLeaveBy() throws {
        let notice = try #require(LeaveNotices.plan([plan("ABC", start: 50_000, travel: 600)], now: 0, fired: [:]).first)
        #expect(notice.id == "clearlist.leave.ABC")
        #expect(notice.leaveBy == 50_000 - 600)
        #expect(notice.fireAt == 50_000 - 1_200)
    }

    @Test func leaveNoticesSkipPlansForSomeoneElse() {
        let mine = plan("a", start: 10_000, travel: 600)
        let theirs = plan("b", start: 10_000, travel: 600, reminds: false)
        #expect(NowNextVectors.ids(LeaveNotices.plan([mine, theirs], now: 0, fired: [:]).map(\.plan)) == ["a"])
    }

    @Test func leaveNoticesAreNeverLate() {
        // fireAt = 10 000 − 600 − 600 = 8 800.
        let p = [plan(start: 10_000, travel: 600)]
        #expect(LeaveNotices.plan(p, now: 8_795, fired: [:]).count == 1)   // exactly 5 s ahead
        #expect(LeaveNotices.plan(p, now: 8_796, fired: [:]).isEmpty)       // 4 s ahead is too close
        #expect(LeaveNotices.plan(p, now: 8_800, fired: [:]).isEmpty)
        // No travel time, no reminder.
        #expect(LeaveNotices.plan([plan(start: 10_000)], now: 0, fired: [:]).isEmpty)
    }

    @Test func leaveNoticesStayWithinADay() {
        let p = [plan(start: 86_400 + 1_200, travel: 600)] // fireAt = now + 86 400 + 0 → exactly a day
        #expect(LeaveNotices.plan(p, now: 0, fired: [:]).count == 1)
        #expect(LeaveNotices.plan([plan(start: 86_400 + 1_201, travel: 600)], now: 0, fired: [:]).isEmpty)
    }

    @Test func leaveNoticesKeepTheSixSoonest() {
        let plans = (0..<9).map { plan("p\($0)", start: 10_000 + (8 - $0) * 1_000, travel: 600) }
        let notices = LeaveNotices.plan(plans, now: 0, fired: [:])
        #expect(notices.count == LeaveNotices.maxPending)
        #expect(notices.map(\.plan.id) == ["p8", "p7", "p6", "p5", "p4", "p3"])
        #expect(notices.map(\.fireAt) == notices.map(\.fireAt).sorted())
    }

    @Test func aFiredNoticeIsNotRepeatedForTheSameStart() {
        let p = plan(start: 10_000, travel: 600)
        let notice = LeaveNotices.plan([p], now: 0, fired: [:])
        #expect(notice.count == 1)
        // The refresh after the notice's fireAt records it...
        let ledger = LeaveNotices.fired([:], scheduled: notice, now: notice[0].fireAt)
        #expect(ledger == ["a": 10_000])
        // ...and a plan at the same start isn't scheduled again, even if the ETA moved its fireAt into the future.
        #expect(LeaveNotices.plan([plan(start: 10_000, travel: 1_800)], now: 100, fired: ledger).isEmpty)
        // A notice that hasn't fired yet isn't recorded.
        #expect(LeaveNotices.fired([:], scheduled: notice, now: notice[0].fireAt - 1).isEmpty)
    }

    @Test func imminentNoticesAreLeftOnlyForPlansStillToRemind() {
        let p = plan(start: 10_000, travel: 600)
        let armed = LeaveNotices.plan([p], now: 0, fired: [:])[0]   // fires at 8 800
        func imminent(_ plans: [NowNextPlan], _ now: Int, lateBy: Int = 0) -> [String] {
            LeaveNotices.imminent([armed], plans: plans, now: now, lateBy: lateBy).map(\.id)
        }
        // Inside its last 5 s (too late to plan again, so `plan` no longer wants it): left as it is.
        #expect(imminent([p], armed.fireAt - 4) == [armed.id])
        #expect(LeaveNotices.plan([p], now: armed.fireAt - 4, fired: [:]).isEmpty)
        // Further ahead it is plan's to keep; once its moment has passed it has gone off, unless it may be late by up to lateBy.
        #expect(imminent([p], armed.fireAt - 5).isEmpty)
        #expect(imminent([p], armed.fireAt).isEmpty)
        #expect(imminent([p], armed.fireAt + 299, lateBy: 300) == [armed.id])
        #expect(imminent([p], armed.fireAt + 300, lateBy: 300).isEmpty)
        // A longer journey keeps it; done, crossed out, moved, someone else's, without travel or another plan loses it.
        #expect(imminent([plan(start: 10_000, travel: 660)], armed.fireAt - 3) == [armed.id])
        let changed = [plan(start: 10_000, travel: 600, checked: true), plan(start: 10_000, travel: 600, crossedOut: true),
                       plan(start: 13_600, travel: 600), plan(start: 10_000, travel: 600, reminds: false), plan(start: 10_000, travel: nil),
                       plan("b", start: 10_000, travel: 600)]
        for other in changed { #expect(imminent([other], armed.fireAt - 3).isEmpty, "\(other)") }
    }

    @Test func aMovedPlanIsRemindedAgain() {
        let fired = ["a": 10_000]
        let moved = plan(start: 20_000, travel: 600)
        #expect(LeaveNotices.plan([moved], now: 9_000, fired: fired).count == 1)
    }

    @Test func firedLedgerForgetsOldPlans() {
        let now = 1_000_000
        let ledger = LeaveNotices.fired(["old": now - 86_401, "edge": now - 86_400, "new": now + 5], scheduled: [], now: now)
        #expect(ledger == ["edge": now - 86_400, "new": now + 5])
    }

    @Test func minutesLeftFollowTheVectors() {
        for row in NowNextVectors.rows("minutesLeft") {
            #expect(LeaveNotices.minutesLeft(leaveBy: row["leaveBy"] as! Int, now: row["now"] as! Int) == row["minutes"] as! Int)
        }
        #expect(LeaveNotices.minutesLeft(leaveBy: 100, now: 99) == 1)
    }

    @Test func tripDayLinksNeedAStopAndARealDate() {
        for row in NowNextVectors.rows("dayLinks") {
            let target = TripDayLink.parse(stop: row["stop"] as? String, day: row["day"] as? String)
            #expect((target != nil) == (row["valid"] as! Bool), "\(row)")
        }
        let upper = TripDayLink.parse(stop: NowNextVectors.stop.uppercased(), day: "2026-03-29") // the spring-forward day
        #expect(upper == TripDayLink.Target(stopID: NowNextVectors.stop, day: "2026-03-29"))
        #expect(TripDayLink.parse(stop: NowNextVectors.stop, day: "2026-6-2") == nil)
        let stored = TripDayLink.stored(upper!)
        #expect(stored == "\(NowNextVectors.stop)|2026-03-29")
        #expect(TripDayLink.parseStored(stored) == upper)
        #expect(TripDayLink.parseStored("junk") == nil && TripDayLink.parseStored(nil) == nil)
        let url = TripDayLink.url(tripID: NowNextVectors.trip.uppercased(), stopID: NowNextVectors.stop, day: "2026-06-02")
        #expect(url?.absoluteString == "clearlist://list?id=\(NowNextVectors.trip)&stop=\(NowNextVectors.stop)&day=2026-06-02")
    }

    @Test func remindersFollowAssigneesOnSharedTripsOnly() {
        // Personal trip: everyone, whatever the assignee.
        #expect(NowNext.remindsHere(tripIsShared: false, assigneeKey: "n:sam", assigneeUserID: nil, me: "ME"))
        // Shared: unassigned reaches everyone; an assignee reaches only that account, case-insensitively.
        #expect(NowNext.remindsHere(tripIsShared: true, assigneeKey: nil, assigneeUserID: nil, me: nil))
        #expect(NowNext.remindsHere(tripIsShared: true, assigneeKey: "u:abc", assigneeUserID: "ABC", me: "abc"))
        #expect(!NowNext.remindsHere(tripIsShared: true, assigneeKey: "u:abc", assigneeUserID: "abc", me: "def"))
        #expect(!NowNext.remindsHere(tripIsShared: true, assigneeKey: "n:sam", assigneeUserID: nil, me: "abc"))
        #expect(!NowNext.remindsHere(tripIsShared: true, assigneeKey: "u:abc", assigneeUserID: "abc", me: nil))
    }

    @Test func promptShowsOnlyWhenItCanHelp() {
        func shows(_ i: Int) -> Bool {
            let on = (0..<5).map { $0 != i }
            return LeavePrompt.shows(enabled: on[0], notAskedYet: on[1], dismissed: !on[2], isToday: on[3], hasUpcomingTimedPlan: on[4])
        }
        #expect(LeavePrompt.shows(enabled: true, notAskedYet: true, dismissed: false, isToday: true, hasUpcomingTimedPlan: true))
        for i in 0..<5 { #expect(!shows(i), "condition \(i) off") }
    }

    @Test func textsReadInBritishEnglish() {
        let plans = NowNextVectors.plans
        let p1 = plans[0], p2 = plans[1]
        #expect(NowNextText.leaveTitle(minutes: 10, name: p1.name) == "Leave in 10 min for British Museum")
        #expect(NowNextText.leaveBody(p1, locale: british) == "14 min walking · starts 10:30")
        var transit = p2
        transit.travelMode = .transit
        #expect(NowNextText.leaveBody(transit, locale: british) == "23 min by public transport · starts 13:00")
        #expect(NowNextText.caption(name: p2.name, start: p2.start, zone: london, locale: british) == "Next · Tower of London · 13:00")
        #expect(TravelText.journey(minutes: 9, mode: .drive) == "9 min driving")
        #expect(TravelText.journey(minutes: 65, mode: .walk) == "1 h 5 min walking")
        // Without travel there's no journey.
        #expect(NowNextText.leaveBody(plans[2], locale: british) == "Starts 19:00")
    }

    // MARK: Time zones and DST

    @Test func timesShowInTheStopsZoneAcrossDaylightSaving() {
        // 2026-03-29 01:00Z is when London springs forward: 00:59Z is 00:59 GMT, 01:00Z is 02:00 BST.
        let before = 1_774_746_000 - 60, after = 1_774_746_000
        let ny = TimeZone(identifier: "America/New_York")!
        #expect(NowNextText.time(before, zone: london, locale: british) == "00:59")
        #expect(NowNextText.time(after, zone: london, locale: british) == "02:00")
        #expect(NowNextText.time(after, zone: ny, locale: british) == "21:00") // 29 March 21:00 the evening before: EDT
    }

    @Test func aZoneChangeMovesTheWordsButNotTheRules() {
        // The same instant on a plan in London (BST, UTC+1) and in New York (EDT, UTC−4).
        let start = 1_780_401_600 // 2026-06-02 12:00Z
        let inLondon = plan(start: start, travel: 840, zone: "Europe/London")
        let inNewYork = plan(start: start, travel: 840, zone: "America/New_York")
        #expect(NowNextText.state(inLondon, locale: british).startText == "13:00")
        #expect(NowNextText.state(inNewYork, locale: british).startText == "08:00")
        #expect(NowNextText.state(inNewYork, locale: british).caption == "Next · Plan a · 08:00")
        #expect(NowNext.leaveBy(inLondon) == NowNext.leaveBy(inNewYork))
        #expect(NowNext.phase(inLondon, now: start - 3_600) == NowNext.phase(inNewYork, now: start - 3_600))
        #expect(LeaveNotices.plan([inLondon], now: 0, fired: [:]).map(\.fireAt) == LeaveNotices.plan([inNewYork], now: 0, fired: [:]).map(\.fireAt))
    }

    @Test func leaveByAcrossTheSpringForwardGapIsPlainSeconds() {
        // A plan at 02:30 BST on 29 March (01:30Z) with a 30 min trip: leave 01:00Z, the second the clocks jump.
        let start = 1_774_746_000 + 1_800
        let p = plan(start: start, travel: 1_800, zone: "Europe/London")
        #expect(NowNext.leaveBy(p) == 1_774_746_000)
        #expect(NowNextText.state(p, locale: british).startText == "02:30")
        #expect(NowNextText.state(p, locale: british).leaveBy == Date(timeIntervalSince1970: 1_774_746_000))
    }
}
