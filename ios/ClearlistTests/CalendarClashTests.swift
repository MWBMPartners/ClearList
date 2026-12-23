//
//  CalendarClashTests.swift
//  ClearlistTests
//
//  Adding to the phone's calendar (ARCHITECTURE A9): CalendarClashVectors.json through `CalendarClash`, as Android runs
//  them, and `InboxCalendarKeeper` over a fake calendar: access asked only by the tap, Calendar Scanning left off, and
//  each Undo rule. Nothing touches the phone's calendar.
//

import Foundation
import Testing
@testable import Clearlist

/// A calendar the test sets up.
nonisolated final class FakePhoneCalendar: InboxPhoneCalendar, @unchecked Sendable {
    private let lock = NSLock()
    private var _state: InboxCalendarAccess = .refused
    private var _answer = true
    private var _requests = 0
    private var _reads = 0
    private var _events: [CalendarClashEvent] = []
    private var _saved: [String: InboxFoundEvent] = [:]
    private var _removed: [String] = []
    private var _removeFails = false

    nonisolated init() {}

    nonisolated private func locked<T>(_ work: () -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return work()
    }

    var state: InboxCalendarAccess { get { locked { _state } } set { locked { _state = newValue } } }
    /// What the person answers to the prompt.
    var answer: Bool { get { locked { _answer } } set { locked { _answer = newValue } } }
    var requests: Int { locked { _requests } }
    var reads: Int { locked { _reads } }
    var clashEvents: [CalendarClashEvent] { get { locked { _events } } set { locked { _events = newValue } } }
    var saved: [String: InboxFoundEvent] { get { locked { _saved } } set { locked { _saved = newValue } } }
    var removed: [String] { locked { _removed } }
    var removeFails: Bool { get { locked { _removeFails } } set { locked { _removeFails = newValue } } }

    @discardableResult
    func put(_ id: String, _ title: String = "The Lanterns", start: Int = 1_804_879_800, repeats: Bool = false,
             guests: Bool = false) -> InboxKeptEvent {
        let event = InboxKeptEvent(id: id, title: title, start: start, end: start + 3600, allDay: false)
        saved[id] = InboxFoundEvent(event: event, repeats: repeats, hasGuests: guests)
        return event
    }

    nonisolated func access() -> InboxCalendarAccess { locked { _state } }
    nonisolated func requestAccess() async -> Bool {
        locked {
            _requests += 1
            _state = _answer ? .full : .refused
            return _answer
        }
    }
    nonisolated func events(from: Int, to: Int) async -> [CalendarClashEvent] {
        locked {
            _reads += 1
            return _events.filter { $0.start < to && max($0.end, $0.start + 1) > from }
        }
    }
    nonisolated func event(id: String) async -> InboxFoundEvent? { locked { _saved[id] } }
    nonisolated func found(from: Int, to: Int) async -> [InboxFoundEvent] {
        locked { _saved.values.filter { $0.event.start < to && $0.event.end > from } }
    }
    nonisolated func remove(id: String) async -> Bool {
        locked {
            guard !_removeFails, _saved.removeValue(forKey: id) != nil else { return false }
            _removed.append(id)
            return true
        }
    }
}

struct CalendarClashVectorTests {
    private struct File: Decodable { var cases: [Case] }
    private struct Case: Decodable {
        var name: String
        var draft: CalendarClashDraft
        var events: [CalendarClashEvent]
        var expected: Expected
    }
    private struct Expected: Decodable { var already: String?; var clashes: [String] }

    @Test func everyCalendarClashVector() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("CalendarClashVectors.json")
        let cases = try JSONDecoder().decode(File.self, from: Data(contentsOf: url)).cases
        #expect(cases.count >= 17)
        for entry in cases {
            for events in [entry.events, entry.events.reversed()] {
                let result = CalendarClash.check(entry.draft, events)
                #expect(result.already?.id == entry.expected.already, "\(entry.name)")
                #expect(result.clashes.map(\.id) == entry.expected.clashes, "\(entry.name)")
            }
        }
    }
}

@MainActor
struct InboxCalendarKeeperTests {
    private let calendar = FakePhoneCalendar()
    private let defaults = UserDefaults(suiteName: "calendar-\(UUID().uuidString)")!
    private var keeper: InboxCalendarKeeper { InboxCalendarKeeper(calendar: calendar, defaults: defaults) }
    private let action = UUID()

    private var draft: CalendarDraft {
        CalendarDraft.make(CalendarDraftInput(
            calendar: ShapeCalendar(title: "The Lanterns", startDate: "2027-03-12", startTime: "19:30",
                                    startZone: "Europe/London", allDay: false, endKnown: false),
            deviceZone: "Europe/London"))!
    }

    private func swimming() -> CalendarClashEvent {
        CalendarClashEvent(id: "swimming", title: "Swimming", start: draft.eventKitStart - 1800, end: draft.eventKitStart + 1800,
                           allDay: false, busy: true, declined: false, cancelled: false)
    }

    @Test func lookingNeverAsksAndReadsNothingWithoutAccess() async {
        calendar.state = .notAsked
        calendar.clashEvents = [swimming()]
        #expect(await keeper.notice(draft) == nil)
        await keeper.added("x", for: action, scope: "alice")
        _ = await keeper.undo(action, scope: "alice")
        #expect(calendar.requests == 0 && calendar.reads == 0)
    }

    @Test func theTapAsksOnceAndScanningStaysOff() async {
        calendar.state = .notAsked
        calendar.clashEvents = [swimming()]
        let notice = await keeper.prepare(draft)
        #expect(notice?.result.clashes.map(\.id) == ["swimming"] && calendar.requests == 1)
        #expect(defaults.object(forKey: InboxCalendarKeeper.scanningKey) as? Bool == false)
        _ = await keeper.prepare(draft)
        #expect(calendar.requests == 1)
    }

    @Test func aScanningChoiceAlreadyMadeIsKept() async {
        defaults.set(true, forKey: InboxCalendarKeeper.scanningKey)
        calendar.state = .notAsked
        _ = await keeper.prepare(draft)
        #expect(defaults.bool(forKey: InboxCalendarKeeper.scanningKey))
    }

    @Test func refusedIsAsBeforeAndIsNotAskedAgain() async {
        calendar.state = .notAsked
        calendar.answer = false
        calendar.clashEvents = [swimming()]
        #expect(await keeper.prepare(draft) == nil)
        #expect(await keeper.prepare(draft) == nil)
        #expect(calendar.requests == 1 && calendar.reads == 0)
        // Allowed later in Settings: scanning still wasn't chosen.
        #expect(defaults.object(forKey: InboxCalendarKeeper.scanningKey) as? Bool == false)
        calendar.state = .full
        calendar.put("e")
        #expect(await keeper.notice(draft) != nil)
    }

    private func add(_ id: String = "e") async {
        calendar.state = .full
        await keeper.added(id, for: action, scope: "alice")
    }

    @Test func undoRemovesOnlyTheOneItAdded() async {
        calendar.put("e")
        calendar.put("other")
        await add()
        #expect(await keeper.undo(action, scope: "alice") == [.removed])
        #expect(calendar.removed == ["e"] && calendar.saved["other"] != nil)
        #expect(keeper.kept(scope: "alice").events(action).isEmpty)
        #expect(await keeper.undo(action, scope: "alice").isEmpty)
    }

    @Test func aChangedEntryIsAskedAboutFirst() async {
        let was = calendar.put("e")
        await add()
        calendar.put("e", "Moved", start: was.start + 3600)
        #expect(await keeper.undo(action, scope: "alice") == [.changed(was)])
        #expect(calendar.removed.isEmpty && keeper.kept(scope: "alice").events(action) == [was])
        #expect(await keeper.remove(was, evenIfChanged: true) == .removed)
    }

    @Test func repeatingAndInvitedEntriesAreLeft() async {
        calendar.put("e")
        await add()
        calendar.put("e", repeats: true)
        #expect(await keeper.undo(action, scope: "alice") == [.repeats])
        calendar.put("g")
        await add("g")
        calendar.put("g", guests: true)
        #expect(await keeper.undo(action, scope: "alice") == [.hasGuests])
        #expect(calendar.removed.isEmpty)
    }

    @Test func goneAccessTakenAwayAndAFailedRemovalAreSaid() async {
        calendar.put("e")
        await add()
        calendar.saved = [:]
        #expect(await keeper.undo(action, scope: "alice") == [.gone])
        calendar.put("e")
        await add()
        calendar.state = .refused
        #expect(await keeper.undo(action, scope: "alice") == [.noAccess])
        calendar.put("e")
        await add()
        calendar.removeFails = true
        #expect(await keeper.undo(action, scope: "alice") == [.failed])
        #expect(calendar.removed.isEmpty)
    }

    /// The calendar gave the entry a new identifier.
    private func reidentify(_ id: String, as new: String) {
        var saved = calendar.saved
        var found = saved.removeValue(forKey: id)!
        found.event.id = new
        saved[new] = found
        calendar.saved = saved
    }

    @Test func anEntryWithANewIdentifierIsFoundByItsExactCopy() async {
        calendar.put("e")
        await add()
        reidentify("e", as: "synced")
        // Neither of these is exact: another name, another time.
        calendar.put("name", "Lanterns")
        calendar.put("time", start: 1_804_879_860)
        // It may be the person's own, so nothing goes until they say.
        let kept = keeper.kept(scope: "alice").events(action)[0]
        #expect(await keeper.undo(action, scope: "alice") == [.changed(kept)])
        #expect(calendar.removed.isEmpty && keeper.kept(scope: "alice").events(action) == [kept])
        #expect(await keeper.remove(kept, evenIfChanged: true) == .removed)
        #expect(calendar.removed == ["synced"])
    }

    @Test func theOneThatWasThereBeforeIsNeverTakenForTheAddedOne() async {
        calendar.put("mine")
        calendar.put("e")
        await add()
        // The person deletes the new one in Calendar.
        var saved = calendar.saved
        saved["e"] = nil
        calendar.saved = saved
        #expect(await keeper.undo(action, scope: "alice") == [.gone])
        #expect(calendar.removed.isEmpty && calendar.saved["mine"] != nil)
    }

    @Test func besideTheOneThatWasThereTheAddedOneIsStillFoundByItsCopy() async {
        calendar.put("mine")
        calendar.put("e")
        await add()
        reidentify("e", as: "synced")
        let kept = keeper.kept(scope: "alice").events(action)[0]
        #expect(await keeper.undo(action, scope: "alice") == [.changed(kept)])
        #expect(await keeper.remove(kept, evenIfChanged: true) == .removed)
        #expect(calendar.removed == ["synced"] && calendar.saved["mine"] != nil)
    }

    @Test func aNewIdentifierWithNoExactCopyIsGone() async {
        calendar.put("e")
        await add()
        calendar.saved = [:]
        calendar.put("other", "Lanterns")
        #expect(await keeper.undo(action, scope: "alice") == [.gone])
        #expect(calendar.removed.isEmpty)
    }

    @Test func twoExactCopiesAreBothLeft() async {
        calendar.put("e")
        await add()
        reidentify("e", as: "one")
        calendar.put("two")
        #expect(await keeper.undo(action, scope: "alice") == [.failed])
        #expect(calendar.removed.isEmpty && calendar.saved.count == 2)
    }

    @Test func whatIsKeptIsByAccountAndGoesWithIt() async {
        calendar.put("e")
        await add()
        #expect(keeper.kept(scope: "bob").events(action).isEmpty)
        #expect(await keeper.undo(action, scope: "bob").isEmpty)
        InboxCalendarKept.removeAll(scope: "alice", defaults: defaults)
        #expect(keeper.kept(scope: "alice").events(action).isEmpty)
    }

    @Test func theLinesAndTheNoteSayIt() {
        var event = swimming()
        event.start = 1_804_878_000
        #expect(InboxCalendarText.clash([event], locale: Locale(identifier: "en_GB"), zone: .gmt)
                == "At the same time: Swimming, 19:00")
        #expect(InboxCalendarText.undone([.removed, .removed]) == "Removed from your calendar.")
        #expect(InboxCalendarText.undone([.changed(InboxKeptEvent(id: "e", title: "", start: 0, end: 0, allDay: false))]) == nil)
        #expect(IdeaSuggestions.fold("É") == "e" && CalendarClash.key(" éye  TEST! ") == "eyetest")
    }
}
