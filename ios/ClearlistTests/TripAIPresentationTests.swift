//
//  TripAIPresentationTests.swift
//  ClearlistTests
//
//  What the trip screens show of AI suggestions (AI trips I2): whether anything shows, which drafts sit where, the
//  words on a card and what each decision sends, and the edit form. Pure rules over states: no views, no network.
//  Android ports these under the same names (`TripAiPlacementTest`, `TripAiCardTest`).
//

import Foundation
import Testing
@testable import Clearlist

private let stopA = UUID(uuidString: "00000000-0000-4000-a000-0000000000a1")!
private let stopB = UUID(uuidString: "00000000-0000-4000-a000-0000000000b1")!
private let trip = UUID(uuidString: "00000000-0000-4000-a000-000000000001")!
private let me = UUID(uuidString: "00000000-0000-4000-8000-0000000000aa")!
private let london = TimeZone(identifier: "Europe/London")!
private let tokyo = TimeZone(identifier: "Asia/Tokyo")!

private func at(_ text: String) -> Date { TripAIStamp.parse(text)! }

private func draft(_ n: Int, stop: UUID = stopA, day: String? = "2027-03-01", start: String? = nil, end: String? = nil,
                   status: String = "suggested", validation: String = "current", poll: Bool = false, yes: Int = 0, no: Int = 0,
                   name: String? = nil) -> TripAISuggestion {
    TripAISuggestion(id: UUID(uuidString: String(format: "00000000-0000-4000-c000-%012d", n))!, listId: stop, name: name ?? "Draft \(n)",
                     dayDate: day, startAt: start.map(at), endAt: end.map(at), zone: "Europe/London", validation: validation,
                     status: status, pollOpen: poll, interested: yes, notInterested: no, createdAt: at("2027-02-27T10:00:00Z"))
}

private func state(_ drafts: [TripAISuggestion], mode: TripAIMode = .shared, canManage: Bool = true, available: Bool = true,
                   members: Int = 7) -> TripAIState {
    TripAIState(tripId: trip, mode: mode, available: available, canManage: canManage, ownerId: me, memberCount: members,
                suggestions: drafts, serverTime: at("2026-12-16T12:00:00Z"))
}

private func plan(_ n: Int, _ start: String?, crossedOut: Bool = false) -> TimedPlan {
    TimedPlan(id: "PLAN-\(n)", name: "Plan \(n)", start: start.map(at), end: nil, crossedOut: crossedOut)
}

struct TripAIPresentationTests {
    // MARK: Whether anything shows

    @Test func nothingShowsUnlessTheServerHasTheFeatureAndTheSwitchIsOn() {
        let withDrafts = state([draft(1, start: "2027-03-01T09:00:00Z", end: "2027-03-01T10:00:00Z")])
        let empty = state([], available: true)
        let off = state([], available: false)
        #expect(TripAIPlacement.shows(isAvailable: true, state: empty))
        #expect(!TripAIPlacement.shows(isAvailable: nil, state: empty), "the probe hasn't answered")
        #expect(!TripAIPlacement.shows(isAvailable: false, state: empty), "a server without the feature")
        #expect(!TripAIPlacement.shows(isAvailable: true, state: nil), "no state yet")
        #expect(!TripAIPlacement.shows(isAvailable: true, state: off), "the switch is off for this caller")
        // A switch turned off later keeps existing drafts readable, votable and decidable.
        var turnedOff = withDrafts
        turnedOff.available = false
        #expect(TripAIPlacement.shows(isAvailable: true, state: turnedOff))
        #expect(!TripAIPlacement.shows(isAvailable: false, state: turnedOff))
        #expect(TripAIPlacement.visible(nil, stop: stopA).isEmpty)
    }

    // MARK: Where drafts sit

    @Test func aDraftSitsBeforeTheFirstPlanThatStartsAfterIt() {
        let plans = [plan(1, "2027-03-01T08:00:00Z"), plan(2, "2027-03-01T13:00:00Z"), plan(3, "2027-03-01T15:00:00Z")]
        let between = draft(1, start: "2027-03-01T12:00:00Z", end: "2027-03-01T12:45:00Z")
        let first = draft(2, start: "2027-03-01T07:00:00Z", end: "2027-03-01T07:30:00Z")
        let last = draft(3, start: "2027-03-01T18:00:00Z", end: "2027-03-01T19:00:00Z")
        let same = draft(4, start: "2027-03-01T12:30:00Z", end: "2027-03-01T13:00:00Z")
        let rows = TripAIPlacement.rows(plans: plans, drafts: [last, between, first, same], day: "2027-03-01")
        #expect(rows == [.draft(first), .plan("PLAN-1"), .draft(between), .draft(same), .plan("PLAN-2"), .plan("PLAN-3"), .draft(last)])
        // Untimed plans are never the anchor, and a draft that starts with a plan sits before the one after it.
        let mixed = [plan(1, "2027-03-01T08:00:00Z"), plan(2, nil), plan(3, "2027-03-01T13:00:00Z")]
        let rows2 = TripAIPlacement.rows(plans: mixed, drafts: [between], day: "2027-03-01")
        #expect(rows2 == [.plan("PLAN-1"), .plan("PLAN-2"), .draft(between), .plan("PLAN-3")])
        #expect(TripAIPlacement.rows(plans: [], drafts: [between], day: "2027-03-01") == [.draft(between)])
    }

    @Test func untimedDraftsGoToIdeas() {
        let idea = draft(1, day: nil)
        let timed = draft(2, start: "2027-03-01T09:00:00Z", end: "2027-03-01T10:00:00Z")
        let dayOnly = draft(3, day: "2027-03-01")
        let gone = draft(4, day: "2027-03-09", start: "2027-03-09T09:00:00Z", end: "2027-03-09T10:00:00Z")
        let ideas = TripAIPlacement.ideaDrafts([timed, idea, dayOnly, gone], days: ["2027-03-01", "2027-03-02"])
        #expect(Set(ideas.map(\.id)) == [idea.id, dayOnly.id, gone.id], "untimed ones, and one whose day the stop no longer has")
        let rows = TripAIPlacement.rows(plans: [plan(1, nil)], drafts: ideas, day: nil)
        #expect(rows.first == .plan("PLAN-1") && rows.count == 4)
        // A day never shows an untimed draft.
        #expect(TripAIPlacement.rows(plans: [], drafts: [idea, dayOnly], day: "2027-03-01").isEmpty)
    }

    @Test func onlySuggestedDraftsShowAndDiscardedOnesOfferUndo() {
        let all = [draft(1), draft(2, status: "discarded"), draft(3, status: "accepted"), draft(4, status: "superseded"), draft(5, status: "archived")]
        let admin = TripAIPlacement.visible(state(all), stop: stopA)
        #expect(admin.map(\.name) == ["Draft 1", "Draft 2"], "suggested, and discarded for Undo")
        let member = TripAIPlacement.visible(state(all, canManage: false), stop: stopA)
        #expect(member.map(\.name) == ["Draft 1"], "someone who can't decide has no Undo")
    }

    @Test func draftsOfAnotherStopOrDayAreNotShown() {
        let here = draft(1, start: "2027-03-01T09:00:00Z", end: "2027-03-01T10:00:00Z")
        let otherStop = draft(2, stop: stopB, start: "2027-03-01T09:00:00Z", end: "2027-03-01T10:00:00Z")
        let otherDay = draft(3, day: "2027-03-02", start: "2027-03-02T09:00:00Z", end: "2027-03-02T10:00:00Z")
        let s = state([here, otherStop, otherDay])
        let mine = TripAIPlacement.visible(s, stop: stopA)
        #expect(mine.map(\.id) == [here.id, otherDay.id])
        #expect(TripAIPlacement.rows(plans: [], drafts: mine, day: "2027-03-01") == [.draft(here)])
        #expect(TripAIPlacement.rows(plans: [], drafts: mine, day: "2027-03-02") == [.draft(otherDay)])
        #expect(TripAIPlacement.visible(s, stop: stopB).map(\.id) == [otherStop.id])
    }

    // MARK: Words

    @Test func cardWordsRenderAsTypedNotAsMarkdown() throws {
        let loud = draft(1, name: "**Louvre** [tickets](https://example.com) <b>x</b>")
        #expect(TripAIDraftText.accessibilityLabel(loud, zone: london).contains("**Louvre** [tickets](https://example.com) <b>x</b>"))
        // The card shows names, places and reasons with Text(verbatim:), never a Text(String) that reads Markdown.
        let source = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("Clearlist/ViewsTripAIDraftCard.swift")
        let text = try String(contentsOf: source, encoding: .utf8)
        for shown in ["Text(verbatim: draft.name)", "Text(verbatim: draft.reason)", "Text(verbatim: text)", "Text(verbatim: TripAIText.discardedName(draft.name))"] {
            #expect(text.contains(shown), "\(shown)")
        }
        #expect(!text.contains("Text(draft.name)") && !text.contains("Text(draft.reason)"))
    }

    @Test func tallyWordsCountMembersWhoHaventVoted() {
        let polled = draft(1, poll: true, yes: 4, no: 1)
        #expect(TripAIDecisions.tallies(state([polled], members: 7), polled) == "4 interested · 1 not for me · 2 haven't voted")
        #expect(TripAIDecisions.tallies(state([polled], members: 5), polled) == "4 interested · 1 not for me · 0 haven't voted")
        #expect(TripAIDecisions.tallies(state([polled], members: 3), polled)?.hasSuffix("0 haven't voted") == true, "never negative")
        let quiet = draft(2)
        #expect(TripAIDecisions.tallies(state([quiet]), quiet) == nil, "no poll and no votes: nothing to report")
        let closed = draft(3, yes: 1)
        #expect(TripAIDecisions.tallies(state([closed], members: 4), closed) == "1 interested · 0 not for me · 3 haven't voted", "a closed poll keeps its votes")
        #expect(TripAIDecisions.tallies(state([polled], mode: .local, members: 1), polled) == nil, "a local draft has no poll")
    }

    @Test func cardAccessibilitySaysNotConfirmed() {
        let timed = draft(1, start: "2027-03-01T09:00:00Z", end: "2027-03-01T10:00:00Z", name: "Tate Modern")
        let label = TripAIDraftText.accessibilityLabel(timed, zone: london, locale: Locale(identifier: "en_GB"))
        #expect(label.hasPrefix("AI suggestion, Tate Modern, ") && label.hasSuffix(", not confirmed"))
        #expect(label.contains("9:00") || label.contains("09:00"))
        let idea = TripAIDraftText.accessibilityLabel(draft(2, day: nil, name: "Kew"), zone: london)
        #expect(idea == "AI suggestion, Kew, Idea, not confirmed")
        #expect(TripAIText.openingHoursNotChecked == "Opening hours not checked" && TripAIText.needsChecking == "Needs checking")
    }

    @Test func timesShowInTheStopsZone() {
        let utc = draft(1, start: "2027-07-01T00:00:00Z", end: "2027-07-01T02:30:00Z")
        let en = Locale(identifier: "en_GB")
        #expect(TripAIDraftText.timeRange(utc, zone: london, locale: en) == "1:00 – 3:30", "London is an hour ahead in July")
        #expect(TripAIDraftText.timeRange(utc, zone: tokyo, locale: en) == "9:00 – 11:30")
        #expect(TripAIDraftText.timeRange(draft(2, day: nil), zone: london) == nil)
        let one = draft(3, start: "2027-07-01T00:00:00Z")
        #expect(TripAIDraftText.timeRange(one, zone: tokyo, locale: en) == "9:00")
        var routed = utc
        routed.travelMinutes = 12
        routed.travelMode = "transit"
        routed.routeCheckedAt = at("2027-06-30T23:00:00Z")
        let travel = TripAIDraftText.travel(routed, zone: london, locale: en) ?? ""
        #expect(travel.hasPrefix("About 12 min by transit, estimated at ") && travel.hasSuffix(":00"), "\(travel)")
        routed.place = TripAIPlace(name: "Tate", address: "Bankside", lat: 51.5, lng: -0.1, tz: nil, mapsId: nil)
        #expect(TripAIDraftText.place(routed) == "Tate, Bankside")
    }

    // MARK: Who decides

    @Test func membersSeeVotesButNoDecisions() {
        let open = draft(1, poll: true)
        let member = state([open], canManage: false)
        #expect(!TripAIDecisions.showsDecisions(member) && !TripAIDecisions.canPoll(member))
        #expect(TripAIDecisions.canVote(member, open), "viewers and editors vote while a poll is open")
        #expect(!TripAIDecisions.canVote(member, draft(2)), "no poll, no vote")
        #expect(!TripAIDecisions.canVote(member, draft(3, status: "discarded", poll: true)))
        let admin = state([open])
        #expect(TripAIDecisions.showsDecisions(admin) && TripAIDecisions.canPoll(admin) && TripAIDecisions.canVote(admin, open))
        let local = state([open], mode: .local)
        #expect(TripAIDecisions.showsDecisions(local) && !TripAIDecisions.canPoll(local) && !TripAIDecisions.canVote(local, open))
    }

    @Test func acceptDayAsksFirstWhenAnyDraftNeedsChecking() {
        let a = draft(1, start: "2027-03-01T09:00:00Z", end: "2027-03-01T10:00:00Z")
        let b = draft(2, start: "2027-03-01T11:00:00Z", end: "2027-03-01T12:00:00Z", validation: "needs_checking")
        let stale = draft(3, start: "2027-03-01T13:00:00Z", end: "2027-03-01T14:00:00Z", validation: "stale")
        let other = draft(4, day: "2027-03-02", start: "2027-03-02T13:00:00Z", end: "2027-03-02T14:00:00Z")
        let gone = draft(5, start: "2027-03-01T15:00:00Z", end: "2027-03-01T16:00:00Z", status: "discarded")
        let s = state([other, b, a, gone, stale])
        let day = TripAIDecisions.dayDrafts(s, stop: stopA, day: "2027-03-01")
        #expect(day.map(\.id) == [a.id, b.id, stale.id], "this day's suggested drafts, by time")
        #expect(TripAIDecisions.needsChecking(day))
        #expect(!TripAIDecisions.needsChecking([a, other]))
        #expect(TripAIDecisions.needsChecking([stale]), "a stale draft asks too")
        // The batch is the server's: 24 to accept, 50 to discard, each with the revision seen.
        let many = (1...60).map { draft($0 + 100, start: "2027-03-01T09:00:00Z", end: "2027-03-01T10:00:00Z") }
        #expect(TripAIDecisions.items(many, limit: TripAITaxonomy.maxAcceptBatch).count == 24)
        #expect(TripAIDecisions.items(many, limit: TripAITaxonomy.maxDiscardBatch).count == 50)
        #expect(TripAIDecisions.items([a], limit: 24) == [TripAIItem(suggestionId: a.id, revision: 1)])
    }

    @Test func conflictReplyNamesEachDraft() {
        let a = draft(1, name: "Tate Modern")
        let b = draft(2, name: "Kew Gardens")
        let message = TripAIDecisions.conflictMessage([TripAIConflict(suggestionId: a.id, reason: "overlap"),
                                                       TripAIConflict(suggestionId: b.id, reason: "outside_stop"),
                                                       TripAIConflict(suggestionId: UUID(), reason: "revision_changed")], drafts: [a, b])
        let lines = message.components(separatedBy: "\n")
        #expect(lines.count == 3)
        #expect(lines[0] == "Tate Modern overlaps another plan" && lines[1] == "Kew Gardens falls outside the stop's days")
        #expect(lines[2] == "AI suggestion was changed by someone else", "an unknown draft is still said")
        #expect(TripAIDecisions.conflictMessage([], drafts: []) == TripAIText.message(for: .conflict([])))
    }

    // MARK: The edit form

    private let stops = [TripAIEditStop(id: stopA, name: "London", days: ["2027-03-01", "2027-03-02"], zoneID: "Europe/London"),
                         TripAIEditStop(id: stopB, name: "Paris", days: ["2027-03-03"], zoneID: "Europe/Paris")]

    @Test func theEditFormSendsOnlyWhatChanged() throws {
        let original = draft(1, start: "2027-03-01T09:00:00Z", end: "2027-03-01T10:00:00Z", name: "Tate Modern")
        var form = TripAIEditForm(draft: original, stops: stops)
        #expect(form.problem == nil && form.changes == nil, "untouched: nothing to save")
        #expect(form.startMinute == 540 && form.endMinute == 600 && form.timed)
        form.name = "  Tate Britain "
        #expect(form.changes == TripAIChanges(name: "Tate Britain"), "a name alone is a name-only edit")
        form.name = "Tate Modern"
        form.travelMode = "transit"
        #expect(form.changes == TripAIChanges(travelMode: "transit"))
        form.travelMode = "walk"
        form.startMinute = 600
        form.endMinute = 690
        let moved = try #require(form.changes?.time)
        #expect(moved == .init(dayDate: "2027-03-01", startAt: at("2027-03-01T10:00:00Z"), endAt: at("2027-03-01T11:30:00Z")), "the whole time group")
        // Another day, in the stop's zone (an hour ahead in Paris).
        form.stopID = stopB
        form.day = "2027-03-03"
        let paris = try #require(form.changes)
        #expect(paris.listId == stopB && paris.time == .init(dayDate: "2027-03-03", startAt: at("2027-03-03T09:00:00Z"), endAt: at("2027-03-03T10:30:00Z")))
        // An Idea, and a day without times.
        form.timed = false
        #expect(form.changes?.time == .init(dayDate: "2027-03-03", startAt: nil, endAt: nil))
        form.day = nil
        form.timed = false
        #expect(form.changes?.time == .init(dayDate: nil, startAt: nil, endAt: nil))
        #expect(TripAIEditForm(draft: draft(2, day: nil), stops: stops).timed == false)
    }

    @Test func theEditFormRefusesWhatTheServerRefuses() {
        let original = draft(1, start: "2027-03-01T09:00:00Z", end: "2027-03-01T10:00:00Z")
        var form = TripAIEditForm(draft: original, stops: stops)
        form.name = "   "
        #expect(form.problem == .name && form.changes == nil)
        form.name = String(repeating: "x", count: 201)
        #expect(form.problem == .name)
        form.name = "ok"
        form.endMinute = form.startMinute
        #expect(form.problem == .ends)
        form.endMinute = form.startMinute - 30
        #expect(form.problem == .ends)
        form.startMinute = 6 * 60
        form.endMinute = 14 * 60 + 1
        #expect(form.problem == .tooLong)
        form.endMinute = 14 * 60
        #expect(form.problem == nil, "exactly 8 hours is allowed")
        form.stopID = stopB
        #expect(form.problem == .day, "the day isn't one of the new stop's")
        form.day = nil
        #expect(form.problem == .day, "a timed draft needs a day")
        form.timed = false
        #expect(form.problem == nil)
    }
}
